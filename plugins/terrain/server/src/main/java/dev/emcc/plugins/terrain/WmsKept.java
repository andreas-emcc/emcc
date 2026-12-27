package dev.emcc.plugins.terrain;

import dev.emcc.sdk.Bytes;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;

/**
 * A tile as the plugin cache keeps it (function 14): a small header and the answer's 262 144 bytes as
 * received, so a changed byte order or no-data setting is noticed rather than trusted. The header holds
 * the host and the layer the tile came from, the byte order and the no-data value; a kept tile of another
 * host or layer, or of other data settings, is not used (heights of the wrong layer give wrong viewsheds).
 */
final class WmsKept {

  private static final int MAGIC = 0x574D5348; // "WMSH"
  private static final byte VERSION = 1;
  private static final int MAX_TEXT = 1_024;

  private WmsKept() {}

  /** What a kept entry holds. */
  record Entry(String host, String layer, boolean bigEndian, double noData, Bytes body) {

    /** Whether the tile may be used under the settings: the same host, layer, byte order and no-data value. */
    boolean matches(WmsSettings s) {
      return host.equals(s.host()) && layer.equals(s.layer()) && bigEndian == s.bigEndian() && Double.compare(noData, s.noData()) == 0;
    }
  }

  static Bytes encode(WmsSettings s, Bytes body) {
    byte[] host = s.host().getBytes(StandardCharsets.UTF_8);
    byte[] layer = s.layer().getBytes(StandardCharsets.UTF_8);
    ByteBuffer out = ByteBuffer.allocate(4 + 1 + 1 + 8 + 2 + host.length + 2 + layer.length + body.size());
    out.putInt(MAGIC).put(VERSION).put((byte) (s.bigEndian() ? 1 : 0)).putDouble(s.noData());
    out.putShort((short) host.length).put(host).putShort((short) layer.length).put(layer).put(body.toArray());
    return Bytes.of(out.array());
  }

  /** The entry, or {@code null} for anything that is not one this version wrote (it is then fetched again). */
  static @Nullable Entry decode(Bytes data) {
    try {
      ByteBuffer in = ByteBuffer.wrap(data.toArray());
      if (in.getInt() != MAGIC || in.get() != VERSION) {
        return null;
      }
      boolean big = in.get() == 1;
      double noData = in.getDouble();
      String host = text(in);
      String layer = text(in);
      if (in.remaining() != WmsGrid.TILE_BYTES) {
        return null;
      }
      byte[] body = new byte[WmsGrid.TILE_BYTES];
      in.get(body);
      return new Entry(host, layer, big, noData, Bytes.of(body));
    } catch (BufferUnderflowException | IllegalArgumentException e) {
      return null;
    }
  }

  private static String text(ByteBuffer in) {
    int length = in.getShort() & 0xFFFF;
    if (length > MAX_TEXT) {
      throw new IllegalArgumentException("text too long");
    }
    byte[] b = new byte[length];
    in.get(b);
    return new String(b, StandardCharsets.UTF_8);
  }

  // ---------------------------------------------------------------- the layer's bounds, kept so that kept tiles serve with the server away

  private static final int LAYER_MAGIC = 0x574D534C; // "WMSL"

  /** The layer the capabilities last gave: where the WMS covers (function 14). */
  record Layer(String host, String layer, WmsGrid.Crs crs, double[] bounds, double[] geo) {}

  static Bytes encodeLayer(Layer l) {
    byte[] host = l.host().getBytes(StandardCharsets.UTF_8);
    byte[] name = l.layer().getBytes(StandardCharsets.UTF_8);
    ByteBuffer out = ByteBuffer.allocate(4 + 1 + 4 + 8 * 8 + 2 + host.length + 2 + name.length);
    out.putInt(LAYER_MAGIC).put(VERSION).putInt(l.crs().number);
    for (double v : l.bounds()) {
      out.putDouble(v);
    }
    for (double v : l.geo()) {
      out.putDouble(v);
    }
    out.putShort((short) host.length).put(host).putShort((short) name.length).put(name);
    return Bytes.of(out.array());
  }

  static @Nullable Layer decodeLayer(Bytes data) {
    try {
      ByteBuffer in = ByteBuffer.wrap(data.toArray());
      if (in.getInt() != LAYER_MAGIC || in.get() != VERSION) {
        return null;
      }
      int number = in.getInt();
      WmsGrid.@Nullable Crs crs = null;
      for (WmsGrid.Crs c : WmsGrid.Crs.values()) {
        if (c.number == number) {
          crs = c;
        }
      }
      double[] bounds = new double[4];
      double[] geo = new double[4];
      for (int i = 0; i < 4; i++) {
        bounds[i] = in.getDouble();
      }
      for (int i = 0; i < 4; i++) {
        geo[i] = in.getDouble();
      }
      String host = text(in);
      String name = text(in);
      return crs == null ? null : new Layer(host, name, crs, bounds, geo);
    } catch (BufferUnderflowException | IllegalArgumentException e) {
      return null;
    }
  }
}
