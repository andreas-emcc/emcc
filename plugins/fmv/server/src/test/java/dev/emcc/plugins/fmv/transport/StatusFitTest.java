package dev.emcc.plugins.fmv.transport;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.PluginStatus;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The plugin's status within {@link PluginStatus#MAX_DETAIL} (M10; owner: 512 stays, in the CDA's session). */
class StatusFitTest {

  @Test
  void partsThatFitAreJoined() {
    assertThat(LinkWorker.fit(List.of())).isEqualTo("no links");
    assertThat(LinkWorker.fit(List.of("UAV in: Receiving H.264", "UAV out: Rendering UAV 1 1280×720 25 to 127.0.0.1:15162", "WMS: fetching from 127.0.0.1, 11 tiles kept")))
        .isEqualTo("UAV in: Receiving H.264; UAV out: Rendering UAV 1 1280×720 25 to 127.0.0.1:15162; WMS: fetching from 127.0.0.1, 11 tiles kept");
  }

  @Test
  void thoseThatDoNotFitAreCountedNeverCutInside() {
    List<String> parts = new ArrayList<>();
    for (int i = 1; i <= 30; i++) {
      parts.add("Output link " + i + ": Rendering Hawk " + i + " 1280×720 25 to 127.0.0.1:" + (15000 + i));
    }
    String s = LinkWorker.fit(parts);
    assertThat(s.length()).isLessThanOrEqualTo(PluginStatus.MAX_DETAIL);
    assertThat(s).startsWith("Output link 1: Rendering Hawk 1 ").matches(".*; … and \\d+ more");
    int shown = s.split("; ").length - 1;
    assertThat(s).endsWith("… and " + (30 - shown) + " more");
    assertThat(s).contains(parts.get(shown - 1)).doesNotContain(parts.get(shown)); // whole parts only
  }

  @Test
  void aLastPartThatJustFitsIsShownWhole() {
    String a = "x".repeat(300);
    String b = "y".repeat(PluginStatus.MAX_DETAIL - 300 - 2);
    assertThat(LinkWorker.fit(List.of(a, b))).isEqualTo(a + "; " + b).hasSize(PluginStatus.MAX_DETAIL);
  }

  @Test
  void whenTheRestFitsNoRoomIsKeptForTheCount() {
    String a = "x".repeat(250);
    String b = "y".repeat(250);
    String c = "z".repeat(PluginStatus.MAX_DETAIL - 500 - 4); // the three just fit
    assertThat(LinkWorker.fit(List.of(a, b, c))).isEqualTo(a + "; " + b + "; " + c).hasSize(PluginStatus.MAX_DETAIL);
  }

  @Test
  void aFirstPartTooLongOnItsOwnIsCut() {
    String long1 = "z".repeat(700);
    assertThat(LinkWorker.fit(List.of(long1))).hasSize(PluginStatus.MAX_DETAIL).endsWith("…");
    String s = LinkWorker.fit(List.of(long1, "UAV out: Waiting for a pose"));
    assertThat(s.length()).isLessThanOrEqualTo(PluginStatus.MAX_DETAIL);
    assertThat(s).endsWith("…; … and 1 more");
  }
}
