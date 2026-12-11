package dev.emcc.ecore.plugin;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * CR-0061 part 5 (SDK 1.12.0): the secret keys of connection tasks' {@code keyedSha256}, by name, from local
 * configuration only ({@code settings/credentials/key-<name>.properties}, ADR-0060). A plugin never gets a key, only the
 * SHA-256 of a key's 32 bytes followed by its data (MAVLink 2's signing, ADR-0069 point 10).
 *
 * <p>A key that is wrong (a bad name, not 64 hex digits) does not stop the start (owner, in the CDA's session, 2026-12-07):
 * it is logged as an error naming the setting, never the key, and a task that asks for it fails as for a key that is not
 * there. Immutable; {@link #keyedSha256} takes a new digest per call, with no lock (overview 4.2).
 */
public final class SigningKeys {

  /** As {@code HttpCall.credential}'s name (CR-0061 part 5). */
  private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

  /** A key's length in bytes. */
  public static final int KEY_BYTES = 32;

  /** The setting of a key's secret: {@code emc2.keys.<name>.secret}. */
  public static String setting(String name) {
    return "emc2.keys." + name + ".secret";
  }

  private static final SigningKeys NONE = new SigningKeys(Map.of(), Map.of());

  private final Map<String, byte[]> keys;
  /** Why a configured name has no usable key, by name. */
  private final Map<String, String> faults;

  private SigningKeys(Map<String, byte[]> keys, Map<String, String> faults) {
    this.keys = keys;
    this.faults = faults;
  }

  /** No keys. */
  public static SigningKeys none() {
    return NONE;
  }

  /**
   * The keys from their settings: each name's secret as 64 hex digits (null when the setting is missing).
   *
   * @param error told of each wrong key, naming its setting and never its value
   */
  public static SigningKeys of(Map<String, ? extends @Nullable String> secrets, Consumer<String> error) {
    Map<String, byte[]> keys = new TreeMap<>();
    Map<String, String> faults = new TreeMap<>();
    secrets.forEach((name, hex) -> {
      String why = problem(name, hex);
      if (why == null) {
        keys.put(name, HexFormat.of().parseHex(hex.strip()));
      } else {
        faults.put(name, why);
        error.accept("The signing key " + setting(name) + " " + why + "; the links that use it fail until it is fixed");
      }
    });
    return new SigningKeys(Map.copyOf(keys), Map.copyOf(faults));
  }

  private static @Nullable String problem(String name, @Nullable String hex) {
    if (!NAME.matcher(name).matches()) {
      return "has a bad name: a key's name is 1 to 64 letters, digits, '.', '_' or '-'";
    }
    if (hex == null || hex.isBlank()) {
      return "is missing";
    }
    String h = hex.strip();
    if (h.length() != 2 * KEY_BYTES || !h.chars().allMatch(c -> Character.digit(c, 16) >= 0)) {
      return "is not " + KEY_BYTES + " bytes as " + 2 * KEY_BYTES + " hex digits";
    }
    return null;
  }

  /** The names of the usable keys. */
  public java.util.Set<String> names() {
    return keys.keySet();
  }

  /**
   * The SHA-256 of the named key's 32 bytes followed by {@code data}: 32 bytes.
   *
   * @throws IllegalArgumentException if no usable key has that name; the message names the setting, never the key
   */
  public byte[] keyedSha256(String name, byte[] data) {
    Objects.requireNonNull(name, "key");
    Objects.requireNonNull(data, "data");
    byte[] key = keys.get(name);
    if (key == null) {
      String fault = faults.get(name);
      throw new IllegalArgumentException(fault != null ? "the signing key " + setting(name) + " " + fault
          : "no signing key " + name + " (" + setting(name) + " in settings/credentials/key-" + name + ".properties)");
    }
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("the JDK has no SHA-256", e);
    }
    digest.update(key);
    digest.update(data);
    return digest.digest();
  }

  /** Never shows the keys, only their names. */
  @Override
  public String toString() {
    return "SigningKeys[" + keys.keySet() + (faults.isEmpty() ? "" : ", wrong: " + faults.keySet()) + ", keys not shown]";
  }
}
