package dev.emcc.ecore;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.plugin.CertificateDetails;
import dev.emcc.ecore.plugin.ListenerConfig;
import dev.emcc.ecore.plugin.PluginFolders;
import dev.emcc.ecore.plugin.TlsCredentials;
import dev.emcc.sdk.User;
import dev.emcc.sdk.json.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Owner AQI (M11): the TLS credentials' certificates in full, with the links that use each, for Settings › Certificates. */
class CertificatesTest {

  /** A plugin whose links each have a name and name a TLS credential. */
  private static final String MANIFEST = """
      {"id": "alpha", "name": "Alpha links", "version": "0.1.0", "sdkVersion": "^1.0.0", "kind": "general",
       "server": {"entryClass": "%s"},
       "settings": {"type": "object", "additionalProperties": false, "properties": {
         "fallback": {"type": "string", "x-emc2": {"kind": "tls-credential"}},
         "links": {"type": "array", "default": [], "items": {"$ref": "#/$defs/link"}}},
        "$defs": {"link": {"type": "object", "additionalProperties": false, "properties": {
          "name": {"type": "string"},
          "transport": {"type": "string", "enum": ["tcp", "tls"], "default": "tls"},
          "credential": {"type": "string", "x-emc2": {"kind": "tls-credential", "enabledWhen": {"property": "transport", "in": ["tls"]}}}}}}}}
      """;

  @TempDir Path data;
  @TempDir Path plugins;
  @TempDir Path keys;

  @BeforeEach
  void makeAChainSignedByACa() throws Exception {
    keytool("-genkeypair", "-alias", "ca", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=emcc test CA", "-validity", "400",
        "-ext", "bc:c", "-storetype", "PKCS12", "-keystore", "ca.p12", "-storepass", "test-only-1");
    keytool("-exportcert", "-rfc", "-alias", "ca", "-keystore", "ca.p12", "-storepass", "test-only-1", "-file", "ca.crt");
    keytool("-genkeypair", "-alias", "client", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=emcc-client", "-validity", "400",
        "-storetype", "PKCS12", "-keystore", "client.p12", "-storepass", "test-only-1");
    keytool("-certreq", "-alias", "client", "-keystore", "client.p12", "-storepass", "test-only-1", "-file", "client.csr");
    keytool("-gencert", "-alias", "ca", "-keystore", "ca.p12", "-storepass", "test-only-1", "-infile", "client.csr", "-outfile",
        "client.crt", "-rfc", "-sigalg", "SHA256withRSA", "-validity", "200", "-ext", "san=dns:emcc.test,ip:127.0.0.1", "-ext", "ku:c=digitalSignature,keyAgreement",
        "-ext", "eku=clientAuth");
    keytool("-importcert", "-noprompt", "-alias", "ca", "-file", "ca.crt", "-keystore", "client.p12", "-storepass", "test-only-1");
    keytool("-importcert", "-noprompt", "-alias", "client", "-file", "client.crt", "-keystore", "client.p12", "-storepass", "test-only-1");
    keytool("-importcert", "-noprompt", "-alias", "ca", "-file", "ca.crt", "-storetype", "PKCS12", "-keystore", "trust.p12",
        "-storepass", "test-only-1");
  }

  @Test
  void givesEveryCredentialsCertificatesInFullAndTheLinksThatUseIt() {
    TlsCredentials.Store client = new TlsCredentials.Store(keys.resolve("client.p12"), TlsCredentials.StoreType.PKCS12, "test-only-1");
    TlsCredentials.Store trust = new TlsCredentials.Store(keys.resolve("trust.p12"), TlsCredentials.StoreType.PKCS12, "test-only-1");
    ListenerConfig listeners = new ListenerConfig(10, Map.of(
        "tak", new TlsCredentials("emc2.tls.tak", trust, new TlsCredentials.KeyStoreIdentity(client)),
        "broken", new TlsCredentials("emc2.tls.broken", new TlsCredentials.Store(keys.resolve("trust.p12"), TlsCredentials.StoreType.PKCS12,
            "wrong"), null)));
    new PluginFolders(plugins).install("alpha", MANIFEST.formatted(PluginFolders.ENTRY_CLASS), true);
    try (ECore core = new ECore(ECoreConfig.defaults().dataDirectory(data).pluginsDirectory(plugins).listeners(listeners))) {
      core.start();
      core.plugins().settings().change("alpha", (JsonObject) dev.emcc.ecore.json.ModelJson.toJsonValue(core.json().parse("""
          {"fallback": "tak", "links": [{"name": "North", "credential": "tak"}, {"name": "South", "credential": "other"},
                                         {"credential": "tak"}, {"name": "tak", "credential": ""},
                                         {"name": "tak", "transport": "tcp", "credential": "tak"}, {"name": "tak", "transport": "tcp"}]}""")),
          User.noLoginUser());
      Instant now = Instant.now();

      List<Certificates.Credential> credentials = new Certificates(core.plugins(), core.json()).credentials(now);

      assertThat(credentials).extracting(Certificates.Credential::name).containsExactly("broken", "tak");
      assertThat(credentials.get(0).error()).contains("password is wrong");
      assertThat(credentials.get(0).identity()).isEmpty();
      assertThat(credentials.get(0).usedBy()).isEmpty();
      Certificates.Credential tak = credentials.get(1);
      assertThat(tak.setting()).isEqualTo("emc2.tls.tak");
      assertThat(tak.identity()).extracting(CertificateDetails::subject).containsExactly("CN=emcc-client", "CN=emcc test CA");
      CertificateDetails own = tak.identity().getFirst();
      assertThat(own.issuer()).isEqualTo("CN=emcc test CA");
      assertThat(own.state()).isEqualTo("valid");
      assertThat(own.notAfterMillis()).isGreaterThan(own.notBeforeMillis());
      assertThat(own.hostNames()).containsExactly("DNS:emcc.test", "IP:127.0.0.1");
      assertThat(own.keyUsage()).containsExactly("digitalSignature", "keyAgreement");
      assertThat(own.extendedKeyUsage()).containsExactly("clientAuth");
      assertThat(own.ca()).isFalse();
      assertThat(own.keyType()).isEqualTo("EC");
      assertThat(own.keySize()).isEqualTo(256);
      assertThat(own.signatureAlgorithm()).isEqualTo("SHA256withRSA");
      assertThat(own.serial()).matches("[0-9A-F]+");
      assertThat(own.sha256()).matches("([0-9A-F]{2}:){31}[0-9A-F]{2}");
      CertificateDetails ca = tak.identity().get(1);
      assertThat(ca.ca()).isTrue();
      assertThat(ca.keyType()).isEqualTo("RSA");
      assertThat(ca.keySize()).isEqualTo(2048);
      assertThat(tak.trusted()).singleElement().satisfies(t -> assertThat(t.sha256()).isEqualTo(ca.sha256()));
      assertThat(tak.usedBy()).containsExactlyInAnyOrder(
          new Certificates.Use("alpha", "Alpha links", "/fallback", "", false),
          new Certificates.Use("alpha", "Alpha links", "/links/0/credential", "North", false),
          new Certificates.Use("alpha", "Alpha links", "/links/2/credential", "", false),
          new Certificates.Use("alpha", "Alpha links", "/links/3/credential", "tak", true)); // C11: empty is the link's name; not over tcp
      assertThat(credentials.toString()).as("never a path or a password").doesNotContain("test-only-1").doesNotContain("p12")
          .doesNotContain(keys.toString());

      assertThat(new Certificates(core.plugins(), core.json()).credentials(now.plusSeconds(190L * 86_400)).get(1).identity().getFirst()
          .state()).as("within 30 days of its end").isEqualTo("soon");
      assertThat(new Certificates(core.plugins(), core.json()).credentials(now.plusSeconds(300L * 86_400)).get(1).identity().getFirst()
          .state()).isEqualTo("expired");
      assertThat(new Certificates(core.plugins(), core.json()).credentials(now.minusSeconds(86_400)).get(1).identity().getFirst()
          .state()).isEqualTo("not-yet");
    }
  }

  private void keytool(String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "keytool").toString()));
    command.addAll(List.of(args));
    Process p = new ProcessBuilder(command).directory(keys.toFile()).redirectErrorStream(true).start();
    String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(p.waitFor()).as(output).isZero();
    assertThat(Files.isDirectory(keys)).isTrue();
  }
}
