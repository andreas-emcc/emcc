package dev.emcc.plugins.gmti.transport;

/**
 * How many of something happened in the last minute, from a total that only grows, sampled once a
 * second ({@code ais}'s pattern; the playbook, work package 4). Not thread-safe: the worker uses it.
 *
 * <p>M10's N4 (PCA-simulator's note, L5): in a link's first minute the count is the total so far, and
 * {@link #period()} says so ("in 9 s"); after it, the count is the newest sample less the one taken 60 s
 * before it, so it covers exactly a minute and is at most a second old. Before M10 it was the live total
 * less the oldest of 61 samples, which covered 60 to 61 s (610 at 10 a second) and, in the first minute,
 * the total so far without saying so.
 */
final class Rate {

  private static final int SECONDS = 60;

  private final long[] samples = new long[SECONDS + 1];
  private int next;
  private long taken;

  /** Takes the total as it is now; once a second. */
  void sample(long total) {
    samples[next] = total;
    next = (next + 1) % samples.length;
    taken++;
  }

  /** Whether a whole minute has been sampled, so that {@link #count} covers exactly the last minute. */
  boolean fullMinute() {
    return taken > SECONDS;
  }

  /** In the first minute the total so far; then the newest sample less the one 60 s before it. */
  long count(long total) {
    if (!fullMinute()) {
      return total;
    }
    int newest = (next + samples.length - 1) % samples.length;
    return Math.max(0, samples[newest] - samples[next]);
  }

  /** What {@link #count} covers, as the status says it: "a minute", or in the first minute "in 9 s" (at least 1 s). */
  String period() {
    return fullMinute() ? "a minute" : "in " + Math.max(1, taken) + " s";
  }
}
