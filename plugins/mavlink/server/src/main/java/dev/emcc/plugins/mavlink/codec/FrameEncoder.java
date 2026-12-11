package dev.emcc.plugins.mavlink.codec;

import java.util.Arrays;
import java.util.function.UnaryOperator;

/**
 * Writes MAVLink 2 frames (the brief, function 9): the payload's trailing zeros cut, the CRC with the
 * message's {@code CRC_EXTRA}, and, with a key, the signature. Stateless; the caller keeps the
 * sequence numbers and the timestamps.
 */
public final class FrameEncoder {

  private FrameEncoder() {}

  /** An unsigned frame. */
  public static byte[] encode(int sequence, int system, int component, MavMessage message) {
    return frame(sequence, system, component, message, false);
  }

  /**
   * A signed frame (MAVLink 2's message signing).
   *
   * @param keyedSha256 SHA-256 of the key followed by its argument, e.g. {@code data ->
   *     task.keyedSha256(name, data)}: the key never reaches the plugin
   * @param linkId the signing link id, 0 to 255
   * @param timestamp 10 µs units since 2015-01-01 00:00:00 UTC, 48 bits
   */
  public static byte[] encodeSigned(int sequence, int system, int component, MavMessage message, int linkId, long timestamp,
      UnaryOperator<byte[]> keyedSha256) {
    if (linkId < 0 || linkId > 255 || timestamp < 0 || timestamp >= 1L << 48) {
      throw new IllegalArgumentException("link id 0 to 255 and a 48-bit timestamp");
    }
    byte[] unsigned = frame(sequence, system, component, message, true);
    byte[] out = Arrays.copyOf(unsigned, unsigned.length + FrameParser.SIGNATURE);
    int s = unsigned.length;
    out[s] = (byte) linkId;
    for (int i = 0; i < 6; i++) {
      out[s + 1 + i] = (byte) (timestamp >>> (8 * i));
    }
    byte[] hash = keyedSha256.apply(Arrays.copyOf(out, s + 7));
    System.arraycopy(hash, 0, out, s + 7, 6);
    return out;
  }

  private static byte[] frame(int sequence, int system, int component, MavMessage message, boolean signed) {
    byte[] payload = message.truncatedPayload();
    byte[] out = new byte[FrameParser.HEADER + payload.length + 2];
    int id = message.id();
    out[0] = (byte) FrameParser.STX_V2;
    out[1] = (byte) payload.length;
    out[2] = (byte) (signed ? FrameParser.IFLAG_SIGNED : 0);
    out[3] = 0;
    out[4] = (byte) sequence;
    out[5] = (byte) system;
    out[6] = (byte) component;
    out[7] = (byte) id;
    out[8] = (byte) (id >>> 8);
    out[9] = (byte) (id >>> 16);
    System.arraycopy(payload, 0, out, FrameParser.HEADER, payload.length);
    var crc = new Crc();
    crc.accumulate(out, 1, FrameParser.HEADER - 1 + payload.length);
    crc.accumulate(message.def().crcExtra());
    out[out.length - 2] = (byte) crc.value();
    out[out.length - 1] = (byte) (crc.value() >>> 8);
    return out;
  }
}
