package dev.emcc.plugins.terrain;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.folder.GeoTiffResult;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;

/**
 * One WMS tile in BIL32 (the brief's function 14, ADR-0070 point 5): exactly 256 × 256 posts of 4 bytes,
 * row 0 north, in the setting's byte order, no header. GeoServer's DDS/BIL module answers a request
 * for more than it can give, or for a wrong layer, with an XML service exception, often with HTTP 200;
 * such an answer is a failure with its text. A height is no data when it is the setting's value, NaN, the
 * module's fill (32768 and -32768, which the module writes outside its data) or outside -500 to 9 000 m;
 * the last are counted, and a tile of which more than half are outside, or a tiny number that is not zero (a float of
 * the other byte order is as often one as the other), says "check the byte order".
 */
final class BilTile {

  /** The lowest and highest height taken as a height, metres. */
  static final float LOWEST = -500;
  static final float HIGHEST = 9_000;
  /** A height below this and not zero is no height a surface has: the other byte order's float often looks so. */
  private static final float TINY = 0.001f;

  private BilTile() {}

  /** What a tile answer is. */
  sealed interface Result permits Decoded, Failed {}

  /**
   * A tile that decoded.
   *
   * @param heights the posts as little-endian 32-bit floats, NaN for no data (the SDK raster's own form)
   * @param valid how many posts have a height
   * @param outOfRange how many posts were outside -500 to 9 000 m and are no data
   * @param checkByteOrder more than half the posts were outside that range
   */
  record Decoded(Bytes heights, int valid, int outOfRange, boolean checkByteOrder) implements Result {

    /** The tile as the SDK's raster answer, so that {@link WindowField} reads it like a GeoTIFF window. */
    GeoTiffResult.Raster raster(WmsGrid.Tile tile) {
      return new GeoTiffResult.Raster(
          tile.key(), tile.region(), WmsGrid.POSTS, WmsGrid.POSTS, 1, GeoTiffResult.SampleType.FLOAT32, null, tile.georeference(), heights);
    }
  }

  /** A body that is not a tile, with the reason for the status and the log (at most 200 characters of the server's own words). */
  record Failed(String reason) implements Result {}

  /**
   * Decodes an answer's body.
   *
   * @param body the body as received
   * @param contentType the {@code Content-Type} header, or {@code null}
   * @param bigEndian the byte order of the answer
   * @param noData the layer's no-data value
   */
  static Result decode(Bytes body, @Nullable String contentType, boolean bigEndian, double noData) {
    // a tile of the exact length is binary, whatever its first byte is (0x3C is "<" too); the content type may still say it is text
    if (isTextType(contentType) || (body.size() != WmsGrid.TILE_BYTES && startsLikeXml(body))) {
      return new Failed("service exception: " + exceptionText(body));
    }
    if (body.size() != WmsGrid.TILE_BYTES) {
      return new Failed("the answer is " + body.size() + " bytes, not " + WmsGrid.TILE_BYTES + (contentType == null ? "" : " (" + abbreviate(contentType, 60) + ")"));
    }
    ByteBuffer in = ByteBuffer.wrap(body.toArray()).order(bigEndian ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
    int n = WmsGrid.POSTS * WmsGrid.POSTS;
    float[] v = new float[n];
    float setNoData = (float) noData;
    int outside = 0;
    int tiny = 0;
    for (int i = 0; i < n; i++) {
      float h = in.getFloat();
      if (Float.isNaN(h) || h == setNoData || h == 32_768f || h == -32_768f || h >= 32_767f) {
        h = Float.NaN;
      } else if (h < LOWEST || h > HIGHEST) {
        outside++;
        h = Float.NaN;
      } else if (h != 0 && Math.abs(h) < TINY) {
        tiny++; // a height of a millimetre or less that is not zero: what a float of the other byte order often is
      }
      v[i] = h;
    }
    // A byte-swapped height is as often a tiny number as a huge one: both say that the order is wrong
    boolean check = outside + tiny > n / 2;
    ByteBuffer out = ByteBuffer.allocate(WmsGrid.TILE_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    int valid = 0;
    for (int i = 0; i < n; i++) {
      float h = v[i];
      if (check) {
        h = Float.NaN; // a tile of the wrong byte order has no heights worth using: the few posts that look right are luck
      }
      if (!Float.isNaN(h)) {
        valid++;
      }
      out.putFloat(h);
    }
    return new Decoded(Bytes.of(out.array()), valid, outside, check);
  }

  private static boolean isTextType(@Nullable String contentType) {
    if (contentType == null) {
      return false;
    }
    String t = contentType.toLowerCase(java.util.Locale.ROOT);
    return t.contains("xml") || t.contains("html") || t.startsWith("text/");
  }

  private static boolean startsLikeXml(Bytes body) {
    for (int i = 0; i < Math.min(body.size(), 64); i++) {
      byte b = body.get(i);
      if (b == ' ' || b == '\n' || b == '\r' || b == '\t') {
        continue;
      }
      return b == '<';
    }
    return false;
  }

  /** The text of a service exception: what is between the tags, at most 200 characters; else the start of the body. */
  static String exceptionText(Bytes body) {
    String text = new String(body.toArray(), 0, Math.min(body.size(), 4_096), StandardCharsets.UTF_8);
    int open = text.indexOf("<ServiceException");
    String inner = text;
    if (open >= 0) {
      int gt = text.indexOf('>', open);
      int close = text.indexOf("</ServiceException>", gt + 1);
      if (gt >= 0) {
        inner = text.substring(gt + 1, close < 0 ? text.length() : close);
      }
    }
    String plain = inner.replaceAll("<[^>]*>", " ").replaceAll("<!\\[CDATA\\[|\\]\\]>", " ").replaceAll("\\s+", " ").strip();
    return plain.isEmpty() ? "an XML answer" : abbreviate(plain, 200);
  }

  static String abbreviate(String text, int max) {
    return text.length() <= max ? text : text.substring(0, max - 1) + "…";
  }
}
