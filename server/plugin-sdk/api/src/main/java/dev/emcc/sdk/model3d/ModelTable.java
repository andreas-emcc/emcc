package dev.emcc.sdk.model3d;

import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * SDK 1.11.0 (CR-0059 part 2; ADR-0067 point 3): the shipped table from a symbol to a model, as the
 * SDK's own code, so that ECore's library and the test kit's fake cannot disagree.
 *
 * <p><b>Plugins ask {@link ModelLibrary#forSymbol}</b>, not this table, so the models an admin adds
 * in M11 reach them without a change.
 *
 * <p><b>What it reads:</b> APP-6D and APP-6E symbols only (20 digits, or APP-6E's 30-digit form,
 * whose first 20 digits are laid out alike): the <b>symbol set</b> (digits 5 and 6) and the
 * <b>entity</b> (digits 11 to 16: the entity, its type and its subtype). The version, context,
 * identity, status, amplifier and modifier digits are not read. APP-6B and vessel symbols get no
 * model. "xx" below is any subtype:
 *
 * <table>
 *   <caption>The entries (owner AGZ, AHU A, AHV A)</caption>
 *   <tr><th>Symbol set</th><th>Entity</th><th>Model</th></tr>
 *   <tr><td>10, land unit</td><td>{@code 1205xx}, armour (armoured, mechanised, self-propelled, tracked)</td><td>{@code tank}</td></tr>
 *   <tr><td>15, land equipment</td><td>{@code 1201xx}, armoured vehicles</td><td>{@code tank}</td></tr>
 *   <tr><td>15, land equipment</td><td>{@code 1202xx}, tanks</td><td>{@code tank}</td></tr>
 *   <tr><td>15, land equipment</td><td>{@code 1203xx}, tank recovery vehicles</td><td>{@code tank}</td></tr>
 *   <tr><td>15, land equipment</td><td>{@code 14xxxx}, utility vehicles</td><td>{@code truck}</td></tr>
 *   <tr><td>01, air</td><td>{@code 1102xx} and {@code 1202xx}, military and civilian rotary wing</td><td>{@code helicopter}</td></tr>
 *   <tr><td>01, air</td><td>{@code 110104}, fighter, and {@code 110105}, fighter/bomber</td><td>{@code fighter}</td></tr>
 * </table>
 *
 * <p>Any other symbol gets no model: among them other fixed wing, UAVs, ships, land units other
 * than armour, and every other land equipment entity.
 *
 * <p><b>SDK 1.13.0 (CR-0063): an admin's rules on top.</b> An admin's {@code models.json} (the data
 * model's {@code model-table.schema.json}) gives {@link Rule}s, which {@link #modelId(List, Symbol)}
 * reads before this table, as ECore's library and the test kit's {@code FakeModelLibrary.rules}
 * do. They read the same digits, and optionally the standard identity (digit 4).
 */
public final class ModelTable {

  /** The tank, 9.5 × 5.4 × 2.5 m. */
  public static final String TANK = "tank";
  /** The truck, 7.5 × 3.9 × 4.1 m. */
  public static final String TRUCK = "truck";
  /** The helicopter, 12.0 × 9.1 × 3.6 m. */
  public static final String HELICOPTER = "helicopter";
  /** The fighter, 15.0 × 10.1 × 4.3 m. */
  public static final String FIGHTER = "fighter";

  /** The shipped models' ids in the library's order: tank, truck, helicopter, fighter. */
  public static final List<String> SHIPPED_IDS = List.of(TANK, TRUCK, HELICOPTER, FIGHTER);

  private ModelTable() {}

  /**
   * SDK 1.13.0 (CR-0063 part 2, owner AQB C): one rule of an admin's table, checked as the schema
   * checks a {@code symbols} item.
   *
   * @param symbolSet 2 digits, APP-6D/E digits 5 and 6
   * @param entity 2, 4 or 6 digits, a prefix of digits 11 to 16 (the entity; with its type; with its
   *     subtype)
   * @param identities the standard identities it matches (digit 4: {@code 0} pending to {@code 6}
   *     hostile), 1 to 7 of {@code 0} to {@code 6}; empty for any identity
   * @param model the model's id ({@link Model3d#checkId}), the admin's or a shipped one
   */
  public record Rule(String symbolSet, String entity, Set<Character> identities, String model) {

    private static final Pattern SET = Pattern.compile("[0-9]{2}");
    private static final Pattern ENTITY = Pattern.compile("([0-9]{2}){1,3}");

    public Rule {
      Objects.requireNonNull(symbolSet, "symbolSet");
      Objects.requireNonNull(entity, "entity");
      Objects.requireNonNull(identities, "identities");
      if (!SET.matcher(symbolSet).matches()) {
        throw new IllegalArgumentException("a rule's symbolSet is 2 digits: " + symbolSet);
      }
      if (!ENTITY.matcher(entity).matches()) {
        throw new IllegalArgumentException("a rule's entity is 2, 4 or 6 digits: " + entity);
      }
      identities = Set.copyOf(identities);
      for (char c : identities) {
        if (c < '0' || c > '6') {
          throw new IllegalArgumentException("a standard identity is one digit 0 to 6: " + c);
        }
      }
      Model3d.checkId(model);
    }

    /** A rule for any identity. */
    public Rule(String symbolSet, String entity, String model) {
      this(symbolSet, entity, Set.of(), model);
    }

    /** Whether the rule matches these 20 digits. */
    private boolean matches(String digits) {
      return digits.startsWith(symbolSet, 4) && digits.startsWith(entity, 10) && (identities.isEmpty() || identities.contains(digits.charAt(3)));
    }

    /** Whether this rule wins over {@code other}, which matches too: the longer entity, then an identity, then neither (the earlier stays). */
    private boolean beats(Rule other) {
      if (entity.length() != other.entity.length()) {
        return entity.length() > other.entity.length();
      }
      return !identities.isEmpty() && other.identities.isEmpty();
    }
  }

  /**
   * SDK 1.13.0 (CR-0063 part 2; owner AQA A): the model an admin's {@code rules} give {@code
   * symbol}, else the shipped table's ({@link #modelId(Symbol)}), else {@code null}. Of the rules
   * that match, the longest {@code entity} wins; at the same length one with identities wins over
   * one without; then the first in the list. The answer is the rule's {@code model} whether or not
   * the library has it.
   */
  public static @Nullable String modelId(List<Rule> rules, Symbol symbol) {
    Objects.requireNonNull(rules, "rules");
    String digits = digits(Objects.requireNonNull(symbol, "symbol"));
    if (digits == null) {
      return null;
    }
    @Nullable Rule best = null;
    for (Rule rule : rules) {
      if (rule.matches(digits) && (best == null || rule.beats(best))) {
        best = rule;
      }
    }
    return best != null ? best.model() : modelId(symbol);
  }

  /** The symbol's first 20 digits when it is an APP-6D or APP-6E symbol the table reads, else null. */
  private static @Nullable String digits(Symbol symbol) {
    SymbolStandard standard = symbol.standard();
    String sidc = symbol.sidc();
    if (standard != SymbolStandard.APP_6D && standard != SymbolStandard.APP_6E) {
      return null;
    }
    if (sidc.length() != 20 && !(standard == SymbolStandard.APP_6E && sidc.length() == 30)) {
      return null;
    }
    for (int i = 0; i < 20; i++) {
      if (sidc.charAt(i) < '0' || sidc.charAt(i) > '9') {
        return null;
      }
    }
    return sidc.substring(0, 20);
  }

  /** The id of the shipped model the table gives {@code symbol}, or {@code null}: no model. */
  public static @Nullable String modelId(Symbol symbol) {
    String sidc = digits(symbol);
    if (sidc == null) {
      return null;
    }
    String set = sidc.substring(4, 6);
    String entity = sidc.substring(10, 16);
    return switch (set) {
      case "10" -> entity.startsWith("1205") ? TANK : null;
      case "15" -> {
        if (entity.startsWith("1201") || entity.startsWith("1202") || entity.startsWith("1203")) {
          yield TANK;
        }
        yield entity.startsWith("14") ? TRUCK : null;
      }
      case "01" -> {
        if (entity.startsWith("1102") || entity.startsWith("1202")) {
          yield HELICOPTER;
        }
        yield entity.equals("110104") || entity.equals("110105") ? FIGHTER : null;
      }
      default -> null;
    };
  }
}
