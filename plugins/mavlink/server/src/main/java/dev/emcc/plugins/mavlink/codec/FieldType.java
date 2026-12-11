package dev.emcc.plugins.mavlink.codec;

/** A MAVLink field's base type, as {@code common.xml} names it, with its size in bytes on the wire (little endian). */
public enum FieldType {
  UINT8("uint8_t", 1, false, false),
  INT8("int8_t", 1, true, false),
  CHAR("char", 1, false, false),
  UINT16("uint16_t", 2, false, false),
  INT16("int16_t", 2, true, false),
  UINT32("uint32_t", 4, false, false),
  INT32("int32_t", 4, true, false),
  FLOAT("float", 4, true, true),
  UINT64("uint64_t", 8, false, false),
  INT64("int64_t", 8, true, false),
  DOUBLE("double", 8, true, true);

  private final String xmlName;
  private final int size;
  private final boolean signed;
  private final boolean floating;

  FieldType(String xmlName, int size, boolean signed, boolean floating) {
    this.xmlName = xmlName;
    this.size = size;
    this.signed = signed;
    this.floating = floating;
  }

  /** The type's name in the XML, also what {@code CRC_EXTRA} hashes. */
  public String xmlName() {
    return xmlName;
  }

  /** Bytes of one element. */
  public int size() {
    return size;
  }

  public boolean signed() {
    return signed;
  }

  /** {@code float} or {@code double}. */
  public boolean floating() {
    return floating;
  }

  /** The type of an XML name, {@code uint8_t_mavlink_version} as {@code uint8_t}. */
  public static FieldType ofXml(String name) {
    String base = name.equals("uint8_t_mavlink_version") ? "uint8_t" : name;
    for (FieldType t : values()) {
      if (t.xmlName.equals(base)) {
        return t;
      }
    }
    throw new IllegalArgumentException("unknown MAVLink type " + name);
  }
}
