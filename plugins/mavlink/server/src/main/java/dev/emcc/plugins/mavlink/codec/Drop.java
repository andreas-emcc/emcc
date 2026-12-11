package dev.emcc.plugins.mavlink.codec;

/** Why the parser dropped input (the brief, function 9): counted, never fatal. */
public enum Drop {
  /** A MAVLink 1 frame (start marker {@code 0xFE}). */
  MAVLINK_1("MAVLink 1"),
  /** The CRC does not match. */
  BAD_CRC("bad CRC"),
  /** A message id the codec does not know: its CRC cannot be checked. */
  UNKNOWN_MESSAGE("unknown message"),
  /** An unknown incompatibility flag, a payload longer than the message allows or empty, a truncated frame, or bytes that are no frame. */
  MALFORMED("malformed");

  private final String counter;

  Drop(String counter) {
    this.counter = counter;
  }

  /** The counter's name in the Monitor, without the {@code dropped: } prefix. */
  public String counter() {
    return counter;
  }
}
