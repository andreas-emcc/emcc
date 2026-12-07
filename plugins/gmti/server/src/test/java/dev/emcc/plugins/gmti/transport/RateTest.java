package dev.emcc.plugins.gmti.transport;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The status's rates (M10, N4; PCA-simulator's note, L5): the first minute says so, and a minute is exactly 60 s. */
class RateTest {

  @Test
  void m10n4_theFirstMinuteIsTheTotalSoFar_andSaysSo() {
    var rate = new Rate();
    assertThat(rate.period()).as("before the first sample").isEqualTo("in 1 s");
    assertThat(rate.count(5)).isEqualTo(5);
    long total = 0;
    for (int second = 1; second <= 9; second++) {
      total += 10;
      rate.sample(total);
    }
    assertThat(rate.fullMinute()).isFalse();
    assertThat(rate.count(total + 1)).as("the total so far, the live one").isEqualTo(91);
    assertThat(rate.period()).isEqualTo("in 9 s");
    for (int second = 10; second <= 60; second++) {
      total += 10;
      rate.sample(total);
    }
    assertThat(rate.period()).as("60 samples: still the first minute").isEqualTo("in 60 s");
    assertThat(rate.count(total)).isEqualTo(600);
  }

  @Test
  void m10n4_afterAMinute_exactlyTheLastSixtySeconds_notSixtyToSixtyOne() {
    // PCA-simulator's reading at 10 dwells a second: 610 between two samples, as the live total ran up to a second ahead.
    var rate = new Rate();
    long total = 0;
    for (int second = 1; second <= 200; second++) {
      total += 10;
      rate.sample(total);
      if (second > 60) {
        assertThat(rate.period()).isEqualTo("a minute");
        assertThat(rate.count(total + 9)).as("second %d: what came since the newest sample waits for the next", second).isEqualTo(600);
      }
    }
  }

  @Test
  void m10n4_aQuietMinuteIsZero() {
    var rate = new Rate();
    for (int second = 1; second <= 61; second++) {
      rate.sample(second <= 30 ? second : 30);
    }
    assertThat(rate.count(30)).as("29 between the samples at 1 s and 61 s").isEqualTo(29);
    for (int second = 62; second <= 122; second++) {
      rate.sample(30);
    }
    assertThat(rate.count(30)).isZero();
  }
}
