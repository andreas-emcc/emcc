package dev.emcc.plugins.fmv.out;

import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * One simulated track in a pose's {@code objects} (CR-0059 part 3; brief section 12 function 39):
 * the track to draw as a 3D model. This record checks the schema's ranges again, as {@link Pose}
 * does, so that a track made in a test cannot be one the schema refuses.
 *
 * @param id the object's id (a UUID)
 * @param standard {@code APP-6D} or {@code APP-6E}
 * @param sidc its SIDC, 20 or 30 digits
 * @param lon its longitude, −180 to 180
 * @param lat its latitude, −90 to 90
 * @param height its height in metres HAE, −1 000 to 20 000, for an air track; {@code null} for a
 *     ground track, which stands on the ground
 * @param heading 0 to below 360, clockwise from true north
 * @param policy its label's policy, 1 to 64 characters
 * @param classification its label's classification, 1 to 64 characters
 */
public record Track(
    String id, String standard, String sidc, double lon, double lat, @Nullable Double height, double heading, String policy, String classification) {

  /** The schema's {@code objects}' {@code maxItems}. */
  public static final int MAX = 32;

  private static final Pattern UUID = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
  private static final Pattern SIDC = Pattern.compile("^[0-9]{20}([0-9]{10})?$");

  public Track {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(standard, "standard");
    Objects.requireNonNull(sidc, "sidc");
    Objects.requireNonNull(policy, "policy");
    Objects.requireNonNull(classification, "classification");
    check(UUID.matcher(id).matches(), "id");
    check(standard.equals("APP-6D") || standard.equals("APP-6E"), "symbol.standard");
    check(SIDC.matcher(sidc).matches(), "symbol.sidc");
    check(lon >= -180 && lon <= 180 && lat >= -90 && lat <= 90, "position");
    check(height == null || (height >= -1000 && height <= 20_000), "position's height");
    check(heading >= 0 && heading < 360, "heading");
    check(!policy.isEmpty() && policy.length() <= 64, "label.policy");
    check(!classification.isEmpty() && classification.length() <= 64, "label.classification");
  }

  private static void check(boolean ok, String what) {
    if (!ok) {
      throw new IllegalArgumentException("a track's " + what + " is out of range");
    }
  }
}
