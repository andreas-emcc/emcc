package dev.emcc.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.ecore.history.ThinningSettings;
import dev.emcc.ecore.persistence.PictureStoreChoice;
import dev.emcc.ecore.persistence.PostgresSettings;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** {@code emc2.history.thinning.*} (ADR-0073 points 1, 4, 7 and 8). */
class HistoryPropertiesTest {

  private static final ZoneId ZONE = ZoneId.of("Europe/Stockholm");
  private static final PictureStoreChoice POSTGRESQL =
      PictureStoreChoice.postgres(new PostgresSettings("127.0.0.1", 15434, "emcc", "emcc", "not-a-real-password", "emcc"));

  @Test
  void withNothingSetThinningIsOnWithTheDefaults() {
    ThinningSettings settings = new HistoryProperties(null, null, null, null).settings(ZONE);

    assertThat(settings).isEqualTo(ThinningSettings.defaults(ZONE));
    assertThat(settings.enabled()).isTrue();
    assertThat(settings.zone()).isEqualTo(ZONE);
    assertThat(new HistoryProperties(null, " ", " ", null).settings(ZONE)).isEqualTo(ThinningSettings.defaults(ZONE));
  }

  @Test
  void anAdminsValuesAreTaken() {
    ThinningSettings settings = new HistoryProperties(false, "2d:30s, 14d:5m,365d:1h", "23:30", Duration.ofMinutes(45)).settings(ZoneOffset.UTC);

    assertThat(settings.enabled()).isFalse();
    assertThat(settings.bands()).isEqualTo(ThinningSettings.parseBands("2d:30s,14d:5m,365d:1h"));
    assertThat(settings.at()).isEqualTo(LocalTime.of(23, 30));
    assertThat(settings.maxDuration()).isEqualTo(Duration.ofMinutes(45));
  }

  @Test
  void aWrongValueStopsTheStartNamingItsKey() {
    assertThatThrownBy(() -> new HistoryProperties(null, "1d:10s,7d:5s", null, null).settings(ZONE))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("emc2.history.thinning.bands").hasMessageContaining("must both rise");
    assertThatThrownBy(() -> new HistoryProperties(null, "12h:10s", null, null).settings(ZONE))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("emc2.history.thinning.bands").hasMessageContaining("at least 1 day");
    assertThatThrownBy(() -> new HistoryProperties(null, "weekly", null, null).settings(ZONE))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("emc2.history.thinning.bands");
    assertThatThrownBy(() -> new HistoryProperties(null, null, "2", null).settings(ZONE))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("emc2.history.thinning.at").hasMessageContaining("HH:mm");
    assertThatThrownBy(() -> new HistoryProperties(null, null, null, Duration.ofSeconds(30)).settings(ZONE))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("emc2.history.thinning.max-duration");
    assertThatThrownBy(() -> new HistoryProperties(null, null, null, Duration.ofHours(30)).settings(ZONE))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("emc2.history.thinning.max-duration");
  }

  @Test
  void withTheFileStoreTheSettingsAreIgnoredEvenWhenWrong() {
    HistoryProperties wrong = new HistoryProperties(false, "nonsense", "25:00", Duration.ZERO);

    assertThat(wrong.anySet()).isTrue();
    assertThat(new HistoryProperties(null, null, null, null).anySet()).isFalse();
    assertThat(ECoreLifecycle.thinning(wrong, PictureStoreChoice.FILES)).isEqualTo(ThinningSettings.defaults(ZoneId.systemDefault()));
    assertThatThrownBy(() -> ECoreLifecycle.thinning(wrong, POSTGRESQL)).isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("emc2.history.thinning.bands");
    assertThat(ECoreLifecycle.thinning(new HistoryProperties(false, null, null, null), POSTGRESQL).enabled()).isFalse();
  }
}
