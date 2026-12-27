package dev.emcc.plugins.fmv.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.testkit.TestJson;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The announced vehicles and which get a link (M12's F5; brief section 16, functions 64 and 65). */
class VehicleLinksTest {

  static final Instant T0 = Instant.parse("2026-12-19T10:00:00Z");

  static UUID id(int n) {
    return UUID.fromString(String.format("0193a1f2-7c4e-7d10-9a3b-%012d", n));
  }

  static JsonObject item(String name, int port, boolean on) {
    return (JsonObject) TestJson.parse("{\"source\":\"mavlink\",\"name\":\"" + name + "\",\"port\":" + port + ",\"on\":" + on + "}");
  }

  @Test
  void anItemAnnouncesKeepsChangesAndWithdrawsAVehicle() {
    VehicleLinks v = new VehicleLinks();
    assertThat(v.onItem(id(1), item("Hawk 1", 5600, true), T0)).isEqualTo(VehicleLinks.Change.CHANGED);
    assertThat(v.onItem(id(1), item("Hawk 1", 5600, true), T0.plusSeconds(5))).isEqualTo(VehicleLinks.Change.KEPT);
    assertThat(v.get(id(1)).last()).isEqualTo(T0.plusSeconds(5));
    assertThat(v.onItem(id(1), item("Hawk 1", 5602, true), T0.plusSeconds(10))).isEqualTo(VehicleLinks.Change.CHANGED);
    assertThat(v.onItem(id(1), item("Hawk One", 5602, true), T0.plusSeconds(15))).isEqualTo(VehicleLinks.Change.CHANGED);
    assertThat(v.onItem(id(1), item("Hawk One", 5602, false), T0.plusSeconds(20))).isEqualTo(VehicleLinks.Change.CHANGED);
    assertThat(v.size()).isZero();
    assertThat(v.onItem(id(1), item("Hawk One", 5602, false), T0.plusSeconds(25))).as("a withdrawal of none").isEqualTo(VehicleLinks.Change.NONE);
  }

  @Test
  void theNamesAndTheChannelFollowTheVehicle() {
    VehicleLinks v = new VehicleLinks();
    v.onItem(id(1), item("Hawk 1", 5600, true), T0);
    VehicleLinks.Vehicle hawk = v.get(id(1));
    assertThat(hawk.displayName()).isEqualTo("Hawk 1 (vehicle)");
    assertThat(hawk.channelLink()).isEqualTo("vehicle-0193a1f2-7c4e-7d10-9a3b-000000000001").hasSize(44);
    assertThat(hawk.linkId()).isEqualTo("vehicle:0193a1f2-7c4e-7d10-9a3b-000000000001");
    v.onItem(id(2), item("x".repeat(128), 5601, true), T0);
    assertThat(v.get(id(2)).displayName()).as("a channel's name is at most 128").hasSize(128).endsWith(" (vehicle)");
  }

  @Test
  void aPayloadThatIsNotTheKindsIsRefused() {
    VehicleLinks v = new VehicleLinks();
    for (String bad : new String[] {"{\"name\":\"H\",\"port\":5600,\"on\":true}", "{\"source\":\"Mav Link\",\"name\":\"H\",\"port\":5600,\"on\":true}",
        "{\"source\":\"mavlink\",\"name\":\"\",\"port\":5600,\"on\":true}", "{\"source\":\"mavlink\",\"name\":\"H\",\"port\":80,\"on\":true}",
        "{\"source\":\"mavlink\",\"name\":\"H\",\"port\":70000,\"on\":true}", "{\"source\":\"mavlink\",\"name\":\"H\",\"port\":5600.5,\"on\":true}",
        "{\"source\":\"mavlink\",\"name\":\"H\",\"port\":5600}"}) {
      assertThatThrownBy(() -> v.onItem(id(1), (JsonObject) TestJson.parse(bad), T0)).as(bad).isInstanceOf(IllegalArgumentException.class);
    }
    assertThat(v.size()).isZero();
  }

  @Test
  void thirtySecondsOfSilenceDropAVehicleAndTwentyNineKeepIt() {
    VehicleLinks v = new VehicleLinks();
    v.onItem(id(1), item("Hawk 1", 5600, true), T0);
    assertThat(v.expire(T0.plus(Duration.ofMillis(29_999)))).isEmpty();
    assertThat(v.expire(T0.plusSeconds(30))).extracting(VehicleLinks.Vehicle::id).containsExactly(id(1));
    assertThat(v.size()).isZero();
  }

  @Test
  void theLinksAreTakenInTheOrderOfTheFirstItemsAndAPortGoesToTheFirst() {
    VehicleLinks v = new VehicleLinks();
    v.onItem(id(1), item("Hawk 1", 5600, true), T0);
    v.onItem(id(2), item("Kite 2", 5600, true), T0);
    v.onItem(id(3), item("Owl 3", 5700, true), T0);
    v.onItem(id(1), item("Hawk 1", 5600, true), T0.plusSeconds(5)); // a later item keeps the first place
    assertThat(v.place(Map.of())).extracting(VehicleLinks.Placed::refusal).containsExactly(null, "port 5600 in use by Hawk 1 (vehicle)", null);
    assertThat(v.place(Map.of(5700, "UAV North"))).extracting(VehicleLinks.Placed::refusal)
        .containsExactly(null, "port 5600 in use by Hawk 1 (vehicle)", "port 5700 in use by UAV North");
  }

  @Test
  void atMostEightLinksAndSixtyFourVehiclesKept() {
    VehicleLinks v = new VehicleLinks();
    for (int i = 1; i <= VehicleLinks.MAX_KEPT; i++) {
      assertThat(v.onItem(id(i), item("V" + i, 20000 + i, true), T0)).isEqualTo(VehicleLinks.Change.CHANGED);
    }
    assertThat(v.onItem(id(65), item("V65", 30000, true), T0)).isEqualTo(VehicleLinks.Change.NONE);
    assertThat(v.dropped()).isEqualTo(1);
    assertThat(v.onItem(id(1), item("V1", 20001, true), T0.plusSeconds(5))).as("a vehicle kept is still taken").isEqualTo(VehicleLinks.Change.KEPT);
    var placed = v.place(Map.of());
    assertThat(placed).hasSize(64);
    assertThat(placed.subList(0, 8)).allSatisfy(p -> assertThat(p.refusal()).isNull());
    assertThat(placed.subList(8, 64)).allSatisfy(p -> assertThat(p.refusal()).isEqualTo("more than 8 vehicle links"));
    v.onItem(id(3), item("V3", 20003, false), T0);
    assertThat(v.place(Map.of()).get(7).vehicle().id()).as("the ninth moves up").isEqualTo(id(9));
  }
}
