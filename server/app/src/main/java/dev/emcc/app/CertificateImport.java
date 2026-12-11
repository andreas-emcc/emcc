package dev.emcc.app;

import dev.emcc.ecore.plugin.CertificateDetails;
import dev.emcc.ecore.plugin.PluginHost;
import dev.emcc.ecore.plugin.TlsCredentials;
import dev.emcc.ecore.plugin.TlsCredentials.StoreType;
import dev.emcc.ecore.plugin.TlsStores;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.IterableConfigurationPropertySource;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundleKey;
import org.springframework.boot.ssl.SslBundleRegistry;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.ssl.SslStoreBundle;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.http.HttpStatus;

/**
 * The certificate import in Settings › Certificates (CR-0064, M11 C11): a TLS credential by name (ADR-0062), or the
 * HTTPS certificate (ADR-0061).
 *
 * <ul>
 *   <li><b>Check</b> (owner, in the CDA's session: "Check, then Import"): opens the uploaded stores in memory, runs every
 *       check of point 5, and answers the certificates, the warnings and what the admin must confirm. It writes nothing.
 *   <li><b>Import</b>: the same checks, then the files: the stores under new names ({@code tls-<name>-trust-<time>.p12}
 *       and the like; never an uploaded file's name), each private before its content, then the properties file that
 *       names them with their passwords, moved into place last. The replaced files are kept once as {@code .previous}.
 *       A TLS credential is used at once by new handshakes; a replaced HTTPS certificate by new connections; the first
 *       HTTPS certificate at the next start.
 * </ul>
 *
 * <p>The passwords go into the properties file only: never into an answer, a refusal, a warning or the log. One log line
 * per import, written or refused.
 */
class CertificateImport {

  private static final Logger LOG = LoggerFactory.getLogger(CertificateImport.class);

  /** CR-0064 point 5: at most 1 MiB a file. */
  static final int MAX_FILE = 1024 * 1024;
  /** CR-0064 point 5: at most 256 certificates in a trust store (and a PEM chain). */
  static final int MAX_CERTIFICATES = 256;
  /** CR-0064 point 1: a TLS credential's name. */
  static final Pattern NAME = Pattern.compile("[a-z0-9-]{1,64}");
  static final String TLS = "tls";
  static final String HTTPS = "https";
  /** The sources that win over the settings files (ADR-0060 point 5), with the words a refusal uses. */
  private static final Map<String, String> WINNING = Map.of("commandLineArgs", "the command line", "systemProperties",
      "a Java system property (-D on the command line)", "systemEnvironment", "an environment variable");
  private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

  /**
   * An uploaded store.
   *
   * @param format {@code pkcs12}, {@code jks} or {@code pem}
   * @param file a key or trust store, or a PEM file of certificates (a PEM identity's chain); Base64
   * @param privateKey a PEM identity's private key; Base64
   * @param password the store's password, or a PEM key's; cleared once the request is done
   * @param alias the key to use where a key store holds several
   */
  record Part(@Nullable String format, @Nullable String file, @Nullable String privateKey, char @Nullable [] password,
      @Nullable String alias) {
    @Override
    public String toString() {
      return "Part[" + format + ", password not shown]";
    }
  }

  /**
   * The request, for a check and for an import alike.
   *
   * @param kind {@value #TLS} or {@value #HTTPS}
   * @param name a TLS credential's name; none for HTTPS
   * @param trust a TLS credential's trust store; none for HTTPS
   * @param identity the client's certificate and key, or the server's
   * @param replace the admin confirmed Replace (point 8)
   * @param confirmSoon the admin confirmed a certificate within 30 days of its expiry
   */
  record Request(@Nullable String kind, @Nullable String name, @Nullable Part trust, @Nullable Part identity, boolean replace,
      boolean confirmSoon) {
    void clear() {
      for (Part p : Arrays.asList(trust, identity)) {
        if (p != null && p.password() != null) {
          Arrays.fill(p.password(), '\0');
        }
      }
    }

    @Override
    public String toString() {
      return "Request[" + kind + ", " + name + ", passwords not shown]";
    }
  }

  /**
   * What a check found, or what an import did.
   *
   * @param written whether files were written
   * @param replaces the name, or the HTTPS certificate, exists and is replaced
   * @param identity the client's or the server's chain, its own certificate first
   * @param trusted the trust store's certificates
   * @param confirm what the admin must confirm before the import: {@code replace}, {@code expires-soon}
   * @param applies {@code new-handshakes} (a TLS credential), {@code new-connections} (a replaced HTTPS certificate) or
   *     {@code next-start}
   * @param httpsAddress where users find emcc once the first HTTPS certificate applies
   */
  record Answer(boolean written, String kind, @Nullable String name, boolean replaces, List<CertificateDetails> identity,
      List<CertificateDetails> trusted, List<String> warnings, List<String> confirm, String applies, @Nullable String httpsAddress) {}

  /** A refused check or import: nothing was written; the reason names the check, never a password. */
  static final class Refused extends Exception {
    private final HttpStatus status;

    Refused(HttpStatus status, String reason) {
      super(reason, null, false, false);
      this.status = status;
    }

    HttpStatus status() {
      return status;
    }
  }

  private record Trust(StoreType type, byte[] data, @Nullable String password, List<X509Certificate> certificates) {}

  /**
   * @param data a key store, or a PEM identity's chain
   * @param key a PEM identity's private key file
   * @param alias the key's alias in a key store
   * @param keys how many keys the key store holds
   */
  private record Identity(StoreType type, byte[] data, byte @Nullable [] key, @Nullable String password, @Nullable String alias,
      int keys, PrivateKey privateKey, List<X509Certificate> chain) {}

  private record Checked(String kind, @Nullable String name, @Nullable Trust trust, @Nullable Identity identity, boolean exists,
      List<String> warnings, List<String> confirm, String applies, @Nullable String httpsAddress) {}

  private final Path emcc;
  private final Path folder;
  private final ConfigurableEnvironment environment;
  private final Supplier<PluginHost> plugins;
  private final @Nullable SslBundleRegistry registry;
  private final @Nullable SslBundles bundles;
  private final Clock clock;
  private final AtomicBoolean busy = new AtomicBoolean();

  CertificateImport(Path emcc, ConfigurableEnvironment environment, Supplier<PluginHost> plugins, @Nullable SslBundleRegistry registry,
      @Nullable SslBundles bundles, Clock clock) {
    this.emcc = emcc.toAbsolutePath().normalize();
    this.folder = this.emcc.resolve(SettingsFiles.CREDENTIALS);
    this.environment = environment;
    this.plugins = plugins;
    this.registry = registry;
    this.bundles = bundles;
    this.clock = clock;
  }

  /** Checks without writing anything. */
  Answer check(Request request, String host) throws Refused {
    try {
      Checked c = checked(request, host);
      return answer(c, false);
    } finally {
      request.clear();
    }
  }

  /** Checks, then writes and applies; one log line whatever the outcome. */
  Answer importNow(Request request, String host, String userId) throws Refused {
    String what = describe(request);
    if (!busy.compareAndSet(false, true)) {
      LOG.warn("Certificate import by {}: {} refused: another import is running", userId, what);
      throw new Refused(HttpStatus.CONFLICT, "another certificate import is running: try again when it has ended");
    }
    try {
      Checked c = checked(request, host);
      if (c.confirm().contains("replace") && !request.replace()) {
        throw new Refused(HttpStatus.CONFLICT, (c.kind().equals(TLS) ? "the TLS credential " + c.name() : "the HTTPS certificate")
            + " exists: confirm Replace");
      }
      if (c.confirm().contains("expires-soon") && !request.confirmSoon()) {
        throw new Refused(HttpStatus.CONFLICT, "the certificate expires within " + TlsCredentials.EXPIRY_WARNING_DAYS + " days: confirm it");
      }
      Answer done = c.kind().equals(TLS) ? writeTls(c) : writeHttps(c);
      LOG.info("Certificate import by {}: {}, {}; {}", userId, what, c.exists() ? "replaced" : "new", summary(c));
      return done;
    } catch (Refused e) {
      LOG.warn("Certificate import by {}: {} refused: {}", userId, what, printable(String.valueOf(e.getMessage())));
      throw e;
    } finally {
      busy.set(false);
      request.clear();
    }
  }

  private static String describe(Request r) {
    if (HTTPS.equals(r.kind())) {
      return "the HTTPS certificate";
    }
    String name = r.name() == null ? "" : r.name();
    return "TLS credential " + (NAME.matcher(name).matches() ? name : "(a name that is not allowed)");
  }

  /** The log's words for what was imported: never a password, a key or a file's content. */
  private static String summary(Checked c) {
    StringBuilder out = new StringBuilder();
    if (c.identity() != null) {
      X509Certificate own = c.identity().chain().getFirst();
      out.append("identity ").append(printable(own.getSubjectX500Principal().getName())).append(", issuer ")
          .append(printable(own.getIssuerX500Principal().getName())).append(", serial ").append(own.getSerialNumber().toString(16).toUpperCase(Locale.ROOT))
          .append(", expires ").append(own.getNotAfter().toInstant());
    } else {
      out.append("no identity");
    }
    if (c.trust() != null) {
      out.append("; trust store of ").append(c.trust().certificates().size()).append(" certificates");
    }
    return out.toString();
  }

  /** A name from an uploaded certificate, for the log: control characters escaped, so it stays one line. */
  static String printable(String s) {
    StringBuilder out = new StringBuilder();
    s.codePoints().forEach(c -> out.append(Character.isISOControl(c) ? String.format("%cu%04x", '\\', c) : Character.toString(c)));
    return out.toString();
  }

  private Answer answer(Checked c, boolean written) {
    Instant now = clock.instant();
    return new Answer(written, c.kind(), c.name(), c.exists(),
        c.identity() == null ? List.of() : c.identity().chain().stream().map(x -> CertificateDetails.of(x, now)).toList(),
        c.trust() == null ? List.of() : c.trust().certificates().stream().map(x -> CertificateDetails.of(x, now)).toList(),
        c.warnings(), written ? List.of() : c.confirm(), c.applies(), c.httpsAddress());
  }

  // ---- the checks (point 5) ----

  private Checked checked(Request r, String host) throws Refused {
    String kind = r.kind() == null ? "" : r.kind();
    if (!kind.equals(TLS) && !kind.equals(HTTPS)) {
      throw new Refused(HttpStatus.BAD_REQUEST, "kind must be tls or https");
    }
    boolean tls = kind.equals(TLS);
    String name = null;
    if (tls) {
      name = r.name() == null ? "" : r.name();
      if (!NAME.matcher(name).matches()) {
        throw new Refused(HttpStatus.BAD_REQUEST, "a TLS credential's name is 1 to 64 lower-case letters, digits and hyphens");
      }
    } else if (r.name() != null && !r.name().isEmpty()) {
      throw new Refused(HttpStatus.BAD_REQUEST, "the HTTPS certificate has no name");
    }
    writable();

    Trust trust = null;
    if (tls) {
      if (r.trust() == null) {
        throw new Refused(HttpStatus.BAD_REQUEST, "a TLS credential needs its trust store: the CA certificates of the peers");
      }
      trust = trust(r.trust());
    } else if (r.trust() != null) {
      throw new Refused(HttpStatus.BAD_REQUEST, "the HTTPS certificate has no trust store: give its key store, or its chain and key");
    }
    Identity identity = r.identity() == null ? null : identity(r.identity());
    if (!tls && identity == null) {
      throw new Refused(HttpStatus.BAD_REQUEST, "the HTTPS certificate needs its key store, or its chain and private key");
    }

    List<String> warnings = new ArrayList<>();
    List<String> confirm = new ArrayList<>();
    Instant now = clock.instant();
    if (identity != null) {
      X509Certificate own = identity.chain().getFirst();
      Instant notAfter = own.getNotAfter().toInstant();
      Instant notBefore = own.getNotBefore().toInstant();
      String subject = own.getSubjectX500Principal().getName();
      if (notAfter.isBefore(now)) {
        throw new Refused(HttpStatus.BAD_REQUEST, "the certificate (" + subject + ") expired on " + day(notAfter));
      }
      if (notBefore.isAfter(now)) {
        throw new Refused(HttpStatus.BAD_REQUEST, "the certificate (" + subject + ") is not valid before " + day(notBefore));
      }
      if (notAfter.isBefore(now.plus(Duration.ofDays(TlsCredentials.EXPIRY_WARNING_DAYS)))) {
        warnings.add("The certificate expires on " + day(notAfter) + ", within " + TlsCredentials.EXPIRY_WARNING_DAYS + " days.");
        confirm.add("expires-soon");
      }
    }

    Path own = ownFile(kind, name);
    List<String> prefixes = prefixes(kind, name);
    overridden(prefixes);
    if (!tls) {
      String bundle = environment.getProperty("server.ssl.bundle", "").strip();
      if (!bundle.isEmpty() && !bundle.equals(HttpsSettings.BUNDLE)) {
        throw new Refused(HttpStatus.CONFLICT, "the server uses the SSL bundle " + bundle + " (server.ssl.bundle), not emcc's: the import"
            + " writes the bundle " + HttpsSettings.BUNDLE);
      }
    }
    elsewhere(prefixes, own, warnings, name);

    boolean exists;
    String applies;
    String httpsAddress = null;
    if (tls) {
      exists = plugins.get().tlsCredentials().containsKey(name) || Files.exists(own);
      applies = "new-handshakes";
      if (exists) {
        warnings.add("Links already connected keep the old credential until they reconnect: switch a link off and on to use the new one"
            + " at once.");
      }
    } else {
      boolean on = HttpsConfiguration.httpsOn(environment);
      exists = on || holdsAny(own, prefixes);
      applies = on ? "new-connections" : "next-start";
      hostNames(Objects.requireNonNull(identity).chain().getFirst(), host, warnings);
      warnings.add("Browsers remember for a year that this host is HTTPS only (HSTS): with a certificate they do not trust, users cannot"
          + " click past the warning. Use a certificate from a CA the users' browsers trust.");
      if (!on) {
        httpsAddress = httpsAddress(host);
        warnings.add("HTTPS starts at the next start of emcc, and plain HTTP stops then: users open " + httpsAddress + ". "
            + HttpsConfiguration.REDIRECT_PORT + " can keep a plain HTTP port that only redirects to HTTPS.");
      }
    }
    if (exists) {
      confirm.addFirst("replace");
    }
    return new Checked(kind, name, trust, identity, exists, List.copyOf(warnings), List.copyOf(confirm), applies, httpsAddress);
  }

  private void writable() throws Refused {
    if (!Files.isDirectory(folder)) {
      throw new Refused(HttpStatus.CONFLICT, "settings/credentials/ does not exist in emcc's folder: make it, as the release ships it");
    }
    if (!Files.isWritable(folder)) {
      throw new Refused(HttpStatus.CONFLICT, "the account emcc runs as may not write settings/credentials/: give it write access there"
          + " (the service's install script does; server/README.md, \"Settings files\")");
    }
  }

  private Trust trust(Part p) throws Refused {
    StoreType type = format(p, "the trust store");
    byte[] data = file(p.file(), "the trust store");
    try {
      if (type == StoreType.PEM) {
        List<X509Certificate> certificates = TlsStores.pemCertificates(data);
        if (certificates.size() > MAX_CERTIFICATES) {
          throw new Refused(HttpStatus.BAD_REQUEST, "the trust store holds more than " + MAX_CERTIFICATES + " certificates");
        }
        return new Trust(type, data, null, certificates);
      }
      char[] password = password(p, "the trust store");
      KeyStore store = TlsStores.load(data, type, password);
      if (store.size() > MAX_CERTIFICATES) {
        throw new Refused(HttpStatus.BAD_REQUEST, "the trust store holds more than " + MAX_CERTIFICATES + " entries");
      }
      List<X509Certificate> certificates = TlsStores.certificates(store);
      if (certificates.isEmpty()) {
        throw new Refused(HttpStatus.BAD_REQUEST, "the trust store holds no certificate");
      }
      return new Trust(type, data, new String(password), certificates);
    } catch (IOException | GeneralSecurityException | RuntimeException e) {
      throw new Refused(HttpStatus.BAD_REQUEST, "the trust store cannot be read: " + TlsStores.reason(e));
    }
  }

  private Identity identity(Part p) throws Refused {
    StoreType type = format(p, "the key store");
    byte[] data = file(p.file(), type == StoreType.PEM ? "the certificate chain" : "the key store");
    try {
      if (type == StoreType.PEM) {
        byte[] key = file(p.privateKey(), "the private key");
        List<X509Certificate> chain = TlsStores.pemCertificates(data);
        if (chain.size() > MAX_CERTIFICATES) {
          throw new Refused(HttpStatus.BAD_REQUEST, "the certificate chain holds more than " + MAX_CERTIFICATES + " certificates");
        }
        String password = p.password() == null || p.password().length == 0 ? null : new String(p.password());
        PrivateKey privateKey;
        try {
          privateKey = TlsStores.pemPrivateKey(key, password);
          TlsStores.matches(privateKey, chain.getFirst());
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
          throw new Refused(HttpStatus.BAD_REQUEST, "the private key cannot be used: " + TlsStores.reason(e));
        }
        return new Identity(type, data, key, password, null, 1, privateKey, chain);
      }
      if (p.privateKey() != null) {
        throw new Refused(HttpStatus.BAD_REQUEST, "a separate private key goes with a PEM chain only: a key store holds its own");
      }
      char[] password = password(p, "the key store");
      KeyStore store = TlsStores.load(data, type, password);
      List<String> aliases = TlsStores.keyAliases(store);
      String alias = p.alias() == null || p.alias().isBlank() ? null : p.alias().strip();
      if (alias == null && aliases.size() > 1) {
        throw new Refused(HttpStatus.BAD_REQUEST, "the key store holds " + aliases.size() + " keys: pick one of " + String.join(", ", aliases));
      }
      TlsStores.KeyEntry entry = TlsStores.keyEntry(store, alias, password);
      if (entry.chain().size() > MAX_CERTIFICATES) {
        throw new Refused(HttpStatus.BAD_REQUEST, "the key's chain holds more than " + MAX_CERTIFICATES + " certificates");
      }
      return new Identity(type, data, null, new String(password), alias == null ? aliases.getFirst() : alias, aliases.size(), entry.key(),
          entry.chain());
    } catch (IOException | GeneralSecurityException | RuntimeException e) {
      throw new Refused(HttpStatus.BAD_REQUEST, (type == StoreType.PEM ? "the certificate chain" : "the key store") + " cannot be read: "
          + TlsStores.reason(e));
    }
  }

  private static StoreType format(Part p, String what) throws Refused {
    String f = p.format() == null ? "" : p.format().toLowerCase(Locale.ROOT);
    return switch (f) {
      case "pkcs12" -> StoreType.PKCS12;
      case "jks" -> StoreType.JKS;
      case "pem" -> StoreType.PEM;
      default -> throw new Refused(HttpStatus.BAD_REQUEST, what + "'s format must be pkcs12, jks or pem");
    };
  }

  private static byte[] file(@Nullable String base64, String what) throws Refused {
    if (base64 == null || base64.isEmpty()) {
      throw new Refused(HttpStatus.BAD_REQUEST, what + " is missing");
    }
    if (base64.length() > (MAX_FILE / 3 + 1) * 4 + 4) {
      throw new Refused(HttpStatus.CONTENT_TOO_LARGE, what + " is larger than 1 MiB");
    }
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(base64);
    } catch (IllegalArgumentException e) {
      throw new Refused(HttpStatus.BAD_REQUEST, what + " is not sent as Base64");
    }
    if (bytes.length > MAX_FILE) {
      throw new Refused(HttpStatus.CONTENT_TOO_LARGE, what + " is larger than 1 MiB");
    }
    return bytes;
  }

  private static char[] password(Part p, String what) throws Refused {
    if (p.password() == null || p.password().length == 0) {
      throw new Refused(HttpStatus.BAD_REQUEST, what + "'s password is missing");
    }
    return p.password();
  }

  private static String day(Instant at) {
    return at.atOffset(ZoneOffset.UTC).toLocalDate().toString();
  }

  /** The keys' prefixes this import writes. */
  private static List<String> prefixes(String kind, @Nullable String name) {
    return kind.equals(TLS) ? List.of("emc2.tls." + name) : List.of(HttpsSettings.JKS.substring(0, HttpsSettings.JKS.length() - 1),
        HttpsSettings.PEM.substring(0, HttpsSettings.PEM.length() - 1));
  }

  private Path ownFile(String kind, @Nullable String name) {
    return folder.resolve(kind.equals(TLS) ? "tls-" + name + ".properties" : "https.properties");
  }

  /** Point 5: an environment variable or the command line would win over the file, so the import would have no effect. */
  private void overridden(List<String> prefixes) throws Refused {
    for (var winner : WINNING.entrySet()) {
      PropertySource<?> source = environment.getPropertySources().get(winner.getKey());
      if (source == null) {
        continue;
      }
      for (ConfigurationPropertySource c : ConfigurationPropertySources.from(source)) {
        if (c instanceof IterableConfigurationPropertySource names) {
          for (String prefix : prefixes) {
            ConfigurationPropertyName p = ConfigurationPropertyName.of(prefix);
            var hit = names.stream().filter(p::isAncestorOf).findFirst();
            if (hit.isPresent()) {
              throw new Refused(HttpStatus.CONFLICT, hit.get() + " is set by " + winner.getValue() + ", which wins over the credentials"
                  + " file: the import would have no effect. Remove it there first.");
            }
          }
        }
      }
    }
  }

  /** Point 5: the same keys in another settings file are refused; the deprecated prefix only warns. */
  private void elsewhere(List<String> prefixes, Path own, List<String> warnings, @Nullable String name) throws Refused {
    List<ConfigurationPropertyName> mine = prefixes.stream().map(ConfigurationPropertyName::of).toList();
    ConfigurationPropertyName old = name == null ? null : ConfigurationPropertyName.of("emc2.listeners.credentials." + name);
    for (Path file : settingsFiles()) {
      if (file.equals(own)) {
        continue;
      }
      Map<String, String> keys;
      try {
        keys = CredentialFiles.read(file);
      } catch (IOException | IllegalArgumentException e) {
        continue; // the server read it at start, or it is not one of its files
      }
      String where = emcc.relativize(file).toString().replace('\\', '/');
      for (String key : keys.keySet()) {
        ConfigurationPropertyName k = ConfigurationPropertyName.adapt(key, '.');
        if (mine.stream().anyMatch(p -> p.isAncestorOf(k))) {
          throw new Refused(HttpStatus.CONFLICT, key + " is also set in " + where + ": remove it there, or edit that file by hand");
        }
        if (old != null && old.isAncestorOf(k)) {
          warnings.add("The deprecated lines emc2.listeners.credentials." + name + ".* in " + where + " are no longer used once this"
              + " credential is imported.");
          old = null;
        }
      }
    }
  }

  /** The settings files the server reads: the deprecated local one, settings/emcc.properties and the credentials files. */
  private List<Path> settingsFiles() {
    List<Path> out = new ArrayList<>();
    out.add(emcc.resolve(SettingsFiles.LOCAL));
    out.add(emcc.resolve(SettingsFiles.SETTINGS));
    out.addAll(credentialProperties());
    return out.stream().filter(Files::isRegularFile).toList();
  }

  private List<Path> credentialProperties() {
    List<Path> out = new ArrayList<>();
    try (DirectoryStream<Path> all = Files.newDirectoryStream(folder, "*.properties")) {
      all.forEach(out::add);
    } catch (IOException e) {
      // checked as writable before; nothing to compare with
    }
    out.sort(null);
    return out;
  }

  private static boolean holdsAny(Path file, List<String> prefixes) {
    try {
      List<ConfigurationPropertyName> mine = prefixes.stream().map(ConfigurationPropertyName::of).toList();
      return CredentialFiles.read(file).keySet().stream().map(k -> ConfigurationPropertyName.adapt(k, '.'))
          .anyMatch(k -> mine.stream().anyMatch(p -> p.isAncestorOf(k)));
    } catch (IOException e) {
      return true;
    }
  }

  /** Point 5 for HTTPS: warns when none of the certificate's host names is the host the browser used. */
  private static void hostNames(X509Certificate own, String host, List<String> warnings) {
    List<String> names = CertificateDetails.of(own, Instant.EPOCH).hostNames();
    String plain = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    boolean matches = false;
    for (String n : names) {
      if (n.startsWith("DNS:")) {
        matches |= dnsMatches(n.substring(4).toLowerCase(Locale.ROOT), plain.toLowerCase(Locale.ROOT));
      } else if (n.startsWith("IP:")) {
        matches |= sameAddress(n.substring(3), plain);
      }
    }
    if (!matches) {
      warnings.add(names.isEmpty()
          ? "The certificate names no host (no subject alternative name): browsers will refuse it."
          : "None of the certificate's host names (" + String.join(", ", names) + ") is " + plain
              + ", the host this browser used: browsers that use that address will warn.");
    }
  }

  private static boolean dnsMatches(String pattern, String host) {
    if (pattern.startsWith("*.")) {
      int dot = host.indexOf('.');
      return dot > 0 && host.substring(dot).equals(pattern.substring(1));
    }
    return pattern.equals(host);
  }

  private static boolean sameAddress(String a, String b) {
    try {
      return InetAddress.ofLiteral(a).equals(InetAddress.ofLiteral(b));
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private String httpsAddress(String host) {
    int port = environment.getProperty("server.port", Integer.class, 8080);
    String h = host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
    return "https://" + h + (port == 443 ? "" : ":" + port) + "/";
  }

  // ---- the writes (points 2, 7, 8, 9) ----

  private Answer writeTls(Checked c) throws Refused {
    String name = Objects.requireNonNull(c.name());
    Trust trust = Objects.requireNonNull(c.trust());
    Identity identity = c.identity();
    String stamp = STAMP.format(clock.instant());
    String prefix = "emc2.tls." + name + ".";
    List<Path> written = new ArrayList<>();
    try {
      Path trustFile = CredentialFiles.freeName(folder, "tls-" + name + "-trust-" + stamp, extension(trust.type(), false));
      CredentialFiles.writeNew(trustFile, trust.data());
      written.add(trustFile);
      Map<String, String> lines = new LinkedHashMap<>();
      lines.put(prefix + "trust-store", location(trustFile));
      lines.put(prefix + "trust-store-type", trust.type().name());
      if (trust.password() != null) {
        lines.put(prefix + "trust-store-password", trust.password());
      }
      TlsCredentials.Identity ecoreIdentity = null;
      if (identity != null) {
        if (identity.type() == StoreType.PEM) {
          Path chain = CredentialFiles.freeName(folder, "tls-" + name + "-cert-" + stamp, "pem");
          CredentialFiles.writeNew(chain, identity.data());
          written.add(chain);
          Path key = CredentialFiles.freeName(folder, "tls-" + name + "-key-" + stamp, "key");
          CredentialFiles.writeNew(key, Objects.requireNonNull(identity.key()));
          written.add(key);
          lines.put(prefix + "key-store-type", "PEM");
          lines.put(prefix + "certificate", location(chain));
          lines.put(prefix + "private-key", location(key));
          if (identity.password() != null) {
            lines.put(prefix + "private-key-password", identity.password());
          }
          ecoreIdentity = new TlsCredentials.PemIdentity(chain, key, identity.password());
        } else {
          // ECore uses a key store's first key: a store of several keys is written with the chosen one only
          boolean alone = identity.keys() == 1;
          StoreType type = alone ? identity.type() : StoreType.PKCS12;
          byte[] data = alone ? identity.data() : onlyKey(identity);
          Path keys = CredentialFiles.freeName(folder, "tls-" + name + "-key-" + stamp, extension(type, true));
          CredentialFiles.writeNew(keys, data);
          written.add(keys);
          lines.put(prefix + "key-store", location(keys));
          lines.put(prefix + "key-store-type", type.name());
          lines.put(prefix + "key-store-password", Objects.requireNonNull(identity.password()));
          ecoreIdentity = new TlsCredentials.KeyStoreIdentity(new TlsCredentials.Store(keys, type, identity.password()));
        }
      }
      TlsCredentials before = plugins.get().tlsCredentials().get(name);
      TlsCredentials.Read read = plugins.get().installTlsCredential(name, new TlsCredentials.Store(trustFile, trust.type(), trust.password()),
          ecoreIdentity);
      if (read instanceof TlsCredentials.Unreadable u) {
        throw new Refused(HttpStatus.INTERNAL_SERVER_ERROR, "the new files cannot be used: " + u.reason() + ". Nothing changed.");
      }
      try {
        swapProperties(ownFile(TLS, name), lines, prefixes(TLS, name), List.of("trust-store", "key-store", "certificate", "private-key"));
      } catch (IOException e) {
        if (before != null) { // the files on disk are the old ones: so is the credential in use
          plugins.get().installTlsCredential(name, before.trust(), before.identity());
        }
        throw e;
      }
      written.clear();
      return answer(c, true);
    } catch (IOException | GeneralSecurityException e) {
      throw new Refused(HttpStatus.INTERNAL_SERVER_ERROR, "the files cannot be written in settings/credentials/: " + reason(e)
          + ". Nothing changed.");
    } finally {
      deleteQuietly(written);
    }
  }

  private Answer writeHttps(Checked c) throws Refused {
    Identity identity = Objects.requireNonNull(c.identity());
    String stamp = STAMP.format(clock.instant());
    List<Path> written = new ArrayList<>();
    try {
      Map<String, String> lines = new LinkedHashMap<>();
      String prefix;
      if (identity.type() == StoreType.PEM) {
        prefix = HttpsSettings.PEM;
        Path chain = CredentialFiles.freeName(folder, "https-cert-" + stamp, "pem");
        CredentialFiles.writeNew(chain, identity.data());
        written.add(chain);
        Path key = CredentialFiles.freeName(folder, "https-key-" + stamp, "key");
        CredentialFiles.writeNew(key, Objects.requireNonNull(identity.key()));
        written.add(key);
        lines.put(prefix + "keystore.certificate", location(chain));
        lines.put(prefix + "keystore.private-key", location(key));
        if (identity.password() != null) {
          lines.put(prefix + "keystore.private-key-password", identity.password());
        }
      } else {
        prefix = HttpsSettings.JKS;
        Path keys = CredentialFiles.freeName(folder, "https-key-" + stamp, extension(identity.type(), true));
        CredentialFiles.writeNew(keys, identity.data());
        written.add(keys);
        lines.put(prefix + "keystore.location", location(keys));
        lines.put(prefix + "keystore.type", identity.type().name());
        lines.put(prefix + "keystore.password", Objects.requireNonNull(identity.password()));
        if (identity.keys() > 1) {
          lines.put(prefix + "key.alias", Objects.requireNonNull(identity.alias()));
        }
      }
      SslBundle before = null;
      if (c.applies().equals("new-connections")) {
        before = updateBundle(identity);
      }
      try {
        swapProperties(ownFile(HTTPS, null), lines, prefixes(HTTPS, null),
            List.of("keystore.location", "keystore.certificate", "keystore.private-key", "truststore.location", "truststore.certificate"));
      } catch (IOException e) {
        if (before != null && registry != null) {
          registry.updateBundle(HttpsSettings.BUNDLE, before);
        }
        throw e;
      }
      written.clear();
      return answer(c, true);
    } catch (IOException e) {
      throw new Refused(HttpStatus.INTERNAL_SERVER_ERROR, "the files cannot be written in settings/credentials/: " + reason(e)
          + ". Nothing changed.");
    } finally {
      deleteQuietly(written);
    }
  }

  /** Point 9: the edge's bundle replaced in place, so new connections get the new certificate; the bundle before. */
  private SslBundle updateBundle(Identity identity) throws Refused {
    if (registry == null || bundles == null) {
      throw new Refused(HttpStatus.INTERNAL_SERVER_ERROR, "the server cannot replace its certificate while it runs. Nothing changed.");
    }
    try {
      SslBundle before = bundles.getBundle(HttpsSettings.BUNDLE);
      String password = identity.password() == null ? "emcc" : identity.password();
      KeyStore store = KeyStore.getInstance("PKCS12");
      store.load(null, null);
      store.setKeyEntry(HttpsSettings.BUNDLE, identity.privateKey(), password.toCharArray(), identity.chain().toArray(new Certificate[0]));
      SslBundle next = SslBundle.of(SslStoreBundle.of(store, password, null), SslBundleKey.of(password, HttpsSettings.BUNDLE),
          before.getOptions(), before.getProtocol());
      registry.updateBundle(HttpsSettings.BUNDLE, next);
      return before;
    } catch (IOException | GeneralSecurityException | RuntimeException e) {
      throw new Refused(HttpStatus.INTERNAL_SERVER_ERROR, "the server cannot use the new certificate: " + reason(e) + ". Nothing changed.");
    }
  }

  /**
   * The properties file replaced in one step (points 2 and 8), after its old content is kept as {@code .previous}; then
   * the store files it named are kept as {@code .previous} too, where they are in the folder and no other file names
   * them. The older {@code .previous} files go.
   */
  private void swapProperties(Path own, Map<String, String> lines, List<String> prefixes, List<String> fileKeys) throws IOException {
    Map<String, String> before = CredentialFiles.read(own);
    StringBuilder text = new StringBuilder();
    text.append("# Written by emcc's certificate import (Settings > Certificates) on ").append(clock.instant()).append(".\n")
        .append("# Imported again, this file is replaced and kept once as ").append(own.getFileName()).append(".previous.\n");
    lines.forEach((k, v) -> text.append(CredentialFiles.line(k, v)));
    List<ConfigurationPropertyName> mine = prefixes.stream().map(ConfigurationPropertyName::of).toList();
    before.forEach((k, v) -> { // the admin's other lines stay
      ConfigurationPropertyName key = ConfigurationPropertyName.adapt(k, '.');
      if (mine.stream().noneMatch(p -> p.isAncestorOf(key))) {
        text.append(CredentialFiles.line(k, v));
      }
    });

    Set<Path> oldStores = stores(before, prefixes, fileKeys);
    Set<Path> watched = watched(prefixes, fileKeys);
    Set<Path> stillNamed = new LinkedHashSet<>(); // by the other settings files
    for (Path other : credentialProperties()) {
      if (!other.equals(own) && !other.equals(CredentialFiles.previous(own))) {
        CredentialFiles.read(other).values().forEach(v -> stillNamed.add(resolve(v)));
      }
    }
    CredentialFiles.read(emcc.resolve(SettingsFiles.SETTINGS)).values().forEach(v -> stillNamed.add(resolve(v)));
    if (Files.exists(own)) {
      Path previous = CredentialFiles.previous(own);
      for (Path p : stores(CredentialFiles.read(previous), prefixes, fileKeys)) { // the older generation goes
        Files.deleteIfExists(CredentialFiles.previous(p));
        if (!watched.contains(p) && !stillNamed.contains(p) && !oldStores.contains(p)) {
          Files.deleteIfExists(p); // one a watch held in place at the last import
        }
      }
      CredentialFiles.replace(previous, Files.readAllBytes(own));
    }
    CredentialFiles.replace(own, text.toString().getBytes(StandardCharsets.ISO_8859_1));
    for (Path old : oldStores) {
      if (!stillNamed.contains(old) && Files.isRegularFile(old)) {
        try {
          if (watched.contains(old)) { // Spring's watch of the bundle it started with must not see it go: copied, left in place
            Files.copy(old, CredentialFiles.previous(old), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
          } else {
            CredentialFiles.keepAsPrevious(old);
          }
        } catch (IOException e) {
          LOG.warn("settings/credentials/{} could not be kept as .previous: {}", old.getFileName(), e.getMessage());
        }
      }
    }
  }

  /**
   * The store files the running server's HTTPS bundle was started with: with {@code reload-on-update}, Spring watches
   * them and would reload the old bundle from its start's settings if one moved, so the import never moves or deletes
   * them. Empty for a TLS credential.
   */
  private Set<Path> watched(List<String> prefixes, List<String> fileKeys) {
    Set<Path> out = new LinkedHashSet<>();
    if (prefixes.equals(prefixes(HTTPS, null))) {
      for (String p : prefixes) {
        for (String k : fileKeys) {
          String value = environment.getProperty(p + "." + k, "");
          if (!value.isBlank()) {
            out.add(resolve(value));
          }
        }
      }
    }
    return out;
  }

  /** The store files a properties file names under these keys, in the credentials folder. */
  private Set<Path> stores(Map<String, String> keys, List<String> prefixes, List<String> fileKeys) {
    Set<Path> out = new LinkedHashSet<>();
    List<ConfigurationPropertyName> files = new ArrayList<>();
    for (String p : prefixes) {
      for (String k : fileKeys) {
        files.add(ConfigurationPropertyName.of(p + "." + k));
      }
    }
    keys.forEach((k, v) -> {
      if (files.contains(ConfigurationPropertyName.adapt(k, '.'))) {
        Path p = resolve(v);
        if (p.startsWith(folder) && !p.equals(folder)) {
          out.add(p);
        }
      }
    });
    return out;
  }

  /** A value as the settings files resolve it ({@code %emcc%/}), and Spring's {@code file:}; else from the folder emcc runs in. */
  private Path resolve(String value) {
    String v = value.strip();
    if (v.startsWith(SettingsFiles.EMCC + "/") || v.startsWith(SettingsFiles.EMCC + "\\")) {
      return emcc.resolve(v.substring(SettingsFiles.EMCC.length() + 1)).normalize();
    }
    if (v.startsWith("file:")) {
      v = v.substring("file:".length());
    }
    try {
      return Path.of(v).toAbsolutePath().normalize(); // as Spring reads it: from the folder the server runs in
    } catch (RuntimeException e) {
      return emcc;
    }
  }

  private static String location(Path file) {
    return SettingsFiles.EMCC + "/settings/credentials/" + file.getFileName();
  }

  private static String extension(StoreType type, boolean keys) {
    return switch (type) {
      case PKCS12 -> "p12";
      case JKS -> "jks";
      case PEM -> keys ? "key" : "pem";
    };
  }

  /** A PKCS #12 store with only the chosen key, under the store's password. */
  private static byte[] onlyKey(Identity identity) throws GeneralSecurityException, IOException {
    char[] password = Objects.requireNonNull(identity.password()).toCharArray();
    KeyStore store = KeyStore.getInstance("PKCS12");
    store.load(null, null);
    store.setKeyEntry(Objects.requireNonNull(identity.alias()), identity.privateKey(), password, identity.chain().toArray(new Certificate[0]));
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    store.store(out, password);
    return out.toByteArray();
  }

  /** A file error with the file's name only, never the folder's path. */
  private static String reason(Exception e) {
    if (e instanceof java.nio.file.FileSystemException f) {
      String file = f.getFile() == null ? "" : Path.of(f.getFile()).getFileName() + ": ";
      return file + (f.getReason() == null ? e.getClass().getSimpleName() : f.getReason());
    }
    String m = e.getMessage();
    return m == null ? e.getClass().getSimpleName() : m;
  }

  private static void deleteQuietly(List<Path> files) {
    for (Path p : files) {
      try {
        Files.deleteIfExists(p);
      } catch (IOException e) {
        LOG.warn("settings/credentials/{} could not be removed after a failed import: {}", p.getFileName(), e.getMessage());
      }
    }
  }
}
