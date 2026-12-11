package dev.emcc.plugins.mavlink.codec;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The brief's acceptance criterion 3: frames that QGroundControl 5.1.5 sent to a mavlink link when it
 * connected (recorded once in K1's live check, 2026-12-07, by a loopback relay; one datagram a line, in
 * hex) decode to the expected messages. Neither codec wrote them.
 */
class RecordedFramesTest {

  @Test
  void criterion3_qgroundControlsFramesDecode() throws IOException {
    List<String> lines;
    try (InputStream in = RecordedFramesTest.class.getResourceAsStream("/recorded/qgroundcontrol-5.1.5-connect.hex")) {
      lines = new String(in.readAllBytes(), StandardCharsets.US_ASCII).lines().filter(l -> !l.isBlank()).toList();
    }
    var found = new CodecTest.Found();
    var parser = new FrameParser();
    for (String line : lines) {
      byte[] datagram = HexFormat.of().parseHex(line.strip());
      parser.datagram(datagram, 0, datagram.length, found);
    }
    // SYSTEM_TIME (2) is no message of the brief's: dropped as unknown, its CRC not checkable.
    assertThat(found.drops.keySet()).containsOnly(Drop.UNKNOWN_MESSAGE);
    assertThat(found.frames).allSatisfy(f -> {
      assertThat(f.system()).isEqualTo(255);
      assertThat(f.component()).isEqualTo(190);
      assertThat(f.signature()).isNull();
    });
    Map<String, Long> byName = found.frames.stream().collect(Collectors.groupingBy(f -> f.message().def().name(), Collectors.counting()));
    assertThat(byName).containsKeys("HEARTBEAT", "COMMAND_LONG", "PARAM_REQUEST_READ", "PARAM_REQUEST_LIST", "MISSION_REQUEST_LIST", "MISSION_ACK");
    MavMessage heartbeat = first(found, "HEARTBEAT");
    assertThat(heartbeat.integer("type")).isEqualTo(Mav.TYPE_GCS);
    assertThat(heartbeat.integer("mavlink_version")).isEqualTo(3);
    MavMessage hash = first(found, "PARAM_REQUEST_READ");
    assertThat(hash.text("param_id")).isEqualTo("_HASH_CHECK");
    assertThat(hash.integer("param_index")).isEqualTo(-1);
    assertThat(found.frames.stream().map(Frame::message).filter(m -> m.def() == Messages.COMMAND_LONG)
        .map(m -> (int) m.integer("command") + ":" + (int) m.real("param1")))
        .contains(Mav.CMD_REQUEST_MESSAGE + ":" + Messages.AUTOPILOT_VERSION.id(), Mav.CMD_REQUEST_MESSAGE + ":" + Messages.GIMBAL_MANAGER_INFORMATION.id());
    assertThat(first(found, "MISSION_REQUEST_LIST").integer("target_system")).isEqualTo(1);
  }

  private static MavMessage first(CodecTest.Found found, String name) {
    Function<Frame, MavMessage> m = Frame::message;
    return found.frames.stream().map(m).filter(x -> x.def().name().equals(name)).findFirst().orElseThrow();
  }
}
