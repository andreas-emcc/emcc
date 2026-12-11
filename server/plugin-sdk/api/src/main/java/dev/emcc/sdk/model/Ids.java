package dev.emcc.sdk.model;

import java.util.UUID;

/**
 * SDK 1.12.0: ids for objects and layers (CR-0061 part 1). The data model accepts any UUID; use
 * version 7, whose time ordering suits the store's indexes ({@code model/README.md}). The web SDK's
 * {@code uuidv7()} makes the same.
 *
 * <p>As RFC 9562 section 5.7 gives it: a 48-bit Unix time in milliseconds, the version 7, 12 random
 * bits, the variant {@code 10} and 62 random bits. The random bits are those of a {@link
 * UUID#randomUUID()}, from the JDK's strong generator, as {@code ObjectWriter}'s ids had them before;
 * any thread may call it. The JDK shares one generator for {@code randomUUID}, which may wait on a
 * lock inside the JDK, as every {@code UUID.randomUUID()} call does; the plugin holds no lock of its
 * own (rule C4). Ids made in the same millisecond do not sort among themselves.
 *
 * <pre>{@code
 * UUID id = Ids.uuidV7();                         // for a new object or layer
 * }</pre>
 *
 * <p>Ids that never reach the store (runs, jobs, requests) may stay {@link UUID#randomUUID()}.
 */
public final class Ids {

  /** The largest time a version 7 UUID holds: 2^48 − 1 ms after 1970-01-01. */
  public static final long MAX_EPOCH_MILLIS = (1L << 48) - 1;

  private Ids() {}

  /** A UUID version 7 from the current time. */
  public static UUID uuidV7() {
    return uuidV7(System.currentTimeMillis());
  }

  /**
   * A UUID version 7 for the given time, for tests and for a plugin that keeps its own clock.
   *
   * @param epochMillis milliseconds since 1970-01-01, 0 to {@link #MAX_EPOCH_MILLIS}
   * @throws IllegalArgumentException if the time is outside that range
   */
  public static UUID uuidV7(long epochMillis) {
    if (epochMillis < 0 || epochMillis > MAX_EPOCH_MILLIS) {
      throw new IllegalArgumentException("time outside 0 to 2^48 - 1 ms: " + epochMillis);
    }
    UUID random = UUID.randomUUID(); // version 4: 122 random bits, the variant 10 already set
    long msb = (epochMillis << 16) | 0x7000L | (random.getMostSignificantBits() & 0x0FFFL);
    return new UUID(msb, random.getLeastSignificantBits());
  }
}
