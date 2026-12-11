package dev.emcc.ecore.plugin;

import dev.emcc.ecore.persistence.PluginCacheStore;
import dev.emcc.ecore.runtime.Answer;
import dev.emcc.ecore.runtime.MessageHandler;
import dev.emcc.ecore.runtime.Overflow;
import dev.emcc.ecore.runtime.Owner;
import dev.emcc.ecore.runtime.ReplyHandle;
import dev.emcc.ecore.runtime.WorkerHandle;
import dev.emcc.ecore.runtime.WorkerOptions;
import dev.emcc.ecore.runtime.WorkerRuntime;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.cache.CacheResult;
import dev.emcc.sdk.cache.PluginCache;
import dev.emcc.sdk.worker.WorkerRef;
import java.util.Objects;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * One plugin's cache (SDK 1.13.0 {@code PluginCache}; CR-0062 part 1). Every call is an ask on the plugin's behalf to
 * ECore's cache worker, which owns the {@link PluginCacheStore}: its own worker, not the documents', so a tile cache's
 * traffic never holds up another plugin's documents. It counts under the plugin's cap of outstanding asks (CR-0005), and
 * its one answer arrives within {@link PluginCache#ANSWER_WITHIN}, always delivered. A bad key, data over {@link
 * PluginCache#MAX_ENTRY_BYTES} and a negative limit throw at the call, as the SDK says.
 */
final class PluginCaches implements PluginCache {

  /** The owner of the cache worker. */
  static final String OWNER = "core-cache";

  /** A call to the cache worker; {@code data} only for a put, {@code limit} only for a limit. */
  record Call(Kind kind, String pluginId, String key, @Nullable Bytes data, long limit, ReplyHandle<CacheResult> replyTo) {}

  enum Kind { GET, PUT, DELETE, LIMIT, USAGE }

  private final String pluginId;
  private final Owner owner;
  private final WorkerRuntime runtime;
  private final WorkerHandle<Call> worker;

  PluginCaches(String pluginId, Owner owner, WorkerRuntime runtime, WorkerHandle<Call> worker) {
    this.pluginId = pluginId;
    this.owner = owner;
    this.runtime = runtime;
    this.worker = worker;
  }

  /** Starts ECore's cache worker, the single user of {@code store} (rule C2). */
  static WorkerHandle<Call> startWorker(WorkerRuntime runtime, PluginCacheStore store) {
    MessageHandler<Call> handler = (call, ctx) -> call.replyTo().reply(switch (call.kind()) {
      case GET -> result(call.key(), store.get(call.pluginId(), call.key()));
      case PUT -> result(call.key(), store.put(call.pluginId(), call.key(), Objects.requireNonNull(call.data()).toArray()));
      case DELETE -> result(call.key(), store.delete(call.pluginId(), call.key()));
      case LIMIT -> usage(store.limit(call.pluginId(), call.limit()));
      case USAGE -> usage(store.usage(call.pluginId()));
    });
    return runtime.owner(OWNER).spawn(WorkerOptions.<Call>of("cache", () -> handler).mailbox(10_000, Overflow.DROP_NEWEST));
  }

  /** The store's answer as the SDK's. */
  static CacheResult result(String key, PluginCacheStore.Result result) {
    return switch (result) {
      case PluginCacheStore.Result.Found found -> new CacheResult.Found(key, Bytes.of(found.data()));
      case PluginCacheStore.Result.Missing missing -> new CacheResult.Missing(key);
      case PluginCacheStore.Result.Written written -> new CacheResult.Written(key);
      case PluginCacheStore.Result.Refused refused -> new CacheResult.Failed(key, switch (refused.reason()) {
        case TOO_LARGE -> CacheResult.Reason.TOO_LARGE;
        case DRIVE_RESERVE -> CacheResult.Reason.DRIVE_RESERVE;
        case OTHER -> CacheResult.Reason.OTHER;
      }, refused.message());
    };
  }

  static CacheResult.Usage usage(PluginCacheStore.Usage u) {
    return new CacheResult.Usage(u.entries(), u.bytes(), u.limit(), u.driveReserve());
  }

  /** A context's cache where ECore gives none (tests of other parts): every call throws. */
  static PluginCache none() {
    return new PluginCache() {
      @Override
      public <M extends Message> void get(String key, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
        throw unavailable();
      }

      @Override
      public <M extends Message> void put(String key, Bytes data, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
        throw unavailable();
      }

      @Override
      public <M extends Message> void delete(String key, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
        throw unavailable();
      }

      @Override
      public <M extends Message> void limit(long bytes, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
        throw unavailable();
      }

      @Override
      public <M extends Message> void usage(WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
        throw unavailable();
      }

      private IllegalStateException unavailable() {
        return new IllegalStateException("this ECore runs without a plugin cache");
      }
    };
  }

  @Override
  public <M extends Message> void get(String key, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
    call(Kind.GET, PluginCache.checkKey(key), null, 0, target, toMessage);
  }

  @Override
  public <M extends Message> void put(String key, Bytes data, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
    call(Kind.PUT, PluginCache.checkKey(key), PluginCache.checkData(data), 0, target, toMessage);
  }

  @Override
  public <M extends Message> void delete(String key, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
    call(Kind.DELETE, PluginCache.checkKey(key), null, 0, target, toMessage);
  }

  @Override
  public <M extends Message> void limit(long bytes, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
    if (bytes < 0) {
      throw new IllegalArgumentException("a cache's limit is not negative: " + bytes);
    }
    call(Kind.LIMIT, "", null, bytes, target, toMessage);
  }

  @Override
  public <M extends Message> void usage(WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage) {
    call(Kind.USAGE, "", null, 0, target, toMessage);
  }

  private <M extends Message> void call(Kind kind, String key, @Nullable Bytes data, long limit, WorkerRef<M> target,
      Function<CacheResult, ? extends M> toMessage) {
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(toMessage, "toMessage");
    runtime.<Call, CacheResult, M>askFor(owner, worker, replyTo -> new Call(kind, pluginId, key, data, limit, replyTo),
        PluginCache.ANSWER_WITHIN, PluginWorkers.handleOf(target), answer -> toMessage.apply(result(key, answer)));
  }

  private static CacheResult result(String key, Answer<CacheResult> answer) {
    return switch (answer) {
      case Answer.Ok<CacheResult> ok -> ok.value();
      case Answer.Failed<CacheResult> failed -> new CacheResult.Failed(key, CacheResult.Reason.OTHER, failed.reason());
      case Answer.TimedOut<CacheResult> timedOut ->
          new CacheResult.Failed(key, CacheResult.Reason.OTHER, "no answer within " + PluginCache.ANSWER_WITHIN.toSeconds() + " s");
    };
  }
}
