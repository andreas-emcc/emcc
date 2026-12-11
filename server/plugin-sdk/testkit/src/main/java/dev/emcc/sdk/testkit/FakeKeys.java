package dev.emcc.sdk.testkit;

import dev.emcc.sdk.connection.TaskContext;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * SDK 1.12.0 (CR-0061 part 5): the keys the fakes hold for {@link TaskContext#keyedSha256}, and the
 * hash computed as ECore computes it.
 */
final class FakeKeys {

  /** A key's name, as an HTTP credential's. */
  private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,64}");

  private FakeKeys() {}

  /** Checks a test key's name and length, and returns a copy of its bytes. */
  static byte[] checked(String name, byte[] key) {
    checkName(name);
    Objects.requireNonNull(key, "key");
    if (key.length != TaskContext.KEY_BYTES) {
      throw new IllegalArgumentException("a key is " + TaskContext.KEY_BYTES + " bytes, not " + key.length + ": " + name);
    }
    return key.clone();
  }

  /**
   * SHA-256(key ‖ data) for the key named {@code name}.
   *
   * @throws IllegalArgumentException if the name is not valid or no such key is set up, naming {@code setUpBy}
   */
  static byte[] keyedSha256(Map<String, byte[]> keys, String name, byte[] data, String setUpBy) {
    checkName(name);
    Objects.requireNonNull(data, "data");
    byte[] key = keys.get(name);
    if (key == null) {
      throw new IllegalArgumentException("no key named " + name + " is configured (" + setUpBy + ")");
    }
    try {
      MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
      sha256.update(key);
      sha256.update(data);
      return sha256.digest();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every Java runtime has SHA-256", e);
    }
  }

  private static void checkName(String name) {
    Objects.requireNonNull(name, "key");
    if (!NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("a key's name is 1 to 64 letters, digits, '.', '_' or '-': " + name);
    }
  }
}
