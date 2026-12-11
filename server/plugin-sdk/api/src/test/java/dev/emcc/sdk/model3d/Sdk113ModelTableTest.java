package dev.emcc.sdk.model3d;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** SDK 1.13.0 (CR-0063 part 2; owner AQA A, AQB C): an admin's rules on top of the shipped table. */
class Sdk113ModelTableTest {

  private static Symbol app6d(String sidc) {
    return new Symbol(SymbolStandard.APP_6D, sidc, null);
  }

  /** Land unit, armour: friend (identity 3) and hostile (6); and hostile with the subtype 01. */
  private static final Symbol FRIEND_ARMOUR = app6d("10031000001205000000");
  private static final Symbol HOSTILE_ARMOUR = app6d("10061000001205000000");
  private static final Symbol HOSTILE_ARMOUR_01 = app6d("10061000001205010000");
  /** Sea surface, a combatant (entity 1201): the shipped table gives it no model. */
  private static final Symbol FRIEND_SHIP = app6d("10033000001201000000");

  @Test
  void withoutRulesTheShippedTableAnswers() {
    assertThat(ModelTable.modelId(List.of(), FRIEND_ARMOUR)).isEqualTo(ModelTable.TANK);
    assertThat(ModelTable.modelId(List.of(), FRIEND_SHIP)).isNull();
  }

  @Test
  void anAdminsRuleWinsOverTheShippedTableAndAddsWhereItIsSilent() {
    var rules = List.of(new ModelTable.Rule("10", "1205", "cv90"), new ModelTable.Rule("30", "1201", "corvette"));
    assertThat(ModelTable.modelId(rules, FRIEND_ARMOUR)).isEqualTo("cv90");
    assertThat(ModelTable.modelId(rules, FRIEND_SHIP)).isEqualTo("corvette");
    assertThat(ModelTable.modelId(rules, app6d("10031500001201000000"))).as("land equipment: the shipped table still answers").isEqualTo(ModelTable.TANK);
  }

  @Test
  void atTheSameLengthAnIdentityWinsAndOtherwiseTheFirstRule() {
    var rules = List.of(
        new ModelTable.Rule("10", "1205", "cv90"),
        new ModelTable.Rule("10", "1205", Set.of('5', '6'), "bmp-2"),
        new ModelTable.Rule("10", "1205", "later"));
    assertThat(ModelTable.modelId(rules, HOSTILE_ARMOUR)).isEqualTo("bmp-2");
    assertThat(ModelTable.modelId(rules, FRIEND_ARMOUR)).as("the first of the two without an identity").isEqualTo("cv90");
  }

  @Test
  void theLongestEntityWinsOverAnIdentity() {
    var rules = List.of(new ModelTable.Rule("10", "1205", Set.of('6'), "bmp-2"), new ModelTable.Rule("10", "120501", "leopard"));
    assertThat(ModelTable.modelId(rules, HOSTILE_ARMOUR_01)).isEqualTo("leopard");
    assertThat(ModelTable.modelId(rules, HOSTILE_ARMOUR)).isEqualTo("bmp-2");
    assertThat(ModelTable.modelId(List.of(new ModelTable.Rule("10", "12", "armour-ish")), HOSTILE_ARMOUR_01)).isEqualTo("armour-ish");
  }

  @Test
  void aLongerEntityBeatsATieOfIdentitiesAndTheFirstOfTwoIdentityRulesWins() {
    var rules = List.of(
        new ModelTable.Rule("10", "1205", Set.of('6'), "first-hostile"),
        new ModelTable.Rule("10", "1205", "any"),
        new ModelTable.Rule("10", "1205", Set.of('5', '6'), "second-hostile"),
        new ModelTable.Rule("10", "120501", "subtype"));
    assertThat(ModelTable.modelId(rules, HOSTILE_ARMOUR)).as("an identity-less rule after an identity rule loses; the first identity rule wins").isEqualTo("first-hostile");
    assertThat(ModelTable.modelId(rules, HOSTILE_ARMOUR_01)).as("6 digits beat 4, identities or not").isEqualTo("subtype");
    assertThat(ModelTable.modelId(rules, app6d("10051000001205000000"))).as("suspect: only the second identity rule").isEqualTo("second-hostile");
  }

  @Test
  void theContextDigitIsNotReadAndApp6eIsReadByItsFirst20Digits() {
    var rules = List.of(new ModelTable.Rule("10", "1205", Set.of('6'), "bmp-2"));
    assertThat(ModelTable.modelId(rules, app6d("10261000001205000000"))).as("simulation context").isEqualTo("bmp-2");
    var app6e = new Symbol(SymbolStandard.APP_6E, "130610000012050000000000000000", null);
    assertThat(ModelTable.modelId(rules, app6e)).isEqualTo("bmp-2");
  }

  @Test
  void onlyApp6dAndApp6eSymbolsAreRead() {
    var rules = List.of(new ModelTable.Rule("10", "12", "any"));
    assertThat(ModelTable.modelId(rules, new Symbol(SymbolStandard.APP_6B, "SHGPUCA----D---", null))).isNull();
    assertThat(ModelTable.modelId(rules, app6d("1006100000120500000"))).as("19 digits").isNull();
  }

  @Test
  void theRulesModelIsGivenWhetherOrNotALibraryHasIt() {
    assertThat(ModelTable.modelId(List.of(new ModelTable.Rule("30", "12", "not-in-any-library")), FRIEND_SHIP)).isEqualTo("not-in-any-library");
  }

  @Test
  void aRuleIsCheckedAsTheSchemaChecksIt() {
    assertThat(new ModelTable.Rule("01", "110300", Set.of('0', '6'), "uav-small").identities()).containsExactlyInAnyOrder('0', '6');
    assertThatThrownBy(() -> new ModelTable.Rule("1", "1205", "cv90")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("symbolSet");
    assertThatThrownBy(() -> new ModelTable.Rule("10", "120", "cv90")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("2, 4 or 6");
    assertThatThrownBy(() -> new ModelTable.Rule("10", "12050100", "cv90")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ModelTable.Rule("10", "1205", Set.of('7'), "cv90")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("0 to 6");
    assertThatThrownBy(() -> new ModelTable.Rule("10", "1205", "CV90")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("model id");
    assertThatThrownBy(() -> new ModelTable.Rule("10", "1205", "x".repeat(33))).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aRulesIdentitiesAreCopied() {
    var ids = new HashSet<Character>(Set.of('6'));
    var rule = new ModelTable.Rule("10", "1205", ids, "bmp-2");
    ids.add('3');
    assertThat(rule.identities()).containsExactly('6');
    assertThatThrownBy(() -> rule.identities().add('3')).isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void aModelIdIsCheckedByItsOwnCall() {
    assertThat(Model3d.checkId("bmp-2")).isEqualTo("bmp-2");
    assertThatThrownBy(() -> Model3d.checkId("2s1")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Model3d.checkId("bmp--2")).isInstanceOf(IllegalArgumentException.class);
  }
}
