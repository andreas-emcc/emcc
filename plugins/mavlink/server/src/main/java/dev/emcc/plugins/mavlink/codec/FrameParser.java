package dev.emcc.plugins.mavlink.codec;

import java.util.Arrays;

/**
 * Cuts bytes into MAVLink 2 frames (the brief, function 9). For TCP, {@link #feed} keeps an
 * unfinished frame for the next read; for UDP, {@link #datagram} parses one datagram whole, so a frame
 * never spans two. Every bad input is dropped and reported to the sink, and parsing goes on with the
 * next start marker. Not thread-safe: one per socket reader.
 */
public final class FrameParser {

  /** MAVLink 2's start marker. */
  public static final int STX_V2 = 0xFD;
  /** MAVLink 1's start marker. */
  public static final int STX_V1 = 0xFE;
  /** Header bytes from the start marker through the message id. */
  public static final int HEADER = 10;
  /** The signature's bytes: link id, timestamp, signature. */
  public static final int SIGNATURE = 13;
  /** The incompatibility flag "signed". */
  public static final int IFLAG_SIGNED = 0x01;
  /** The longest frame: header, 255 payload bytes, CRC, signature. */
  public static final int MAX_FRAME = HEADER + 255 + 2 + SIGNATURE;

  /** What the parser found. */
  public interface Sink {
    void frame(Frame frame);

    void dropped(Drop why);
  }

  private byte[] buffer = new byte[2 * MAX_FRAME];
  private int length;
  private boolean skipping;

  /** Adds bytes from a stream; complete frames go to the sink, an unfinished one waits for more. */
  public void feed(byte[] bytes, int offset, int count, Sink sink) {
    if (length + count > buffer.length) {
      buffer = Arrays.copyOf(buffer, Math.max(buffer.length * 2, length + count));
    }
    System.arraycopy(bytes, offset, buffer, length, count);
    length += count;
    int used = parse(sink);
    System.arraycopy(buffer, used, buffer, 0, length - used);
    length -= used;
    if (buffer.length > 4 * MAX_FRAME && length < MAX_FRAME) {
      buffer = Arrays.copyOf(buffer, 2 * MAX_FRAME);
    }
  }

  /** Parses one datagram on its own: whatever is left unfinished at its end is a truncated frame. */
  public void datagram(byte[] bytes, int offset, int count, Sink sink) {
    length = 0;
    skipping = false;
    feed(bytes, offset, count, sink);
    if (length > 0) {
      sink.dropped(Drop.MALFORMED);
      length = 0;
    }
    skipping = false;
  }

  /** Parses the buffer; returns how many bytes are done with. */
  private int parse(Sink sink) {
    int at = 0;
    while (at < length) {
      int b = buffer[at] & 0xFF;
      if (b != STX_V2 && b != STX_V1) {
        if (!skipping) {
          sink.dropped(Drop.MALFORMED); // bytes that are no frame: counted once per run of them
          skipping = true;
        }
        at++;
        continue;
      }
      skipping = false;
      if (b == STX_V1) {
        if (length - at < 2) {
          return at;
        }
        int total = 8 + (buffer[at + 1] & 0xFF);
        if (length - at < total) {
          return at;
        }
        sink.dropped(Drop.MAVLINK_1);
        at += total;
        continue;
      }
      if (length - at < HEADER) {
        return at;
      }
      int payload = buffer[at + 1] & 0xFF;
      int incompat = buffer[at + 2] & 0xFF;
      if ((incompat & ~IFLAG_SIGNED) != 0) {
        sink.dropped(Drop.MALFORMED);
        at++;
        skipping = true; // the rest of this false frame is not counted again
        continue;
      }
      boolean signed = (incompat & IFLAG_SIGNED) != 0;
      int total = HEADER + payload + 2 + (signed ? SIGNATURE : 0);
      if (length - at < total) {
        return at;
      }
      int msgId = (buffer[at + 7] & 0xFF) | (buffer[at + 8] & 0xFF) << 8 | (buffer[at + 9] & 0xFF) << 16;
      MessageDef def = Messages.byId(msgId);
      if (def == null) {
        sink.dropped(Drop.UNKNOWN_MESSAGE);
        at += total;
        continue;
      }
      if (payload == 0 || payload > def.maxLength()) {
        sink.dropped(Drop.MALFORMED);
        at++;
        skipping = true;
        continue;
      }
      var crc = new Crc();
      crc.accumulate(buffer, at + 1, HEADER - 1 + payload);
      crc.accumulate(def.crcExtra());
      int crcAt = at + HEADER + payload;
      int received = (buffer[crcAt] & 0xFF) | (buffer[crcAt + 1] & 0xFF) << 8;
      if (crc.value() != received) {
        sink.dropped(Drop.BAD_CRC);
        at++;
        skipping = true;
        continue;
      }
      Frame.Signature signature = null;
      if (signed) {
        int s = crcAt + 2;
        long timestamp = 0;
        for (int i = 6; i >= 1; i--) {
          timestamp = timestamp << 8 | (buffer[s + i] & 0xFF);
        }
        signature = new Frame.Signature(buffer[s] & 0xFF, timestamp, Arrays.copyOfRange(buffer, s + 7, s + 13),
            Arrays.copyOfRange(buffer, at, s + 7));
      }
      MavMessage message = MavMessage.decode(def, buffer, at + HEADER, payload);
      sink.frame(new Frame(buffer[at + 4] & 0xFF, buffer[at + 5] & 0xFF, buffer[at + 6] & 0xFF, message, signature));
      at += total;
    }
    return at;
  }
}
