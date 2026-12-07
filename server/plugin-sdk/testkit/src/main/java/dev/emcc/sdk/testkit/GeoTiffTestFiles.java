package dev.emcc.sdk.testkit;

import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.PixelInterleavedSampleModel;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.plugins.tiff.BaselineTIFFTagSet;
import javax.imageio.plugins.tiff.GeoTIFFTagSet;
import javax.imageio.plugins.tiff.TIFFDirectory;
import javax.imageio.plugins.tiff.TIFFField;
import javax.imageio.plugins.tiff.TIFFTag;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.jspecify.annotations.Nullable;

/**
 * SDK 1.10.0 (CR-0056 part 3 point 6): small GeoTIFF test files for a plugin's tests, written into a
 * test folder so that {@link FakeFolders}' {@code geoTiffInfo} and {@code readGeoTiff} read them as
 * ECore reads a real file. Written by the JDK's TIFF writer with the GeoTIFF tags a GDAL file has.
 *
 * <pre>{@code
 * GeoTiffTestFiles.writeAll(tempDir);
 * var ctx = FakePluginContext.builder("terrain").folder("heights", tempDir).build();
 * ctx.folders().folder("heights").geoTiffInfo(GeoTiffTestFiles.HEIGHTS_3006_INT16, Duration.ofSeconds(5), worker, TerrainMsg.Info::new);
 * }</pre>
 *
 * <p><b>A file of a test's own</b> (SDK 1.10.0): {@link #write} with {@link #grey} or {@link #rgb},
 * {@link #keys}, {@link #tiepoint} and {@link #scale} writes any size and place.
 *
 * <p>Each file's samples follow a formula, so a test knows every value:
 * <ul>
 *   <li>{@link #ORTHO_4326_RGB}: 64 × 48, 8-bit RGB, tiled 16 × 16; EPSG:4326, the top-left
 *       corner at 17.0° E 62.5° N, pixels 0.001° by 0.0005°; red = column, green = row, blue =
 *       (3 × column + row) mod 256.
 *   <li>{@link #ORTHO_3006_RGB}: 40 × 30, 8-bit RGB, strips of 8 rows, LZW; EPSG:3006, the
 *       top-left corner at E 615 000 N 6 923 000 (near Sundsvall), 10 m pixels; the bands as above.
 *   <li>{@link #HEIGHTS_3006_INT16}: 50 × 40, 16-bit signed, Deflate; EPSG:3006, the corner as
 *       above, 25 m pixels; height = 10 × column − row, but pixel (0, 0) is the {@code GDAL_NODATA}
 *       value −32768; vertical reference 5613 (RH2000).
 *   <li>{@link #HEIGHTS_4326_FLOAT32}: 30 × 20, 32-bit float, tiled 16 × 16; EPSG:4326, the corner
 *       at 17.2° E 62.45° N, pixels 0.01° by 0.005°; height = column + row / 10, but the last pixel
 *       (29, 19) is the {@code GDAL_NODATA} value −9999.
 *   <li>{@link #POINT_4326_UINT16}: 10 × 10, 16-bit unsigned, {@code PixelIsPoint}; the tiepoint
 *       puts pixel (0, 0)'s centre at 17.0° E 62.0° N, pixels 0.1°; value = 60 000 + 10 × column + row.
 *   <li>{@link #ROTATED}: 8 × 8, 8-bit grey, EPSG:4326 by a model transformation with shear.
 *   <li>{@link #PLAIN}: 8 × 8, 8-bit grey, a TIFF without a georeference.
 * </ul>
 */
public final class GeoTiffTestFiles {

  public static final String ORTHO_4326_RGB = "ortho-4326-rgb.tif";
  public static final String ORTHO_3006_RGB = "ortho-3006-rgb.tif";
  public static final String HEIGHTS_3006_INT16 = "heights-3006-int16.tif";
  public static final String HEIGHTS_4326_FLOAT32 = "heights-4326-float32.tif";
  public static final String POINT_4326_UINT16 = "heights-4326-pixel-is-point.tif";
  public static final String ROTATED = "rotated.tif";
  public static final String PLAIN = "plain.tif";

  /** The names of every file {@link #writeAll} writes. */
  public static final List<String> ALL = List.of(ORTHO_4326_RGB, ORTHO_3006_RGB, HEIGHTS_3006_INT16, HEIGHTS_4326_FLOAT32, POINT_4326_UINT16, ROTATED, PLAIN);

  private static final int GDAL_NODATA = 42113;

  private GeoTiffTestFiles() {}

  /** Writes every test file into {@code dir}, which exists. */
  public static void writeAll(Path dir) {
    write(dir.resolve(ORTHO_4326_RGB), rgb(64, 48), 16, -1, null, keys(2, 1, 4326, null), tiepoint(0, 0, 17.0, 62.5), scale(0.001, 0.0005), null, null);
    write(dir.resolve(ORTHO_3006_RGB), rgb(40, 30), 0, 8, "LZW", keys(1, 1, 3006, null), tiepoint(0, 0, 615_000, 6_923_000), scale(10, 10), null, null);
    write(dir.resolve(HEIGHTS_3006_INT16), grey(DataBuffer.TYPE_SHORT, 50, 40, (c, r) -> c == 0 && r == 0 ? -32768 : 10 * c - r), 0, 4, "Deflate",
        keys(1, 1, 3006, 5613), tiepoint(0, 0, 615_000, 6_923_000), scale(25, 25), null, "-32768");
    write(dir.resolve(HEIGHTS_4326_FLOAT32), grey(DataBuffer.TYPE_FLOAT, 30, 20, (c, r) -> c == 29 && r == 19 ? -9999 : c + r / 10.0), 16, -1, null,
        keys(2, 1, 4326, null), tiepoint(0, 0, 17.2, 62.45), scale(0.01, 0.005), null, "-9999");
    write(dir.resolve(POINT_4326_UINT16), grey(DataBuffer.TYPE_USHORT, 10, 10, (c, r) -> 60_000 + 10 * c + r), 0, -1, null,
        keys(2, 2, 4326, null), tiepoint(0, 0, 17.0, 62.0), scale(0.1, 0.1), null, null);
    write(dir.resolve(ROTATED), grey(DataBuffer.TYPE_BYTE, 8, 8, (c, r) -> c + r), 0, -1, null, keys(2, 1, 4326, null), null, null,
        new double[] {0.001, 0.0002, 0, 17.0, 0, -0.001, 0, 62.5, 0, 0, 0, 0, 0, 0, 0, 1}, null);
    write(dir.resolve(PLAIN), grey(DataBuffer.TYPE_BYTE, 8, 8, (c, r) -> c * r), 0, -1, null, null, null, null, null, null);
  }

  /** SDK 1.10.0: a pixel's value by its column and row, for {@link #grey}. */
  public interface Values {
    double at(int column, int row);
  }

  /**
   * SDK 1.10.0 (public from PCA-terrain's finding, 2026-11-24): a {@code w} × {@code h} 8-bit RGB
   * image, red = column, green = row, blue = 3 × column + row, each mod 256, for {@link #write}.
   */
  public static BufferedImage rgb(int w, int h) {
    var image = new BufferedImage(w, h, BufferedImage.TYPE_3BYTE_BGR);
    WritableRaster r = image.getRaster();
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        r.setSample(x, y, 0, x & 0xFF);
        r.setSample(x, y, 1, y & 0xFF);
        r.setSample(x, y, 2, (3 * x + y) & 0xFF);
      }
    }
    return image;
  }

  /**
   * SDK 1.10.0: a one-band image of {@code w} × {@code h} samples of the {@link DataBuffer} type
   * {@code type} ({@code TYPE_BYTE}, {@code TYPE_SHORT}, {@code TYPE_USHORT}, {@code TYPE_INT},
   * {@code TYPE_FLOAT} or {@code TYPE_DOUBLE}), each pixel {@code values.at(column, row)}, for
   * {@link #write}.
   */
  public static BufferedImage grey(int type, int w, int h, Values values) {
    var model = new PixelInterleavedSampleModel(type, w, h, 1, w, new int[] {0});
    WritableRaster raster = Raster.createWritableRaster(model, null);
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        raster.setSample(x, y, 0, values.at(x, y));
      }
    }
    var colours = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_GRAY), false, false, Transparency.OPAQUE, type);
    return new BufferedImage(colours, raster, false, null);
  }

  /**
   * SDK 1.10.0: a GeoKey directory: the model type (1 projected, 2 geographic), the raster type (1
   * area, 2 point), the CRS code (e.g. 4326 or 3006) and a vertical code, or {@code null}.
   */
  public static char[] keys(int model, int rasterType, int code, @Nullable Integer vertical) {
    var k = new ArrayList<Integer>(List.of(1, 1, 0, 0, 1024, 0, 1, model, 1025, 0, 1, rasterType, model == 1 ? 3072 : 2048, 0, 1, code));
    if (vertical != null) {
      k.addAll(List.of(4096, 0, 1, vertical));
    }
    k.set(3, (k.size() - 4) / 4);
    char[] out = new char[k.size()];
    for (int i = 0; i < out.length; i++) {
      out[i] = (char) k.get(i).intValue();
    }
    return out;
  }

  /** SDK 1.10.0: a tiepoint: pixel ({@code i}, {@code j}) is at ({@code x}, {@code y}), the longitude or easting first. */
  public static double[] tiepoint(double i, double j, double x, double y) {
    return new double[] {i, j, 0, x, y, 0};
  }

  /** SDK 1.10.0: the pixel scale, {@code sx} along a row and {@code sy} down a column, both positive. */
  public static double[] scale(double sx, double sy) {
    return new double[] {sx, sy, 0};
  }

  /**
   * SDK 1.10.0 (public from PCA-terrain's finding, 2026-11-24): writes one TIFF of a test's own
   * size and place: tiled when {@code tile} is above 0, else in strips of {@code rowsPerStrip} rows
   * (the writer's choice below 1); {@code compression} {@code null} (none), {@code "LZW"} or {@code
   * "Deflate"}, without a predictor; with the GeoTIFF tags given ({@code null} leaves one out) and
   * {@code GDAL_NODATA}.
   *
   * <pre>{@code
   * GeoTiffTestFiles.write(dir.resolve("hill.tif"),
   *     GeoTiffTestFiles.grey(DataBuffer.TYPE_FLOAT, 120, 80, (c, r) -> 400 + c * 0.5 + r * 0.25), 16, -1, "Deflate",
   *     GeoTiffTestFiles.keys(1, 1, 3006, null), GeoTiffTestFiles.tiepoint(0, 0, 615_000, 6_923_000),
   *     GeoTiffTestFiles.scale(10, 10), null, "-9999");
   * }</pre>
   *
   * @throws java.io.UncheckedIOException if the file cannot be written
   */
  public static void write(
      Path file, BufferedImage image, int tile, int rowsPerStrip, @Nullable String compression, char @Nullable [] keys,
      double @Nullable [] tiepoint, double @Nullable [] scale, double @Nullable [] transformation, @Nullable String noData) {
    ImageWriter writer = ImageIO.getImageWritersByFormatName("tiff").next();
    try (OutputStream out = Files.newOutputStream(file); ImageOutputStream ios = new MemoryCacheImageOutputStream(out)) {
      writer.setOutput(ios);
      ImageWriteParam param = writer.getDefaultWriteParam();
      if (tile > 0) {
        param.setTilingMode(ImageWriteParam.MODE_EXPLICIT);
        param.setTiling(tile, tile, 0, 0);
      }
      if (compression != null) {
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionType(compression);
      }
      TIFFDirectory dir = TIFFDirectory.createFromMetadata(writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), param));
      GeoTIFFTagSet geo = GeoTIFFTagSet.getInstance();
      if (tile <= 0 && rowsPerStrip > 0) {
        dir.addTIFFField(new TIFFField(BaselineTIFFTagSet.getInstance().getTag(BaselineTIFFTagSet.TAG_ROWS_PER_STRIP), rowsPerStrip));
      }
      if (keys != null) {
        dir.addTIFFField(new TIFFField(geo.getTag(GeoTIFFTagSet.TAG_GEO_KEY_DIRECTORY), TIFFTag.TIFF_SHORT, keys.length, keys));
      }
      if (tiepoint != null) {
        dir.addTIFFField(new TIFFField(geo.getTag(GeoTIFFTagSet.TAG_MODEL_TIE_POINT), TIFFTag.TIFF_DOUBLE, tiepoint.length, tiepoint));
      }
      if (scale != null) {
        dir.addTIFFField(new TIFFField(geo.getTag(GeoTIFFTagSet.TAG_MODEL_PIXEL_SCALE), TIFFTag.TIFF_DOUBLE, scale.length, scale));
      }
      if (transformation != null) {
        dir.addTIFFField(new TIFFField(geo.getTag(GeoTIFFTagSet.TAG_MODEL_TRANSFORMATION), TIFFTag.TIFF_DOUBLE, transformation.length, transformation));
      }
      if (noData != null) {
        var tag = new TIFFTag("GDAL_NODATA", GDAL_NODATA, 1 << TIFFTag.TIFF_ASCII);
        dir.addTIFFField(new TIFFField(tag, TIFFTag.TIFF_ASCII, 1, new String[] {noData}));
      }
      writer.write(null, new IIOImage(image, null, dir.getAsMetadata()), param);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot write " + file, e);
    } finally {
      writer.dispose();
    }
  }
}
