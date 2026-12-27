package dev.emcc.plugins.mavlink;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.channel.ChannelId;
import dev.emcc.sdk.channel.ChannelInfo;
import dev.emcc.sdk.channel.ChannelSpec;
import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.TestJson;
import java.net.DatagramSocket;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A vehicle's video link announced to {@code fmv} (the brief, section 10; M12's M2): acceptance
 * criteria 42 to 44 against the test kit's channels. Criterion 45 is live, with {@code fmv}'s F5.
 */
class VideoAnnouncementTest {

  static final String KIND = "fmv.vehicle-video";
  static final ChannelId FMV = new ChannelId("fmv", "vehicle-video");

  /** {@code fmv}'s channel as its brief's section 16 function 63 offers it. */
  static ChannelInfo fmvChannel() {
    return ChannelInfo.of("fmv", ChannelSpec.of("vehicle-video", "Vehicle video", "fmv-vehicle-video").declaredKinds(Set.of(KIND)).kinds(Set.of()));
  }

  /** The kind's payload schema, as {@code fmv}'s brief section 16 function 62 gives it (its manifest has it from F5). */
  static JsonObject schema() {
    return (JsonObject) TestJson.parse("""
        { "type": "object", "additionalProperties": false,
          "required": ["source", "name", "port", "on"],
          "properties": {
            "source": { "type": "string", "pattern": "^[a-z][a-z0-9]*(-[a-z0-9]+)*$", "maxLength": 64 },
            "name": { "type": "string", "minLength": 1, "maxLength": 128 },
            "port": { "type": "integer", "minimum": 1024, "maximum": 65535 },
            "on": { "type": "boolean" } } }""");
  }

  static String id(int n) {
    return "0193a1b2-c3d4-7e5f-8a9b-0000000000%02d".formatted(n);
  }

  static String vehicle(int n, String name, String videoUri, boolean camera) {
    return """
        {"id": "%s", "name": "%s", "systemId": %d, "home": {"longitude": 17.30, "latitude": 62.40, "height": 10},
         "camera": {"on": %b, "videoUri": "%s"}}""".formatted(id(n), name, n, camera, videoUri);
  }

  /** Criterion 42's eight vehicles: four announced, four not. */
  static final List<String> EIGHT = List.of(
      vehicle(1, "Hawk 1", "5600", true),
      vehicle(2, "Hawk 2", "udp://127.0.0.1:5601", true),
      vehicle(3, "Hawk 3", "mpegts://0.0.0.0:5602", true),
      vehicle(4, "Hawk 4", "LOCALHOST:5603", true),
      vehicle(5, "Owl 5", "udp://10.0.0.7:5600", true),
      vehicle(6, "Owl 6", "5600x", true),
      vehicle(7, "Owl 7", "80", true),
      vehicle(8, "Owl 8", "", true));

  private final DatagramSocket controller = Rig.controllerSocket();
  private final int listen = Rig.freeUdpPort();

  private JsonObject settings(List<String> vehicles) {
    return Rig.udpLink(listen, controller.getLocalPort(), String.join(",\n", vehicles));
  }

  private Rig rig(List<String> vehicles, boolean fmv) {
    FakePluginContext ctx = Rig.builder(settings(vehicles), true).build();
    ctx.channels().declare(KIND, schema());
    if (fmv) {
      ctx.channels().addOther(fmvChannel());
    }
    return new Rig(ctx, controller).started();
  }

  private static List<DeclaredItem> sent(Rig rig) {
    return rig.ctx.channels().sentDeclared(FMV);
  }

  private static JsonObject payload(String name, int port, boolean on) {
    return JsonObject.builder().put("source", JsonString.of("mavlink")).put("name", JsonString.of(name)).put("port", JsonNumber.of(port))
        .put("on", JsonBoolean.of(on)).build();
  }

  private static List<String> on(List<DeclaredItem> items, boolean on) {
    return items.stream().filter(i -> i.payload().get("on").equals(JsonBoolean.of(on))).map(i -> ((JsonString) i.payload().get("name")).value()).toList();
  }

  @Test
  void criterion42_theVehiclesWhoseVideoIsAPortHereAreAnnouncedOnceAtTheStart() {
    try (Rig rig = rig(EIGHT, true)) {
      List<DeclaredItem> items = sent(rig);
      assertThat(items).extracting(DeclaredItem::id).containsExactly(
          UUID.fromString(id(1)), UUID.fromString(id(2)), UUID.fromString(id(3)), UUID.fromString(id(4)));
      assertThat(items).extracting(DeclaredItem::payload).containsExactly(
          payload("Hawk 1", 5600, true), payload("Hawk 2", 5601, true), payload("Hawk 3", 5602, true), payload("Hawk 4", 5603, true));
      SecurityLabel label = rig.ctx.defaultLabel();
      assertThat(items).extracting(DeclaredItem::label).containsOnly(label); // no label set: the server's default (the vehicle's)
      Map<String, String> details = rig.ctx.connectionTask("qgc-1").details();
      assertThat(details).containsEntry("video Hawk 1", "announced to fmv at 127.0.0.1:5600")
          .containsEntry("video Hawk 2", "announced to fmv at 127.0.0.1:5601")
          .containsEntry("video Hawk 3", "announced to fmv at 127.0.0.1:5602")
          .containsEntry("video Hawk 4", "announced to fmv at 127.0.0.1:5603")
          .containsEntry("video Owl 5", "not announced (another host: 10.0.0.7)")
          .containsEntry("video Owl 6", "not announced (no port in videoUri)")
          .containsEntry("video Owl 7", "video port 80 below 1024: not announced")
          .containsEntry("video Owl 8", "not announced (no videoUri)");
    }
  }

  @Test
  void criterion43_repeatedEvery5SecondsAndWithdrawnOnceWhenTheCameraGoesOffTheVehicleGoesOrThePluginStops() {
    List<String> four = EIGHT.subList(0, 4);
    try (Rig rig = rig(four, true)) {
      assertThat(sent(rig)).hasSize(4);
      rig.seconds(4.9);
      assertThat(sent(rig)).as("not yet").hasSize(4);
      rig.seconds(0.1);
      assertThat(on(sent(rig).subList(4, sent(rig).size()), true)).containsExactly("Hawk 1", "Hawk 2", "Hawk 3", "Hawk 4");

      // Hawk 1's camera off: one withdrawal, then no more of it.
      rig.ctx.changeSettings(settings(List.of(vehicle(1, "Hawk 1", "5600", false), four.get(1), four.get(2), four.get(3))));
      rig.settle();
      List<DeclaredItem> after = sent(rig).subList(8, sent(rig).size());
      assertThat(after).hasSize(1);
      assertThat(after.getFirst().payload()).isEqualTo(payload("Hawk 1", 5600, false));
      assertThat(rig.ctx.connectionTask("qgc-1").details()).containsEntry("video Hawk 1", "not announced (camera off)");
      rig.seconds(5);
      List<DeclaredItem> repeat = sent(rig).subList(9, sent(rig).size());
      assertThat(on(repeat, true)).containsExactly("Hawk 2", "Hawk 3", "Hawk 4");
      assertThat(on(repeat, false)).isEmpty();

      // Hawk 2 removed: one withdrawal.
      int before = sent(rig).size();
      rig.ctx.changeSettings(settings(List.of(vehicle(1, "Hawk 1", "5600", false), four.get(2), four.get(3))));
      rig.settle();
      List<DeclaredItem> removed = sent(rig).subList(before, sent(rig).size());
      assertThat(removed).extracting(DeclaredItem::payload).containsExactly(payload("Hawk 2", 5601, false));

      // A new port goes at once.
      before = sent(rig).size();
      rig.ctx.changeSettings(settings(List.of(vehicle(1, "Hawk 1", "5600", false), vehicle(3, "Hawk 3", "5612", true), four.get(3))));
      rig.settle();
      assertThat(sent(rig).subList(before, sent(rig).size())).extracting(DeclaredItem::payload).containsExactly(payload("Hawk 3", 5612, true));

      // The plugin stops: Hawk 3 and Hawk 4 are withdrawn.
      before = sent(rig).size();
      rig.plugin.stop();
      assertThat(sent(rig).subList(before, sent(rig).size())).extracting(DeclaredItem::payload)
          .containsExactly(payload("Hawk 3", 5612, false), payload("Hawk 4", 5603, false));
    }
  }

  @Test
  void criterion43_aDisabledLinkWithdrawsItsVehicles() {
    try (Rig rig = rig(EIGHT.subList(0, 2), true)) {
      String disabled = TestJson.write(settings(EIGHT.subList(0, 2))).replace("\"name\": \"qgc-1\"", "\"name\": \"qgc-1\", \"enabled\": false")
          .replace("\"name\":\"qgc-1\"", "\"name\":\"qgc-1\",\"enabled\":false");
      rig.ctx.changeSettings((JsonObject) TestJson.parse(disabled));
      rig.settle();
      assertThat(on(sent(rig), false)).containsExactly("Hawk 1", "Hawk 2");
      rig.seconds(6);
      assertThat(sent(rig)).as("nothing more").hasSize(4);
    }
  }

  @Test
  void criterion44_withoutFmvNothingIsSentAndTheVehiclesAreAnnouncedWhenItsChannelAppears() {
    try (Rig rig = rig(EIGHT.subList(0, 2), false)) {
      rig.seconds(6);
      assertThat(sent(rig)).isEmpty();
      assertThat(rig.vehicles()).hasSize(2); // they fly as before
      assertThat(rig.ctx.connectionTask("qgc-1").details()).containsEntry("video Hawk 1", "not announced (no fmv channel)");
      rig.ctx.channels().addOther(fmvChannel());
      rig.settle();
      assertThat(on(sent(rig), true)).containsExactly("Hawk 1", "Hawk 2");
      assertThat(rig.ctx.connectionTask("qgc-1").details()).containsEntry("video Hawk 1", "announced to fmv at 127.0.0.1:5600");
    }
  }
}
