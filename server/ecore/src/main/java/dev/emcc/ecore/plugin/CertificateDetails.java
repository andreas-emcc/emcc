package dev.emcc.ecore.plugin;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.security.interfaces.DSAPublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.EdECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.interfaces.XECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Owner AQI (M11): one installed certificate with every property the Settings' Certificates panel shows. Read from the
 * certificate alone: never a path or a password.
 *
 * @param subject the subject's distinguished name (RFC 2253)
 * @param issuer the issuer's distinguished name (RFC 2253)
 * @param serial the serial number, in hex
 * @param notBeforeMillis the start of its validity
 * @param notAfterMillis the end of its validity
 * @param state {@code valid}, {@code soon} (within {@value TlsCredentials#EXPIRY_WARNING_DAYS} days of its end),
 *     {@code expired} or {@code not-yet} (before its start)
 * @param hostNames the subject alternative names, each as {@code DNS:…}, {@code IP:…}, {@code email:…} or {@code URI:…}
 * @param keyUsage the key usage's names, empty without the extension
 * @param extendedKeyUsage the extended key usage's names (an unknown one as its OID), empty without the extension
 * @param ca whether its basic constraints make it a CA
 * @param signatureAlgorithm the algorithm the issuer signed it with
 * @param keyType its public key's algorithm
 * @param keySize its public key's size in bits, or 0 where it has none to tell
 * @param sha256 the SHA-256 fingerprint of its DER encoding, as colon-separated upper-case hex
 */
public record CertificateDetails(String subject, String issuer, String serial, long notBeforeMillis, long notAfterMillis,
    String state, List<String> hostNames, List<String> keyUsage, List<String> extendedKeyUsage, boolean ca,
    String signatureAlgorithm, String keyType, int keySize, String sha256) {

  private static final String[] KEY_USAGE = {"digitalSignature", "nonRepudiation", "keyEncipherment", "dataEncipherment",
      "keyAgreement", "keyCertSign", "cRLSign", "encipherOnly", "decipherOnly"};

  private static final Map<String, String> EXTENDED_KEY_USAGE = Map.of(
      "1.3.6.1.5.5.7.3.1", "serverAuth", "1.3.6.1.5.5.7.3.2", "clientAuth", "1.3.6.1.5.5.7.3.3", "codeSigning",
      "1.3.6.1.5.5.7.3.4", "emailProtection", "1.3.6.1.5.5.7.3.8", "timeStamping", "1.3.6.1.5.5.7.3.9", "OCSPSigning",
      "2.5.29.37.0", "anyExtendedKeyUsage");

  private static final Map<Integer, String> NAME_TYPES = Map.of(0, "other", 1, "email", 2, "DNS", 3, "X400", 4, "DirName",
      5, "EDI", 6, "URI", 7, "IP", 8, "RID");

  public CertificateDetails {
    hostNames = List.copyOf(hostNames);
    keyUsage = List.copyOf(keyUsage);
    extendedKeyUsage = List.copyOf(extendedKeyUsage);
  }

  /** The certificate's details as at {@code now}. */
  public static CertificateDetails of(X509Certificate x, Instant now) {
    Instant notBefore = x.getNotBefore().toInstant();
    Instant notAfter = x.getNotAfter().toInstant();
    String state = notAfter.isBefore(now) ? "expired" : now.isBefore(notBefore) ? "not-yet"
        : notAfter.isBefore(now.plus(Duration.ofDays(TlsCredentials.EXPIRY_WARNING_DAYS))) ? "soon" : "valid";
    PublicKey key = x.getPublicKey();
    return new CertificateDetails(x.getSubjectX500Principal().getName(), x.getIssuerX500Principal().getName(),
        x.getSerialNumber().toString(16).toUpperCase(java.util.Locale.ROOT), notBefore.toEpochMilli(), notAfter.toEpochMilli(),
        state, hostNames(x), keyUsage(x), extendedKeyUsage(x), x.getBasicConstraints() >= 0, x.getSigAlgName(),
        key.getAlgorithm(), keySize(key), sha256(x));
  }

  private static List<String> hostNames(X509Certificate x) {
    Collection<List<?>> names;
    try {
      names = x.getSubjectAlternativeNames();
    } catch (CertificateParsingException e) {
      return List.of("(unreadable: " + e.getMessage() + ")");
    }
    if (names == null) {
      return List.of();
    }
    List<String> out = new ArrayList<>();
    for (List<?> n : names) {
      if (n.size() >= 2 && n.get(0) instanceof Integer type) {
        Object value = n.get(1);
        out.add(NAME_TYPES.getOrDefault(type, String.valueOf(type)) + ":"
            + (value instanceof String s ? s : value instanceof byte[] b ? HexFormat.of().formatHex(b) : String.valueOf(value)));
      }
    }
    return out;
  }

  private static List<String> keyUsage(X509Certificate x) {
    boolean[] bits = x.getKeyUsage();
    if (bits == null) {
      return List.of();
    }
    List<String> out = new ArrayList<>();
    for (int i = 0; i < bits.length && i < KEY_USAGE.length; i++) {
      if (bits[i]) {
        out.add(KEY_USAGE[i]);
      }
    }
    return out;
  }

  private static List<String> extendedKeyUsage(X509Certificate x) {
    List<String> oids;
    try {
      oids = x.getExtendedKeyUsage();
    } catch (CertificateParsingException e) {
      return List.of("(unreadable: " + e.getMessage() + ")");
    }
    return oids == null ? List.of() : oids.stream().map(o -> EXTENDED_KEY_USAGE.getOrDefault(o, o)).toList();
  }

  private static int keySize(PublicKey key) {
    return switch (key) {
      case RSAPublicKey rsa -> rsa.getModulus().bitLength();
      case ECPublicKey ec -> ec.getParams().getOrder().bitLength();
      case DSAPublicKey dsa -> dsa.getParams() == null ? 0 : dsa.getParams().getP().bitLength();
      case EdECPublicKey ed -> curveBits(ed.getParams());
      case XECPublicKey xec -> xec.getParams() instanceof NamedParameterSpec n ? curveBits(n) : 0;
      default -> 0;
    };
  }

  private static int curveBits(NamedParameterSpec spec) {
    return switch (spec.getName()) {
      case "Ed25519", "X25519" -> 255;
      case "Ed448", "X448" -> 448;
      default -> 0;
    };
  }

  private static String sha256(X509Certificate x) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(x.getEncoded());
      return HexFormat.ofDelimiter(":").withUpperCase().formatHex(digest);
    } catch (NoSuchAlgorithmException | CertificateEncodingException e) {
      return "(unreadable: " + e.getMessage() + ")";
    }
  }
}
