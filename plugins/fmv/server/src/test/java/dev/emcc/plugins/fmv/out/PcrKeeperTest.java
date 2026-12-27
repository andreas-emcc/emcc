package dev.emcc.plugins.fmv.out;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.plugins.fmv.ts.Program;
import dev.emcc.plugins.fmv.ts.TsMuxer;
import dev.emcc.plugins.fmv.ts.TsReader;
import dev.emcc.plugins.fmv.ts.VideoSize;
import dev.emcc.sdk.Bytes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The sender's PCR between the pictures' (FW-6): the sender's own steps ({@link UdpSendTask#next},
 * {@link UdpSendTask#waitNanos}) on a simulated clock, fed by the real muxer.
 */
class PcrKeeperTest {

  private static final long MS = 1_000_000L;
  private static final long PCR_100_MS = 2_700_000L;
  private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");

  /** One datagram on the wire. */
  private record Sent(long at, byte[] datagram) {}

  /** What a run sent, and the datagrams the pacer dropped for want of room. */
  private record Run(List<Sent> sent, long dropped) {}

  /**
   * Pictures at {@code fps} for 30 s, their times ±3 ms off the frame period's, muxed with a KLV item each
   * and offered to the sender 40 ms after their time plus up to {@code jitterMs} of encoder jitter; each poll wakes up to {@code
   * lateMs} late.
   * {@code bytesPerSecond} of video: a keyframe each second with half of it, the rest shared.
   */
  private static Run run(int fps, double maxRate, int bytesPerSecond, int lateMs, int jitterMs) {
    Random random = new Random(fps * 1000L + (long) (maxRate / 1e6));
    TsMuxer mux = new TsMuxer();
    Pacer pacer = new Pacer(maxRate);
    PcrKeeper keeper = new PcrKeeper();
    long period = 1_000_000_000L / fps;
    int pictures = 30 * fps;
    long[] offerAt = new long[pictures];
    long[] poseJitter = new long[pictures];
    for (int i = 0; i < pictures; i++) {
      poseJitter[i] = (long) ((random.nextDouble() - 0.5) * 6 * MS); // the simulator's timer: ±3 ms
      offerAt[i] = i * period + poseJitter[i] + 40 * MS + (long) (random.nextDouble() * jitterMs * MS);
    }
    List<Sent> sent = new ArrayList<>();
    long now = 0;
    int i = 0;
    while (i < pictures || pacer.waiting() > 0) {
      while (i < pictures && offerAt[i] <= now) {
        boolean keyframe = i % fps == 0;
        int size = fps == 1 ? bytesPerSecond : keyframe ? bytesPerSecond / 2 : bytesPerSecond / 2 / (fps - 1);
        byte[] au = new byte[size];
        random.nextBytes(au);
        Instant time = T0.plusNanos(i * period + poseJitter[i]);
        for (byte[] d : mux.picture(time, keyframe, au, new byte[100])) {
          UdpSendTask.offer(pacer, keeper, Bytes.of(d), now);
        }
        i++;
      }
      for (byte[] b; (b = UdpSendTask.next(pacer, keeper, now)) != null; ) {
        sent.add(new Sent(now, b));
      }
      long wait = UdpSendTask.waitNanos(pacer, keeper, now);
      long wake = wait < 0 ? Long.MAX_VALUE : now + Math.max(MS, wait) + (long) (random.nextDouble() * lateMs * MS);
      long offer = i < pictures ? offerAt[i] : Long.MAX_VALUE;
      now = Math.min(wake, offer); // the poll returns at its timeout, or when a picture's datagrams come
    }
    return new Run(sent, pacer.dropped());
  }

  @ParameterizedTest(name = "{0} fps at {1} bit/s, polls up to {2} ms late, encoder jitter up to {3} ms")
  @CsvSource({"1, 1e6, 2, 30", "5, 1e6, 2, 30", "1, 20e6, 2, 30", "5, 20e6, 2, 30", "25, 2e6, 2, 30", "1, 20e6, 15, 30", "5, 20e6, 15, 30",
      "1, 20e6, 2, 80", "5, 20e6, 2, 80"})
  void thePcrComesEvery100MsOrSoonerAndNeverGoesBack(int fps, double maxRate, int lateMs, int jitterMs) {
    // the 0.5 Mbit/s preset; a 1 fps keyframe takes 0.5 s on the wire at 1 Mbit/s, a 25 fps one 125 ms at 2 Mbit/s
    Run run = run(fps, maxRate, 62_500, lateMs, jitterMs);
    assertThat(run.dropped()).isZero();
    List<Sent> sent = run.sent();
    long lastAt = -1;
    long last = -1;
    long longest = 0;
    long pcrBytes = 0;
    int videoCc = -1;
    Map<Integer, Integer> cc = new HashMap<>();
    List<Long> beyondWire = new ArrayList<>();
    for (Sent s : sent) {
      byte[] d = s.datagram();
      boolean pcrOnly = d.length == TsReader.PACKET;
      assertThat(d.length).isIn(TsReader.PACKET, TsMuxer.DATAGRAM); // the owner's choice: one packet for a PCR
      if (pcrOnly) {
        pcrBytes += d.length;
        assertThat((d[3] >> 4) & 3).as("an adaptation field only").isEqualTo(2);
        assertThat(d[3] & 0xF).as("a packet without payload keeps the counter").isEqualTo(videoCc);
      }
      for (int p = 0; p < d.length; p += TsReader.PACKET) {
        int pid = ((d[p + 1] & 0x1F) << 8) | (d[p + 2] & 0xFF);
        if (pid != TsMuxer.NULL_PID && (d[p + 3] & 0x10) != 0) {
          Integer before = cc.put(pid, d[p + 3] & 0xF);
          if (before != null) {
            assertThat(d[p + 3] & 0xF).as("continuity of PID %d", pid).isEqualTo((before + 1) & 0xF);
          }
          if (pid == TsMuxer.VIDEO_PID) {
            videoCc = d[p + 3] & 0xF;
          }
        }
        long pcr = TsMuxer.pcrAt(d, p);
        if (pcr < 0) {
          continue;
        }
        if (last >= 0) {
          longest = Math.max(longest, s.at() - lastAt);
          long step = Math.floorMod(pcr - last, TsMuxer.PCR_WRAP);
          if (pcrOnly) {
            beyondWire.add(step - (s.at() - lastAt) * 27 / 1000);
          }
          // by 100 ms at most; with the encoder's pictures up to 80 ms late, two of them 200 ms apart may
          // come 120 ms apart with one PCR between, and a step may be a few ms longer
          assertThat(step).as("the PCR goes on, by 100 ms at most").isBetween(1L, jitterMs <= 30 ? PCR_100_MS : PCR_100_MS * 11 / 10);
        }
        if ((d[p + 1] & 0x40) != 0) { // a picture's first packet: its PTS stays ahead of its PCR
          int pes = p + 5 + (d[p + 4] & 0xFF);
          long pts = ((d[pes + 9] & 0x0EL) << 29) | ((d[pes + 10] & 0xFFL) << 22) | ((d[pes + 11] & 0xFEL) << 14)
              | ((d[pes + 12] & 0xFFL) << 7) | ((d[pes + 13] & 0xFEL) >> 1);
          long lead = Math.floorMod(pts - pcr / 300, 1L << 33);
          assertThat(lead).as("the picture's lead over its PCR, 90 kHz").isBetween(8_100L, TsMuxer.PCR_LEAD_90KHZ);
        }
        last = pcr;
        lastAt = s.at();
      }
    }
    assertThat(longest).as("the longest time between two PCRs on the wire").isLessThan(100 * MS);
    if (fps <= 5) { // without a keyframe holding the wire, a PCR packet's PCR follows its time on the wire
      beyondWire.sort(null);
      assertThat(beyondWire.get(beyondWire.size() / 2)).as("the median PCR step beyond its time on the wire, 27 MHz").isLessThanOrEqualTo(27_000L);
    }
    double seconds = sent.get(sent.size() - 1).at() / 1e9;
    assertThat(pcrBytes * 8 / seconds).as("the PCR packets' bits a second").isLessThan(24_000);
    double rate = sent.stream().mapToLong(x -> x.datagram().length).sum() * 8 / seconds;
    assertThat(rate).isLessThanOrEqualTo(maxRate * 1.0001);
    assertThat(readsAsBefore(sent)).as("fmv's own reader takes the stream").isTrue();
  }

  @Test
  void aSenderNearItsRateStillSendsThePcrInTime() {
    Run run = run(5, 1e6, 100_000, 2, 30); // 0.8 Mbit/s of video at 1 Mbit/s: with the muxer's own, about 0.9
    assertThat(run.dropped()).isZero();
    List<Sent> sent = run.sent();
    long lastAt = -1;
    long longest = 0;
    for (Sent s : sent) {
      for (int p = 0; p < s.datagram().length; p += TsReader.PACKET) {
        if (TsMuxer.pcrAt(s.datagram(), p) >= 0) {
          if (lastAt >= 0) {
            longest = Math.max(longest, s.at() - lastAt);
          }
          lastAt = s.at();
        }
      }
    }
    assertThat(longest).isLessThan(100 * MS);
    double seconds = sent.get(sent.size() - 1).at() / 1e9;
    double rate = sent.stream().mapToLong(x -> x.datagram().length).sum() * 8 / seconds;
    assertThat(rate).isLessThanOrEqualTo(1e6 * 1.0001);
  }

  @Test
  void noneBeforeThePicturesPcrAndNoneLongAfterTheLast() {
    PcrKeeper keeper = new PcrKeeper();
    assertThat(keeper.waitNanos(0)).isEqualTo(-1);
    assertThat(keeper.due(500 * MS)).isNull();
    byte[] picture = new TsMuxer().picture(T0, true, new byte[500], null).get(0);
    byte[] psiOnly = picture.clone();
    keeper.sending(psiOnly, 0); // the PAT, PMT and the picture's first packets
    assertThat(keeper.waitNanos(0)).isEqualTo(PcrKeeper.EVERY_NANOS);
    assertThat(keeper.due(69 * MS)).isNull();
    byte[] due = keeper.due(70 * MS);
    assertThat(due).isNotNull();
    assertThat(TsMuxer.pcrAt(due, 0) - TsMuxer.pcrAt(picture, 2 * TsReader.PACKET)).isEqualTo(70 * 27_000L);
    long at = 70 * MS;
    for (long w; (w = keeper.waitNanos(at)) >= 0 && keeper.waitNanos(at + w) >= 0; ) {
      at += w;
      assertThat(keeper.due(at)).isNotNull();
    }
    assertThat(at).isBetween(PcrKeeper.KEEP_NANOS - PcrKeeper.EVERY_NANOS, PcrKeeper.KEEP_NANOS);
    assertThat(keeper.added()).isEqualTo(at / PcrKeeper.EVERY_NANOS);
  }

  @Test
  void aPicturesPcrBehindTheLastIsRaisedOneTickPastItAcrossTheWrap() {
    PcrKeeper keeper = new PcrKeeper();
    long near = TsMuxer.PCR_WRAP - 27_000L * 50; // 50 ms before the wrap
    byte[] first = TsMuxer.pcrOnly(near, 0);
    first[3] = 0x30; // with a payload, as a picture's first packet
    keeper.sending(first, 0);
    byte[] extra = keeper.due(PcrKeeper.EVERY_NANOS);
    assertThat(TsMuxer.pcrAt(extra, 0)).isEqualTo(27_000L * 20); // past the wrap
    byte[] behind = TsMuxer.pcrOnly(TsMuxer.PCR_WRAP - 27_000L * 10, 1);
    behind[3] = 0x31;
    keeper.sending(behind, PcrKeeper.EVERY_NANOS + MS);
    assertThat(TsMuxer.pcrAt(behind, 0)).isEqualTo(27_000L * 20 + 1);
    assertThat(keeper.raised()).isEqualTo(1);
    byte[] ahead = TsMuxer.pcrOnly(27_000L * 30, 2);
    ahead[3] = 0x32;
    keeper.sending(ahead, PcrKeeper.EVERY_NANOS + 2 * MS);
    assertThat(TsMuxer.pcrAt(ahead, 0)).isEqualTo(27_000L * 30);
    assertThat(keeper.raised()).isEqualTo(1);
  }

  @Test
  void aPcrOnlyPacketReadsBackAndTheMuxersPcrIsUntouched() {
    long pcr = 0x1_2345_6789L * 300 + 299;
    byte[] p = TsMuxer.pcrOnly(pcr, 9);
    assertThat(p).hasSize(TsReader.PACKET);
    assertThat(p[0]).isEqualTo((byte) 0x47);
    assertThat(((p[1] & 0x1F) << 8) | (p[2] & 0xFF)).isEqualTo(TsMuxer.VIDEO_PID);
    assertThat(p[3]).isEqualTo((byte) 0x29);
    assertThat(p[4] & 0xFF).isEqualTo(183);
    assertThat(p[5]).isEqualTo((byte) 0x10);
    assertThat(TsMuxer.pcrAt(p, 0)).isEqualTo(pcr);
    TsMuxer.pcrAt(p, 0, 12_345L);
    assertThat(TsMuxer.pcrAt(p, 0)).isEqualTo(12_345L);
    for (int i = 12; i < p.length; i++) {
      assertThat(p[i]).isEqualTo((byte) 0xFF);
    }
  }

  /** fmv's own reader finds the program in the stream with the PCR packets in it. */
  private static boolean readsAsBefore(List<Sent> sent) {
    TsReader reader = new TsReader();
    List<String> dropped = new ArrayList<>();
    int[] klv = {0};
    TsReader.Sink sink = new TsReader.Sink() {
      @Override
      public void program(Program program) {}

      @Override
      public void header(byte[] packets) {}

      @Override
      public void klv(byte[] payload) {
        klv[0]++;
      }

      @Override
      public void dropped(String reason) {
        dropped.add(reason);
      }

      @Override
      public void size(VideoSize size) {}
    };
    for (Sent s : sent) {
      reader.feed(s.datagram(), 0, s.datagram().length, sink);
    }
    return reader.program() != null && dropped.isEmpty() && klv[0] > 0;
  }
}
