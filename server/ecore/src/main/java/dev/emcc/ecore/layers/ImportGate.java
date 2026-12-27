package dev.emcc.ecore.layers;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;

/**
 * SEC-062: how many layer file checks and imports run, so that each counts from before its file is read: at most {@code
 * perUser} for one user and {@code onServer} in all (ADR-0074 point 9's limits). A check holds its pass while it reads
 * and checks the file; an import holds it from then until its job ends. Lock-free; thread-safe.
 */
public final class ImportGate {

  /** Why a pass is refused. */
  public enum Busy { USER, SERVER }

  /** A place taken; {@link #release} gives it back, once. */
  public final class Pass {
    private final String userId;
    private final AtomicBoolean released = new AtomicBoolean();

    private Pass(String userId) {
      this.userId = userId;
    }

    /** Gives the place back; a second call does nothing. */
    public void release() {
      if (released.compareAndSet(false, true)) {
        byUser.computeIfPresent(userId, (id, n) -> n <= 1 ? null : n - 1);
        total.decrementAndGet();
      }
    }
  }

  /** A pass, or why there is none. */
  public record Entry(@Nullable Pass pass, @Nullable Busy busy) {}

  private final int perUser;
  private final int onServer;
  private final Map<String, Integer> byUser = new ConcurrentHashMap<>();
  private final AtomicInteger total = new AtomicInteger();

  public ImportGate(int perUser, int onServer) {
    this.perUser = perUser;
    this.onServer = onServer;
  }

  /** A place for {@code userId}, or why not: the user's own first, then the server's. */
  public Entry enter(String userId) {
    Objects.requireNonNull(userId, "userId");
    boolean[] taken = {false};
    byUser.compute(userId, (id, n) -> {
      int now = n == null ? 0 : n;
      if (now >= perUser) {
        return n;
      }
      taken[0] = true;
      return now + 1;
    });
    if (!taken[0]) {
      return new Entry(null, Busy.USER);
    }
    for (int now = total.get(); ; now = total.get()) {
      if (now >= onServer) {
        byUser.computeIfPresent(userId, (id, n) -> n <= 1 ? null : n - 1);
        return new Entry(null, Busy.SERVER);
      }
      if (total.compareAndSet(now, now + 1)) {
        return new Entry(new Pass(userId), null);
      }
    }
  }

  /** How many places are taken (tests, the log). */
  public int taken() {
    return total.get();
  }
}
