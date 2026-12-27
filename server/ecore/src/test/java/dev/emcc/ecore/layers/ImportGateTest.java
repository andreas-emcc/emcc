package dev.emcc.ecore.layers;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Objects;
import org.junit.jupiter.api.Test;

/** SEC-062: the layer file checks and imports that run, by user and on the server. */
class ImportGateTest {

  private final ImportGate gate = new ImportGate(1, 2);

  @Test
  void eachUserHasItsPlacesAndTheServerItsOwn() {
    ImportGate.Pass a = Objects.requireNonNull(gate.enter("a").pass());
    assertThat(gate.enter("a").busy()).isEqualTo(ImportGate.Busy.USER);
    assertThat(gate.enter("b").pass()).isNotNull();
    assertThat(gate.enter("c").busy()).isEqualTo(ImportGate.Busy.SERVER);
    assertThat(gate.taken()).isEqualTo(2);

    a.release();
    a.release(); // once only

    assertThat(gate.taken()).isEqualTo(1);
    assertThat(gate.enter("a").pass()).isNotNull();
  }

  @Test
  void aRefusalForTheServerTakesNoPlaceOfTheUsers() {
    ImportGate.Pass a = Objects.requireNonNull(gate.enter("a").pass());
    gate.enter("b");
    assertThat(gate.enter("c").busy()).isEqualTo(ImportGate.Busy.SERVER);

    a.release();

    assertThat(gate.enter("c").pass()).as("c holds nothing from its refusal").isNotNull();
    assertThat(gate.taken()).isEqualTo(2);
  }
}
