package dev.emcc.ecore.history;

import dev.emcc.ecore.runtime.HandlerContext;
import dev.emcc.ecore.runtime.MessageHandler;
import dev.emcc.ecore.runtime.SendOutcome;

/**
 * ECore's history worker (ADR-0073 point 7): its timer's tick starts a night's run when one is due,
 * and each step of the run is a message it sends itself, so that a handler call is one slice of a
 * copy or one try of a swap, well within the worker's budget, and a stop takes effect between two
 * steps. All the work and state is the {@link Thinner}'s.
 */
final class HistoryWorker implements MessageHandler<HistoryWorker.Msg> {

  sealed interface Msg {}

  /** The timer's message. */
  enum Tick implements Msg { TICK }

  /** The run's next step. */
  enum Step implements Msg { STEP }

  private final Thinner thinner;
  /** Whether a step is in the mailbox: never two. A step that was dropped is sent again at the next tick. */
  private boolean stepQueued;

  HistoryWorker(Thinner thinner) {
    this.thinner = thinner;
  }

  @Override
  public void handle(Msg message, HandlerContext<Msg> ctx) {
    switch (message) {
      case Tick tick -> {
        if (thinner.tick()) {
          queueStep(ctx);
        }
      }
      case Step step -> {
        stepQueued = false;
        if (thinner.step()) {
          queueStep(ctx);
        }
      }
    }
  }

  private void queueStep(HandlerContext<Msg> ctx) {
    if (!stepQueued) {
      stepQueued = ctx.self().send(Step.STEP) == SendOutcome.ACCEPTED;
    }
  }
}
