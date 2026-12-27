package dev.emcc.ecore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.persistence.DataFolderLock;
import dev.emcc.ecore.persistence.ReleaseMarker;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ADR-0076 (M12 C6): ECore's lock on its data folder and the release marker it writes there. */
class ECoreDataFolderTest {

  private static final ModelJson JSON = new ModelJson();

  @TempDir
  Path data;

  private ECoreConfig config(String release) {
    return ECoreConfig.defaults().dataDirectory(data).release(new ReleaseMarker.Release(release, "2026-12-12"));
  }

  @Test
  void aSecondECoreOnTheSameDataFolderIsRefusedAndTheFolderIsFreeAfterTheStop() {
    try (ECore first = new ECore(config("M12"))) {
      first.start();
      assertThat(DataFolderLock.isHeld(data)).isTrue();
      ECore second = new ECore(config("M12"));
      assertThatThrownBy(second::start).isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Another emcc runs on the data folder").hasMessageContaining(DataFolderLock.FILE);
      assertThat(second.state()).isEqualTo(ECore.State.STOPPED);
      assertThat(first.state()).isEqualTo(ECore.State.RUNNING);
    }
    assertThat(DataFolderLock.isHeld(data)).isFalse();
    try (ECore again = new ECore(config("M12"))) {
      again.start(); // the file left behind holds nothing
      assertThat(again.state()).isEqualTo(ECore.State.RUNNING);
    }
  }

  @Test
  void theMarkerNamesTheReleaseThatRanAndTheOneBefore() throws Exception {
    try (ECore core = new ECore(config("M11"))) {
      core.start();
    }
    assertThat(ReleaseMarker.read(data, JSON)).isEqualTo(new ReleaseMarker.Stored("M11", null));
    try (ECore core = new ECore(config("M12"))) {
      core.start();
    }
    assertThat(ReleaseMarker.read(data, JSON)).isEqualTo(new ReleaseMarker.Stored("M12", "M11"));
    String text = Files.readString(data.resolve(ReleaseMarker.FILE));
    try (ECore core = new ECore(config("M12"))) {
      core.start(); // the same release: the marker stays as it is
    }
    assertThat(Files.readString(data.resolve(ReleaseMarker.FILE))).isEqualTo(text);
    assertThat(JSON.parse(text).get("date").asString()).isEqualTo("2026-12-12");
  }

  @Test
  void withoutAReleaseNoMarkerIsWrittenButTheFolderIsStillLocked() {
    try (ECore core = new ECore(ECoreConfig.defaults().dataDirectory(data))) {
      core.start();
      assertThat(DataFolderLock.isHeld(data)).isTrue();
    }
    assertThat(data.resolve(ReleaseMarker.FILE)).doesNotExist();
  }
}
