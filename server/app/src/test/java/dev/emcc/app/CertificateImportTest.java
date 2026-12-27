package dev.emcc.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.ecore.ECore;
import dev.emcc.ecore.ECoreConfig;
import dev.emcc.ecore.plugin.ListenerConfig;
import dev.emcc.ecore.plugin.TlsCredentials;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

/**
 * CR-0064 (M11 C11): the certificate import's checks and writes, on a folder of its own with a running ECore. The
 * stores are made here with {@code keytool}; the passwords are test-only.
 */
@ExtendWith(OutputCaptureExtension.class)
class CertificateImportTest {

  private static final String PASSWORD = "test-only-imp0rt";

  @TempDir Path emcc;
  @TempDir Path keys;
  @TempDir Path data;
  @TempDir Path plugins;
  private ECore core;
  private StandardEnvironment environment;
  private CertificateImport importer;
  private final SkippingClock clock = new SkippingClock();
  private Path credentials;

  @BeforeEach
  void start() throws Exception {
    credentials = Files.createDirectories(emcc.resolve("settings").resolve("credentials"));
    keytool("-genkeypair", "-alias", "ca", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=import test CA", "-validity", "400",
        "-ext", "bc:c", "-storetype", "PKCS12", "-keystore", "ca.p12", "-storepass", PASSWORD);
    keytool("-exportcert", "-rfc", "-alias", "ca", "-keystore", "ca.p12", "-storepass", PASSWORD, "-file", "ca.pem");
    keytool("-importcert", "-noprompt", "-alias", "ca", "-file", "ca.pem", "-storetype", "PKCS12", "-keystore", "trust.p12",
        "-storepass", PASSWORD);
    client("client", "client.p12", "200");
    core = new ECore(ECoreConfig.defaults().dataDirectory(data).pluginsDirectory(plugins).listeners(new ListenerConfig(10, Map.of())));
    core.start();
    environment = new StandardEnvironment();
    importer = new CertificateImport(emcc, environment, core::plugins, null, null, clock);
  }

  @AfterEach
  void stop() {
    core.close();
  }

  @Test
  void checksWithoutWritingThenImportsPrivateFilesThatEcoreUsesAtOnce(CapturedOutput output) throws Exception {
    CertificateImport.Answer checked = importer.check(tls("north", false), "localhost");
    assertThat(checked.written()).isFalse();
    assertThat(checked.replaces()).isFalse();
    assertThat(checked.confirm()).isEmpty();
    assertThat(checked.identity()).extracting(d -> d.subject()).containsExactly("CN=client", "CN=import test CA");
    assertThat(checked.trusted()).hasSize(1);
    assertThat(checked.applies()).isEqualTo("new-handshakes");
    assertThat(files()).as("a check writes nothing").isEmpty();

    CertificateImport.Answer done = importer.importNow(tls("north", false), "localhost", "admin-1");
    assertThat(done.written()).isTrue();
    assertThat(files()).hasSize(3).anyMatch(f -> f.equals("tls-north.properties"))
        .anyMatch(f -> f.matches("tls-north-trust-\\d{8}T\\d{6}Z\\.p12")).anyMatch(f -> f.matches("tls-north-key-\\d{8}T\\d{6}Z\\.p12"));
    for (String f : files()) {
      assertThat(SettingsFiles.readableByOthers(credentials.resolve(f))).as(f + " is private (ADR-0060's check finds nothing)").isFalse();
    }
    String properties = Files.readString(credentials.resolve("tls-north.properties"), StandardCharsets.ISO_8859_1);
    assertThat(properties).contains("emc2.tls.north.trust-store=%emcc%/settings/credentials/tls-north-trust-")
        .contains("emc2.tls.north.key-store-password=" + PASSWORD).contains("emc2.tls.north.trust-store-type=PKCS12");
    assertThat(core.plugins().tlsCredentials().get("north").read()).as("used at once").isInstanceOf(TlsCredentials.Usable.class);

    String json = JsonMapper.builder().build().writeValueAsString(List.of(checked, done));
    assertThat(json).as("never a password or a path in an answer").doesNotContain(PASSWORD).doesNotContain(emcc.toString().replace('\\', '/'))
        .doesNotContain("p12");
    assertThat(output.getAll()).contains("Certificate import by admin-1: TLS credential north, new; identity CN=client, issuer CN=import test CA")
        .contains("trust store of 1 certificates").doesNotContain(PASSWORD);
  }

  @Test
  void aWrongPasswordWritesNothingAndSaysWhich(CapturedOutput output) throws Exception {
    CertificateImport.Request wrong = new CertificateImport.Request("tls", "north", part("pkcs12", "trust.p12", "not-the-one"),
        part("pkcs12", "client.p12", PASSWORD), false, false);
    assertThatThrownBy(() -> importer.importNow(wrong, "localhost", "admin-1")).isInstanceOf(CertificateImport.Refused.class)
        .hasMessage("the trust store cannot be read: the password is wrong");
    assertThat(files()).isEmpty();
    assertThat(core.plugins().tlsCredentials()).isEmpty();
    assertThat(output.getAll()).contains("Certificate import by admin-1: TLS credential north refused: the trust store cannot be read: the"
        + " password is wrong").doesNotContain("not-the-one");
  }

  @Test
  void replacingNeedsConfirmationAndKeepsThePreviousFilesOnce() throws Exception {
    importer.importNow(tls("north", false), "localhost", "admin-1");
    List<String> first = files();
    TlsCredentials credential = core.plugins().tlsCredentials().get("north");

    assertThat(importer.check(tls("north", false), "localhost").confirm()).containsExactly("replace");
    assertThatThrownBy(() -> importer.importNow(tls("north", false), "localhost", "admin-1"))
        .isInstanceOfSatisfying(CertificateImport.Refused.class, r -> assertThat(r.status()).isEqualTo(HttpStatus.CONFLICT))
        .hasMessage("the TLS credential north exists: confirm Replace");

    clock.skip(Duration.ofSeconds(1)); // a new second: new names (TEST-6: no sleep)
    client("client2", "client2.p12", "200");
    CertificateImport.Answer second = importer.importNow(new CertificateImport.Request("tls", "north", part("pkcs12", "trust.p12", PASSWORD),
        part("pkcs12", "client2.p12", PASSWORD), true, false), "localhost", "admin-1");
    assertThat(second.replaces()).isTrue();
    assertThat(second.warnings()).anyMatch(w -> w.startsWith("Links already connected keep the old credential"));
    assertThat(core.plugins().tlsCredentials().get("north")).as("replaced in place").isSameAs(credential);
    assertThat(((TlsCredentials.Usable) credential.read()).identity().getFirst().getSubjectX500Principal().getName()).isEqualTo("CN=client2");
    List<String> previous = files().stream().filter(f -> f.endsWith(".previous")).toList();
    assertThat(previous).containsExactlyInAnyOrderElementsOf(first.stream().map(f -> f + ".previous").toList());
    for (String f : previous) {
      assertThat(SettingsFiles.readableByOthers(credentials.resolve(f))).as(f).isFalse();
    }

    clock.skip(Duration.ofSeconds(1));
    importer.importNow(tls("north", true), "localhost", "admin-1");
    assertThat(files().stream().filter(f -> f.endsWith(".previous"))).as("kept once: the older ones are gone").hasSize(3)
        .noneMatch(f -> previous.contains(f) && !f.equals("tls-north.properties.previous")); // that one is overwritten
    assertThat(files()).hasSize(6);
  }

  @Test
  void keysThatWouldWinOverTheFileOrAreSetElsewhereRefuseTheImport() throws Exception {
    environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
        new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            Map.of("EMC2_TLS_NORTH_TRUSTSTOREPASSWORD", "x")));
    assertThatThrownBy(() -> importer.check(tls("north", false), "localhost")).hasMessage("emc2.tls.north.truststorepassword is set by an"
        + " environment variable, which wins over the credentials file: the import would have no effect. Remove it there first.");
    environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
        new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, Map.of()));

    Files.writeString(emcc.resolve("settings").resolve("emcc.properties"), "emc2.tls.north.trust-store=x.p12\n");
    assertThatThrownBy(() -> importer.check(tls("north", false), "localhost"))
        .hasMessage("emc2.tls.north.trust-store is also set in settings/emcc.properties: remove it there, or edit that file by hand");
    Files.writeString(emcc.resolve("settings").resolve("emcc.properties"), "emc2.listeners.credentials.north.trust-store=x.p12\n");
    assertThat(importer.check(tls("north", false), "localhost").warnings()).contains("The deprecated lines"
        + " emc2.listeners.credentials.north.* in settings/emcc.properties are no longer used once this credential is imported.");
    assertThat(files()).isEmpty();
  }

  @Test
  void aStoreOfSeveralKeysNeedsItsAliasAndACertificateNearItsEndNeedsAConfirmation() throws Exception {
    client("soon", "client.p12", "10"); // a second key in client.p12, ten days left
    CertificateImport.Request any = tls("north", false);
    assertThatThrownBy(() -> importer.check(any, "localhost")).hasMessage("the key store holds 2 keys: pick one of client, soon");

    CertificateImport.Request soon = new CertificateImport.Request("tls", "north", part("pkcs12", "trust.p12", PASSWORD),
        new CertificateImport.Part("pkcs12", base64("client.p12"), null, PASSWORD.toCharArray(), "soon"), false, false);
    CertificateImport.Answer checked = importer.check(soon, "localhost");
    assertThat(checked.confirm()).containsExactly("expires-soon");
    assertThat(checked.identity().getFirst().state()).isEqualTo("soon");
    CertificateImport.Request again = new CertificateImport.Request("tls", "north", part("pkcs12", "trust.p12", PASSWORD),
        new CertificateImport.Part("pkcs12", base64("client.p12"), null, PASSWORD.toCharArray(), "soon"), false, false);
    assertThatThrownBy(() -> importer.importNow(again, "localhost", "admin-1")).hasMessageContaining("confirm it");
    CertificateImport.Request confirmed = new CertificateImport.Request("tls", "north", part("pkcs12", "trust.p12", PASSWORD),
        new CertificateImport.Part("pkcs12", base64("client.p12"), null, PASSWORD.toCharArray(), "soon"), false, true);
    importer.importNow(confirmed, "localhost", "admin-1");
    TlsCredentials.Usable used = (TlsCredentials.Usable) core.plugins().tlsCredentials().get("north").read();
    assertThat(used.identity().getFirst().getSubjectX500Principal().getName()).as("the chosen key, written alone").isEqualTo("CN=soon");
  }

  @Test
  void aPemTrustAndNamesOutOfRuleAreCheckedAndAnExpiredCertificateIsRefused() throws Exception {
    CertificateImport.Request pem = new CertificateImport.Request("tls", "north", new CertificateImport.Part("pem", base64("ca.pem"), null,
        null, null), null, false, false);
    assertThat(importer.check(pem, "localhost").trusted()).hasSize(1);
    assertThatThrownBy(() -> importer.check(new CertificateImport.Request("tls", "North", null, null, false, false), "localhost"))
        .hasMessage("a TLS credential's name is 1 to 64 lower-case letters, digits and hyphens");
    CertificateImport later = new CertificateImport(emcc, environment, core::plugins, null, null,
        Clock.fixed(Instant.now().plus(Duration.ofDays(250)), ZoneOffset.UTC));
    assertThatThrownBy(() -> later.check(tls("north", false), "localhost")).hasMessageStartingWith("the certificate (CN=client) expired on ");
  }

  @Test
  void theFirstHttpsCertificateAppliesAtTheNextStartAndSaysWhere() throws Exception {
    keytool("-genkeypair", "-alias", "emcc", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=emcc.test", "-validity", "100",
        "-ext", "san=dns:emcc.test", "-storetype", "PKCS12", "-keystore", "https.p12", "-storepass", PASSWORD);
    CertificateImport.Request request = new CertificateImport.Request("https", null, null, part("pkcs12", "https.p12", PASSWORD), false,
        false);
    CertificateImport.Answer done = importer.importNow(request, "localhost", "admin-1");
    assertThat(done.applies()).isEqualTo("next-start");
    assertThat(done.httpsAddress()).isEqualTo("https://localhost:8080/");
    assertThat(done.warnings()).anyMatch(w -> w.startsWith("None of the certificate's host names (DNS:emcc.test) is localhost"))
        .anyMatch(w -> w.contains("HSTS")).anyMatch(w -> w.startsWith("HTTPS starts at the next start of emcc"));
    assertThat(Files.readString(credentials.resolve("https.properties"), StandardCharsets.ISO_8859_1))
        .contains("spring.ssl.bundle.jks.emcc.keystore.location=%emcc%/settings/credentials/https-key-")
        .contains("spring.ssl.bundle.jks.emcc.keystore.type=PKCS12");
  }

  @Test
  void onlyHttpsOrPlainHttpFromThisComputerWithoutAProxyMayCarryThePassword() {
    MockHttpServletRequest local = new MockHttpServletRequest();
    local.setRemoteAddr("127.0.0.1");
    assertThat(CertificateImportController.transport(local, false)).isNull();
    assertThat(CertificateImportController.transport(local, true)).endsWith("behind a reverse proxy, only HTTPS");

    MockHttpServletRequest other = new MockHttpServletRequest();
    other.setRemoteAddr("192.0.2.7");
    assertThat(CertificateImportController.transport(other, false)).endsWith("over plain HTTP from another computer");
    other.setSecure(true);
    assertThat(CertificateImportController.transport(other, true)).isNull();

    for (String header : List.of("Forwarded", "X-Forwarded-For", "X-Forwarded-Proto", "X-Real-IP")) {
      MockHttpServletRequest proxied = new MockHttpServletRequest();
      proxied.setRemoteAddr("::1");
      proxied.addHeader(header, "x");
      assertThat(CertificateImportController.transport(proxied, false)).as(header).endsWith("came through a proxy");
    }
  }

  @Test
  void keepsALogLineOneLine() { // the review's R3: a name from an uploaded certificate
    assertThat(CertificateImport.printable("CN=a" + (char) 10 + "b,O=c")).isEqualTo("CN=a" + (char) 92 + "u000ab,O=c");
  }

  @Test
  void readsTheRequestsJson() {
    CertificateImport.Request r = CertificateImportController.parse(("{\"kind\":\"https\",\"identity\":{\"format\":\"pkcs12\",\"file\":\"AA==\","
        + "\"password\":\"x-1\"},\"replace\":true}").getBytes(StandardCharsets.UTF_8));
    assertThat(r.kind()).isEqualTo("https");
    assertThat(r.identity().password()).containsExactly('x', '-', '1');
    assertThat(r.replace()).isTrue();
    assertThat(r.confirmSoon()).isFalse();
    assertThat(r.toString()).doesNotContain("x-1");
  }

  private CertificateImport.Request tls(String name, boolean replace) throws IOException {
    return new CertificateImport.Request("tls", name, part("pkcs12", "trust.p12", PASSWORD), part("pkcs12", "client.p12", PASSWORD), replace,
        false);
  }

  private CertificateImport.Part part(String format, String file, String password) throws IOException {
    return new CertificateImport.Part(format, base64(file), null, password.toCharArray(), null);
  }

  private String base64(String file) throws IOException {
    return Base64.getEncoder().encodeToString(Files.readAllBytes(keys.resolve(file)));
  }

  private List<String> files() throws IOException {
    try (Stream<Path> all = Files.list(credentials)) {
      return all.map(p -> p.getFileName().toString()).sorted().toList();
    }
  }

  /** A client key in {@code store}, signed by the test CA, valid for {@code days}. */
  private void client(String alias, String store, String days) throws Exception {
    keytool("-genkeypair", "-alias", alias, "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=" + alias, "-validity", days,
        "-storetype", "PKCS12", "-keystore", store, "-storepass", PASSWORD);
    keytool("-certreq", "-alias", alias, "-keystore", store, "-storepass", PASSWORD, "-file", alias + ".csr");
    keytool("-gencert", "-alias", "ca", "-keystore", "ca.p12", "-storepass", PASSWORD, "-infile", alias + ".csr", "-outfile", alias + ".crt",
        "-rfc", "-validity", days);
    if (!Files.exists(keys.resolve("ca-in-" + store))) {
      keytool("-importcert", "-noprompt", "-alias", "ca", "-file", "ca.pem", "-keystore", store, "-storepass", PASSWORD);
      Files.writeString(keys.resolve("ca-in-" + store), "");
    }
    keytool("-importcert", "-noprompt", "-alias", alias, "-file", alias + ".crt", "-keystore", store, "-storepass", PASSWORD);
  }

  private void keytool(String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "keytool").toString()));
    command.addAll(List.of(args));
    Process p = new ProcessBuilder(command).directory(keys.toFile()).redirectErrorStream(true).start();
    String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(p.waitFor()).as(out).isZero();
  }
}
