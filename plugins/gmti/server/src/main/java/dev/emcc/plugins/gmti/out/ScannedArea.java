package dev.emcc.plugins.gmti.out;

import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.Position;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The area one sensor without a job area scans, for the job's bounding area {@code J6}–{@code J13}: the box
 * round the dwell areas of its last whole revisit and of the current one so far. The job definition's
 * bounding area is "the actual scanned area", sent again "when the scanned area differs from the area sent
 * in the previous Job Definition Segment" (AEDP 3.7; Edition 3, 2.7).
 *
 * <p>Before M10 the bounding area was the box round the one dwell the job definition went with, so most
 * dwells and reports of a scanning radar lay outside their job's area (FORMAT-RULES G7). Pure; one per
 * sensor, kept by the link's sender.
 */
final class ScannedArea {

  /** A box in degrees; longitudes as the dwell areas' boxes have them ({@link DwellArea#box}). */
  record Box(double west, double south, double east, double north) {

    static Box of(List<Position> corners) {
      double west = 180;
      double east = -180;
      double south = 90;
      double north = -90;
      for (Position p : corners) {
        west = Math.min(west, p.longitude());
        east = Math.max(east, p.longitude());
        south = Math.min(south, p.latitude());
        north = Math.max(north, p.latitude());
      }
      return new Box(west, south, east, north);
    }

    Box with(@Nullable Box other) {
      return other == null ? this
          : new Box(Math.min(west, other.west), Math.min(south, other.south), Math.max(east, other.east), Math.max(north, other.north));
    }

    boolean holds(Box other) {
      return west <= other.west && south <= other.south && east >= other.east && north >= other.north;
    }

    /** A to D, clockwise from north-west, as {@link DwellArea#box}. */
    List<Position> corners() {
      return List.of(Position.of(west, north), Position.of(east, north), Position.of(east, south), Position.of(west, south));
    }
  }

  private @Nullable Box previous;
  private @Nullable Box current;
  private @Nullable Box sent;

  /**
   * Takes the next dwell's area.
   *
   * @param newRevisit the dwell is the first of a revisit: the revisit before it is whole now
   * @return whether the scanned area differs from the one last sent ({@link #send()}), so that the job
   *     definition goes again: the dwell lies outside it, or a new revisit's area is another
   */
  boolean add(Geometry dwellArea, boolean newRevisit) {
    Box dwell = Box.of(DwellArea.box(dwellArea));
    if (newRevisit && current != null) {
      previous = current;
      current = null;
    }
    current = dwell.with(current);
    if (sent == null || !sent.holds(dwell)) {
      return true;
    }
    return newRevisit && !sent.equals(box());
  }

  /** The bounding area to send now, remembered as sent. */
  List<Position> send() {
    sent = box();
    return sent.corners();
  }

  private Box box() {
    if (current == null) {
      throw new IllegalStateException("no dwell yet");
    }
    return current.with(previous);
  }
}
