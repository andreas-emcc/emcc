package dev.emcc.plugins.terrain;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;

/**
 * A compute worker's answer to {@link ComputeMsg.RunHeights}.
 *
 * @param requestId the call it answers
 * @param outcome how it ended
 * @param posts {@code columns × rows × 4} bytes, 32-bit floats, little endian, row 0 north; empty unless {@code DONE}
 * @param spacingMetres the spacing of the finest source that gave a height to any post, {@link Double#NaN} when none did
 * @param partlyWithoutData whether some post has no height
 */
record HeightsComputed(long requestId, Outcome outcome, Bytes posts, double spacingMetres, boolean partlyWithoutData) implements Message {

  /** How a computation ended. */
  enum Outcome {
    DONE,
    TIMED_OUT
  }
}
