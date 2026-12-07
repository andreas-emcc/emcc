package dev.emcc.sdk.model3d;

import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import java.util.List;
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

  /** The id of the shipped model the table gives {@code symbol}, or {@code null}: no model. */
  public static @Nullable String modelId(Symbol symbol) {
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
