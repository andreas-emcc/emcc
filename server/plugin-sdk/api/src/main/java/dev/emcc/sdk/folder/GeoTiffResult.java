package dev.emcc.sdk.folder;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.geo.GeoReference;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * SDK 1.10.0 (CR-0056 part 3; owner TQ1 A): the outcome of {@link LocalFolder#geoTiffInfo} or
 * {@link LocalFolder#readGeoTiff}, delivered to the worker as a message. Exactly one arrives per
 * call. A sealed type of its own, so that the exhaustive switches over {@link FolderResult} stay
 * valid.
 *
 * <pre>{@code
 * switch (msg.result()) {
 *   case GeoTiffResult.Info i -> read(i.georeference().window(17.2, 62.3, 17.4, 62.5, 4));
 *   case GeoTiffResult.Raster r -> heights.put(r.region(), r);   // r.sample(column, row, 0)
 *   case GeoTiffResult.Failed f -> status("cannot read " + f.path() + ": " + f.message());
 * }
 * }</pre>
 */
public sealed interface GeoTiffResult permits GeoTiffResult.Info, GeoTiffResult.Raster, GeoTiffResult.Failed {

  /** The relative path the call named. */
  String path();

  /** How one sample is stored, as the file has it. */
  enum SampleType {
    UINT8(1),
    INT16(2),
    UINT16(2),
    INT32(4),
    FLOAT32(4),
    FLOAT64(8);

    private final int bytes;

    SampleType(int bytes) {
      this.bytes = bytes;
    }

    /** The bytes one sample takes in {@link Raster#samples()}. */
    public int bytes() {
      return bytes;
    }
  }

  /**
   * What the file holds, without its pixels.
   *
   * @param path the file, as the call named it
   * @param width the image's width in pixels
   * @param height the image's height in pixels
   * @param bands 1 to 4
   * @param sampleType how each sample is stored
   * @param noData the {@code GDAL_NODATA} value, or {@code null}
   * @param georeference the full image's georeference
   */
  record Info(String path, int width, int height, int bands, SampleType sampleType, @Nullable Double noData, GeoReference georeference)
      implements GeoTiffResult {
    public Info {
      Objects.requireNonNull(path, "path");
      Objects.requireNonNull(sampleType, "sampleType");
      Objects.requireNonNull(georeference, "georeference");
      if (width < 1 || height < 1 || bands < 1 || bands > 4) {
        throw new IllegalArgumentException("width and height at least 1, bands 1 to 4: " + width + ", " + height + ", " + bands);
      }
    }
  }

  /**
   * The samples of one region.
   *
   * @param path the file, as the call named it
   * @param region the region answered: the one asked for, clamped to the image
   * @param width the answer's width, {@code region.outputWidth()}
   * @param height the answer's height, {@code region.outputHeight()}
   * @param bands 1 to 4
   * @param sampleType how each sample is stored
   * @param noData the {@code GDAL_NODATA} value, or {@code null}
   * @param georeference the answer's own georeference: its pixel (0, 0) is the region's top-left
   *     pixel and its pixel size the file's times the step, so its pixels convert directly
   * @param samples pixel-interleaved, row by row from the top, little-endian, {@code width ×
   *     height × bands × sampleType.bytes()} bytes
   */
  record Raster(
      String path, GeoTiffRegion region, int width, int height, int bands, SampleType sampleType, @Nullable Double noData,
      GeoReference georeference, Bytes samples) implements GeoTiffResult {
    public Raster {
      Objects.requireNonNull(path, "path");
      Objects.requireNonNull(region, "region");
      Objects.requireNonNull(sampleType, "sampleType");
      Objects.requireNonNull(georeference, "georeference");
      Objects.requireNonNull(samples, "samples");
      if (width < 1 || height < 1 || bands < 1 || bands > 4) {
        throw new IllegalArgumentException("width and height at least 1, bands 1 to 4: " + width + ", " + height + ", " + bands);
      }
      long size = (long) width * height * bands * sampleType.bytes();
      if (samples.size() != size) {
        throw new IllegalArgumentException("samples are " + size + " bytes, not " + samples.size());
      }
    }

    /**
     * One sample as a {@code double}: an integer type's value (unsigned ones as unsigned), a float's
     * as stored.
     *
     * @throws IndexOutOfBoundsException outside the raster
     */
    public double sample(int column, int row, int band) {
      if (column < 0 || column >= width || row < 0 || row >= height || band < 0 || band >= bands) {
        throw new IndexOutOfBoundsException("(" + column + ", " + row + ", " + band + ") is outside " + width + " × " + height + " × " + bands);
      }
      int at = ((row * width + column) * bands + band) * sampleType.bytes();
      return switch (sampleType) {
        case UINT8 -> samples.get(at) & 0xFF;
        case INT16 -> (short) (u(at) | u(at + 1) << 8);
        case UINT16 -> u(at) | u(at + 1) << 8;
        case INT32 -> int32(at);
        case FLOAT32 -> Float.intBitsToFloat(int32(at));
        case FLOAT64 -> Double.longBitsToDouble((int32(at) & 0xFFFF_FFFFL) | (long) int32(at + 4) << 32);
      };
    }

    private int u(int at) {
      return samples.get(at) & 0xFF;
    }

    private int int32(int at) {
      return u(at) | u(at + 1) << 8 | u(at + 2) << 16 | u(at + 3) << 24;
    }
  }

  /**
   * No result, with its reason.
   *
   * @param path the path the call named
   * @param reason why
   * @param message a text for the log or the user; it may name the relative path, never the folder's absolute one
   */
  record Failed(String path, Reason reason, String message) implements GeoTiffResult {
    public Failed {
      Objects.requireNonNull(path, "path");
      Objects.requireNonNull(reason, "reason");
      Objects.requireNonNull(message, "message");
    }
  }

  /** Why a call gave no result: the folder's reasons, then the reader's. */
  enum Reason {
    /** The folder's setting is empty. */
    NOT_SET,
    /** The folder does not exist or cannot be read. */
    MISSING,
    /** An absolute path, a drive letter, a backslash or a NUL character. */
    INVALID_PATH,
    /** The path, resolved with its links, lies outside the folder; or the region lies outside the image. */
    OUTSIDE,
    /** Nothing at the path. */
    NOT_FOUND,
    /** A directory where a file was asked for. */
    WRONG_KIND,
    /** An answer over {@link LocalFolder#MAX_RASTER_BYTES}, or a region that needs over {@link LocalFolder#MAX_DECODE_BYTES} decoded. */
    TOO_LARGE,
    /** The read failed. */
    IO,
    /** {@link LocalFolder#MAX_CONCURRENT_CALLS} calls are in progress. */
    BUSY,
    /** No result within the call's timeout. */
    TIMEOUT,
    /** Not a TIFF, or a damaged one. */
    NOT_TIFF,
    /** A TIFF without a georeference. */
    NOT_GEOTIFF,
    /**
     * A BigTIFF, a compression the JDK does not read, a predictor it does not decode (any but
     * horizontal differencing on 8-bit samples, e.g. GDAL's {@code PREDICTOR=2} on 16-bit heights;
     * from {@code geoTiffInfo} on), a palette or 1-bit image, another sample format, more than 4
     * bands, a georeference by several tiepoints without a pixel scale, or one that is not north up.
     */
    UNSUPPORTED,
    /** Anything but EPSG:4326 or EPSG:3006, a user-defined one (code 32767) included. */
    UNSUPPORTED_CRS,
    /** A model transformation with rotation or shear. */
    ROTATED
  }
}
