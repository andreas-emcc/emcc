package dev.emcc.plugins.mavlink.codec;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One message as {@code common.xml} defines it, and what MAVLink 2 derives from it: the wire order
 * (the base fields sorted by their element size, largest first, stable; then the extensions in their
 * XML order), each field's offset, the payload's length and {@code CRC_EXTRA}.
 *
 * <p>Written by hand from the XML (ADR-0069 point 6; no generator). {@code MessageDefTest} checks
 * every definition against the XML of the pinned commit in the test resources.
 */
public final class MessageDef {

  private final int id;
  private final String name;
  private final List<Field> fields;
  private final List<Field> wire;
  private final Map<String, Integer> offsets = new HashMap<>();
  private final Map<String, Field> byName = new HashMap<>();
  private final int baseLength;
  private final int maxLength;
  private final int crcExtra;

  /**
   * @param id the message id, 0 to 2^24 - 1
   * @param name the message's name in the XML
   * @param spec its fields in XML order, comma-separated: {@code type name}, {@code type[n] name} for
   *     an array, a leading {@code +} for an extension field
   */
  public MessageDef(int id, String name, String spec) {
    if (id < 0 || id > 0xFF_FFFF) {
      throw new IllegalArgumentException("message id out of range: " + id);
    }
    this.id = id;
    this.name = name;
    List<Field> parsed = new ArrayList<>();
    for (String part : spec.split(",")) {
      String p = part.strip();
      boolean ext = p.startsWith("+");
      if (ext) {
        p = p.substring(1);
      }
      String[] tn = p.split("\\s+");
      String type = tn[0];
      int length = 0;
      int bracket = type.indexOf('[');
      if (bracket >= 0) {
        length = Integer.parseInt(type.substring(bracket + 1, type.length() - 1));
        type = type.substring(0, bracket);
      }
      parsed.add(new Field(tn[1], FieldType.ofXml(type), length, ext));
    }
    this.fields = List.copyOf(parsed);
    List<Field> base = new ArrayList<>(parsed.stream().filter(f -> !f.extension()).toList());
    base.sort(Comparator.comparingInt((Field f) -> f.type().size()).reversed()); // List.sort is stable
    List<Field> order = new ArrayList<>(base);
    parsed.stream().filter(Field::extension).forEach(order::add);
    this.wire = List.copyOf(order);
    int offset = 0;
    int baseEnd = 0;
    for (Field f : wire) {
      offsets.put(f.name(), offset);
      byName.put(f.name(), f);
      offset += f.bytes();
      if (!f.extension()) {
        baseEnd = offset;
      }
    }
    this.baseLength = baseEnd;
    this.maxLength = offset;
    if (maxLength > 255) {
      throw new IllegalArgumentException(name + " is longer than a payload may be");
    }
    this.crcExtra = crcExtra(name, base);
  }

  private static int crcExtra(String name, List<Field> base) {
    var crc = new Crc();
    crc.accumulate((name + " ").getBytes(StandardCharsets.US_ASCII));
    for (Field f : base) {
      crc.accumulate((f.type().xmlName() + " ").getBytes(StandardCharsets.US_ASCII));
      crc.accumulate((f.name() + " ").getBytes(StandardCharsets.US_ASCII));
      if (f.isArray()) {
        crc.accumulate(f.length());
      }
    }
    int v = crc.value();
    return (v & 0xFF) ^ (v >>> 8);
  }

  public int id() {
    return id;
  }

  public String name() {
    return name;
  }

  /** The fields in XML order. */
  public List<Field> fields() {
    return fields;
  }

  /** The fields in wire order. */
  public List<Field> wireOrder() {
    return wire;
  }

  /** The field of that name; {@code IllegalArgumentException} for none. */
  public Field field(String fieldName) {
    Field f = byName.get(fieldName);
    if (f == null) {
      throw new IllegalArgumentException(name + " has no field " + fieldName);
    }
    return f;
  }

  public boolean hasField(String fieldName) {
    return byName.containsKey(fieldName);
  }

  int offset(String fieldName) {
    return offsets.get(fieldName);
  }

  /** The payload's length without extensions (MAVLink 1's). */
  public int baseLength() {
    return baseLength;
  }

  /** The payload's length with every extension: the most a frame of it may carry. */
  public int maxLength() {
    return maxLength;
  }

  /** The seed MAVLink adds to the CRC, from the name and the base fields. */
  public int crcExtra() {
    return crcExtra;
  }

  @Override
  public String toString() {
    return name + " (" + id + ")";
  }
}
