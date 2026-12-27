package dev.emcc.plugins.terrain;

import dev.emcc.sdk.http.EndpointRequest;
import dev.emcc.sdk.http.HttpReply;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Reading a request's body and writing the answers, with the checks the brief asks of every value (400 with the reason). */
final class Bodies {

  private Bodies() {}

  static JsonObject object(EndpointRequest request) {
    if (request.body() instanceof JsonObject body) {
      return body;
    }
    throw new BadRequest("the body is a JSON object");
  }

  /**
   * A position {@code [longitude, latitude]}: two finite numbers, longitude -180 to 180 and
   * latitude -90 to 90, in that order (ADR-0007).
   */
  static double[] position(JsonObject body, String name) {
    JsonValue value = body.get(name);
    if (!(value instanceof JsonArray array) || array.size() != 2 || !(array.get(0) instanceof JsonNumber lonNumber) || !(array.get(1) instanceof JsonNumber latNumber)) {
      throw new BadRequest("\"" + name + "\" is a position [longitude, latitude].");
    }
    double lon = lonNumber.doubleValue();
    double lat = latNumber.doubleValue();
    if (!(lon >= -180 && lon <= 180)) {
      throw new BadRequest("\"" + name + "\": the longitude is -180 to 180 (the order is longitude, latitude): " + lonNumber.text());
    }
    if (!(lat >= -90 && lat <= 90)) {
      throw new BadRequest("\"" + name + "\": the latitude is -90 to 90 (the order is longitude, latitude): " + latNumber.text());
    }
    return new double[] {lon, lat};
  }

  /** A finite number within {@code min} to {@code max}. */
  static double number(JsonObject body, String name, double min, double max, String unit) {
    JsonValue value = body.get(name);
    if (!(value instanceof JsonNumber number)) {
      throw new BadRequest("\"" + name + "\" is a number.");
    }
    double v = number.doubleValue();
    if (!(v >= min && v <= max)) {
      throw new BadRequest("\"" + name + "\" is " + plain(min) + " to " + plain(max) + " " + unit + ": " + number.text());
    }
    return v;
  }

  /**
   * The box and posts of a {@code terrain.heights} call (function 15): ECore has checked the request against the schema, so a value
   * that is not what it says is a bug of ECore's, and still refused, with the reason, and never thrown. A box has its west before its
   * east and its south before its north.
   */
  static Planner.BoxRequest box(JsonObject json) {
    double west = finite(json, "west", -180, 180);
    double south = finite(json, "south", -90, 90);
    double east = finite(json, "east", -180, 180);
    double north = finite(json, "north", -90, 90);
    int columns = posts(json, "columns");
    int rows = posts(json, "rows");
    if (!(west < east)) {
      throw new BadRequest("west must be less than east (a box across the antimeridian is two asks): " + plain(west) + " and " + plain(east));
    }
    if (!(south < north)) {
      throw new BadRequest("south must be less than north: " + plain(south) + " and " + plain(north));
    }
    return new Planner.BoxRequest(west, south, east, north, columns, rows);
  }

  /** The most positions one {@code GET /heights} takes (function 18). */
  static final int MAX_LOOKUP = 64;

  /** A plain decimal number: no exponent, no "NaN" or "Infinity", no hexadecimal. */
  private static final Pattern DECIMAL = Pattern.compile("[+-]?\\d{1,9}(\\.\\d{1,15})?");

  /**
   * The positions of {@code GET /heights?at=<lon>,<lat>;<lon>,<lat>…} (function 18): 1 to 64, each longitude (-180 to 180) first, then
   * latitude (-90 to 90) in decimal degrees (ADR-0007). Anything else is refused with the reason, counting the positions from 1.
   */
  static List<double[]> positions(EndpointRequest request) {
    List<String> values = request.query().get("at");
    if (values == null || values.isEmpty()) {
      throw new BadRequest("at: the positions are missing: at=<longitude>,<latitude>;<longitude>,<latitude>");
    }
    if (values.size() > 1) {
      throw new BadRequest("at: given " + values.size() + " times, once with the positions separated by ;");
    }
    String at = values.get(0).strip();
    if (at.isEmpty()) {
      throw new BadRequest("at: no positions");
    }
    String[] pairs = at.split(";", -1);
    if (pairs.length > MAX_LOOKUP) {
      throw new BadRequest("at: " + pairs.length + " positions, at most " + MAX_LOOKUP);
    }
    List<double[]> out = new ArrayList<>(pairs.length);
    for (int n = 0; n < pairs.length; n++) {
      String[] numbers = pairs[n].split(",", -1);
      String where = "at " + (n + 1) + ": ";
      if (numbers.length != 2) {
        throw new BadRequest(where + "a position is <longitude>,<latitude>, not \"" + shorten(pairs[n]) + "\"");
      }
      double lon = coordinate(numbers[0], "longitude", -180, 180, where);
      double lat = coordinate(numbers[1], "latitude", -90, 90, where);
      out.add(new double[] {lon, lat});
    }
    return List.copyOf(out);
  }

  private static double coordinate(String text, String name, double min, double max, String where) {
    String t = text.strip();
    if (!DECIMAL.matcher(t).matches()) {
      throw new BadRequest(where + name + " \"" + shorten(t) + "\" is not a decimal number of degrees (the order is longitude, latitude)");
    }
    double v = Double.parseDouble(t);
    if (!(v >= min && v <= max)) {
      throw new BadRequest(where + name + " " + plain(v) + " outside " + plain(min) + " to " + plain(max) + " (the order is longitude, latitude)");
    }
    return v;
  }

  /** A piece of the request for the words of a refusal: never the whole of a long one. */
  private static String shorten(String text) {
    return text.codePointCount(0, text.length()) <= 40 ? text : text.substring(0, text.offsetByCodePoints(0, 40)) + "…";
  }

  private static double finite(JsonObject json, String name, double min, double max) {
    if (!(json.get(name) instanceof JsonNumber number) || !(number.doubleValue() >= min && number.doubleValue() <= max)) {
      throw new BadRequest("\"" + name + "\" is a number from " + plain(min) + " to " + plain(max));
    }
    return number.doubleValue();
  }

  private static int posts(JsonObject json, String name) {
    if (!(json.get(name) instanceof JsonNumber number) || number.doubleValue() != Math.rint(number.doubleValue()) || number.doubleValue() < 2 || number.doubleValue() > MAX_POSTS) {
      throw new BadRequest("\"" + name + "\" is a whole number of posts from 2 to " + MAX_POSTS);
    }
    return (int) number.doubleValue();
  }

  /** The most posts along a side of a {@code terrain.heights} answer. */
  static final int MAX_POSTS = 1_024;

  static HttpReply error(int status, String message) {
    return HttpReply.json(status, JsonObject.of(Map.of("error", JsonString.of(message))));
  }

  static String plain(double v) {
    return v == Math.rint(v) ? Long.toString((long) v) : Double.toString(v);
  }
}
