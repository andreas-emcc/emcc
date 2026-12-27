package dev.emcc.plugins.terrain;

import dev.emcc.sdk.Message;
import java.util.List;

/**
 * A compute worker's answer to {@link ComputeMsg.RunPoints}.
 *
 * @param requestId the request it answers
 * @param outcome how it ended
 * @param heights one height in metres for each position, {@link Double#NaN} for no data; empty unless {@code DONE}
 */
record PointsComputed(long requestId, Outcome outcome, List<Double> heights) implements Message {

  PointsComputed {
    heights = List.copyOf(heights);
  }

  /** How a computation ended. */
  enum Outcome {
    DONE,
    TIMED_OUT
  }

  /** The heights of a job's positions; after each position the time is checked, and after the budget the outcome is {@code TIMED_OUT}. */
  static PointsComputed run(long requestId, PointsJob job) {
    long deadline = System.nanoTime() + job.budgetNanos();
    java.util.ArrayList<Double> heights = new java.util.ArrayList<>(job.points().size());
    for (PointsJob.Point point : job.points()) {
      if (System.nanoTime() > deadline) {
        return new PointsComputed(requestId, Outcome.TIMED_OUT, List.of());
      }
      heights.add(point.height());
    }
    return new PointsComputed(requestId, Outcome.DONE, heights);
  }
}
