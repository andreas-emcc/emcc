package dev.emcc.app;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * The system's time plus an offset a test moves forward instead of sleeping (the review's TEST-6). It still runs, so what
 * the real time stamps (an IAM's tokens) and what this clock judges stay comparable.
 */
final class SkippingClock extends Clock {

  private volatile Duration skipped = Duration.ZERO;

  void skip(Duration d) {
    skipped = skipped.plus(d);
  }

  void reset() {
    skipped = Duration.ZERO;
  }

  @Override
  public ZoneId getZone() {
    return ZoneOffset.UTC;
  }

  @Override
  public Clock withZone(ZoneId zone) {
    return this;
  }

  @Override
  public Instant instant() {
    return Instant.now().plus(skipped);
  }
}
