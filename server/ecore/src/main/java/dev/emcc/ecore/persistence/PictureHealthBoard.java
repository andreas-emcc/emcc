package dev.emcc.ecore.persistence;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The picture store's last {@link PictureHealth}, for the Monitor (M11 C4). The persistence worker,
 * the store's only user while ECore runs, sets it after each flush; anyone may read it at any time
 * without asking the worker. No lock: one immutable value, published atomically, as {@code
 * StoreCounts}.
 */
public final class PictureHealthBoard {

  private final AtomicReference<PictureHealth> current;

  public PictureHealthBoard(PictureHealth initial) {
    current = new AtomicReference<>(Objects.requireNonNull(initial, "initial"));
  }

  public PictureHealth current() {
    return current.get();
  }

  /** Called by the persistence worker only. */
  void set(PictureHealth health) {
    current.set(health);
  }
}
