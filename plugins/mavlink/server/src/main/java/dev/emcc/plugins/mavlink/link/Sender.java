package dev.emcc.plugins.mavlink.link;

import dev.emcc.plugins.mavlink.codec.FrameEncoder;
import java.time.Instant;
import java.time.InstantSource;
import java.util.HashMap;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * Encodes what the worker sends: one sequence number per vehicle and component, wrapping at 255
 * (the brief, function 9), and, on a link with a key, MAVLink 2's signature (function 21). Lives in
 * a task's run; not thread-safe.
 */
final class Sender {

  /** MAVLink 2's signing epoch, 2015-01-01 00:00:00 UTC. */
  static final Instant EPOCH = Instant.parse("2015-01-01T00:00:00Z");

  private final Map<Integer, Integer> sequences = new HashMap<>();
  private final @Nullable UnaryOperator<byte[]> keyedSha256;
  private final int linkId;
  private final InstantSource clock;
  private long lastTimestamp = -1;

  /** Unsigned. */
  Sender() {
    this(null, 0, InstantSource.system());
  }

  /**
   * @param keyedSha256 the task's {@code keyedSha256} with the link's key, or null for no signing
   * @param linkId the link id in the signatures
   */
  Sender(@Nullable UnaryOperator<byte[]> keyedSha256, int linkId, InstantSource clock) {
    this.keyedSha256 = keyedSha256;
    this.linkId = linkId;
    this.clock = clock;
  }

  byte[] encode(LinkInbox.Send send) {
    int key = send.system() << 8 | send.component();
    int sequence = sequences.merge(key, 0, (old, zero) -> (old + 1) & 0xFF);
    UnaryOperator<byte[]> hash = keyedSha256;
    if (hash == null) {
      return FrameEncoder.encode(sequence, send.system(), send.component(), send.message());
    }
    return FrameEncoder.encodeSigned(sequence, send.system(), send.component(), send.message(), linkId, nextTimestamp(), hash);
  }

  /** The clock's timestamp, 10 µs units since 2015, never at or below the last one sent. */
  long nextTimestamp() {
    lastTimestamp = Math.max(timestamp(clock.instant()), lastTimestamp + 1);
    return lastTimestamp;
  }

  static long timestamp(Instant t) {
    return (t.getEpochSecond() - EPOCH.getEpochSecond()) * 100_000 + t.getNano() / 10_000;
  }
}
