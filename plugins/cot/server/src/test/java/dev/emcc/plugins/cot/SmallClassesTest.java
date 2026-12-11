package dev.emcc.plugins.cot;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The small helpers: the text cleaner and the counters. */
class SmallClassesTest {

  @Test
  void textFromAPeerHasNoControlCharacterNoLineSeparatorAndIsCut() {
    String dirty = "a\nb\rc\u0085d\u2028e\u2029f\tg";
    assertThat(Text.clean(dirty)).isEqualTo("a b c d e f g");
    String cut = Text.clean("x".repeat(500));
    assertThat(cut).hasSize(Text.MAX).endsWith("...");
    assertThat(Text.clean("plain text")).isEqualTo("plain text");
  }

  @Test
  void countersAddUpAndTheLaterSnapshotWins() {
    var a = new Counters(5, 1, 0, 2, 0);
    var b = new Counters(3, 0, 1, 0, 4);
    assertThat(a.plus(b)).isEqualTo(new Counters(8, 1, 1, 2, 4));
    assertThat(a.max(new Counters(4, 3, 0, 2, 0))).isEqualTo(new Counters(5, 3, 0, 2, 0));
    assertThat(a.dropped()).isEqualTo(3);
  }

  @Test
  void aLinkAddsUpTheCountersOfAllItsRunsAndKeepsOnlyTheLastFewApart() {
    var stream = new LinkRuntime(Config.parse(Manifest.settingDefaults().with("links",
        dev.emcc.sdk.json.JsonArray.of(dev.emcc.sdk.testkit.TestJson.parse("{\"name\":\"s\",\"direction\":\"in\",\"host\":\"h.example.local\",\"port\":1}")))).links().getFirst());
    UUID first = UUID.randomUUID();
    stream.observe(first, new Counters(10, 1, 0, 0, 0));
    stream.observe(first, new Counters(7, 0, 0, 0, 0)); // a snapshot that was replaced late: the larger one stays
    assertThat(stream.reader().read()).isEqualTo(10);
    for (int i = 0; i < 10; i++) {
      stream.observe(UUID.randomUUID(), new Counters(1, 0, 0, 0, 0));
    }
    assertThat(stream.reader().read()).isEqualTo(20);
    assertThat(stream.reader().malformed()).isEqualTo(1);
  }
}
