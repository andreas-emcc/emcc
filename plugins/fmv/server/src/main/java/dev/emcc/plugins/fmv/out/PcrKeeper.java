package dev.emcc.plugins.fmv.out;

import dev.emcc.plugins.fmv.ts.TsMuxer;
import dev.emcc.plugins.fmv.ts.TsReader;
import dev.emcc.sdk.Bytes;
import java.util.ArrayDeque;
import java.util.Deque;
import org.jspecify.annotations.Nullable;

/**
 * The sender's PCR between the pictures' (FW-6, the external review of M11; owner, in PCA-fmv's
 * session, 2026-12-13): the muxer puts a PCR in each picture's first packet only, so at a low frame
 * rate, or while a large picture takes long on the wire at a low {@code maxRate}, the PCR came less
 * often than ISO/IEC 13818-1's every 100 ms. The sender, which knows when each datagram leaves, sends a
 * datagram of one {@link TsMuxer#pcrOnly} packet (188 bytes; the owner's choice) once {@link
 * #EVERY_NANOS} have passed since the last PCR left (since the clock passed it, for a picture that waited
 * in the pacer's queue):
 *
 * <ul>
 *   <li>its PCR is the muxer's clock: the last queued picture's PCR plus the time since it was queued,
 *       in 27 MHz (the pacer's delay is not in it);
 *   <li>held between the PCR before it and the next picture's (the queued one's, else the last
 *       picture's plus the mean frame period): at least 1 tick past the one before and at most 100 ms
 *       past it; at most 1 ms (or half the way) before the next picture's and, once that picture is
 *       queued or the clock is near it (the interval plus the encoder's jitter of the last 2 s), at
 *       least 90 ms before it where it can. So the pictures keep their PCRs and their lead while a
 *       large picture holds the wire, and each PCR follows the one before by 100 ms at most, unless the
 *       next picture is more than 200 ms ahead of the last PCR;
 *   <li>its continuity counter is the video PID's last one, which a packet without payload keeps;
 *   <li>a picture's own PCR behind the last one sent is raised to it plus one tick, so that the PCR
 *       never goes back (a picture a few ms off its frame period); the picture's lead over its PTS
 *       (100 ms) is that much shorter;
 *   <li>none before the first picture's PCR, and none {@link #KEEP_NANOS} after the last picture's,
 *       when the link has no pictures to send.
 * </ul>
 *
 * Pure: the caller gives the time in nanoseconds and sends what it gets.
 */
final class PcrKeeper {

  /** How long after the last PCR left the next is sent: with a pacer slot and the poll's lateness, still under 100 ms. */
  static final long EVERY_NANOS = 70_000_000L;

  /** 100 ms in 27 MHz: ISO/IEC 13818-1's longest time between two PCRs. */
  static final long PCR_100_MS = 2_700_000L;

  /** How long after the last picture's PCR the keeper goes on: longer than a frame at 1 fps with one frame lost. */
  static final long KEEP_NANOS = 3_000_000_000L;

  /** How far back the queued pictures are kept, for the mean frame period and the encoder's jitter. */
  static final long KEPT_NANOS = 2_000_000_000L;

  private static final long PCR_1_MS = 27_000L;

  /** How much nearer than 100 ms to the next picture's PCR: the pictures' times are a few ms off the frame period. */
  private static final long NEXT_MARGIN = 10 * PCR_1_MS;

  /** The last PCR sent, or -1, and when it left. */
  private long last = -1;
  private long lastAt;
  /** When the last picture's PCR left. */
  private long pictureAt;
  /** The queued pictures of the last {@link #KEPT_NANOS}, {PCR, when queued}, oldest first: the muxer's clock is the last's. */
  private final Deque<long[]> clock = new ArrayDeque<>();
  private int continuity = -1;
  /** The PCRs of the pictures in the pacer's queue, oldest first; a dropped one's goes when a later one is sent. */
  private final Deque<Long> ahead = new ArrayDeque<>();
  private long added;
  private long raised;

  /** A muxed datagram went into the pacer's queue at {@code now}: its PCR, if it carries one, is ahead. */
  void queued(Bytes datagram, long now) {
    for (int p = 0; p + TsReader.PACKET <= datagram.size(); p += TsReader.PACKET) {
      int pid = ((datagram.get(p + 1) & 0x1F) << 8) | (datagram.get(p + 2) & 0xFF);
      if (pid == TsMuxer.VIDEO_PID && (datagram.get(p + 3) & 0x20) != 0 && (datagram.get(p + 4) & 0xFF) >= 7 && (datagram.get(p + 5) & 0x10) != 0) {
        byte[] head = new byte[12];
        for (int i = 0; i < head.length; i++) {
          head[i] = datagram.get(p + i);
        }
        long pcr = TsMuxer.pcrAt(head, 0);
        ahead.addLast(pcr);
        remember(pcr, now);
      }
    }
  }

  /**
   * Before a muxed datagram goes at {@code now}: reads the video PID's continuity counter and PCR, and
   * raises a PCR behind the last one sent, in place.
   */
  void sending(byte[] datagram, long now) {
    for (int p = 0; p + TsReader.PACKET <= datagram.length; p += TsReader.PACKET) {
      int pid = ((datagram[p + 1] & 0x1F) << 8) | (datagram[p + 2] & 0xFF);
      if (pid != TsMuxer.VIDEO_PID) {
        continue;
      }
      if ((datagram[p + 3] & 0x10) != 0) {
        continuity = datagram[p + 3] & 0xF;
      }
      long pcr = TsMuxer.pcrAt(datagram, p);
      if (pcr < 0) {
        continue;
      }
      Long queued;
      do { // past a dropped picture's, to this one's
        queued = ahead.pollFirst();
      } while (queued != null && queued != pcr);
      if (clock.isEmpty()) { // not seen queued: its own time is the clock
        remember(pcr, now);
      }
      if (last >= 0 && !after(pcr, last)) {
        pcr = (last + 1) % TsMuxer.PCR_WRAP;
        TsMuxer.pcrAt(datagram, p, pcr);
        raised++;
      }
      last = pcr;
      // a picture sent late (behind a large one) counts as sent when the clock passed its PCR, so the
      // next PCR comes sooner and catches up with the clock, at most EVERY_NANOS sooner
      long behind = Math.floorMod(clockAt(now) - pcr, TsMuxer.PCR_WRAP);
      lastAt = now - (behind > TsMuxer.PCR_WRAP / 2 ? 0 : Math.min(EVERY_NANOS, behind * 1000 / 27));
      pictureAt = now;
    }
  }

  /** How long until a PCR packet is due: 0 now, {@code -1} while none will be. */
  long waitNanos(long now) {
    if (last < 0 || continuity < 0 || now - pictureAt >= KEEP_NANOS) {
      return -1;
    }
    return Math.max(0, lastAt + EVERY_NANOS - now);
  }

  /** The PCR packet due at {@code now}, as one datagram, else {@code null}; it counts as sent then. */
  byte @Nullable [] due(long now) {
    if (waitNanos(now) != 0) {
      return null;
    }
    long fromClock = Math.floorMod(clockAt(now) - last, TsMuxer.PCR_WRAP);
    long step = fromClock > TsMuxer.PCR_WRAP / 2 ? 1 : fromClock; // the clock behind the last PCR: one tick on
    Long next = ahead.peekFirst();
    boolean queued = next != null;
    if (next == null) {
      next = expected();
    }
    if (next != null) {
      long gap = Math.floorMod(next - last, TsMuxer.PCR_WRAP);
      if (gap == 0 || gap > TsMuxer.PCR_WRAP / 2) {
        if (queued) {
          step = 1; // the picture is behind already: it is raised when it goes
        } // else the expected picture is late (lost): the clock alone
      } else {
        // the next picture queued, or the clock near it: it may go before the next PCR (the encoder's
        // pictures come up to their spread of the last 2 s early)
        long toClock = Math.floorMod(next - clockAt(now), TsMuxer.PCR_WRAP);
        boolean soon = queued || toClock <= EVERY_NANOS * 27 / 1000 + spread() + NEXT_MARGIN || toClock > TsMuxer.PCR_WRAP / 2;
        long least = soon ? gap - (PCR_100_MS - NEXT_MARGIN) : 1;
        step = Math.min(Math.max(step, least), gap - Math.min(gap / 2, PCR_1_MS));
      }
    }
    step = Math.max(1, Math.min(step, PCR_100_MS));
    long pcr = (last + step) % TsMuxer.PCR_WRAP;
    last = pcr;
    lastAt = now;
    added++;
    return TsMuxer.pcrOnly(pcr, continuity);
  }

  /** The next picture's PCR: the last queued one's plus the mean frame period of the kept ones, or {@code null}. */
  private @Nullable Long expected() {
    if (clock.size() < 2) {
      return null;
    }
    long latest = clock.peekLast()[0];
    long span = Math.floorMod(latest - clock.peekFirst()[0], TsMuxer.PCR_WRAP);
    if (span == 0 || span > TsMuxer.PCR_WRAP / 2) {
      return null;
    }
    return (latest + span / (clock.size() - 1)) % TsMuxer.PCR_WRAP;
  }

  private void remember(long pcr, long now) {
    clock.addLast(new long[] {pcr, now});
    while (clock.size() > 1 && now - clock.peekFirst()[1] > KEPT_NANOS) {
      clock.removeFirst();
    }
  }

  /** How far apart the kept pictures' PCRs less their queue times lie, 27 MHz: the encoder's jitter. */
  private long spread() {
    long[] latest = clock.peekLast();
    long low = 0;
    long high = 0;
    for (long[] c : clock) {
      long d = Math.floorMod(c[0] - latest[0] + TsMuxer.PCR_WRAP / 2, TsMuxer.PCR_WRAP) - TsMuxer.PCR_WRAP / 2 + (latest[1] - c[1]) * 27 / 1000;
      low = Math.min(low, d);
      high = Math.max(high, d);
    }
    return high - low;
  }

  /** The muxer's clock at {@code now}: the last queued picture's PCR plus the time since it was queued. */
  private long clockAt(long now) {
    long[] latest = clock.peekLast();
    return Math.floorMod(latest[0] + (now - latest[1]) * 27 / 1000, TsMuxer.PCR_WRAP);
  }

  /** Whether {@code pcr} comes after {@code before}, across the wrap. */
  private static boolean after(long pcr, long before) {
    long d = Math.floorMod(pcr - before, TsMuxer.PCR_WRAP);
    return d != 0 && d <= TsMuxer.PCR_WRAP / 2;
  }

  /** The PCR packets sent so far. */
  long added() {
    return added;
  }

  /** The pictures' PCRs raised so far, being behind the last one sent. */
  long raised() {
    return raised;
  }
}
