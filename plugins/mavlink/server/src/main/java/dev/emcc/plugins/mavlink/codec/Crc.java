package dev.emcc.plugins.mavlink.codec;

/** MAVLink's checksum, CRC-16/MCRF4XX (the X.25 polynomial, start 0xFFFF, no final XOR). Not thread-safe; one per use. */
public final class Crc {

  private int crc = 0xFFFF;

  /** Adds one byte (its low 8 bits). */
  public void accumulate(int b) {
    int tmp = (b ^ crc) & 0xFF;
    tmp = (tmp ^ (tmp << 4)) & 0xFF;
    crc = ((crc >>> 8) ^ (tmp << 8) ^ (tmp << 3) ^ (tmp >>> 4)) & 0xFFFF;
  }

  public void accumulate(byte[] bytes) {
    accumulate(bytes, 0, bytes.length);
  }

  public void accumulate(byte[] bytes, int offset, int length) {
    for (int i = offset; i < offset + length; i++) {
      accumulate(bytes[i]);
    }
  }

  public int value() {
    return crc;
  }
}
