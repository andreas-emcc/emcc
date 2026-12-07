package dev.emcc.plugins.terrain;

import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.geo.GeoReference;
import dev.emcc.sdk.model.Position;
import org.jspecify.annotations.Nullable;

/**
 * One GeoTIFF file of the index (the brief's function 13): what {@code LocalFolder.geoTiffInfo} said
 * about it. The plugin never reads a file's bytes itself; it asks ECore for windows ({@link GeoWindow}).
 *
 * @param path the file, relative to the folder, as the listing spelled it
 * @param sampleType how a sample is stored
 * @param noData the {@code GDAL_NODATA} value, or {@code null}
 * @param georeference the whole image's georeference
 * @param spacingMetres the ground spacing north to south: the pixel height in metres (at the centre for EPSG:4326)
 * @param west the box of the image in WGS84, degrees
 * @param south see {@code west}
 * @param east see {@code west}
 * @param north see {@code west}
 */
record GeoFile(String path, GeoTiffResult.SampleType sampleType, @Nullable Double noData, GeoReference georeference, double spacingMetres,
    double west, double south, double east, double north) {

  /** Metres in one degree of latitude, the one number that turns a latitude interval into a spacing, for every source alike. */
  static final double METRES_PER_DEGREE = 111_195;

  /** A DTED value that is no data, and counts as none in a GeoTIFF too (function 13). */
  static final double VOID = -32_767;

  /** Whether the plugin takes this file, and if not why not: one band of a 16 or 32 bit integer or a floating point height. */
  static @Nullable String problem(GeoTiffResult.Info info) {
    if (info.bands() != 1 || info.sampleType() == GeoTiffResult.SampleType.UINT8) {
      return "it is not a height model: " + info.bands() + (info.bands() == 1 ? " band" : " bands") + " of " + info.sampleType()
          + ", and heights are one band of INT16, UINT16, INT32, FLOAT32 or FLOAT64";
    }
    return null;
  }

  /** The index entry of a file the plugin takes ({@link #problem} is {@code null}). */
  static GeoFile of(GeoTiffResult.Info info) {
    GeoReference g = info.georeference();
    double spacing = g.crs() == GeoReference.Crs.EPSG_3006 ? g.pixelHeight() : g.pixelHeight() * METRES_PER_DEGREE;
    double west = 180;
    double south = 90;
    double east = -180;
    double north = -90;
    int w = g.width();
    int h = g.height();
    // the corners and the edges' midpoints: an EPSG:3006 image's edges are not along the meridians
    double[][] at = {{0, 0}, {w, 0}, {0, h}, {w, h}, {w / 2.0, 0}, {w / 2.0, h}, {0, h / 2.0}, {w, h / 2.0}};
    for (double[] c : at) {
      Position p = g.toWgs84(c[0], c[1]);
      west = Math.min(west, p.longitude());
      east = Math.max(east, p.longitude());
      south = Math.min(south, p.latitude());
      north = Math.max(north, p.latitude());
    }
    return new GeoFile(info.path(), info.sampleType(), info.noData(), g, spacing, west, south, east, north);
  }

  /** Whether the position is inside the image (not the margin of its box). */
  boolean contains(double lon, double lat) {
    if (lon < west || lon > east || lat < south || lat > north) {
      return false;
    }
    GeoReference.Pixel p = georeference.toPixel(Position.of(lon, lat));
    return p.column() >= 0 && p.column() <= georeference.width() && p.row() >= 0 && p.row() <= georeference.height();
  }

  /** How the file is named in a note: its spacing, e.g. {@code the 2 m GeoTIFF}. */
  String label() {
    return "the " + spacing(spacingMetres) + " GeoTIFF";
  }

  /** A spacing for words: a whole number of metres from 10 m up, else to one decimal ({@code 2.5 m}), never a trailing {@code .0}. */
  static String spacing(double metres) {
    if (metres >= 10 || Math.abs(metres - Math.rint(metres)) < 0.05) {
      return Math.round(metres) + " m";
    }
    return Math.round(metres * 10) / 10.0 + " m";
  }
}
