package dev.emcc.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ssl.SslBundleRegistry;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * CR-0064 point 9 (C11): over HTTPS, a renewed certificate imported in Settings is served to new connections without a
 * restart, and the old key store is kept as {@code .previous}. The emcc folder is the test's own; the certificates are
 * made here with {@code keytool}, their passwords test-only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.ssl.bundle.jks.emcc.keystore.location=file:target/cert-import-https/settings/credentials/https-old.p12",
    "spring.ssl.bundle.jks.emcc.keystore.password=test-only-old",
    "spring.ssl.bundle.jks.emcc.keystore.type=PKCS12",
    "spring.ssl.bundle.watch.file.quiet-period=500ms"}) // so the watch of the old store acts within the test
@ActiveProfiles(LoginConfiguration.DEV_PROFILE)
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
class CertificateImportHttpsTest {

  private static final Path EMCC = Path.of("target", "cert-import-https").toAbsolutePath();
  private static final Path CREDENTIALS = EMCC.resolve("settings").resolve("credentials");
  @TempDir static Path folder;

  @Autowired private Environment environment;

  static { // before the context: the bundle's store must exist, named by the folder's https.properties as an admin wrote it
    try {
      if (Files.exists(EMCC)) {
        try (var all = Files.walk(EMCC)) {
          all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
      }
      Files.createDirectories(CREDENTIALS);
      keytool("-genkeypair", "-alias", "emcc", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=old.emcc.test", "-ext",
          "SAN=dns:localhost,ip:127.0.0.1", "-validity", "20", "-storetype", "PKCS12", "-keystore", "https-old.p12", "-storepass",
          "test-only-old");
      keytool("-genkeypair", "-alias", "emcc", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=new.emcc.test", "-ext",
          "SAN=dns:localhost,ip:127.0.0.1", "-validity", "300", "-storetype", "PKCS12", "-keystore", "new.p12", "-storepass",
          "test-only-new");
      Files.writeString(CREDENTIALS.resolve("https.properties"), """
          spring.ssl.bundle.jks.emcc.keystore.location=%emcc%/settings/credentials/https-old.p12
          spring.ssl.bundle.jks.emcc.keystore.password=test-only-old
          emc2.https.hsts-max-age=0
          """);
    } catch (Exception e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  @TestConfiguration
  static class Folder {
    @Bean
    @Primary
    CertificateImport testCertificateImport(ConfigurableEnvironment environment, ECoreLifecycle ecore,
        ObjectProvider<SslBundleRegistry> registry, ObjectProvider<SslBundles> bundles) {
      return new CertificateImport(EMCC, environment, () -> ecore.core().plugins(), registry.getIfAvailable(), bundles.getIfAvailable(),
          Clock.systemUTC());
    }
  }

  @DynamicPropertySource
  static void folders(DynamicPropertyRegistry registry) {
    registry.add("emc2.plugins.directory", () -> folder.resolve("plugins").toString());
    registry.add("emc2.data.directory", () -> folder.resolve("data").toString());
  }

  @Test
  void aRenewedCertificateServesNewConnectionsWithoutARestart(CapturedOutput output) throws Exception {
    assertThat(served()).isEqualTo("CN=old.emcc.test");
    String body = "{\"kind\":\"https\",\"identity\":{\"format\":\"pkcs12\",\"file\":\""
        + Base64.getEncoder().encodeToString(Files.readAllBytes(CREDENTIALS.resolve("new.p12"))) + "\",\"password\":\"test-only-new\"}";

    HttpResponse<String> checked = post(CertificateImportController.CHECK_PATH, body + "}");
    assertThat(checked.statusCode()).as(checked.body()).isEqualTo(200);
    assertThat(checked.body()).contains("\"confirm\":[\"replace\"]").contains("\"applies\":\"new-connections\"").doesNotContain("test-only");
    assertThat(post(CertificateImportController.IMPORT_PATH, body + "}").statusCode()).as("Replace not confirmed").isEqualTo(409);

    HttpResponse<String> done = post(CertificateImportController.IMPORT_PATH, body + ",\"replace\":true}");
    assertThat(done.statusCode()).as(done.body()).isEqualTo(200);
    assertThat(done.headers().firstValue("Cache-Control")).hasValueSatisfying(v -> assertThat(v).contains("no-store"));
    assertThat(done.body()).contains("\"written\":true").doesNotContain("test-only");
    assertThat(served()).as("a new connection gets the new certificate").isEqualTo("CN=new.emcc.test");
    assertThat(Files.exists(CREDENTIALS.resolve("https-old.p12.previous"))).isTrue();
    assertThat(Files.exists(CREDENTIALS.resolve("https-old.p12"))).as("the store the server started with stays: Spring watches it").isTrue();
    assertThat(Files.readString(CREDENTIALS.resolve("https.properties"), StandardCharsets.ISO_8859_1))
        .contains("emc2.https.hsts-max-age=0").as("the admin's other lines stay").contains("keystore.password=test-only-new");
    assertThat(Files.readString(CREDENTIALS.resolve("https.properties.previous"))).contains("https-old.p12");

    Thread.sleep(2000); // past the watch's quiet period
    HttpResponse<String> panel = HttpClient.newBuilder().sslContext(trustAll()).build()
        .send(HttpRequest.newBuilder(uri(CertificatesController.PATH)).build(), HttpResponse.BodyHandlers.ofString());
    assertThat(panel.body()).as("the panel follows").contains("\"subject\":\"CN=new.emcc.test\"").contains("\"error\":null");
    assertThat(served()).as("the watch does not bring the old one back").isEqualTo("CN=new.emcc.test");
    assertThat(output.getAll()).contains("Certificate import by ").contains("the HTTPS certificate, replaced; identity CN=new.emcc.test")
        .doesNotContain("test-only-new").doesNotContain("SSL reload error");
  }

  private String served() throws Exception {
    try (SSLSocket socket = (SSLSocket) trustAll().getSocketFactory().createSocket(InetAddress.getLoopbackAddress(),
        Integer.parseInt(environment.getRequiredProperty("local.server.port")))) {
      socket.startHandshake();
      return ((X509Certificate) socket.getSession().getPeerCertificates()[0]).getSubjectX500Principal().getName();
    }
  }

  private HttpResponse<String> post(String path, String body) throws Exception {
    return HttpClient.newBuilder().sslContext(trustAll()).connectTimeout(Duration.ofSeconds(5)).build()
        .send(HttpRequest.newBuilder(uri(path)).header("Origin", "https://127.0.0.1:" + environment.getRequiredProperty("local.server.port"))
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private URI uri(String path) {
    return URI.create("https://127.0.0.1:" + environment.getRequiredProperty("local.server.port") + path);
  }

  /** The test checks which certificate is served, not whether it is trusted. */
  private static SSLContext trustAll() throws Exception {
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(null, new TrustManager[] {new X509TrustManager() {
      @Override
      public void checkClientTrusted(X509Certificate[] chain, String authType) {}

      @Override
      public void checkServerTrusted(X509Certificate[] chain, String authType) {}

      @Override
      public X509Certificate[] getAcceptedIssuers() {
        return new X509Certificate[0];
      }
    }}, null);
    return context;
  }

  private static void keytool(String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "keytool").toString()));
    command.addAll(List.of(args));
    Process p = new ProcessBuilder(command).directory(CREDENTIALS.toFile()).redirectErrorStream(true).start();
    String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    try (InputStream ignored = p.getErrorStream()) {
      assertThat(p.waitFor()).as(out).isZero();
    }
  }
}
