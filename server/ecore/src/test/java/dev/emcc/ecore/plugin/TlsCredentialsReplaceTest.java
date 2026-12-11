package dev.emcc.ecore.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.ecore.plugin.TlsCredentials.KeyStoreIdentity;
import dev.emcc.ecore.plugin.TlsCredentials.Store;
import dev.emcc.ecore.plugin.TlsCredentials.StoreType;
import dev.emcc.ecore.plugin.TlsCredentials.Unreadable;
import dev.emcc.ecore.plugin.TlsCredentials.Usable;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * CR-0064 point 9 (C11, owner AQO): a TLS credential's new files apply at once to new handshakes, also through a socket
 * factory made before; files that cannot be used change nothing; a new name joins the set.
 */
class TlsCredentialsReplaceTest {

  @TempDir Path keys;
  private SSLServerSocket server;
  private Thread serving;

  @AfterEach
  void stop() throws Exception {
    if (server != null) {
      server.close();
      serving.join(5000);
    }
  }

  @Test
  void aFactoryMadeBeforeAReplaceUsesTheNewKeysAndTrustAtItsNextHandshake() throws Exception {
    pair("server", "server.p12");
    pair("one", "one.p12");
    pair("two", "two.p12");
    pair("other", "other.p12");
    trustOf("server.p12", "server", "trust-server.p12");
    trustOf("other.p12", "other", "trust-other.p12");
    trustOf("two.p12", "two", "trust-two.p12");
    serve("server.p12", "trust-two.p12"); // the peer trusts client "two" only

    TlsCredentialSet set = new TlsCredentialSet(Map.of());
    assertThat(set.install("tak", store("trust-server.p12"), identity("one.p12"))).isInstanceOf(Usable.class);
    TlsCredentials credential = set.get("tak");
    SSLSocketFactory factory = credential.context(Instant.now()).getSocketFactory(); // as a link holds it

    assertThat(handshake(factory)).as("client one is refused by the peer").isFalse();

    assertThat(set.install("tak", store("trust-server.p12"), identity("two.p12"))).isInstanceOf(Usable.class);
    assertThat(set.get("tak")).as("replaced in place").isSameAs(credential);
    assertThat(handshake(factory)).as("the same factory now shows client two").isTrue();

    Store wrong = new Store(keys.resolve("trust-server.p12"), StoreType.PKCS12, "not-the-password");
    assertThat(set.install("tak", wrong, identity("one.p12"))).isInstanceOfSatisfying(Unreadable.class,
        u -> assertThat(u.reason()).isEqualTo("emc2.tls.tak.trust-store cannot be read: the password is wrong"));
    assertThat(handshake(factory)).as("unusable files change nothing").isTrue();

    assertThat(set.install("tak", store("trust-other.p12"), identity("two.p12"))).isInstanceOf(Usable.class);
    assertThat(handshake(factory)).as("the new trust holds, and the old session is not resumed").isFalse();
    assertThat(credential.setting()).isEqualTo("emc2.tls.tak");
  }

  @Test
  void aNewNameJoinsTheSetOnlyWhenItsFilesCanBeUsed() throws Exception {
    pair("server", "server.p12");
    trustOf("server.p12", "server", "trust-server.p12");
    TlsCredentialSet set = new TlsCredentialSet(Map.of());

    assertThat(set.install("north", new Store(keys.resolve("trust-server.p12"), StoreType.PKCS12, "wrong"), null))
        .isInstanceOf(Unreadable.class);
    assertThat(set).isEmpty();
    assertThat(set.install("north", store("trust-server.p12"), null)).isInstanceOf(Usable.class);
    assertThat(set).containsOnlyKeys("north");
    assertThatThrownBy(() -> set.put("x", set.get("north"))).isInstanceOf(UnsupportedOperationException.class);
  }

  private Store store(String file) {
    return new Store(keys.resolve(file), StoreType.PKCS12, "test-only-1");
  }

  private KeyStoreIdentity identity(String file) {
    return new KeyStoreIdentity(store(file));
  }

  private boolean handshake(SSLSocketFactory factory) {
    try (SSLSocket socket = (SSLSocket) factory.createSocket(InetAddress.getLoopbackAddress(), server.getLocalPort())) {
      socket.setSoTimeout(5000);
      socket.startHandshake();
      return socket.getInputStream().read() == 1; // TLS 1.3: the peer's refusal of our certificate shows here
    } catch (IOException e) {
      return false;
    }
  }

  private void serve(String keyStore, String trustStore) throws Exception {
    KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    km.init(load(keyStore), "test-only-1".toCharArray());
    TrustManagerFactory tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    tm.init(load(trustStore));
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(km.getKeyManagers(), tm.getTrustManagers(), null);
    server = (SSLServerSocket) context.getServerSocketFactory().createServerSocket(0, 10, InetAddress.getLoopbackAddress());
    server.setNeedClientAuth(true);
    serving = new Thread(() -> {
      while (!server.isClosed()) {
        try (SSLSocket s = (SSLSocket) server.accept()) {
          s.setSoTimeout(5000);
          s.startHandshake();
          s.getOutputStream().write(1);
          s.getOutputStream().flush();
        } catch (IOException e) {
          // a refused handshake, or the end of the test
        }
      }
    }, "test-tls-peer");
    serving.start();
  }

  private KeyStore load(String file) throws Exception {
    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(keys.resolve(file))) {
      store.load(in, "test-only-1".toCharArray());
    }
    return store;
  }

  private void pair(String name, String file) throws Exception {
    keytool("-genkeypair", "-alias", name, "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=" + name, "-validity", "40",
        "-ext", "san=dns:localhost,ip:127.0.0.1", "-storetype", "PKCS12", "-keystore", file, "-storepass", "test-only-1");
  }

  private void trustOf(String keyStore, String alias, String trustStore) throws Exception {
    keytool("-exportcert", "-rfc", "-alias", alias, "-keystore", keyStore, "-storepass", "test-only-1", "-file", alias + ".crt");
    keytool("-importcert", "-noprompt", "-alias", alias, "-file", alias + ".crt", "-storetype", "PKCS12", "-keystore", trustStore,
        "-storepass", "test-only-1");
  }

  private void keytool(String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "keytool").toString()));
    command.addAll(List.of(args));
    Process p = new ProcessBuilder(command).directory(keys.toFile()).redirectErrorStream(true).start();
    String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(p.waitFor()).as(output).isZero();
  }
}
