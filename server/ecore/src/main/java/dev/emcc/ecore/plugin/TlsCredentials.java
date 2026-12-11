package dev.emcc.ecore.plugin;

import java.io.IOException;
import java.net.Socket;
import java.security.Principal;
import java.security.cert.CertificateException;
import java.util.concurrent.atomic.AtomicLong;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509ExtendedTrustManager;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateExpiredException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.jspecify.annotations.Nullable;

/**
 * One TLS credential (ADR-0062, M9 C3; ADR-0036 point 5), for listeners' TLS connections (SDK v1 {@code
 * Transport.Tls}) and connection tasks' ({@code TaskContext.tls}, SDK 1.2.0), shared by name (owner, 2026-10-24). From
 * local server configuration only, {@code emc2.tls.<name>.*} in {@code settings/credentials/tls-<name>.properties}
 * (or the deprecated {@code emc2.listeners.credentials.<name>.*}); never in the repository, the plugin's settings, or
 * the plugin's hands.
 *
 * <p>The trust store is required; the identity (the client's certificate and key) only where the peer asks for one.
 * A store is PKCS #12, JKS or PEM; a PEM identity is a certificate chain and a private key in their own files.
 *
 * <p>The files are read once, on first use or when the Monitor first asks ({@link #read()}). A credential
 * imported in Settings replaces them at once ({@link #replace}; CR-0064, ADR-0062 point 5); one changed by hand in
 * the folder applies at the next start. A credential that cannot be read is no reason to stop the server (owner, C3):
 * it says why, in the Monitor and to the task that asks for it.
 */
public final class TlsCredentials {

  /** A store's type ({@code .trust-store-type}, {@code .key-store-type}). */
  public enum StoreType {
    PKCS12, JKS, PEM;

    /** By the file's extension, when the type is not set: {@code .jks}, {@code .pem}/{@code .crt}/{@code .cer}, else PKCS #12. */
    public static StoreType byExtension(Path file) {
      String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
      if (name.endsWith(".jks")) {
        return JKS;
      }
      return name.endsWith(".pem") || name.endsWith(".crt") || name.endsWith(".cer") ? PEM : PKCS12;
    }
  }

  /**
   * A store. A PEM trust store is a file of CA certificates without a password; the others need theirs.
   *
   * @param password null only for PEM
   */
  public record Store(Path file, StoreType type, @Nullable String password) {
    public Store {
      Objects.requireNonNull(file, "file");
      Objects.requireNonNull(type, "type");
    }

    @Override
    public String toString() {
      return "Store[" + file + ", " + type + "]";
    }
  }

  /** The client's certificate and private key: a key store, or PEM files. */
  public sealed interface Identity permits KeyStoreIdentity, PemIdentity {}

  /** A PKCS #12 or JKS key store with its password; its first key entry is the identity. */
  public record KeyStoreIdentity(Store store) implements Identity {
    public KeyStoreIdentity {
      if (store.type() == StoreType.PEM || store.password() == null) {
        throw new IllegalArgumentException("a key store is PKCS #12 or JKS, with its password");
      }
    }
  }

  /**
   * A PEM certificate chain (the client's certificate first) and its private key.
   *
   * @param keyPassword the key's password, if it is encrypted
   */
  public record PemIdentity(Path certificate, Path privateKey, @Nullable String keyPassword) implements Identity {
    public PemIdentity {
      Objects.requireNonNull(certificate, "certificate");
      Objects.requireNonNull(privateKey, "privateKey");
    }

    @Override
    public String toString() {
      return "PemIdentity[" + certificate + ", " + privateKey + "]";
    }
  }

  /** What reading the files gave. */
  public sealed interface Read permits Usable, Unreadable {}

  /**
   * @param identity the client's chain, its own certificate first; empty without an identity
   * @param trusted the trust store's certificates
   */
  public record Usable(SSLContext context, List<X509Certificate> identity, List<X509Certificate> trusted) implements Read {
    public Usable {
      identity = List.copyOf(identity);
      trusted = List.copyOf(trusted);
    }
  }

  /** @param reason why, naming the setting or the file; never a password */
  public record Unreadable(String reason) implements Read {}

  /** What the files gave, with the managers the live context asks; one generation of the credential. */
  private record Loaded(Read read, long generation, @Nullable X509ExtendedKeyManager keys, @Nullable X509ExtendedTrustManager trust) {}

  /** The credential's files now: replaced as a whole by {@link #replace}. */
  private record State(String setting, Store trust, @Nullable Identity identity, @Nullable Loaded loaded) {}

  private volatile State state;
  /** The generation before the current one, so that a handshake that chose its alias just before a replace ends well. */
  private volatile @Nullable Loaded previous;
  private volatile @Nullable SSLContext live;
  private final AtomicLong generations = new AtomicLong();
  /** A leaf lock (rule C4): only the files are read and the state set under it; private, so nothing else can take it. */
  private final Object lock = new Object();

  /** ADR-0062 point 4: a certificate within this many days of its expiry is marked, in the Monitor and the log. */
  public static final int EXPIRY_WARNING_DAYS = 30;

  /**
   * @param setting the keys' prefix, for messages: {@code emc2.tls.<name>} or {@code emc2.listeners.credentials.<name>}
   */
  public TlsCredentials(String setting, Store trust, @Nullable Identity identity) {
    this.state = checked(setting, trust, identity);
  }

  private static State checked(String setting, Store trust, @Nullable Identity identity) {
    Objects.requireNonNull(setting, "setting");
    Objects.requireNonNull(trust, "trust");
    if (trust.type() != StoreType.PEM && trust.password() == null) {
      throw new IllegalArgumentException("a trust store of type " + trust.type() + " needs its password");
    }
    return new State(setting, trust, identity, null);
  }

  /** As before ADR-0062: PKCS #12 or JKS stores by extension, each with its password. */
  public TlsCredentials(@Nullable Path keyStore, @Nullable String keyStorePassword, Path trustStore, String trustStorePassword) {
    this("emc2.tls.(unnamed)", new Store(trustStore, byExtensionNotPem(trustStore), Objects.requireNonNull(trustStorePassword, "trustStorePassword")),
        keyStore == null ? null : new KeyStoreIdentity(new Store(keyStore, byExtensionNotPem(keyStore), requirePassword(keyStorePassword))));
  }

  private static StoreType byExtensionNotPem(Path file) {
    return StoreType.byExtension(file) == StoreType.JKS ? StoreType.JKS : StoreType.PKCS12;
  }

  private static String requirePassword(@Nullable String password) {
    if (password == null) {
      throw new IllegalArgumentException("a key store needs its password");
    }
    return password;
  }

  /** The keys' prefix this credential was read from. */
  public String setting() {
    return state.setting();
  }

  public Store trust() {
    return state.trust();
  }

  public @Nullable Identity identity() {
    return state.identity();
  }

  /** The files, read once; later calls give the same answer, until {@link #replace} reads new ones. */
  public Read read() {
    return loaded().read();
  }

  private Loaded loaded() {
    Loaded known = state.loaded();
    if (known != null) {
      return known;
    }
    synchronized (lock) {
      State s = state;
      if (s.loaded() == null) {
        state = new State(s.setting(), s.trust(), s.identity(), load(s.setting(), s.trust(), s.identity(), generations.incrementAndGet()));
      }
      return Objects.requireNonNull(state.loaded());
    }
  }

  /**
   * CR-0064 point 9 (owner AQO): new files for this credential, read now. Where they can be used, they replace the old
   * ones at once: every new handshake uses them, also through an {@code SSLContext} or socket factory made before (the
   * live context asks the current keys and trust at each handshake), and the contexts' cached sessions are dropped so
   * that none is resumed with the old ones. A connection already open keeps what it has. Where they cannot be used,
   * nothing changes and the answer says why.
   *
   * @param setting the keys' prefix from now on, {@code emc2.tls.<name>}
   */
  public Read replace(String setting, Store trust, @Nullable Identity identity) {
    State next = checked(setting, trust, identity);
    Loaded loaded = load(setting, trust, identity, generations.incrementAndGet()); // the files, outside the lock
    if (loaded.read() instanceof Usable) {
      synchronized (lock) {
        previous = state.loaded();
        state = new State(next.setting(), next.trust(), next.identity(), loaded);
      }
      SSLContext context = live;
      if (context != null) {
        dropSessions(context.getClientSessionContext());
        dropSessions(context.getServerSessionContext());
      }
    }
    return loaded.read();
  }

  private static void dropSessions(@Nullable SSLSessionContext sessions) {
    if (sessions == null) {
      return;
    }
    for (byte[] id : Collections.list(sessions.getIds())) {
      SSLSession session = sessions.getSession(id);
      if (session != null) {
        session.invalidate();
      }
    }
  }

  /**
   * The SSL context, for a connection now: the live one, which asks the credential's current keys and trust at each
   * handshake (CR-0064 point 9).
   *
   * @throws CertificateExpiredException if the identity's certificate has expired (ADR-0062 point 4)
   * @throws GeneralSecurityException if the files cannot be read, with the reason
   */
  SSLContext context(Instant now) throws GeneralSecurityException {
    return switch (read()) {
      case Unreadable u -> throw new GeneralSecurityException(u.reason());
      case Usable u -> {
        if (!u.identity().isEmpty() && u.identity().getFirst().getNotAfter().toInstant().isBefore(now)) {
          X509Certificate own = u.identity().getFirst();
          throw new CertificateExpiredException("its certificate (" + own.getSubjectX500Principal().getName() + ") expired on "
              + own.getNotAfter().toInstant().atOffset(ZoneOffset.UTC).toLocalDate());
        }
        yield live();
      }
    };
  }

  private SSLContext live() throws GeneralSecurityException {
    SSLContext known = live;
    if (known != null) {
      return known;
    }
    synchronized (lock) {
      if (live == null) {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(new KeyManager[] {new LiveKeys()}, new TrustManager[] {new LiveTrust()}, null);
        live = context;
      }
      return Objects.requireNonNull(live);
    }
  }

  /** The current generation's managers; a usable one, since the live context is made only once the files are usable. */
  private Loaded current() {
    return loaded();
  }

  /** The alias names its generation, so that the chain and the key a handshake asks for come from the same files. */
  private static final String ALIAS = "identity-";

  private @Nullable Loaded generation(@Nullable String alias) {
    if (alias == null || !alias.startsWith(ALIAS)) {
      return null;
    }
    long wanted;
    try {
      wanted = Long.parseLong(alias.substring(ALIAS.length()));
    } catch (NumberFormatException e) {
      return null;
    }
    Loaded now = current();
    Loaded before = previous;
    return now.generation() == wanted ? now : before != null && before.generation() == wanted ? before : null;
  }

  private @Nullable String alias(@Nullable String chosen, Loaded from) {
    return chosen == null ? null : ALIAS + from.generation();
  }

  /** The client's keys, asked at each handshake. */
  private final class LiveKeys extends X509ExtendedKeyManager {
    @Override
    public String @Nullable [] getClientAliases(String keyType, Principal @Nullable [] issuers) {
      Loaded l = current();
      return l.keys() == null || l.keys().getClientAliases(keyType, issuers) == null ? null : new String[] {ALIAS + l.generation()};
    }

    @Override
    public @Nullable String chooseClientAlias(String[] keyType, Principal @Nullable [] issuers, @Nullable Socket socket) {
      Loaded l = current();
      return l.keys() == null ? null : alias(l.keys().chooseClientAlias(keyType, issuers, socket), l);
    }

    @Override
    public @Nullable String chooseEngineClientAlias(String[] keyType, Principal @Nullable [] issuers, @Nullable SSLEngine engine) {
      Loaded l = current();
      return l.keys() == null ? null : alias(l.keys().chooseEngineClientAlias(keyType, issuers, engine), l);
    }

    @Override
    public String @Nullable [] getServerAliases(String keyType, Principal @Nullable [] issuers) {
      Loaded l = current();
      return l.keys() == null || l.keys().getServerAliases(keyType, issuers) == null ? null : new String[] {ALIAS + l.generation()};
    }

    @Override
    public @Nullable String chooseServerAlias(String keyType, Principal @Nullable [] issuers, @Nullable Socket socket) {
      Loaded l = current();
      return l.keys() == null ? null : alias(l.keys().chooseServerAlias(keyType, issuers, socket), l);
    }

    @Override
    public @Nullable String chooseEngineServerAlias(String keyType, Principal @Nullable [] issuers, @Nullable SSLEngine engine) {
      Loaded l = current();
      return l.keys() == null ? null : alias(l.keys().chooseEngineServerAlias(keyType, issuers, engine), l);
    }

    @Override
    public X509Certificate @Nullable [] getCertificateChain(@Nullable String alias) {
      Loaded l = generation(alias);
      return l == null || l.keys() == null ? null : l.keys().getCertificateChain(MEMORY_ALIAS);
    }

    @Override
    public @Nullable PrivateKey getPrivateKey(@Nullable String alias) {
      Loaded l = generation(alias);
      return l == null || l.keys() == null ? null : l.keys().getPrivateKey(MEMORY_ALIAS);
    }
  }

  /** The trust, asked at each handshake. */
  private final class LiveTrust extends X509ExtendedTrustManager {
    private X509ExtendedTrustManager trust() throws CertificateException {
      X509ExtendedTrustManager t = current().trust();
      if (t == null) {
        throw new CertificateException("the TLS credential " + setting() + " cannot be read");
      }
      return t;
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
      trust().checkClientTrusted(chain, authType, socket);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
      trust().checkServerTrusted(chain, authType, socket);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
      trust().checkClientTrusted(chain, authType, engine);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
      trust().checkServerTrusted(chain, authType, engine);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
      trust().checkClientTrusted(chain, authType);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
      trust().checkServerTrusted(chain, authType);
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
      X509ExtendedTrustManager t = current().trust();
      return t == null ? new X509Certificate[0] : t.getAcceptedIssuers();
    }
  }

  /** The one alias of the identity in the store kept in memory. */
  private static final String MEMORY_ALIAS = "identity";

  private static Loaded load(String setting, Store trust, @Nullable Identity identity, long generation) {
    String where = setting + ".trust-store";
    try {
      KeyStore trustStore;
      List<X509Certificate> trusted;
      if (trust.type() == StoreType.PEM) {
        trusted = PemFiles.certificates(trust.file());
        trustStore = emptyStore();
        for (int i = 0; i < trusted.size(); i++) {
          trustStore.setCertificateEntry("ca-" + i, trusted.get(i));
        }
      } else {
        trustStore = TlsStores.load(Files.readAllBytes(trust.file()), trust.type(), Objects.requireNonNull(trust.password()).toCharArray());
        trusted = TlsStores.certificates(trustStore);
        if (trusted.isEmpty()) {
          throw new IOException("it has no certificates");
        }
      }
      TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      trustManagers.init(trustStore);

      KeyManagerFactory keyManagers = null;
      List<X509Certificate> chain = List.of();
      if (identity != null) {
        PrivateKey key;
        switch (identity) {
          case KeyStoreIdentity k -> {
            where = setting + ".key-store";
            char[] password = Objects.requireNonNull(k.store().password()).toCharArray();
            TlsStores.KeyEntry entry = TlsStores.keyEntry(TlsStores.load(Files.readAllBytes(k.store().file()), k.store().type(), password),
                null, password);
            key = entry.key();
            chain = entry.chain();
          }
          case PemIdentity p -> {
            where = setting + ".certificate";
            chain = PemFiles.certificates(p.certificate());
            where = setting + ".private-key";
            key = PemFiles.privateKey(p.privateKey(), p.keyPassword());
            TlsStores.matches(key, chain.getFirst());
          }
        }
        char[] memory = {'e', 'm', 'c', 'c'}; // only for the store in memory
        KeyStore keys = emptyStore();
        keys.setKeyEntry(MEMORY_ALIAS, key, memory, chain.toArray(new Certificate[0]));
        keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keys, memory);
      }
      SSLContext context = SSLContext.getInstance("TLS");
      context.init(keyManagers == null ? null : keyManagers.getKeyManagers(), trustManagers.getTrustManagers(), null);
      return new Loaded(new Usable(context, chain, trusted), generation, keyManagers == null ? null : x509(keyManagers.getKeyManagers()),
          x509(trustManagers.getTrustManagers()));
    } catch (NoSuchFileException e) { // no path: the Monitor shows the reason (the log at start names the setting)
      return unreadable(where + ": the file does not exist", generation);
    } catch (java.nio.file.AccessDeniedException e) {
      return unreadable(where + ": the server may not read the file", generation);
    } catch (java.nio.file.FileSystemException e) {
      return unreadable(where + ": the file cannot be opened" + (e.getReason() == null ? "" : ": " + e.getReason()), generation);
    } catch (IOException | GeneralSecurityException | RuntimeException e) {
      return unreadable(where + " cannot be read: " + TlsStores.reason(e), generation);
    }
  }

  private static Loaded unreadable(String reason, long generation) {
    return new Loaded(new Unreadable(reason), generation, null, null);
  }

  private static X509ExtendedKeyManager x509(KeyManager[] managers) throws GeneralSecurityException {
    for (KeyManager m : managers) {
      if (m instanceof X509ExtendedKeyManager x) {
        return x;
      }
    }
    throw new GeneralSecurityException("no X.509 key manager");
  }

  private static X509ExtendedTrustManager x509(TrustManager[] managers) throws GeneralSecurityException {
    for (TrustManager m : managers) {
      if (m instanceof X509ExtendedTrustManager x) {
        return x;
      }
    }
    throw new GeneralSecurityException("no X.509 trust manager");
  }

  private static KeyStore emptyStore() throws GeneralSecurityException, IOException {
    KeyStore store = KeyStore.getInstance("PKCS12");
    store.load(null, null);
    return store;
  }

  /** Never shows the passwords. */
  @Override
  public String toString() {
    State s = state;
    return "TlsCredentials[" + s.setting() + ", trust=" + s.trust() + ", identity=" + s.identity() + ", passwords not shown]";
  }
}
