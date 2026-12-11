package dev.emcc.plugins.mavlink.codec;

import dev.emcc.sdk.Bytes;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * One message's payload, decoded: the message's definition and its whole payload (cut trailing zeros
 * filled in), read field by field. A record of the message id and the SDK's immutable {@link Bytes}, so it
 * may travel in workers' messages.
 *
 * <p>Integers come out as {@code long} (unsigned ones never negative), floats as {@code double},
 * {@code char[]} fields as text up to the first NUL. Build one with {@link #of(MessageDef)}.
 */
public record MavMessage(int id, Bytes bytes) {

  /** Checks that the id is one the codec knows and the payload is its whole length. */
  public MavMessage {
    MessageDef def = Messages.byId(id);
    if (def == null || bytes.size() != def.maxLength()) {
      throw new IllegalArgumentException("not a whole payload of a known message: " + id);
    }
  }

  private static MavMessage of(MessageDef def, byte[] payload) {
    return new MavMessage(def.id(), Bytes.of(payload));
  }

  /** A message from a received payload, as long as the def allows at most; a shorter one is filled with zeros. */
  static MavMessage decode(MessageDef def, byte[] bytes, int offset, int length) {
    byte[] full = new byte[def.maxLength()];
    System.arraycopy(bytes, offset, full, 0, length);
    return of(def, full);
  }

  public static Builder of(MessageDef def) {
    return new Builder(def);
  }

  public MessageDef def() {
    MessageDef def = Messages.byId(id);
    if (def == null) {
      throw new IllegalStateException("checked in the constructor");
    }
    return def;
  }

  /** The payload with its trailing zeros cut, at least one byte (MAVLink 2's rule). */
  byte[] truncatedPayload() {
    byte[] payload = bytes.toArray();
    int n = payload.length;
    while (n > 1 && payload[n - 1] == 0) {
      n--;
    }
    return Arrays.copyOf(payload, n);
  }

  /** An integer field (or one element of an integer array). */
  public long integer(String field) {
    return integer(field, 0);
  }

  public long integer(String field, int index) {
    Field f = def().field(field);
    if (f.type().floating()) {
      throw new IllegalArgumentException(field + " is not an integer");
    }
    return read(f, index).longValue();
  }

  /** A float or double field, or one element of an array. */
  public double real(String field) {
    return real(field, 0);
  }

  public double real(String field, int index) {
    Field f = def().field(field);
    if (!f.type().floating()) {
      throw new IllegalArgumentException(field + " is not a float");
    }
    return read(f, index).doubleValue();
  }

  /** A {@code char[]} or {@code uint8_t[]} field as text, up to its first NUL. */
  public String text(String field) {
    MessageDef def = def();
    Field f = def.field(field);
    byte[] payload = bytes.toArray();
    int at = def.offset(field);
    int n = 0;
    while (n < f.length() && payload[at + n] != 0) {
      n++;
    }
    return new String(payload, at, n, StandardCharsets.UTF_8);
  }

  private Number read(Field f, int index) {
    if (index < 0 || index >= Math.max(1, f.length())) {
      throw new IndexOutOfBoundsException(f.name() + "[" + index + "]");
    }
    ByteBuffer b = ByteBuffer.wrap(bytes.toArray()).order(ByteOrder.LITTLE_ENDIAN);
    int at = def().offset(f.name()) + index * f.type().size();
    return switch (f.type()) {
      case UINT8, CHAR -> b.get(at) & 0xFF;
      case INT8 -> b.get(at);
      case UINT16 -> b.getShort(at) & 0xFFFF;
      case INT16 -> b.getShort(at);
      case UINT32 -> b.getInt(at) & 0xFFFF_FFFFL;
      case INT32 -> b.getInt(at);
      case UINT64, INT64 -> b.getLong(at);
      case FLOAT -> b.getFloat(at);
      case DOUBLE -> b.getDouble(at);
    };
  }

  @Override
  public String toString() {
    MessageDef def = def();
    StringBuilder s = new StringBuilder(def.name()).append('{');
    for (Field f : def.fields()) {
      s.append(f.name()).append('=');
      if (f.type() == FieldType.CHAR) {
        s.append('"').append(text(f.name())).append('"');
      } else if (f.isArray()) {
        s.append('[');
        for (int i = 0; i < f.length(); i++) {
          s.append(i == 0 ? "" : ",").append(read(f, i));
        }
        s.append(']');
      } else {
        s.append(read(f, 0));
      }
      s.append(f == def.fields().getLast() ? "" : ", ");
    }
    return s.append('}').toString();
  }

  /** Sets fields one by one; unset ones are zero. Values beyond a field's range are refused. */
  public static final class Builder {
    private final MessageDef def;
    private final byte[] payload;

    private Builder(MessageDef def) {
      this.def = def;
      this.payload = new byte[def.maxLength()];
    }

    public Builder set(String field, long value) {
      return set(field, 0, value);
    }

    public Builder set(String field, int index, long value) {
      Field f = def.field(field);
      if (f.type().floating()) {
        return set(field, index, (double) value);
      }
      check(f, value);
      ByteBuffer b = buffer(f, index);
      int at = b.position();
      switch (f.type().size()) {
        case 1 -> b.put(at, (byte) value);
        case 2 -> b.putShort(at, (short) value);
        case 4 -> b.putInt(at, (int) value);
        default -> b.putLong(at, value);
      }
      return this;
    }

    public Builder set(String field, double value) {
      return set(field, 0, value);
    }

    public Builder set(String field, int index, double value) {
      Field f = def.field(field);
      if (!f.type().floating()) {
        throw new IllegalArgumentException(field + " is not a float");
      }
      ByteBuffer b = buffer(f, index);
      if (f.type() == FieldType.FLOAT) {
        b.putFloat(b.position(), (float) value);
      } else {
        b.putDouble(b.position(), value);
      }
      return this;
    }

    /** A {@code char[]} or {@code uint8_t[]} field from text, UTF-8, cut at the field's length. */
    public Builder text(String field, String value) {
      Field f = def.field(field);
      if (!f.isArray() || f.type().size() != 1) {
        throw new IllegalArgumentException(field + " is not a text field");
      }
      byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
      int at = def.offset(field);
      Arrays.fill(payload, at, at + f.length(), (byte) 0);
      System.arraycopy(bytes, 0, payload, at, Math.min(bytes.length, f.length()));
      return this;
    }

    public MavMessage build() {
      return MavMessage.of(def, payload.clone());
    }

    private ByteBuffer buffer(Field f, int index) {
      if (index < 0 || index >= Math.max(1, f.length())) {
        throw new IndexOutOfBoundsException(f.name() + "[" + index + "]");
      }
      return ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).position(def.offset(f.name()) + index * f.type().size());
    }

    private static void check(Field f, long value) {
      int bits = f.type().size() * 8;
      if (bits == 64) {
        return;
      }
      long min = f.type().signed() ? -(1L << (bits - 1)) : 0;
      long max = f.type().signed() ? (1L << (bits - 1)) - 1 : (1L << bits) - 1;
      if (value < min || value > max) {
        throw new IllegalArgumentException(f.name() + " out of range: " + value);
      }
    }
  }
}
