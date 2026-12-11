package dev.emcc.plugins.mavlink.codec;

/**
 * One field of a message, as {@code common.xml} defines it.
 *
 * @param name the field's name in the XML
 * @param type its base type
 * @param length the array length, or 0 for a single value
 * @param extension whether it follows the message's {@code <extensions/>} mark (MAVLink 2 only; not sorted, not in {@code CRC_EXTRA})
 */
public record Field(String name, FieldType type, int length, boolean extension) {

  public Field {
    if (length < 0 || length > 255) {
      throw new IllegalArgumentException("array length 0 to 255: " + name);
    }
  }

  /** Bytes on the wire. */
  public int bytes() {
    return type.size() * Math.max(1, length);
  }

  public boolean isArray() {
    return length > 0;
  }
}
