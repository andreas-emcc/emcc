package dev.emcc.ecore.plugin;

import dev.emcc.ecore.plugin.TlsCredentials.StoreType;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.UnrecoverableKeyException;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Reads TLS stores from their bytes, with the JDK's {@code KeyStore} and {@code CertificateFactory} only: for a TLS
 * credential's files ({@link TlsCredentials}) and for the certificate import's checks before anything is written
 * (CR-0064 point 5). Messages never show a password, a key or a file's content.
 */
public final class TlsStores {

  private TlsStores() {}

  /** A PKCS #12 or JKS store, opened with its password. */
  public static KeyStore load(byte[] data, StoreType type, char[] password) throws GeneralSecurityException, IOException {
    if (type == StoreType.PEM) {
      throw new IllegalArgumentException("a PEM file is not a key store");
    }
    KeyStore store = KeyStore.getInstance(type == StoreType.JKS ? "JKS" : "PKCS12");
    try (ByteArrayInputStream in = new ByteArrayInputStream(data)) {
      store.load(in, password);
    }
    return store;
  }

  /** Every certificate the store holds, as trusted certificates or in key entries. */
  public static List<X509Certificate> certificates(KeyStore store) throws GeneralSecurityException {
    List<X509Certificate> out = new ArrayList<>();
    for (String alias : Collections.list(store.aliases())) {
      if (store.getCertificate(alias) instanceof X509Certificate c) {
        out.add(c);
      }
    }
    return out;
  }

  /** The aliases of the store's private keys, in the store's order. */
  public static List<String> keyAliases(KeyStore store) throws GeneralSecurityException {
    List<String> out = new ArrayList<>();
    for (String alias : Collections.list(store.aliases())) {
      if (store.isKeyEntry(alias)) {
        out.add(alias);
      }
    }
    return out;
  }

  /** A key entry: its private key and its chain, the key's own certificate first. */
  public record KeyEntry(PrivateKey key, List<X509Certificate> chain) {
    public KeyEntry {
      Objects.requireNonNull(key, "key");
      chain = List.copyOf(chain);
    }

    @Override
    public String toString() {
      return "KeyEntry[" + chain.size() + " certificates, key not shown]";
    }
  }

  /**
   * The key entry under an alias, or the first one when the alias is null: its key opened with the password, and the
   * key checked against the chain's first certificate.
   *
   * @throws IOException naming what is missing: no such key, no chain
   */
  public static KeyEntry keyEntry(KeyStore store, @Nullable String alias, char[] password) throws GeneralSecurityException, IOException {
    List<String> aliases = keyAliases(store);
    if (aliases.isEmpty()) {
      throw new IOException("it has no private key with a certificate");
    }
    String chosen = alias == null ? aliases.getFirst() : alias;
    if (!aliases.contains(chosen)) {
      throw new IOException("it has no private key under the alias " + chosen);
    }
    Key key = store.getKey(chosen, password); // a wrong key password shows here, not at the handshake
    if (!(key instanceof PrivateKey privateKey)) {
      throw new IOException("its entry " + chosen + " is not a private key");
    }
    List<X509Certificate> chain = new ArrayList<>();
    for (Certificate c : Objects.requireNonNullElse(store.getCertificateChain(chosen), new Certificate[0])) {
      if (c instanceof X509Certificate x) {
        chain.add(x);
      }
    }
    if (chain.isEmpty()) {
      throw new IOException("its private key " + chosen + " has no certificate");
    }
    matches(privateKey, chain.getFirst());
    return new KeyEntry(privateKey, chain);
  }

  /** Every {@code CERTIFICATE} in PEM text, in order; at least one. */
  public static List<X509Certificate> pemCertificates(byte[] pem) throws GeneralSecurityException, IOException {
    return PemFiles.certificates(pem);
  }

  /** The private key in PEM text, decrypted with the password where it is encrypted. */
  public static PrivateKey pemPrivateKey(byte[] pem, @Nullable String password) throws GeneralSecurityException, IOException {
    return PemFiles.privateKey(pem, password);
  }

  /** The key belongs to the certificate: a signature by the one is checked with the other. */
  public static void matches(PrivateKey key, X509Certificate certificate) throws GeneralSecurityException {
    String algorithm = switch (key.getAlgorithm()) {
      case "RSA" -> "SHA256withRSA";
      case "EC" -> "SHA256withECDSA";
      case "Ed25519", "Ed448", "EdDSA" -> key.getAlgorithm();
      default -> null;
    };
    if (algorithm == null) {
      return;
    }
    byte[] probe = "emcc".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    Signature sign = Signature.getInstance(algorithm);
    sign.initSign(key);
    sign.update(probe);
    byte[] signature = sign.sign();
    Signature verify = Signature.getInstance(algorithm);
    try {
      verify.initVerify(certificate.getPublicKey());
      verify.update(probe);
      if (verify.verify(signature)) {
        return;
      }
    } catch (GeneralSecurityException e) {
      // a key of another algorithm than the certificate's
    }
    throw new GeneralSecurityException("the private key does not belong to the first certificate in the certificate file");
  }

  /** The cause a reader gives, without a stack; a wrong password says so. */
  public static String reason(Exception e) {
    if (e instanceof UnrecoverableKeyException || e.getCause() instanceof UnrecoverableKeyException) {
      return "the password is wrong";
    }
    if (e instanceof IOException && e.getCause() instanceof UnrecoverableKeyException) {
      return "the password is wrong";
    }
    String message = e.getMessage();
    if (message != null && (message.contains("keystore password was incorrect") || message.contains("Password verification failed"))) {
      return "the password is wrong";
    }
    return message == null ? e.getClass().getSimpleName() : message;
  }
}
