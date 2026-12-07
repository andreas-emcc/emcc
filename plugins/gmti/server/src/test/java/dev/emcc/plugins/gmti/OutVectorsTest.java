package dev.emcc.plugins.gmti;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.plugins.gmti.format.Edition;
import dev.emcc.plugins.gmti.in.LabelRule;
import dev.emcc.plugins.gmti.out.Sender;
import dev.emcc.sdk.ClassificationLimit;
import dev.emcc.sdk.Classifications;
import dev.emcc.sdk.channel.ChannelItem;
import dev.emcc.sdk.geo.Geodesy;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.Extensions;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Modifiers;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import dev.emcc.sdk.model.TimeAttributes;
import dev.emcc.sdk.testkit.TestJson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * M10, output conformance: what an out link sends for one made-up scene, byte for byte, in both editions. The
 * bytes are {@code check/out-vectors.json}, which {@code check/strict4607.test.mjs} reads with the strict
 * decoder, written from the standard's tables apart from this codec. So a mistake the Java encoder and its
 * own decoder share cannot hide: this test pins the bytes, that one says they are STANAG 4607.
 *
 * <p>The scene is synthetic: a radar south of the equator and west of Greenwich (latitude ≠ longitude,
 * both negative), with a mission, a moving and a still target. When the output changes on purpose, copy
 * {@code target/out-vectors.actual.json}, which this test writes, over the file, and let the strict decoder
 * judge it.
 */
class OutVectorsTest {

  private static final Instant START = Instant.parse("2026-01-12T10:00:00Z");
  private static final UUID SENSOR = UUID.fromString("0123abcd-0000-0000-0000-000000000002");
  private static final SecurityLabel UNCLASSIFIED = SecurityLabel.of("NATO", "UNCLASSIFIED");

  /** The packets of three dwells: one with two targets, the revisit's last without any, the next revisit's first. */
  static List<String> packets(Edition edition) {
    var settings = new Sender.Settings("XN", true, 120, Sender.UDP_PACKET, UNCLASSIFIED, new ClassificationLimit("NATO", "COSMIC TOP SECRET"),
        LabelRule.NATO, true, edition);
    var sender = new Sender(settings, Classifications.nato(), START);
    Position ground = Position.of(-43.1729, -22.9068);
    Position radar = Position.of(-43.1729, -22.9068, 1_234.5);
    var about = new ChannelItem.Sensor("Radar 1", "ATO-1", Duration.ofSeconds(10), 20.0, 50.0, 1.5, 0.9, 45.0, 120.0);
    var area = new Geometry.ArcBand(ground, 20_000, 60_000, 200, 230);
    Position near = Geodesy.direct(ground, 210, 40_000);
    // Heading 30°, straight back towards the radar: its radial speed is -15 m/s
    var moving = detection(Position.of(near.longitude(), near.latitude(), 12.0), 15.0, 30.0);
    var still = detection(Geodesy.direct(ground, 220, 50_000), null, null);
    var reports = List.of(
        new ChannelItem.SensorReport(SENSOR, radar, START.plusMillis(250), area, List.of(moving, still), about)
            .withSequence(new ChannelItem.SensorReport.Sequence(3, 0, false)),
        new ChannelItem.SensorReport(SENSOR, radar, START.plusMillis(450), area, List.of(), about)
            .withSequence(new ChannelItem.SensorReport.Sequence(3, 1, true)),
        new ChannelItem.SensorReport(SENSOR, radar, START.plusMillis(10_250), area, List.of(), about)
            .withSequence(new ChannelItem.SensorReport.Sequence(4, 0, false)));
    var hex = new ArrayList<String>();
    for (ChannelItem.SensorReport report : reports) {
      sender.dwell(report).packets().forEach(p -> hex.add(HexFormat.of().withUpperCase().formatHex(p)));
    }
    return hex;
  }

  /** A wheeled vehicle at {@code at}, moving when it has a speed and a direction. */
  private static ChannelItem.Detection detection(Position at, @Nullable Double speed, @Nullable Double direction) {
    Modifiers.Builder m = Modifiers.builder();
    if (speed != null && direction != null) {
      m.speed(speed).direction(direction);
    }
    var content = new MapObjectContent(MapObjectContent.SYMBOL, MapObjectContent.GENERAL, "manual", new TimeAttributes(START, null, null),
        new UUID(0, 7), new Geometry.Point(at), new Symbol(SymbolStandard.APP_6D, "10061500310000000000", m.build()), null, null, UNCLASSIFIED,
        Extensions.empty());
    return new ChannelItem.Detection(new UUID(0, 8), content);
  }

  @Test
  void m10_theBytesOfBothEditionsAreTheOnesTheStrictDecoderJudges() throws IOException {
    var actual = new StringBuilder("{\n  \"cases\": [\n");
    for (Edition edition : Edition.values()) {
      actual.append("    { \"edition\": \"").append(edition.setting()).append("\", \"packets\": [\n      \"")
          .append(String.join("\",\n      \"", packets(edition))).append("\"\n    ] }").append(edition == Edition.EDITION_4 ? "\n" : ",\n");
    }
    actual.append("  ]\n}\n");
    Path out = Manifest.PLUGIN_FOLDER.resolve("server/target/out-vectors.actual.json");
    Files.createDirectories(out.getParent());
    Files.writeString(out, actual);

    JsonObject file = (JsonObject) TestJson.parse(Files.readString(Manifest.PLUGIN_FOLDER.resolve("check/out-vectors.json")));
    JsonArray cases = (JsonArray) file.get("cases");
    assertThat(cases.values()).hasSize(Edition.values().length);
    for (JsonValue c : cases.values()) {
      JsonObject one = (JsonObject) c;
      Edition edition = Edition.of(one.getString("edition"));
      assertThat(edition).isNotNull();
      List<String> expected = ((JsonArray) one.get("packets")).values().stream().map(v -> ((JsonString) v).value()).toList();
      assertThat(packets(edition)).as("%s: the packets sent, as check/out-vectors.json has them", edition.setting()).isEqualTo(expected);
    }
  }
}
