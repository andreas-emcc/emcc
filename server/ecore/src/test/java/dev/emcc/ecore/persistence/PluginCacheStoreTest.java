package dev.emcc.ecore.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.persistence.PluginCacheStore.Reason;
import dev.emcc.ecore.persistence.PluginCacheStore.Result;
import dev.emcc.ecore.persistence.PluginCacheStore.Usage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SDK 1.13.0 (CR-0062 part 1): plugins' caches, as the test kit's {@code FakeCache} shows them, in files under {@code data/cache/}. */
class PluginCacheStoreTest {

  private static final long GIB = 1024L * 1024 * 1024;

  @TempDir
  Path data;

  private final AtomicLong free = new AtomicLong(100 * GIB);
  private final AtomicLong now = new AtomicLong(System.currentTimeMillis()); // near the files' real times

  private PluginCacheStore store(Path dir) {
    return new PluginCacheStore(dir, d -> free.get(), now::get);
  }

  private static byte[] bytes(int n) {
    return new byte[n];
  }

  private static byte[] text(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static String found(Result result) {
    assertThat(result).isInstanceOf(Result.Found.class);
    return new String(((Result.Found) result).data(), StandardCharsets.UTF_8);
  }

  @Test
  void theLeastRecentlyUsedGoPastTheLimitAFindIsAUseAndARefusedPutChangesNothing() {
    PluginCacheStore store = new PluginCacheStore(null);

    assertThat(store.usage("fmv")).isEqualTo(new Usage(0, 0, PluginCacheStore.DEFAULT_LIMIT, false));
    store.limit("fmv", 300);
    store.put("fmv", "a", bytes(100));
    store.put("fmv", "b", bytes(100));
    store.put("fmv", "c", bytes(100));
    assertThat(store.get("fmv", "a")).isInstanceOf(Result.Found.class); // a is now the most recently used
    assertThat(store.put("fmv", "d", bytes(100))).isEqualTo(new Result.Written());

    assertThat(store.keysOf("fmv")).as("b went: the least recently used").containsExactly("c", "a", "d");
    assertThat(store.put("fmv", "c", bytes(301))).isEqualTo(new Result.Refused(Reason.TOO_LARGE,
        "the entry's 301 bytes are more than the limit of 300"));
    assertThat(store.keysOf("fmv")).as("the refused put changed nothing").containsExactly("c", "a", "d");
    assertThat(store.get("fmv", "b")).isEqualTo(new Result.Missing());
    assertThat(store.delete("fmv", "nothing")).isEqualTo(new Result.Written());
    assertThat(store.limit("fmv", 150)).isEqualTo(new Usage(1, 100, 150, false));
    assertThat(store.keysOf("fmv")).containsExactly("d");
    assertThat(store.usage("cot")).as("no plugin sees another's").isEqualTo(new Usage(0, 0, PluginCacheStore.DEFAULT_LIMIT, false));
    assertThat(store.limit("fmv", 0)).as("0 empties it").isEqualTo(new Usage(0, 0, 0, false));
    assertThat(store.published()).containsKeys("fmv", "cot");
  }

  @Test
  void theDevelopmentFreeBytesStandForTheDrives() {
    PluginCacheStore nearlyFull = PluginCacheStore.of(data, GIB - 1);
    assertThat(nearlyFull.put("fmv", "a", bytes(10))).isEqualTo(new Result.Refused(
        Reason.DRIVE_RESERVE, "the data folder's drive has less than " + GIB + " bytes free"));
    assertThat(nearlyFull.published().get("fmv").driveReserve()).isTrue();

    assertThat(PluginCacheStore.of(data, GIB).put("fmv", "a", bytes(10))).isEqualTo(new Result.Written());
  }

  @Test
  void aPutIsRefusedAtTheDrivesReserveFirstAndNothingIsRemovedForIt() {
    PluginCacheStore store = store(data);
    store.limit("fmv", 150);
    store.put("fmv", "a", bytes(100));
    free.set(GIB - 1);

    assertThat(store.put("fmv", "b", bytes(500))).as("the reserve before the size").isEqualTo(new Result.Refused(
        Reason.DRIVE_RESERVE, "the data folder's drive has less than " + GIB + " bytes free"));
    assertThat(store.usage("fmv")).isEqualTo(new Usage(1, 100, 150, true));
    assertThat(store.published().get("fmv").driveReserve()).isTrue();

    free.set(GIB);
    assertThat(store.put("fmv", "b", bytes(50))).isEqualTo(new Result.Written());
    assertThat(store.usage("fmv")).isEqualTo(new Usage(2, 150, 150, false));
  }

  @Test
  void theFilesTheLimitAndTheOrderOfUseSurviveARestartAndALostEntryIsMissing() throws Exception {
    PluginCacheStore first = store(data);
    first.limit("fmv", 1_000);
    first.put("fmv", "old", text("old tile"));
    first.put("fmv", "new", text("new tile"));
    first.put("fmv", "gone", text("lost"));
    first.put("fmv", "torn", text("torn tile"));
    Path folder = data.resolve("cache").resolve("p-fmv");
    Files.setLastModifiedTime(folder.resolve("e-old.bin"), FileTime.fromMillis(now.get() - 120_000));
    Files.setLastModifiedTime(folder.resolve("e-new.bin"), FileTime.fromMillis(now.get() - 60_000));
    Files.delete(folder.resolve("e-gone.bin"));
    Files.writeString(folder.resolve("e-torn.bin.tmp"), "a write that did not finish");
    assertThat(Files.readString(folder.resolve("limit"))).isEqualTo("1000");

    PluginCacheStore second = store(data);

    assertThat(second.usage("fmv").limit()).isEqualTo(1_000);
    assertThat(second.keysOf("fmv")).as("the files' times give the order of use").containsExactly("old", "new", "torn");
    assertThat(Files.exists(folder.resolve("e-torn.bin.tmp"))).isFalse();
    assertThat(second.get("fmv", "gone")).isEqualTo(new Result.Missing());
    Files.writeString(folder.resolve("e-torn.bin"), "torn");
    assertThat(second.get("fmv", "torn")).as("a file of another size reads as Missing").isEqualTo(new Result.Missing());
    assertThat(Files.exists(folder.resolve("e-torn.bin"))).as("and is removed").isFalse();
    assertThat(second.keysOf("fmv")).containsExactly("old", "new");

    now.addAndGet(PluginCacheStore.TOUCH_EVERY_MILLIS);
    assertThat(found(second.get("fmv", "old"))).isEqualTo("old tile");
    assertThat(Files.getLastModifiedTime(folder.resolve("e-old.bin")).toMillis()).as("a find older than a minute is written")
        .isEqualTo(now.get());
    assertThat(store(data).keysOf("fmv")).as("after the next restart, old is the most recently used").containsExactly("new", "old");
  }

  @Test
  void aLimitFileThatCannotBeReadGivesTheDefault() throws Exception {
    Path folder = data.resolve("cache").resolve("p-fmv");
    Files.createDirectories(folder);
    for (String bad : new String[] {"abc", "-5"}) {
      Files.writeString(folder.resolve("limit"), bad);
      assertThat(store(data).usage("fmv").limit()).as(bad).isEqualTo(PluginCacheStore.DEFAULT_LIMIT);
    }
  }

  @Test
  void entriesOfTheSameTimeComeInTheOrderOfTheirKeys() throws Exception {
    PluginCacheStore first = store(data);
    for (String key : new String[] {"c", "a", "b"}) {
      first.put("fmv", key, bytes(1));
      Files.setLastModifiedTime(data.resolve("cache").resolve("p-fmv").resolve("e-" + key + ".bin"), FileTime.fromMillis(now.get()));
    }

    assertThat(store(data).keysOf("fmv")).containsExactly("a", "b", "c");
  }

  @Test
  void aCacheOverItsLimitAtTheStartIsTrimmed() throws Exception {
    PluginCacheStore first = store(data);
    first.put("fmv", "a", bytes(100));
    first.put("fmv", "b", bytes(100));
    Path folder = data.resolve("cache").resolve("p-fmv");
    Files.writeString(folder.resolve("limit"), "150");
    Files.setLastModifiedTime(folder.resolve("e-a.bin"), FileTime.fromMillis(now.get() - 1_000));

    assertThat(store(data).usage("fmv")).isEqualTo(new Usage(1, 100, 150, false));
    assertThat(Files.exists(folder.resolve("e-a.bin"))).isFalse();
  }
}
