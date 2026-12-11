package dev.emcc.plugins.nvg.mapping;

import dev.emcc.sdk.model.Modifiers;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.TextModifier;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The text amplifiers in an item's {@code modifiers} text, read into the symbol's {@link Modifiers}
 * (owner, 2026-12-07). The text is read as an external system writes it: pairs of an APP-6 amplifier
 * letter and its value, {@code <letter>:<value>}, separated by {@code ;}, e.g.
 * {@code H:Bridge;X:112.0 M MSL;J:F6} <b>[spec check: the format of {@code modifiers}]</b>. A letter
 * the model has no text amplifier for (e.g. {@code X1}), an empty value and a part without a colon
 * are left out; the whole text is still kept in {@code extensions.nvg.modifiers} and goes back as it
 * came. Nothing is written into {@code modifiers}: the way out stays as it came.
 */
final class Amplifiers {

  /** APP-6's amplifier letters, as the symbology service's catalogue names them, and the model's text amplifiers. */
  static final Map<String, TextModifier> LETTERS = Map.ofEntries(
      Map.entry("C", TextModifier.QUANTITY),
      Map.entry("F", TextModifier.REINFORCED_REDUCED),
      Map.entry("G", TextModifier.STAFF_COMMENTS),
      Map.entry("H", TextModifier.ADDITIONAL_INFORMATION),
      Map.entry("J", TextModifier.EVALUATION_RATING),
      Map.entry("K", TextModifier.COMBAT_EFFECTIVENESS),
      Map.entry("L", TextModifier.SIGNATURE_EQUIPMENT),
      Map.entry("M", TextModifier.HIGHER_FORMATION),
      Map.entry("N", TextModifier.HOSTILE),
      Map.entry("P", TextModifier.IFF_SIF),
      Map.entry("T", TextModifier.UNIQUE_DESIGNATION),
      Map.entry("T1", TextModifier.UNIQUE_DESIGNATION_1),
      Map.entry("T2", TextModifier.UNIQUE_DESIGNATION_2),
      Map.entry("V", TextModifier.TYPE),
      Map.entry("W", TextModifier.DTG),
      Map.entry("W1", TextModifier.DTG_1),
      Map.entry("X", TextModifier.ALTITUDE_DEPTH),
      Map.entry("Y", TextModifier.LOCATION),
      Map.entry("AA", TextModifier.SPECIAL_HEADQUARTERS),
      Map.entry("AD", TextModifier.PLATFORM_TYPE),
      Map.entry("AE", TextModifier.EQUIPMENT_TEARDOWN_TIME),
      Map.entry("AF", TextModifier.COMMON_IDENTIFIER),
      Map.entry("AG", TextModifier.AUXILIARY_EQUIPMENT_INDICATOR),
      Map.entry("AO", TextModifier.ENGAGEMENT_BAR),
      Map.entry("AP", TextModifier.TARGET_NUMBER),
      Map.entry("AQ", TextModifier.GUARDED_UNIT),
      Map.entry("AR", TextModifier.SPECIAL_DESIGNATOR),
      Map.entry("AS", TextModifier.COUNTRY));

  private Amplifiers() {}

  /** The text amplifiers a {@code modifiers} text names; a value over the model's length is cut and noted. */
  static Map<TextModifier, String> read(@Nullable String modifiers, List<String> notes) {
    Map<TextModifier, String> texts = new EnumMap<>(TextModifier.class);
    if (modifiers == null) {
      return texts;
    }
    for (String part : modifiers.split(";")) {
      int colon = part.indexOf(':');
      if (colon <= 0) {
        continue;
      }
      TextModifier modifier = LETTERS.get(part.substring(0, colon).strip().toUpperCase(Locale.ROOT));
      String value = part.substring(colon + 1).strip();
      if (modifier == null || value.isEmpty()) {
        continue;
      }
      if (value.length() > TextModifier.MAX_LENGTH) {
        value = value.substring(0, TextModifier.MAX_LENGTH);
        notes.add("value out of range");
      }
      texts.put(modifier, value);
    }
    return texts;
  }

  /** {@code symbol} with these text amplifiers and distances (AM) added to its modifiers; the same symbol when there are none. */
  static Symbol with(Symbol symbol, Map<TextModifier, String> texts, List<Double> distances) {
    if (texts.isEmpty() && distances.isEmpty()) {
      return symbol;
    }
    Modifiers.Builder b = Modifiers.builder();
    Modifiers before = symbol.modifiers();
    if (before != null) {
      before.texts().forEach(b::text);
      if (before.direction() != null) {
        b.direction(before.direction());
      }
      if (before.speed() != null) {
        b.speed(before.speed());
      }
      b.azimuths(before.azimuths());
      b.distances(before.distances());
    }
    texts.forEach(b::text);
    if (!distances.isEmpty()) {
      b.distances(distances);
    }
    return new Symbol(symbol.standard(), symbol.sidc(), b.build());
  }
}
