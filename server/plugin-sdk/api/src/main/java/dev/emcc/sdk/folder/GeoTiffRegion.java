package dev.emcc.sdk.folder;

/**
 * SDK 1.10.0 (CR-0056 part 3): a pixel window of a GeoTIFF's full image, for {@link
 * LocalFolder#readGeoTiff}. The reader clamps it to the image; a window that does not reach into the
 * image answers {@link GeoTiffResult.Reason#OUTSIDE}. With a {@code step} above 1 it reads every
 * step-th pixel of every step-th row, from the window's top-left pixel: a smaller picture of a
 * larger area. {@code GeoReference.window} gives the region that covers a longitude and latitude
 * box.
 *
 * <p>The answer is {@code ceil(width / step)} by {@code ceil(height / step)} pixels (of the clamped
 * window), at most {@link LocalFolder#MAX_RASTER_BYTES}.
 *
 * @param x the window's left column, from 0
 * @param y the window's top row, from 0
 * @param width at least 1
 * @param height at least 1
 * @param step at least 1
 */
public record GeoTiffRegion(int x, int y, int width, int height, int step) {

  public GeoTiffRegion {
    if (x < 0 || y < 0) {
      throw new IllegalArgumentException("x and y are at least 0: " + x + ", " + y);
    }
    if (width < 1 || height < 1) {
      throw new IllegalArgumentException("width and height are at least 1: " + width + ", " + height);
    }
    if (step < 1) {
      throw new IllegalArgumentException("step is at least 1: " + step);
    }
  }

  /** The whole image of {@code width} by {@code height} pixels, every pixel. */
  public static GeoTiffRegion whole(int width, int height) {
    return new GeoTiffRegion(0, 0, width, height, 1);
  }

  /** The window's width in the answer: {@code ceil(width / step)}. */
  public int outputWidth() {
    return (width + step - 1) / step;
  }

  /** The window's height in the answer: {@code ceil(height / step)}. */
  public int outputHeight() {
    return (height + step - 1) / step;
  }
}
