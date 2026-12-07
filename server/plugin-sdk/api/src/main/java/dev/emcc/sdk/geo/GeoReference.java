package dev.emcc.sdk.geo;

import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.model.Position;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * SDK 1.10.0 (CR-0056 part 3): where a GeoTIFF's pixels lie, and their conversion to and from WGS84
 * longitude and latitude (ADR-0007). Pure and immutable, so it travels in messages and works in
 * compute tasks. {@code LocalFolder.geoTiffInfo} and {@code readGeoTiff} give it.
 *
 * <p><b>The grid:</b> x is the longitude (EPSG:4326) or the easting (EPSG:3006), y the latitude or
 * the northing, as GeoTIFF stores them (EPSG:3006's northing-first axis order is not applied). The
 * image is north up: {@code (originX, originY)} is the top-left corner of the top-left pixel,
 * columns go east by {@code pixelWidth} and rows south by {@code pixelHeight}. Pixel coordinates:
 * {@code (0, 0)} is that corner, and a pixel's centre is at {@code +0.5}. A file whose raster type is
 * {@code PixelIsPoint} is shifted by half a pixel to match.
 *
 * <p><b>EPSG:3006</b> (SWEREF 99 TM) converts by the Gauss–Krüger series, to well under a
 * millimetre within Sweden. <b>SWEREF 99 (ETRS89) and WGS84 are taken as the same datum:</b> they
 * differ by about a metre or less, an error accepted for imagery and heights.
 *
 * <p><b>Heights</b> are not converted: {@link #verticalCrs} names the file's vertical reference, and
 * which height a value means is the plugin's to know.
 *
 * @param crs the horizontal reference
 * @param width the grid's width in pixels, at least 1
 * @param height the grid's height in pixels, at least 1
 * @param originX the top-left corner's x
 * @param originY the top-left corner's y
 * @param pixelWidth a pixel's width in x, positive (degrees or metres)
 * @param pixelHeight a pixel's height in y, positive: rows go south
 * @param verticalCrs the file's {@code VerticalCSTypeGeoKey}, or {@code null}
 */
public record GeoReference(
    Crs crs, int width, int height, double originX, double originY, double pixelWidth, double pixelHeight, @Nullable Integer verticalCrs) {

  /** The horizontal references the reader takes. */
  public enum Crs {
    /** WGS84 longitude and latitude in degrees. */
    EPSG_4326(4326),
    /** SWEREF 99 TM, easting and northing in metres. */
    EPSG_3006(3006);

    private final int code;

    Crs(int code) {
      this.code = code;
    }

    /** The EPSG code. */
    public int code() {
      return code;
    }
  }

  /** A position in the grid, in pixels: {@code (0, 0)} is the top-left corner, a pixel's centre at {@code +0.5}. */
  public record Pixel(double column, double row) {}

  public GeoReference {
    Objects.requireNonNull(crs, "crs");
    if (width < 1 || height < 1) {
      throw new IllegalArgumentException("width and height are at least 1: " + width + ", " + height);
    }
    if (!(pixelWidth > 0) || !(pixelHeight > 0) || !Double.isFinite(pixelWidth) || !Double.isFinite(pixelHeight)) {
      throw new IllegalArgumentException("the pixel size is positive: " + pixelWidth + ", " + pixelHeight);
    }
    if (!Double.isFinite(originX) || !Double.isFinite(originY)) {
      throw new IllegalArgumentException("the origin is finite: " + originX + ", " + originY);
    }
  }

  /**
   * The WGS84 position of a point of the grid, e.g. {@code toWgs84(c + 0.5, r + 0.5)} for pixel (c,
   * r)'s centre; outside the image too.
   *
   * @throws IllegalArgumentException for a point so far outside the grid that it has no longitude
   *     and latitude (e.g. thousands of kilometres from an EPSG:3006 image)
   */
  public Position toWgs84(double column, double row) {
    double x = originX + column * pixelWidth;
    double y = originY - row * pixelHeight;
    if (crs == Crs.EPSG_4326) {
      return Position.of(x, y);
    }
    double[] lonLat = SwerefTm.inverse(x, y);
    return Position.of(lonLat[0], lonLat[1]);
  }

  /** The point of the grid at a WGS84 position (its altitude is ignored); outside the image too. */
  public Pixel toPixel(Position position) {
    Objects.requireNonNull(position, "position");
    double x;
    double y;
    if (crs == Crs.EPSG_4326) {
      x = position.longitude();
      y = position.latitude();
    } else {
      double[] en = SwerefTm.forward(position.longitude(), position.latitude());
      x = en[0];
      y = en[1];
    }
    return new Pixel((x - originX) / pixelWidth, (originY - y) / pixelHeight);
  }

  /**
   * The region that covers a longitude and latitude box: the pixel box round its corners and its
   * edges' midpoints (for EPSG:3006, where the box's edges curve), clamped to the image.
   *
   * @param step the region's step, at least 1
   * @return the region, or {@code null} when the box lies outside the image
   * @throws IllegalArgumentException for a box across the antimeridian ({@code west > east}),
   *     {@code south > north}, a value outside ±180 or ±90, or a step below 1
   */
  public @Nullable GeoTiffRegion window(double west, double south, double east, double north, int step) {
    if (!(west <= east)) {
      throw new IllegalArgumentException("west is not above east (a box across the antimeridian is two): " + west + ", " + east);
    }
    if (!(south <= north)) {
      throw new IllegalArgumentException("south is not above north: " + south + ", " + north);
    }
    if (west < -180 || east > 180 || south < -90 || north > 90) {
      throw new IllegalArgumentException("a longitude is -180 to 180 and a latitude -90 to 90");
    }
    if (step < 1) {
      throw new IllegalArgumentException("step is at least 1: " + step);
    }
    double midLon = (west + east) / 2;
    double midLat = (south + north) / 2;
    double[][] points = {
      {west, south}, {west, north}, {east, south}, {east, north}, {west, midLat}, {east, midLat}, {midLon, south}, {midLon, north},
    };
    double minC = Double.POSITIVE_INFINITY;
    double maxC = Double.NEGATIVE_INFINITY;
    double minR = Double.POSITIVE_INFINITY;
    double maxR = Double.NEGATIVE_INFINITY;
    for (double[] p : points) {
      Pixel px = toPixel(Position.of(p[0], p[1]));
      minC = Math.min(minC, px.column());
      maxC = Math.max(maxC, px.column());
      minR = Math.min(minR, px.row());
      maxR = Math.max(maxR, px.row());
    }
    long c0 = Math.max(0, (long) Math.floor(minC));
    long c1 = Math.min(width, (long) Math.ceil(maxC));
    long r0 = Math.max(0, (long) Math.floor(minR));
    long r1 = Math.min(height, (long) Math.ceil(maxR));
    if (c1 <= c0 || r1 <= r0) {
      return null;
    }
    return new GeoTiffRegion((int) c0, (int) r0, (int) (c1 - c0), (int) (r1 - r0), step);
  }

  /**
   * The georeference of the answer to a read of {@code region} (already clamped to this grid): its
   * pixel size is this one's times the step, and each of its pixels' centre is the centre of the
   * file pixel it was read from, so its pixels convert directly.
   */
  public GeoReference ofRegion(GeoTiffRegion region) {
    Objects.requireNonNull(region, "region");
    int step = region.step();
    double shift = 0.5 - step / 2.0; // a sampled pixel's centre stays where it was
    return new GeoReference(
        crs, region.outputWidth(), region.outputHeight(),
        originX + (region.x() + shift) * pixelWidth, originY - (region.y() + shift) * pixelHeight,
        pixelWidth * step, pixelHeight * step, verticalCrs);
  }
}
