package dev.emcc.sdk.folder;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.geo.GeoReference;
import java.awt.Rectangle;
import java.awt.image.Raster;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import javax.imageio.IIOException;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.jspecify.annotations.Nullable;

/**
 * SDK 1.10.0 (CR-0056 part 3 point 5): the SDK's own GeoTIFF decoder, so that ECore and the test kit
 * decode alike. <b>For ECore and the test kit:</b> a plugin calls {@link LocalFolder#geoTiffInfo}
 * and {@link LocalFolder#readGeoTiff}, never this, and never reads a file itself (ADR-0049).
 *
 * <p>The first image of a classic TIFF only (no BigTIFF, no overviews). The tags, the GeoTIFF keys
 * and {@code GDAL_NODATA} are read from the first image file directory by this class; the pixels
 * by the JDK's own TIFF reader ({@code java.desktop}), {@code read} with the {@link ImageReadParam}'s
 * source region and subsampling, so that only the tiles or strips the region touches are decoded.
 * Float samples with a step above 1 are subsampled by this class, since the JDK's reader cuts them
 * to whole numbers when it subsamples; on an LZW or Deflate file, a predictor the JDK does not
 * decode (any but horizontal differencing on 8-bit samples) is refused from the header on.
 * It reads only from the stream it is given: ECore gives it its own {@code ImageInputStream} over
 * the folder's file channel (a {@code ChannelImageInputStream}, CR-0056's build note 4), the test
 * kit a {@code MemoryCacheImageInputStream} over a file's bytes. No cache file, no global ImageIO
 * flag, no thread.
 *
 * <p>Every problem is an answer ({@link GeoTiffResult.Failed}), not an exception, but for a {@code
 * null} argument.
 */
public final class GeoTiffReader {

  private static final int IMAGE_WIDTH = 256;
  private static final int IMAGE_LENGTH = 257;
  private static final int BITS_PER_SAMPLE = 258;
  private static final int COMPRESSION = 259;
  private static final int PHOTOMETRIC = 262;
  private static final int SAMPLES_PER_PIXEL = 277;
  private static final int PREDICTOR = 317;
  private static final int ROWS_PER_STRIP = 278;
  private static final int TILE_WIDTH = 322;
  private static final int TILE_LENGTH = 323;
  private static final int SAMPLE_FORMAT = 339;
  private static final int MODEL_PIXEL_SCALE = 33550;
  private static final int MODEL_TIEPOINT = 33922;
  private static final int MODEL_TRANSFORMATION = 34264;
  private static final int GEO_KEY_DIRECTORY = 34735;
  private static final int GDAL_NODATA = 42113;

  private static final int GT_MODEL_TYPE = 1024;
  private static final int GT_RASTER_TYPE = 1025;
  private static final int GEOGRAPHIC_TYPE = 2048;
  private static final int PROJECTED_CS_TYPE = 3072;
  private static final int VERTICAL_CS_TYPE = 4096;

  /** The most values one tag this reader reads may hold; more is a damaged file. */
  private static final long MAX_VALUES = 1 << 20;

  private GeoTiffReader() {}

  /** The file's {@link GeoTiffResult.Info}, or why not. */
  public static GeoTiffResult info(ImageInputStream in, String path) {
    Objects.requireNonNull(in, "in");
    Objects.requireNonNull(path, "path");
    try {
      return header(in, path);
    } catch (Damaged | EOFException e) {
      return failed(path, GeoTiffResult.Reason.NOT_TIFF, "not a TIFF, or a damaged one: " + e.getMessage());
    } catch (IOException e) {
      return failed(path, GeoTiffResult.Reason.IO, "cannot read " + path);
    }
  }

  /** The samples of {@code region}, clamped to the image, as a {@link GeoTiffResult.Raster}, or why not. */
  public static GeoTiffResult read(ImageInputStream in, String path, GeoTiffRegion region) {
    Objects.requireNonNull(region, "region");
    GeoTiffResult head = info(in, path);
    if (!(head instanceof GeoTiffResult.Info info)) {
      return head;
    }
    if (region.x() >= info.width() || region.y() >= info.height()) {
      return failed(path, GeoTiffResult.Reason.OUTSIDE, "the region lies outside the image of " + info.width() + " × " + info.height() + " pixels");
    }
    var clamped = new GeoTiffRegion(
        region.x(), region.y(), Math.min(region.width(), info.width() - region.x()), Math.min(region.height(), info.height() - region.y()), region.step());
    int sampleBytes = info.sampleType().bytes();
    long answer = (long) clamped.outputWidth() * clamped.outputHeight() * info.bands() * sampleBytes;
    if (answer > LocalFolder.MAX_RASTER_BYTES) {
      return failed(path, GeoTiffResult.Reason.TOO_LARGE, "the answer would be " + answer + " bytes, more than " + LocalFolder.MAX_RASTER_BYTES + "; take a larger step or a smaller region");
    }
    long decode;
    try {
      decode = decodeBytes(in, info, clamped);
    } catch (Damaged | EOFException e) {
      return failed(path, GeoTiffResult.Reason.NOT_TIFF, "not a TIFF, or a damaged one: " + e.getMessage());
    } catch (IOException e) {
      return failed(path, GeoTiffResult.Reason.IO, "cannot read " + path);
    }
    if (decode > LocalFolder.MAX_DECODE_BYTES) {
      return failed(path, GeoTiffResult.Reason.TOO_LARGE, "the region needs " + decode + " bytes of strips or tiles decoded, more than " + LocalFolder.MAX_DECODE_BYTES + " (a file of large strips; a tiled file is read in parts)");
    }
    ImageReader reader = jdkReader();
    if (reader == null) {
      return failed(path, GeoTiffResult.Reason.UNSUPPORTED, "this Java runtime has no TIFF reader");
    }
    try {
      int w = clamped.outputWidth();
      int h = clamped.outputHeight();
      boolean floats = info.sampleType() == GeoTiffResult.SampleType.FLOAT32 || info.sampleType() == GeoTiffResult.SampleType.FLOAT64;
      byte[] samples;
      if (floats && clamped.step() > 1) {
        samples = floatsSubsampled(reader, in, info, clamped, blockRows(in, info));
      } else {
        in.seek(0);
        reader.setInput(in, true, true);
        ImageReadParam param = reader.getDefaultReadParam();
        param.setSourceRegion(new Rectangle(clamped.x(), clamped.y(), clamped.width(), clamped.height()));
        param.setSourceSubsampling(clamped.step(), clamped.step(), 0, 0);
        Raster raster = reader.read(0, param).getRaster();
        if (raster.getWidth() != w || raster.getHeight() != h || raster.getNumBands() != info.bands()) {
          return failed(path, GeoTiffResult.Reason.UNSUPPORTED, "the JDK decoded " + raster.getWidth() + " × " + raster.getHeight() + " × " + raster.getNumBands() + " samples, not " + w + " × " + h + " × " + info.bands());
        }
        samples = interleave(raster, w, h, info.bands(), info.sampleType());
      }
      return new GeoTiffResult.Raster(
          path, clamped, w, h, info.bands(), info.sampleType(), info.noData(), info.georeference().ofRegion(clamped), Bytes.of(samples));
    } catch (WrongSize e) {
      return failed(path, GeoTiffResult.Reason.UNSUPPORTED, e.getMessage());
    } catch (EOFException e) {
      return failed(path, GeoTiffResult.Reason.NOT_TIFF, "a damaged TIFF: it ends early");
    } catch (IIOException e) {
      return failed(path, GeoTiffResult.Reason.UNSUPPORTED, "the JDK's TIFF reader cannot decode it: " + e.getMessage());
    } catch (IOException e) {
      return failed(path, GeoTiffResult.Reason.IO, "cannot read " + path);
    } catch (RuntimeException e) {
      return failed(path, GeoTiffResult.Reason.NOT_TIFF, "a damaged TIFF: " + e);
    } finally {
      reader.dispose();
    }
  }

  // --- the first image file directory ---

  /** A file that is not a TIFF, or a damaged one. */
  private static final class Damaged extends IOException {
    private static final long serialVersionUID = 1L;

    Damaged(String message) {
      super(message);
    }
  }

  private record Entry(int type, long count, long valueAt) {}

  private static GeoTiffResult header(ImageInputStream in, String path) throws IOException {
    in.seek(0);
    int b0 = in.read();
    int b1 = in.read();
    if (b0 == 'I' && b1 == 'I') {
      in.setByteOrder(ByteOrder.LITTLE_ENDIAN);
    } else if (b0 == 'M' && b1 == 'M') {
      in.setByteOrder(ByteOrder.BIG_ENDIAN);
    } else {
      throw new Damaged("no TIFF byte order mark");
    }
    int magic = in.readUnsignedShort();
    if (magic == 43) {
      return failed(path, GeoTiffResult.Reason.UNSUPPORTED, "a BigTIFF; only classic TIFF is read");
    }
    if (magic != 42) {
      throw new Damaged("no TIFF magic number");
    }
    Map<Integer, Entry> tags = directory(in, in.readUnsignedInt());

    long width = integer(in, tags, IMAGE_WIDTH, -1);
    long height = integer(in, tags, IMAGE_LENGTH, -1);
    if (width < 1 || height < 1 || width > Integer.MAX_VALUE || height > Integer.MAX_VALUE) {
      throw new Damaged("no image size");
    }
    long bands = integer(in, tags, SAMPLES_PER_PIXEL, 1);
    if (bands < 1 || bands > 4) {
      return failed(path, GeoTiffResult.Reason.UNSUPPORTED, bands + " bands; 1 to 4 are read");
    }
    if (integer(in, tags, PHOTOMETRIC, 1) == 3 || tags.containsKey(320)) {
      return failed(path, GeoTiffResult.Reason.UNSUPPORTED, "a palette image");
    }
    long[] bits = integers(in, tags, BITS_PER_SAMPLE);
    long[] formats = integers(in, tags, SAMPLE_FORMAT);
    int bps = (int) (bits.length == 0 ? 1 : bits[0]);
    int format = (int) (formats.length == 0 ? 1 : formats[0]);
    for (long b : bits) {
      if (b != bps) {
        return failed(path, GeoTiffResult.Reason.UNSUPPORTED, "bands of different bit depths");
      }
    }
    for (long f : formats) {
      if (f != format) {
        return failed(path, GeoTiffResult.Reason.UNSUPPORTED, "bands of different sample formats");
      }
    }
    GeoTiffResult.SampleType type = sampleType(bps, format);
    if (type == null) {
      return failed(path, GeoTiffResult.Reason.UNSUPPORTED, bps == 1 ? "a 1-bit image" : bps + "-bit samples of format " + format);
    }
    long compression = integer(in, tags, COMPRESSION, 1);
    boolean predicted = compression == 5 || compression == 8 || compression == 32946; // LZW, Deflate: the predictor's compressions
    long predictor = predicted ? integer(in, tags, PREDICTOR, 1) : 1; // the JDK ignores it without one
    if (predictor != 1 && !(predictor == 2 && bps == 8)) { // what the JDK's TIFF reader decodes (PCA-terrain's finding, 2026-11-24)
      return failed(path, GeoTiffResult.Reason.UNSUPPORTED, (predictor == 2
          ? "a predictor (horizontal differencing, TIFF tag 317 = 2) on " + bps + "-bit samples: the JDK's TIFF reader decodes it for 8-bit samples only"
          : predictor == 3 ? "the floating-point predictor (TIFF tag 317 = 3), which the JDK's TIFF reader does not decode" : "predictor " + predictor + ", which the JDK's TIFF reader does not decode")
          + "; write the file without a predictor (GDAL: -co PREDICTOR=1) or uncompressed");
    }

    if (!tags.containsKey(GEO_KEY_DIRECTORY) || !(tags.containsKey(MODEL_TRANSFORMATION) || tags.containsKey(MODEL_TIEPOINT))) {
      return failed(path, GeoTiffResult.Reason.NOT_GEOTIFF, "a TIFF without a georeference");
    }
    Map<Integer, Integer> keys = geoKeys(integers(in, tags, GEO_KEY_DIRECTORY));
    GeoReference.Crs crs = crs(keys);
    if (crs == null) {
      return failed(path, GeoTiffResult.Reason.UNSUPPORTED_CRS, "the reference is " + describe(keys) + "; EPSG:4326 and EPSG:3006 are read");
    }
    double originX;
    double originY;
    double pixelWidth;
    double pixelHeight;
    if (tags.containsKey(MODEL_TRANSFORMATION)) {
      double[] m = doubles(in, tags, MODEL_TRANSFORMATION);
      if (m.length != 16) {
        throw new Damaged("a model transformation of " + m.length + " values");
      }
      if (m[1] != 0 || m[4] != 0) {
        return failed(path, GeoTiffResult.Reason.ROTATED, "the model transformation rotates or shears the image");
      }
      pixelWidth = m[0];
      pixelHeight = -m[5];
      originX = m[3];
      originY = m[7];
    } else {
      double[] tie = doubles(in, tags, MODEL_TIEPOINT);
      double[] scale = doubles(in, tags, MODEL_PIXEL_SCALE);
      if (tie.length < 6 || tie.length % 6 != 0) {
        throw new Damaged("a tiepoint tag of " + tie.length + " values");
      }
      if (scale.length < 2) {
        return tie.length > 6
            ? failed(path, GeoTiffResult.Reason.UNSUPPORTED, "a georeference by " + tie.length / 6 + " tiepoints without a pixel scale")
            : failed(path, GeoTiffResult.Reason.NOT_GEOTIFF, "a tiepoint without a pixel scale");
      }
      pixelWidth = scale[0];
      pixelHeight = scale[1];
      originX = tie[3] - tie[0] * pixelWidth;
      originY = tie[4] + tie[1] * pixelHeight;
    }
    if (!(pixelWidth > 0) || !(pixelHeight > 0) || !Double.isFinite(pixelWidth) || !Double.isFinite(pixelHeight)) {
      return failed(path, GeoTiffResult.Reason.UNSUPPORTED, "the image is not north up with a positive pixel size: " + pixelWidth + ", " + pixelHeight);
    }
    if (keys.getOrDefault(GT_RASTER_TYPE, 1) == 2) { // PixelIsPoint: the tiepoint is a pixel's centre
      originX -= pixelWidth / 2;
      originY += pixelHeight / 2;
    }
    if (!Double.isFinite(originX) || !Double.isFinite(originY)) {
      throw new Damaged("an origin that is not a number");
    }
    var georeference = new GeoReference(crs, (int) width, (int) height, originX, originY, pixelWidth, pixelHeight, keys.get(VERTICAL_CS_TYPE));
    return new GeoTiffResult.Info(path, (int) width, (int) height, (int) bands, type, noData(in, tags), georeference);
  }

  private static Map<Integer, Entry> directory(ImageInputStream in, long offset) throws IOException {
    long length = in.length();
    if (offset < 8 || (length >= 0 && offset + 2 > length)) {
      throw new Damaged("no image file directory");
    }
    in.seek(offset);
    int count = in.readUnsignedShort();
    if (count == 0) {
      throw new Damaged("an empty image file directory");
    }
    Map<Integer, Entry> tags = new HashMap<>();
    for (int i = 0; i < count; i++) {
      long at = offset + 2 + 12L * i;
      in.seek(at);
      int tag = in.readUnsignedShort();
      int type = in.readUnsignedShort();
      long n = in.readUnsignedInt();
      long size = n * typeSize(type);
      long valueAt = size <= 4 ? at + 8 : in.readUnsignedInt();
      tags.putIfAbsent(tag, new Entry(type, n, valueAt));
    }
    return tags;
  }

  private static int typeSize(int type) {
    return switch (type) {
      case 1, 2, 6, 7 -> 1;
      case 3, 8 -> 2;
      case 4, 9, 11 -> 4;
      case 5, 10, 12 -> 8;
      default -> 1; // an unknown type: its values are not read
    };
  }

  private static long[] integers(ImageInputStream in, Map<Integer, Entry> tags, int tag) throws IOException {
    Entry e = tags.get(tag);
    if (e == null) {
      return new long[0];
    }
    if (e.count() > MAX_VALUES) {
      throw new Damaged("tag " + tag + " has " + e.count() + " values");
    }
    in.seek(e.valueAt());
    long[] values = new long[(int) e.count()];
    for (int i = 0; i < values.length; i++) {
      values[i] = switch (e.type()) {
        case 1, 7 -> in.readUnsignedByte();
        case 6 -> in.readByte();
        case 3 -> in.readUnsignedShort();
        case 8 -> in.readShort();
        case 4 -> in.readUnsignedInt();
        case 9 -> in.readInt();
        default -> throw new Damaged("tag " + tag + " is not of an integer type");
      };
    }
    return values;
  }

  private static long integer(ImageInputStream in, Map<Integer, Entry> tags, int tag, long absent) throws IOException {
    long[] values = integers(in, tags, tag);
    return values.length == 0 ? absent : values[0];
  }

  private static double[] doubles(ImageInputStream in, Map<Integer, Entry> tags, int tag) throws IOException {
    Entry e = tags.get(tag);
    if (e == null) {
      return new double[0];
    }
    if (e.count() > MAX_VALUES) {
      throw new Damaged("tag " + tag + " has " + e.count() + " values");
    }
    in.seek(e.valueAt());
    double[] values = new double[(int) e.count()];
    for (int i = 0; i < values.length; i++) {
      values[i] = switch (e.type()) {
        case 12 -> in.readDouble();
        case 11 -> in.readFloat();
        default -> throw new Damaged("tag " + tag + " is not of type DOUBLE");
      };
    }
    return values;
  }

  private static @Nullable Double noData(ImageInputStream in, Map<Integer, Entry> tags) throws IOException {
    Entry e = tags.get(GDAL_NODATA);
    if (e == null || e.type() != 2 || e.count() > 256) {
      return null;
    }
    in.seek(e.valueAt());
    byte[] text = new byte[(int) e.count()];
    in.readFully(text);
    String value = new String(text, java.nio.charset.StandardCharsets.US_ASCII).replace("\0", "").trim();
    if (value.equalsIgnoreCase("nan")) {
      return Double.NaN;
    }
    try {
      return Double.valueOf(value);
    } catch (NumberFormatException ex) {
      return null;
    }
  }

  private static GeoTiffResult.@Nullable SampleType sampleType(int bits, int format) {
    return switch (format) {
      case 1 -> bits == 8 ? GeoTiffResult.SampleType.UINT8 : bits == 16 ? GeoTiffResult.SampleType.UINT16 : null;
      case 2 -> bits == 16 ? GeoTiffResult.SampleType.INT16 : bits == 32 ? GeoTiffResult.SampleType.INT32 : null;
      case 3 -> bits == 32 ? GeoTiffResult.SampleType.FLOAT32 : bits == 64 ? GeoTiffResult.SampleType.FLOAT64 : null;
      default -> null;
    };
  }

  /** The keys whose value is in the directory itself (location 0). */
  private static Map<Integer, Integer> geoKeys(long[] directory) throws Damaged {
    if (directory.length < 4 || directory[0] != 1) {
      throw new Damaged("a GeoKey directory without its header");
    }
    int count = (int) directory[3];
    if (directory.length < 4 + 4L * count) {
      throw new Damaged("a GeoKey directory shorter than its " + count + " keys");
    }
    Map<Integer, Integer> keys = new HashMap<>();
    for (int i = 0; i < count; i++) {
      int at = 4 + 4 * i;
      if (directory[at + 1] == 0) {
        keys.put((int) directory[at], (int) directory[at + 3]);
      }
    }
    return keys;
  }

  private static GeoReference.@Nullable Crs crs(Map<Integer, Integer> keys) {
    Integer model = keys.get(GT_MODEL_TYPE);
    if (model == null) {
      return null;
    }
    if (model == 2 && Integer.valueOf(4326).equals(keys.get(GEOGRAPHIC_TYPE))) {
      return GeoReference.Crs.EPSG_4326;
    }
    if (model == 1 && Integer.valueOf(3006).equals(keys.get(PROJECTED_CS_TYPE))) {
      return GeoReference.Crs.EPSG_3006;
    }
    return null;
  }

  private static String describe(Map<Integer, Integer> keys) {
    Integer model = keys.get(GT_MODEL_TYPE);
    if (model == null) {
      return "not given (no GTModelTypeGeoKey)";
    }
    Integer code = model == 1 ? keys.get(PROJECTED_CS_TYPE) : model == 2 ? keys.get(GEOGRAPHIC_TYPE) : null;
    String kind = model == 1 ? "projected" : model == 2 ? "geographic" : "of model type " + model;
    return code == null ? kind + " without a code" : code == 32767 ? kind + ", user-defined (32767)" : kind + " EPSG:" + code;
  }

  // --- what decoding the region costs ---

  private static long decodeBytes(ImageInputStream in, GeoTiffResult.Info info, GeoTiffRegion r) throws IOException {
    Map<Integer, Entry> tags;
    in.seek(4);
    tags = directory(in, in.readUnsignedInt());
    long pixel = (long) info.bands() * info.sampleType().bytes();
    long tileWidth = integer(in, tags, TILE_WIDTH, -1);
    long tileLength = integer(in, tags, TILE_LENGTH, -1);
    int right = r.x() + r.width() - 1;
    int bottom = r.y() + r.height() - 1;
    if (tileWidth > 0 && tileLength > 0) {
      long across = right / tileWidth - r.x() / tileWidth + 1;
      long down = bottom / tileLength - r.y() / tileLength + 1;
      return product(across, down, tileWidth, tileLength, pixel);
    }
    long rows = Math.min(integer(in, tags, ROWS_PER_STRIP, info.height()), info.height());
    if (rows < 1) {
      rows = info.height();
    }
    long strips = bottom / rows - r.y() / rows + 1;
    return product(strips, rows, info.width(), pixel);
  }

  /** The product, or {@link Long#MAX_VALUE} when it overflows (a tile size of a damaged or crafted file), so the limit refuses it. */
  private static long product(long... factors) {
    long p = 1;
    try {
      for (long f : factors) {
        p = Math.multiplyExact(p, f);
      }
    } catch (ArithmeticException e) {
      return Long.MAX_VALUE;
    }
    return p;
  }

  // --- the pixels ---

  private static @Nullable ImageReader jdkReader() {
    Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("tiff");
    while (readers.hasNext()) {
      ImageReader reader = readers.next();
      if ("java.desktop".equals(reader.getClass().getModule().getName())) {
        return reader;
      }
      reader.dispose();
    }
    return null;
  }

  /** About how many bytes of the region at full resolution {@link #floatsSubsampled} decodes into memory at once. */
  private static final long CHUNK_BYTES = 16L << 20;

  /** A sample the subsampled region did not match: the JDK decoded another size. */
  private static final class WrongSize extends IOException {
    private static final long serialVersionUID = 1L;

    WrongSize(String message) {
      super(message);
    }
  }

  /**
   * Float samples with a step above 1 (PCA-terrain's finding, 2026-11-24): the JDK's TIFF reader cuts
   * float samples to whole numbers when it subsamples, so the region is read at full resolution, in
   * chunks of whole strips or tile rows (so each is decoded once) of about {@link #CHUNK_BYTES}, or
   * of one strip or tile row of the region if that is larger (a file of one large strip is read
   * whole), and every step-th sample taken here. A chunk is never larger than the region at full
   * resolution, which the decode limit has already bounded.
   */
  private static byte[] floatsSubsampled(ImageReader reader, ImageInputStream in, GeoTiffResult.Info info, GeoTiffRegion r, int blockRows)
      throws IOException {
    int w = r.outputWidth();
    int bands = info.bands();
    GeoTiffResult.SampleType type = info.sampleType();
    ByteBuffer out = ByteBuffer.allocate(w * r.outputHeight() * bands * type.bytes()).order(ByteOrder.LITTLE_ENDIAN);
    long rowBytes = Math.max(1L, (long) r.width() * bands * type.bytes());
    int unit = Math.max(1, blockRows);
    long units = Math.max(1L, CHUNK_BYTES / Math.max(1L, rowBytes * unit));
    long chunk = units * unit;
    int end = r.y() + r.height();
    int next = r.y();
    for (int cy = r.y(); cy < end; ) {
      int ce = (int) Math.min(end, (long) cy / unit * unit + chunk);
      in.seek(0);
      reader.setInput(in, true, true);
      ImageReadParam param = reader.getDefaultReadParam();
      param.setSourceRegion(new Rectangle(r.x(), cy, r.width(), ce - cy));
      Raster part = reader.read(0, param).getRaster();
      if (part.getWidth() != r.width() || part.getHeight() != ce - cy || part.getNumBands() != bands) {
        throw new WrongSize("the JDK decoded " + part.getWidth() + " × " + part.getHeight() + " × " + part.getNumBands() + " samples, not "
            + r.width() + " × " + (ce - cy) + " × " + bands);
      }
      for (; next < ce; next += r.step()) {
        int y = part.getMinY() + next - cy;
        for (int col = 0; col < w; col++) {
          int x = part.getMinX() + col * r.step();
          for (int band = 0; band < bands; band++) {
            if (type == GeoTiffResult.SampleType.FLOAT32) {
              out.putFloat(part.getSampleFloat(x, y, band));
            } else {
              out.putDouble(part.getSampleDouble(x, y, band));
            }
          }
        }
      }
      cy = ce;
    }
    return out.array();
  }

  /** The rows of one strip, or of one row of tiles: what the JDK decodes at once. */
  private static int blockRows(ImageInputStream in, GeoTiffResult.Info info) throws IOException {
    in.seek(4);
    Map<Integer, Entry> tags = directory(in, in.readUnsignedInt());
    long tileLength = integer(in, tags, TILE_LENGTH, -1);
    if (integer(in, tags, TILE_WIDTH, -1) > 0 && tileLength > 0) {
      return (int) Math.min(tileLength, info.height());
    }
    long rows = Math.min(integer(in, tags, ROWS_PER_STRIP, info.height()), info.height());
    return (int) Math.max(1, rows);
  }

  private static byte[] interleave(Raster raster, int w, int h, int bands, GeoTiffResult.SampleType type) {
    ByteBuffer out = ByteBuffer.allocate(w * h * bands * type.bytes()).order(ByteOrder.LITTLE_ENDIAN);
    int x0 = raster.getMinX();
    int y0 = raster.getMinY();
    for (int row = 0; row < h; row++) {
      for (int col = 0; col < w; col++) {
        for (int band = 0; band < bands; band++) {
          int x = x0 + col;
          int y = y0 + row;
          switch (type) {
            case UINT8 -> out.put((byte) raster.getSample(x, y, band));
            case INT16, UINT16 -> out.putShort((short) raster.getSample(x, y, band));
            case INT32 -> out.putInt(raster.getSample(x, y, band));
            case FLOAT32 -> out.putFloat(raster.getSampleFloat(x, y, band));
            case FLOAT64 -> out.putDouble(raster.getSampleDouble(x, y, band));
          }
        }
      }
    }
    return out.array();
  }

  private static GeoTiffResult.Failed failed(String path, GeoTiffResult.Reason reason, String message) {
    return new GeoTiffResult.Failed(path, reason, message);
  }
}
