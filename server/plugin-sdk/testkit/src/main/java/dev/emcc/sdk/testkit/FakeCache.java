package dev.emcc.sdk.testkit;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.cache.CacheResult;
import dev.emcc.sdk.cache.PluginCache;
import dev.emcc.sdk.worker.WorkerRef;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * SDK 1.13.0 (CR-0062 part 1): the plugin cache of {@link FakePluginContext} ({@code ctx.cache()}),
 * in memory, as ECore keeps it: the limit ({@link PluginCache#DEFAULT_LIMIT} until set), the least
 * recently used entries removed past it after a put and at once after a lower limit, a get that
 * finds an entry counting as a use, and the refusals ({@code TOO_LARGE}, {@code DRIVE_RESERVE}).
 * Answers arrive at the next {@code runUntilIdle()} and count as outstanding asks.
 *
 * <pre>{@code
 * ctx.cache().seed("tile-1", Bytes.of(png));   // an entry a previous run left
 * ctx.cache().driveReserve(true);              // every put now fails as at a nearly full drive
 * plugin.start();
 * ctx.runUntilIdle();
 * assertThat(ctx.cache().keys()).containsExactly("tile-1");
 * }</pre>
 */
public final class FakeCache implements PluginCache {

  private final FakePluginContext ctx;
  /** In order of use, the least recently used first. */
  private final LinkedHashMap<String, Bytes> entries = new LinkedHashMap<>(16, 0.75f, true);
  private final Deque<String> failures = new ArrayDeque<>();
  private long limit = DEFAULT_LIMIT;
  private long bytes;
  private boolean driveReserve;
  private boolean lastPutAtReserve;

  FakeCache(FakePluginContext ctx) {
    this.ctx = ctx;
  }

  @Override
  public <M extends Message> void get(String key, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
    PluginCache.checkKey(key);
    answer(key, target, toMessage, () -> {
      Bytes data = entries.get(key); // access order: a find counts as a use
      return data == null ? new CacheResult.Missing(key) : new CacheResult.Found(key, data);
    });
  }

  @Override
  public <M extends Message> void put(String key, Bytes data, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
    PluginCache.checkKey(key);
    PluginCache.checkData(data);
    answer(key, target, toMessage, () -> {
      if (driveReserve) {
        lastPutAtReserve = true;
        return new CacheResult.Failed(key, CacheResult.Reason.DRIVE_RESERVE, "the data folder's drive has less than " + DRIVE_RESERVE_BYTES + " bytes free");
      }
      lastPutAtReserve = false;
      if (data.size() > limit) {
        return new CacheResult.Failed(key, CacheResult.Reason.TOO_LARGE, "the entry's " + data.size() + " bytes are more than the limit of " + limit);
      }
      Bytes old = entries.put(key, data);
      bytes += data.size() - (old == null ? 0 : old.size());
      trim();
      return new CacheResult.Written(key);
    });
  }

  @Override
  public <M extends Message> void delete(String key, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
    PluginCache.checkKey(key);
    answer(key, target, toMessage, () -> {
      Bytes old = entries.remove(key);
      if (old != null) {
        bytes -= old.size();
      }
      return new CacheResult.Written(key);
    });
  }

  @Override
  public <M extends Message> void limit(long bytes, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
    if (bytes < 0) {
      throw new IllegalArgumentException("a cache's limit is not negative: " + bytes);
    }
    answer("", target, toMessage, () -> {
      limit = bytes;
      trim();
      return usageNow();
    });
  }

  @Override
  public <M extends Message> void usage(WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
    answer("", target, toMessage, this::usageNow);
  }

  private CacheResult.Usage usageNow() {
    return new CacheResult.Usage(entries.size(), bytes, limit, lastPutAtReserve);
  }

  /** Removes the least recently used entries until the cache is within its limit. */
  private void trim() {
    Iterator<Map.Entry<String, Bytes>> it = entries.entrySet().iterator();
    while (bytes > limit && it.hasNext()) {
      bytes -= it.next().getValue().size();
      it.remove();
    }
  }

  private <M extends Message> void answer(String key, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage, Supplier<CacheResult> operation) {
    CacheResult result;
    if (!ctx.takeAsk()) {
      result = new CacheResult.Failed(key, CacheResult.Reason.OTHER, FakePluginContext.TOO_MANY_ASKS);
    } else {
      String failure = failures.poll();
      result = failure != null ? new CacheResult.Failed(key, CacheResult.Reason.OTHER, failure) : operation.get();
      ctx.returnAsk();
    }
    ctx.deliverAlways(target, () -> toMessage.apply(result));
  }

  // ---------------------------------------------------------------- test controls

  /**
   * Puts an entry as it is, e.g. one a previous run of the plugin left (test setup): the most
   * recently used, within the limit as a put is.
   */
  public void seed(String key, Bytes data) {
    PluginCache.checkKey(key);
    PluginCache.checkData(data);
    Bytes old = entries.put(key, data);
    bytes += data.size() - (old == null ? 0 : old.size());
    trim();
  }

  /** Whether the data folder's drive is at the reserve: while true, every put fails with {@code DRIVE_RESERVE}. */
  public void driveReserve(boolean reached) {
    this.driveReserve = reached;
  }

  /** The next call fails with {@code OTHER} and {@code message}, e.g. a read that failed. */
  public void failNext(String message) {
    failures.add(Objects.requireNonNull(message, "message"));
  }

  /** Loses an entry, as ECore may (a damaged file, an admin emptying the cache): the next get answers {@code Missing}. */
  public void lose(String key) {
    Bytes old = entries.remove(PluginCache.checkKey(key));
    if (old != null) {
      bytes -= old.size();
    }
  }

  /** The keys now, the least recently used first. Reading them is not a use. */
  public List<String> keys() {
    return Collections.unmodifiableList(new ArrayList<>(entries.keySet()));
  }

  /** The entry's data, or null; not a use. */
  public @Nullable Bytes peek(String key) {
    // A loop, not entries.get(key): in an access-ordered map a get would count as a use.
    for (Map.Entry<String, Bytes> e : entries.entrySet()) {
      if (e.getKey().equals(key)) {
        return e.getValue();
      }
    }
    return null;
  }

  /** The data's bytes together now. */
  public long bytes() {
    return bytes;
  }

  /** The limit now: {@link PluginCache#DEFAULT_LIMIT} until the plugin sets one. */
  public long currentLimit() {
    return limit;
  }
}
