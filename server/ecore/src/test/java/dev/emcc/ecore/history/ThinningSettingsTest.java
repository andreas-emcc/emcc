package dev.emcc.ecore.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.ecore.history.ThinningSettings.Band;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The admin's settings for thinning and their checks (ADR-0073 points 4, 7 and 8). */
class ThinningSettingsTest {

  @Test
  void theDefaultsAreOnWithThreeBandsAtTwoForTwoHours() {
    ThinningSettings defaults = ThinningSettings.defaults(ZoneOffset.UTC);

    assertThat(defaults.enabled()).isTrue();
    assertThat(defaults.bands()).containsExactly(new Band(Duration.ofDays(1), Duration.ofSeconds(10)),
        new Band(Duration.ofDays(7), Duration.ofMinutes(1)), new Band(Duration.ofDays(30), Duration.ofMinutes(10)));
    assertThat(defaults.at()).isEqualTo(LocalTime.of(2, 0));
    assertThat(defaults.maxDuration()).isEqualTo(Duration.ofHours(2));
    assertThat(defaults.enabled(false).enabled()).isFalse();
  }

  @Test
  void theBandsAreReadAsAgeAndIntervalPairs() {
    assertThat(ThinningSettings.parseBands("1d:10s, 7d:1m ,30d:10m,365d:1h")).containsExactly(
        new Band(Duration.ofDays(1), Duration.ofSeconds(10)), new Band(Duration.ofDays(7), Duration.ofMinutes(1)),
        new Band(Duration.ofDays(30), Duration.ofMinutes(10)), new Band(Duration.ofDays(365), Duration.ofHours(1)));
    assertThat(ThinningSettings.parseBands("36h:90s").get(0).intervalSeconds()).isEqualTo(90);
    assertThat(ThinningSettings.parseBands("1d:1d").get(0).toString()).isEqualTo("1d:1d");
  }

  @Test
  void aBandThatIsNotWrittenAsAPairIsRefusedWithWhatIsWrong() {
    assertThatThrownBy(() -> ThinningSettings.parseBands("1d")).hasMessageContaining("age:interval").hasMessageContaining("\"1d\"");
    assertThatThrownBy(() -> ThinningSettings.parseBands("1d:10s,")).hasMessageContaining("age:interval");
    assertThatThrownBy(() -> ThinningSettings.parseBands("")).hasMessageContaining("age:interval");
    assertThatThrownBy(() -> ThinningSettings.parseBands("1d:10")).hasMessageContaining("s, m, h or d").hasMessageContaining("\"10\"");
    assertThatThrownBy(() -> ThinningSettings.parseBands("1 day:10s")).hasMessageContaining("s, m, h or d");
    assertThatThrownBy(() -> ThinningSettings.parseBands("-1d:10s")).hasMessageContaining("s, m, h or d");
    assertThatThrownBy(() -> ThinningSettings.parseBands("1d:1.5s")).hasMessageContaining("s, m, h or d");
  }

  @Test
  void anAgeIsFromOneDayAndAnIntervalFromOneSecondToOneDay() {
    assertThatThrownBy(() -> ThinningSettings.parseBands("23h:10s")).hasMessageContaining("at least 1 day").hasMessageContaining("23h");
    assertThatThrownBy(() -> ThinningSettings.parseBands("1d:0s")).hasMessageContaining("from 1 s to 1 day");
    assertThatThrownBy(() -> ThinningSettings.parseBands("3d:25h")).hasMessageContaining("from 1 s to 1 day").hasMessageContaining("25h");
    assertThatThrownBy(() -> new Band(Duration.ofDays(1), Duration.ofMillis(1500))).hasMessageContaining("whole seconds");
    assertThat(ThinningSettings.parseBands("1d:1s,2d:1d")).hasSize(2);
  }

  @Test
  void atMostEightBandsWithAgesAndIntervalsBothRising() {
    assertThatThrownBy(() -> settings("1d:10s,7d:10s")).hasMessageContaining("must both rise").hasMessageContaining("7d:10s follows 1d:10s");
    assertThatThrownBy(() -> settings("7d:10s,1d:1m")).hasMessageContaining("must both rise");
    assertThatThrownBy(() -> settings("1d:1m,7d:10s")).hasMessageContaining("must both rise");
    assertThatThrownBy(() -> settings("1d:10s,1d:1m")).hasMessageContaining("must both rise");
    List<String> nine = new ArrayList<>();
    for (int i = 1; i <= 9; i++) {
      nine.add(i + "d:" + i + "s");
    }
    assertThatThrownBy(() -> settings(String.join(",", nine))).hasMessageContaining("1 to 8 bands").hasMessageContaining("9");
    assertThat(settings(String.join(",", nine.subList(0, 8))).bands()).hasSize(8);
    assertThatThrownBy(() -> new ThinningSettings(true, List.of(), LocalTime.of(2, 0), Duration.ofHours(2), ZoneOffset.UTC))
        .hasMessageContaining("1 to 8 bands");
  }

  @Test
  void theTimeOfDayAndTheLongestRunAreChecked() {
    assertThat(ThinningSettings.parseAt("02:00")).isEqualTo(LocalTime.of(2, 0));
    assertThat(ThinningSettings.parseAt("23:59")).isEqualTo(LocalTime.of(23, 59));
    assertThatThrownBy(() -> ThinningSettings.parseAt("2:00")).hasMessageContaining("HH:mm");
    assertThatThrownBy(() -> ThinningSettings.parseAt("24:00")).hasMessageContaining("HH:mm");
    assertThatThrownBy(() -> ThinningSettings.parseAt("02:60")).hasMessageContaining("HH:mm");
    assertThatThrownBy(() -> ThinningSettings.parseAt("2 am")).hasMessageContaining("HH:mm").hasMessageContaining("\"2 am\"");
    assertThatThrownBy(() -> new ThinningSettings(true, ThinningSettings.parseBands("1d:10s"), LocalTime.of(2, 0), Duration.ofSeconds(59),
        ZoneOffset.UTC)).hasMessageContaining("from 1 minute to 1 day");
    assertThatThrownBy(() -> new ThinningSettings(true, ThinningSettings.parseBands("1d:10s"), LocalTime.of(2, 0), Duration.ofHours(25),
        ZoneOffset.UTC)).hasMessageContaining("from 1 minute to 1 day").hasMessageContaining("25h");
  }

  private static ThinningSettings settings(String bands) {
    return new ThinningSettings(true, ThinningSettings.parseBands(bands), LocalTime.of(2, 0), Duration.ofHours(2), ZoneOffset.UTC);
  }
}
