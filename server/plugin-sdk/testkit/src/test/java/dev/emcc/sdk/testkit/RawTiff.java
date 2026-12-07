package dev.emcc.sdk.testkit;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * A classic little-endian TIFF header and first image file directory written by hand, without
 * pixels, for the reader's refusals that need no decoding (BigTIFF, palettes, bands, sizes, CRSs).
 */
final class RawTiff {

  private record Field(int type, int count, byte[] value) {}

  private final TreeMap<Integer, Field> fields = new TreeMap<>();

  RawTiff shorts(int tag, int... values) {
    ByteBuffer b = le(values.length * 2);
    for (int v : values) {
      b.putShort((short) v);
    }
    fields.put(tag, new Field(3, values.length, b.array()));
    return this;
  }

  RawTiff longs(int tag, long... values) {
    ByteBuffer b = le(values.length * 4);
    for (long v : values) {
      b.putInt((int) v);
    }
    fields.put(tag, new Field(4, values.length, b.array()));
    return this;
  }

  RawTiff doubles(int tag, double... values) {
    ByteBuffer b = le(values.length * 8);
    for (double v : values) {
      b.putDouble(v);
    }
    fields.put(tag, new Field(12, values.length, b.array()));
    return this;
  }

  /** A plain image of {@code bands} 8-bit samples, one strip, with a 4326 georeference. */
  static RawTiff image(long width, long height, int bands) {
    int[] bits = new int[bands];
    java.util.Arrays.fill(bits, 8);
    return new RawTiff()
        .longs(256, width).longs(257, height).shorts(258, bits).shorts(259, 1).shorts(262, bands >= 3 ? 2 : 1)
        .longs(273, 0).shorts(277, bands).longs(278, height).longs(279, width * height * bands)
        .doubles(33550, 0.001, 0.001, 0).doubles(33922, 0, 0, 0, 17.0, 62.5, 0)
        .shorts(34735, 1, 1, 0, 3, 1024, 0, 1, 2, 1025, 0, 1, 1, 2048, 0, 1, 4326);
  }

  private byte @org.jspecify.annotations.Nullable [] strip;

  /**
   * One strip of pixel data, written after the tags, with its offset (273) and byte count (279)
   * filled in.
   */
  RawTiff strip(byte[] data) {
    strip = data.clone();
    longs(273, 0).longs(279, data.length);
    return this;
  }

  /**
   * One strip of {@code height} rows of 16-bit samples, horizontally differenced (TIFF's predictor
   * 2) and Deflate-compressed, as GDAL's {@code COMPRESS=DEFLATE PREDICTOR=2} writes them.
   */
  static byte[] deflatedDifferences(int width, int height, int[] samples) {
    return deflatedDifferences(width, height, samples, 2);
  }

  /** As {@link #deflatedDifferences(int, int, int[])}, with samples of 1 or 2 bytes. */
  static byte[] deflatedDifferences(int width, int height, int[] samples, int bytes) {
    ByteBuffer raw = le(width * height * bytes);
    for (int row = 0; row < height; row++) {
      int previous = 0;
      for (int col = 0; col < width; col++) {
        int v = samples[row * width + col];
        if (bytes == 1) {
          raw.put((byte) (v - previous));
        } else {
          raw.putShort((short) (v - previous));
        }
        previous = v;
      }
    }
    var deflater = new java.util.zip.Deflater();
    deflater.setInput(raw.array());
    deflater.finish();
    var out = new ByteArrayOutputStream();
    byte[] buffer = new byte[4096];
    while (!deflater.finished()) {
      out.write(buffer, 0, deflater.deflate(buffer));
    }
    deflater.end();
    return out.toByteArray();
  }

  byte[] bytes() {
    var out = new ByteArrayOutputStream();
    int ifdAt = 8;
    int n = fields.size();
    int dataAt = ifdAt + 2 + 12 * n + 4;
    if (strip != null) {
      int stripAt = dataAt + fields.values().stream().mapToInt(f -> f.value().length > 4 ? f.value().length : 0).sum();
      longs(273, stripAt);
    }
    List<byte[]> data = new ArrayList<>();
    ByteBuffer ifd = le(2 + 12 * n + 4);
    ifd.putShort((short) n);
    for (var e : fields.entrySet()) {
      Field f = e.getValue();
      ifd.putShort(e.getKey().shortValue()).putShort((short) f.type()).putInt(f.count());
      if (f.value().length <= 4) {
        ifd.put(java.util.Arrays.copyOf(f.value(), 4));
      } else {
        ifd.putInt(dataAt);
        data.add(f.value());
        dataAt += f.value().length;
      }
    }
    ifd.putInt(0);
    out.writeBytes(new byte[] {'I', 'I', 42, 0, 8, 0, 0, 0});
    out.writeBytes(ifd.array());
    data.forEach(out::writeBytes);
    if (strip != null) {
      out.writeBytes(strip);
    }
    return out.toByteArray();
  }

  private static ByteBuffer le(int size) {
    return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
  }
}
