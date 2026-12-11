package dev.emcc.sdk.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** SDK 1.12.0 (CR-0061 part 1): UUID version 7 as RFC 9562 section 5.7 gives it. */
class IdsTest {

  /** RFC 9562 appendix A.6's time, Tuesday, February 22, 2022 2:22:22.00 PM GMT-05:00. */
  private static final long RFC_MILLIS = 0x017F22E279B0L;

  @Test
  void holdsTheTimeTheVersionAndTheVariant() {
    UUID id = Ids.uuidV7(RFC_MILLIS);
    assertThat(id.toString()).as("the RFC example's first 48 bits and the version").startsWith("017f22e2-79b0-7");
    assertThat(id.version()).isEqualTo(7);
    assertThat(id.variant()).as("the variant 10").isEqualTo(2);
    assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(RFC_MILLIS);
  }

  @Test
  void theCurrentTimeIsNow() {
    long before = System.currentTimeMillis();
    UUID id = Ids.uuidV7();
    long after = System.currentTimeMillis();
    assertThat(id.getMostSignificantBits() >>> 16).isBetween(before, after);
    assertThat(id.version()).isEqualTo(7);
  }

  @Test
  void laterMillisecondsSortLater() {
    UUID earlier = Ids.uuidV7(RFC_MILLIS);
    UUID later = Ids.uuidV7(RFC_MILLIS + 1);
    assertThat(earlier.toString()).as("as text, as the store's indexes see them").isLessThan(later.toString());
  }

  @Test
  void theRandomBitsDiffer() {
    var ids = new HashSet<UUID>();
    for (int i = 0; i < 10_000; i++) {
      ids.add(Ids.uuidV7(RFC_MILLIS));
    }
    assertThat(ids).as("the same millisecond, 74 random bits").hasSize(10_000);
  }

  @Test
  void theEdgesOfTheRangeAreAcceptedAndBeyondThemNot() {
    assertThat(Ids.uuidV7(0).getMostSignificantBits() >>> 16).isZero();
    assertThat(Ids.uuidV7(Ids.MAX_EPOCH_MILLIS).getMostSignificantBits() >>> 16).isEqualTo(Ids.MAX_EPOCH_MILLIS);
    assertThatThrownBy(() -> Ids.uuidV7(-1)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Ids.uuidV7(Ids.MAX_EPOCH_MILLIS + 1)).isInstanceOf(IllegalArgumentException.class);
  }
}
