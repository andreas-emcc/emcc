package dev.emcc.ecore.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.json.ModelJson;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ADR-0076 (M12 C6): {@code data/release.json}. */
class ReleaseMarkerTest {

  private static final ModelJson JSON = new ModelJson();

  @TempDir
  Path data;

  @Test
  void aNewFolderGetsTheMarkerWithoutAPreviousRelease() throws Exception {
    assertThat(ReleaseMarker.update(data, new ReleaseMarker.Release("M12", null), JSON)).isNull();
    assertThat(JSON.parse(Files.readString(data.resolve(ReleaseMarker.FILE))).toString())
        .isEqualTo("{\"format\":\"emcc-release/1\",\"release\":\"M12\"}");
  }

  @Test
  void aNewerReleaseInTheMarkerIsReplacedAfterAWarning() {
    ReleaseMarker.update(data, new ReleaseMarker.Release("M13", "2027-02-01"), JSON);
    ReleaseMarker.Stored before = ReleaseMarker.update(data, new ReleaseMarker.Release("M12", "2026-12-20"), JSON);
    assertThat(before).isEqualTo(new ReleaseMarker.Stored("M13", null));
    assertThat(ReleaseMarker.read(data, JSON)).isEqualTo(new ReleaseMarker.Stored("M12", "M13"));
  }

  @Test
  void aMarkerThatCannotBeReadCountsAsNone() throws Exception {
    Files.writeString(data.resolve(ReleaseMarker.FILE), "{not json");
    assertThat(ReleaseMarker.read(data, JSON)).isNull();
    Files.writeString(data.resolve(ReleaseMarker.FILE), "{\"format\":\"emcc-release/2\",\"release\":\"M20\"}");
    assertThat(ReleaseMarker.read(data, JSON)).isNull();
    assertThat(ReleaseMarker.update(data, new ReleaseMarker.Release("M12", null), JSON)).isNull();
    assertThat(ReleaseMarker.read(data, JSON)).isEqualTo(new ReleaseMarker.Stored("M12", null));
  }

  @Test
  void comparesReleasesByMilestoneAndPointRelease() {
    assertThat(ReleaseMarker.newer("M13", "M12")).isTrue();
    assertThat(ReleaseMarker.newer("M12.1", "M12")).isTrue();
    assertThat(ReleaseMarker.newer("M12-RC3", "M12")).isFalse();
    assertThat(ReleaseMarker.newer("M9", "M12")).isFalse();
    assertThat(ReleaseMarker.newer("M10", "M9-RC1")).isTrue();
    assertThat(ReleaseMarker.newer("dev", "M12")).isFalse();
    assertThat(ReleaseMarker.newer("M13", "snapshot")).isFalse();
  }
}
