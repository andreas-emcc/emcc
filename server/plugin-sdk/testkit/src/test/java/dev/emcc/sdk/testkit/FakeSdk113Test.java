package dev.emcc.sdk.testkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.cache.CacheResult;
import dev.emcc.sdk.cache.PluginCache;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** SDK 1.13.0 (CR-0062 part 1; owner APP A, APQ A) in the test kit: the plugin cache. */
class FakeSdk113Test {

  record Answer(CacheResult result) implements Message {}

  private final List<CacheResult> answers = new ArrayList<>();

  private WorkerRef<Answer> recorder(FakePluginContext ctx) {
    return ctx.workers().spawn(WorkerSpec.of("main", Answer.class, () -> (m, c) -> answers.add(m.result())));
  }

  private static Bytes bytes(int size) {
    return Bytes.of(new byte[size]);
  }

  @Test
  void anEntryIsPutFoundAndDeleted() {
    var ctx = FakePluginContext.builder("fmv").build();
    var main = recorder(ctx);
    Bytes tile = Bytes.utf8("tile");
    ctx.cache().get("b1", main, Answer::new);
    ctx.cache().put("b1", tile, main, Answer::new);
    ctx.cache().get("b1", main, Answer::new);
    ctx.cache().delete("b1", main, Answer::new);
    ctx.cache().get("b1", main, Answer::new);
    ctx.runUntilIdle();
    assertThat(answers).containsExactly(
        new CacheResult.Missing("b1"), new CacheResult.Written("b1"), new CacheResult.Found("b1", tile), new CacheResult.Written("b1"), new CacheResult.Missing("b1"));
    assertThat(ctx.cache().keys()).isEmpty();
  }

  @Test
  void theDefaultLimitIs256MibAndHasNoCountLimit() {
    var ctx = FakePluginContext.builder("fmv").build();
    var main = recorder(ctx);
    for (int i = 0; i < 2_000; i++) {
      ctx.cache().put("e" + i, bytes(10), main, Answer::new);
    }
    ctx.cache().usage(main, Answer::new);
    ctx.runUntilIdle();
    assertThat(PluginCache.DEFAULT_LIMIT).isEqualTo(256L * 1024 * 1024);
    assertThat(answers.getLast()).isEqualTo(new CacheResult.Usage(2_000, 20_000, PluginCache.DEFAULT_LIMIT, false));
  }

  @Test
  void pastTheLimitTheLeastRecentlyUsedGoAndAGetCountsAsAUse() {
    var ctx = FakePluginContext.builder("fmv").build();
    var main = recorder(ctx);
    ctx.cache().limit(300, main, Answer::new);
    ctx.cache().put("a", bytes(100), main, Answer::new);
    ctx.cache().put("b", bytes(100), main, Answer::new);
    ctx.cache().put("c", bytes(100), main, Answer::new);
    ctx.cache().get("a", main, Answer::new); // a is now the most recently used
    ctx.cache().put("d", bytes(100), main, Answer::new); // b goes
    ctx.runUntilIdle();
    assertThat(ctx.cache().keys()).containsExactly("c", "a", "d");
    assertThat(ctx.cache().bytes()).isEqualTo(300);
  }

  @Test
  void aLowerLimitRemovesAtOnceAndAHigherRemovesNothing() {
    var ctx = FakePluginContext.builder("fmv").build();
    var main = recorder(ctx);
    for (String k : List.of("a", "b", "c", "d")) {
      ctx.cache().put(k, bytes(100), main, Answer::new);
    }
    ctx.cache().limit(250, main, Answer::new);
    ctx.cache().limit(10_000, main, Answer::new);
    ctx.cache().limit(0, main, Answer::new);
    ctx.runUntilIdle();
    assertThat(answers.subList(4, 7)).containsExactly(
        new CacheResult.Usage(2, 200, 250, false), new CacheResult.Usage(2, 200, 10_000, false), new CacheResult.Usage(0, 0, 0, false));
    assertThat(ctx.cache().currentLimit()).isZero();
  }

  @Test
  void anEntryLargerThanTheLimitIsRefusedAndOneLargerThan4MibThrows() {
    var ctx = FakePluginContext.builder("fmv").build();
    var main = recorder(ctx);
    ctx.cache().limit(50, main, Answer::new);
    ctx.cache().put("big", bytes(51), main, Answer::new);
    ctx.runUntilIdle();
    assertThat(answers.getLast()).isInstanceOfSatisfying(CacheResult.Failed.class, f -> {
      assertThat(f.key()).isEqualTo("big");
      assertThat(f.reason()).isEqualTo(CacheResult.Reason.TOO_LARGE);
    });
    assertThatThrownBy(() -> ctx.cache().put("huge", bytes(PluginCache.MAX_ENTRY_BYTES + 1), main, Answer::new))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("at most " + PluginCache.MAX_ENTRY_BYTES);
    assertThatThrownBy(() -> ctx.cache().get("../x", main, Answer::new)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ctx.cache().limit(-1, main, Answer::new)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void atTheDrivesReserveEveryPutFailsAndNothingIsRemoved() {
    var ctx = FakePluginContext.builder("fmv").build();
    var main = recorder(ctx);
    ctx.cache().seed("kept", bytes(10));
    ctx.cache().driveReserve(true);
    ctx.cache().put("new", bytes(10), main, Answer::new);
    ctx.cache().usage(main, Answer::new);
    ctx.runUntilIdle();
    assertThat(answers.getFirst()).isInstanceOfSatisfying(CacheResult.Failed.class, f -> assertThat(f.reason()).isEqualTo(CacheResult.Reason.DRIVE_RESERVE));
    assertThat(answers.getLast()).isEqualTo(new CacheResult.Usage(1, 10, PluginCache.DEFAULT_LIMIT, true));
    ctx.cache().driveReserve(false);
    ctx.cache().put("new", bytes(10), main, Answer::new);
    ctx.cache().usage(main, Answer::new);
    ctx.runUntilIdle();
    assertThat(answers.getLast()).isEqualTo(new CacheResult.Usage(2, 20, PluginCache.DEFAULT_LIMIT, false));
  }

  @Test
  void aLostEntryReadsAsMissingAndAFailureIsOther() {
    var ctx = FakePluginContext.builder("fmv").build();
    var main = recorder(ctx);
    ctx.cache().seed("a", bytes(1));
    ctx.cache().lose("a");
    ctx.cache().get("a", main, Answer::new);
    ctx.cache().failNext("read failed");
    ctx.cache().usage(main, Answer::new);
    ctx.runUntilIdle();
    assertThat(answers).containsExactly(new CacheResult.Missing("a"), new CacheResult.Failed("", CacheResult.Reason.OTHER, "read failed"));
  }

  @Test
  void aReplacingPutKeepsTheBytesRightAndMakesTheEntryTheMostRecentlyUsed() {
    var ctx = FakePluginContext.builder("fmv").build();
    var main = recorder(ctx);
    ctx.cache().put("a", bytes(100), main, Answer::new);
    ctx.cache().put("b", bytes(100), main, Answer::new);
    ctx.cache().put("a", bytes(40), main, Answer::new);
    ctx.runUntilIdle();
    assertThat(ctx.cache().keys()).containsExactly("b", "a");
    assertThat(ctx.cache().bytes()).isEqualTo(140);
  }

  @Test
  void aRefusedPutChangesNothingAndTheReserveIsCheckedFirst() {
    var ctx = FakePluginContext.builder("fmv").build();
    var main = recorder(ctx);
    ctx.cache().limit(50, main, Answer::new);
    ctx.cache().put("a", bytes(10), main, Answer::new);
    ctx.cache().put("a", bytes(60), main, Answer::new); // too large: the old "a" stays
    ctx.cache().failNext("write failed");
    ctx.cache().put("b", bytes(10), main, Answer::new);
    ctx.runUntilIdle();
    assertThat(answers.get(2)).isInstanceOfSatisfying(CacheResult.Failed.class, f -> assertThat(f.reason()).isEqualTo(CacheResult.Reason.TOO_LARGE));
    assertThat(answers.get(3)).isEqualTo(new CacheResult.Failed("b", CacheResult.Reason.OTHER, "write failed"));
    assertThat(ctx.cache().peek("a")).isEqualTo(bytes(10));
    assertThat(ctx.cache().keys()).containsExactly("a");
    ctx.cache().driveReserve(true);
    ctx.cache().put("c", bytes(60), main, Answer::new); // over the limit too: the reserve answers
    ctx.runUntilIdle();
    assertThat(answers.getLast()).isInstanceOfSatisfying(CacheResult.Failed.class, f -> assertThat(f.reason()).isEqualTo(CacheResult.Reason.DRIVE_RESERVE));
  }

  @Test
  void aSeedIsKeptWithinTheLimit() {
    var ctx = FakePluginContext.builder("fmv").build();
    var main = recorder(ctx);
    ctx.cache().limit(150, main, Answer::new);
    ctx.runUntilIdle();
    ctx.cache().seed("a", bytes(100));
    ctx.cache().seed("b", bytes(100));
    assertThat(ctx.cache().keys()).containsExactly("b");
  }

  @Test
  void peekingIsNotAUse() {
    var ctx = FakePluginContext.builder("fmv").build();
    ctx.cache().seed("a", bytes(1));
    ctx.cache().seed("b", bytes(1));
    assertThat(ctx.cache().peek("a")).isNotNull();
    assertThat(ctx.cache().peek("z")).isNull();
    assertThat(ctx.cache().keys()).containsExactly("a", "b");
  }
}
