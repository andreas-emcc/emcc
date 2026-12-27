package dev.emcc.plugins.mavlink.codec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** The brief's acceptance criteria 1, 2 and 4 for the codec, and the signature's layout (26, with K4). */
class CodecTest {

  /** Collects what a parser found. */
  static final class Found implements FrameParser.Sink {
    final List<Frame> frames = new ArrayList<>();
    final Map<Drop, Integer> drops = new EnumMap<>(Drop.class);

    @Override
    public void frame(Frame frame) {
      frames.add(frame);
    }

    @Override
    public void dropped(Drop why) {
      drops.merge(why, 1, Integer::sum);
    }

    int count(Drop why) {
      return drops.getOrDefault(why, 0);
    }
  }

  /** A message with every field set to a value that differs per field, the last byte non-zero. */
  static MavMessage filled(MessageDef def, int seed) {
    var b = MavMessage.of(def);
    int n = seed;
    for (Field f : def.fields()) {
      for (int i = 0; i < Math.max(1, f.length()); i++) {
        n++;
        if (f.type().floating()) {
          b.set(f.name(), i, n + 0.25);
        } else {
          b.set(f.name(), i, (n % 100) + 1);
        }
      }
    }
    return b.build();
  }

  static Found parse(byte[] bytes) {
    var found = new Found();
    new FrameParser().datagram(bytes, 0, bytes.length, found);
    return found;
  }

  @Test
  void criterion1_everyMessageRoundTrips() {
    for (MessageDef def : Messages.ALL) {
      MavMessage message = filled(def, def.id());
      byte[] frame = FrameEncoder.encode(7, 42, 1, message);
      Found found = parse(frame);
      assertThat(found.drops).as(def.name()).isEmpty();
      assertThat(found.frames).hasSize(1);
      Frame f = found.frames.getFirst();
      assertThat(f.message()).as(def.name()).isEqualTo(message);
      assertThat(f.sequence()).isEqualTo(7);
      assertThat(f.system()).isEqualTo(42);
      assertThat(f.component()).isEqualTo(1);
      assertThat(f.signature()).isNull();
    }
  }

  @Test
  void criterion1_trailingZerosAreCutAndFilledIn() {
    // A COMMAND_ACK with only command and result set: its 7 extension bytes and nothing else are zero.
    MavMessage ack = MavMessage.of(Messages.COMMAND_ACK).set("command", 400).set("result", 0).build();
    byte[] frame = FrameEncoder.encode(0, 1, 1, ack);
    assertThat(frame[1]).as("payload length: command only, result 0 cut").isEqualTo((byte) 2);
    assertThat(frame).hasSize(FrameParser.HEADER + 2 + 2);
    Frame f = parse(frame).frames.getFirst();
    assertThat(f.message()).isEqualTo(ack);
    assertThat(f.message().integer("progress")).isZero();
    // An all-zero payload keeps its first byte.
    MavMessage zero = MavMessage.of(Messages.MISSION_ITEM_REACHED).build();
    assertThat(FrameEncoder.encode(0, 1, 1, zero)[1]).isEqualTo((byte) 1);
    assertThat(parse(FrameEncoder.encode(0, 1, 1, zero)).frames.getFirst().message()).isEqualTo(zero);
  }

  @Test
  void aHeartbeatHasTheKnownBytes() {
    // PX4 quadrotor, AUTO.READY, standby: checked by hand against MAVLink 2's frame layout.
    MavMessage hb = MavMessage.of(Messages.HEARTBEAT).set("type", 2).set("autopilot", 12).set("base_mode", 1)
        .set("custom_mode", (4L << 16) | (1L << 24)).set("system_status", 3).set("mavlink_version", 3).build();
    byte[] frame = FrameEncoder.encode(0, 1, 1, hb);
    assertThat(Arrays.copyOf(frame, 19)).containsExactly(0xFD, 9, 0, 0, 0, 1, 1, 0, 0, 0, 0, 0, 4, 1, 2, 12, 1, 3, 3);
  }

  @Test
  void criterion2_latitudeAndLongitudeKeepTheirPlaces() {
    // A vehicle at [17.30, 62.40] sends lat 624000000 and lon 173000000.
    double[] position = {17.30, 62.40};
    MavMessage gpi = MavMessage.of(Messages.GLOBAL_POSITION_INT).set("lat", Degrees.toE7(position[1])).set("lon", Degrees.toE7(position[0])).build();
    MavMessage back = parse(FrameEncoder.encode(0, 1, 1, gpi)).frames.getFirst().message();
    assertThat(back.integer("lat")).isEqualTo(624_000_000L);
    assertThat(back.integer("lon")).isEqualTo(173_000_000L);
    assertThat(Degrees.lonLat(back.integer("lat"), back.integer("lon"))).containsExactly(17.30, 62.40);
    // And a target of latitude 62.41, longitude 17.31 as MAVLink sends it: [17.31, 62.41].
    assertThat(Degrees.lonLat(624_100_000L, 173_100_000L)).containsExactly(17.31, 62.41);
  }

  @Test
  void criterion4_eachMalformedCaseIsDroppedAndTheNextFrameDecodes() {
    MavMessage hb = filled(Messages.HEARTBEAT, 1);
    byte[] good = FrameEncoder.encode(1, 1, 1, hb);

    byte[] v1 = {(byte) 0xFE, 2, 0, 1, 1, 0, 9, 9, 0x11, 0x22};
    assertDropsThenDecodes(v1, Drop.MAVLINK_1, good);

    byte[] badCrc = good.clone();
    badCrc[badCrc.length - 1] ^= 0x55;
    assertDropsThenDecodes(badCrc, Drop.BAD_CRC, good);

    byte[] unknown = good.clone();
    unknown[7] = (byte) 0xEE; // message id 238 + ...: not one the codec knows
    unknown[8] = 0x7E;
    assertDropsThenDecodes(unknown, Drop.UNKNOWN_MESSAGE, good);

    byte[] flag = good.clone();
    flag[2] = 0x02;
    assertDropsThenDecodes(flag, Drop.MALFORMED, good);

    byte[] tooLong = Arrays.copyOf(good, good.length + 40);
    tooLong[1] = (byte) (Messages.HEARTBEAT.maxLength() + 1);
    assertDropsThenDecodes(tooLong, Drop.MALFORMED, good);

    // Truncated: within one datagram the next frame's marker comes before this one's end.
    byte[] truncated = Arrays.copyOf(good, good.length - 3);
    Found found = parse(concat(truncated, good));
    assertThat(found.frames).hasSize(1);
    assertThat(found.frames.getFirst().message()).isEqualTo(hb);
    assertThat(found.count(Drop.BAD_CRC) + found.count(Drop.MALFORMED)).isPositive();
    // A datagram that ends inside a frame.
    assertThat(parse(truncated).count(Drop.MALFORMED)).isEqualTo(1);
  }

  @Test
  void aStreamKeepsAnUnfinishedFrameForTheNextRead() {
    MavMessage a = filled(Messages.ATTITUDE, 3);
    MavMessage b = filled(Messages.GLOBAL_POSITION_INT, 4);
    byte[] stream = concat(new byte[] {1, 2, 3}, FrameEncoder.encode(1, 1, 1, a), FrameEncoder.encode(2, 1, 1, b));
    var parser = new FrameParser();
    var found = new Found();
    for (int i = 0; i < stream.length; i += 5) {
      parser.feed(stream, i, Math.min(5, stream.length - i), found);
    }
    assertThat(found.frames.stream().map(Frame::message)).containsExactly(a, b);
    assertThat(found.count(Drop.MALFORMED)).isEqualTo(1); // the three bytes before the first marker
  }

  @Test
  void criterion4_randomBytesNeverThrow() {
    var random = new Random(20261207);
    var parser = new FrameParser();
    var found = new Found();
    byte[] good = FrameEncoder.encode(1, 1, 1, filled(Messages.HEARTBEAT, 1));
    for (int i = 0; i < 10_000; i++) {
      byte[] noise = new byte[random.nextInt(300)];
      random.nextBytes(noise);
      if (random.nextBoolean() && noise.length > 0) {
        noise[0] = (byte) 0xFD;
      }
      assertThatCode(() -> new FrameParser().datagram(noise, 0, noise.length, new Found())).doesNotThrowAnyException();
      assertThatCode(() -> parser.feed(noise, 0, noise.length, found)).doesNotThrowAnyException();
    }
    Found after = parse(good);
    assertThat(after.frames).hasSize(1);
  }

  @Test
  void theSameStreamParserFindsFramesAgainAfterNoise() {
    // TEST-8 (the external review): recovery was checked only with a new parser. A TCP link keeps one parser, so after
    // each burst of noise the same parser must find the good frames that follow. Noise can open a frame that seems
    // MAX_FRAME long (a 0xFD with a large length, or an unknown id skipped whole, as MAVLink's reference parser does), so
    // at most that many bytes of good frames go with it; every good frame after them is found.
    var random = new Random(20261213);
    var parser = new FrameParser();
    var found = new Found();
    byte[] good = FrameEncoder.encode(1, 1, 1, filled(Messages.HEARTBEAT, 1));
    int frames = 40;
    int mayBeLost = FrameParser.MAX_FRAME / good.length + 2;
    for (int i = 0; i < 1_000; i++) {
      byte[] noise = new byte[1 + random.nextInt(300)];
      random.nextBytes(noise);
      if (random.nextBoolean()) {
        noise[random.nextInt(noise.length)] = (byte) 0xFD;
      }
      parser.feed(noise, 0, noise.length, found);
      int before = found.frames.size();
      for (int n = 0; n < frames; n++) {
        int split = random.nextInt(good.length); // a stream cuts frames anywhere
        parser.feed(good, 0, split, found);
        parser.feed(good, split, good.length - split, found);
      }
      int got = found.frames.size() - before;
      assertThat(got).as("burst %d: good frames found after %d bytes of noise", i, noise.length).isBetween(frames - mayBeLost, frames);
    }
    found.frames.clear();
    parser.feed(good, 0, good.length, found);
    assertThat(found.frames).as("and the next one at once").hasSize(1);
  }

  @Test
  void aSignedFrameCarriesTheFirstSixBytesOfTheKeyedHash() throws NoSuchAlgorithmException {
    byte[] key = new byte[32];
    Arrays.fill(key, (byte) 7);
    UnaryOperator<byte[]> hash = data -> sha256(key, data);
    MavMessage hb = filled(Messages.HEARTBEAT, 2);
    long timestamp = 0x0102_0304_0506L;
    byte[] frame = FrameEncoder.encodeSigned(9, 1, 1, hb, 3, timestamp, hash);
    assertThat(frame[2]).isEqualTo((byte) FrameParser.IFLAG_SIGNED);
    Frame f = parse(frame).frames.getFirst();
    assertThat(f.message()).isEqualTo(hb);
    Frame.Signature s = f.signature();
    assertThat(s).isNotNull();
    assertThat(s.linkId()).isEqualTo(3);
    assertThat(s.timestamp()).isEqualTo(timestamp);
    byte[] signedPart = Arrays.copyOf(frame, frame.length - 6);
    assertThat(s.signedPart()).isEqualTo(signedPart);
    assertThat(s.signature()).isEqualTo(Arrays.copyOf(sha256(key, signedPart), 6));
  }

  private static byte[] sha256(byte[] key, byte[] data) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      digest.update(key);
      return digest.digest(data);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void assertDropsThenDecodes(byte[] bad, Drop why, byte[] good) {
    Found found = parse(concat(bad, good));
    assertThat(found.count(why)).as(why.counter()).isEqualTo(1);
    assertThat(found.frames).as("the good frame after " + why.counter()).hasSize(1);
  }

  static byte[] concat(byte[]... parts) {
    int n = Arrays.stream(parts).mapToInt(p -> p.length).sum();
    byte[] out = new byte[n];
    int at = 0;
    for (byte[] p : parts) {
      System.arraycopy(p, 0, out, at, p.length);
      at += p.length;
    }
    return out;
  }
}
