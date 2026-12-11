package dev.emcc.sdk.cache;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.document.Documents;
import dev.emcc.sdk.worker.WorkerRef;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Function;

/**
 * SDK 1.13.0 (CR-0062 part 1, owner APP A): the plugin's own cache in the persistence manager,
 * binary entries by key, in the plugin's namespace (no plugin sees another's). Called like {@link
 * Documents}: every call returns at once; exactly one {@link CacheResult} arrives later in {@code
 * target}'s mailbox, converted by {@code toMessage} (plugin code: pure, non-blocking, run in that
 * worker). Answers are always delivered and count as outstanding asks. ECore answers within {@link
 * #ANSWER_WITHIN}, at the latest with {@link CacheResult.Failed}.
 *
 * <p><b>No size limit of its own.</b> The SDK sets no count and no total; the plugin's {@link
 * #limit} is the cache's size, {@link #DEFAULT_LIMIT} until the plugin first sets one. ECore keeps
 * the limit across restarts. After every {@link #put}, and at once after a lower limit, ECore
 * removes the least recently used entries until the cache is within it. A {@link #get} that finds
 * an entry counts as a use.
 *
 * <p><b>The drive's reserve</b> (owner APQ A): ECore refuses a {@link #put} with {@link
 * CacheResult.Reason#DRIVE_RESERVE} while the data folder's drive has less than {@link
 * #DRIVE_RESERVE_BYTES} free, so the picture and the documents can still be written. It removes
 * nothing for it; the administrator keeps the limit small enough for the drive.
 *
 * <p><b>A cache, not a store.</b> ECore may lose entries: a damaged entry reads as {@link
 * CacheResult.Missing}, an admin may empty the cache while emcc is stopped, and the copies between
 * the picture's stores (ADR-0068) leave it out. A plugin works without its entries, e.g. by
 * fetching again. Keep durable state in {@link Documents}.
 *
 * <pre>{@code
 * cache.put(key, Bytes.of(png), self, CacheAnswer::new);
 * ...
 * switch (answer.result()) {
 *   case CacheResult.Found f -> draw(f.data());
 *   case CacheResult.Missing m -> fetch(m.key());
 *   case CacheResult.Written w -> {}
 *   case CacheResult.Failed f -> log.warn("cache {}: {} ({})", f.key(), f.reason(), f.message());
 *   case CacheResult.Usage u -> status.cache(u.entries(), u.bytes(), u.limit());
 * }
 * }</pre>
 */
public interface PluginCache {

  /** The largest entry, in bytes (4 MiB). */
  int MAX_ENTRY_BYTES = 4 * 1024 * 1024;

  /** The cache's size until the plugin first sets one with {@link #limit}, in bytes (256 MiB). */
  long DEFAULT_LIMIT = 256L * 1024 * 1024;

  /** ECore refuses a put while the data folder's drive has less free than this, in bytes (1 GiB). */
  long DRIVE_RESERVE_BYTES = 1024L * 1024 * 1024;

  /** ECore answers every call within this time. */
  Duration ANSWER_WITHIN = Documents.ANSWER_WITHIN;

  /**
   * Answers {@link CacheResult.Found} or {@link CacheResult.Missing}. Finding an entry counts as a
   * use of it.
   */
  <M extends Message> void get(String key, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage);

  /**
   * Creates or replaces the entry, which becomes the most recently used, then removes the least
   * recently used others past the limit. Answers {@link CacheResult.Written}, or {@link
   * CacheResult.Failed}, checked in this order: {@link CacheResult.Reason#DRIVE_RESERVE} at the
   * drive's reserve, then {@link CacheResult.Reason#TOO_LARGE} for data larger than the limit. A
   * refused put changes nothing: an entry it would have replaced stays as it was.
   *
   * @throws IllegalArgumentException if the key is not valid ({@link #checkKey}) or the data is
   *     larger than {@link #MAX_ENTRY_BYTES} ({@link #checkData})
   */
  <M extends Message> void put(String key, Bytes data, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage);

  /** Removes the entry, if there is one. Answers {@link CacheResult.Written}. */
  <M extends Message> void delete(String key, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage);

  /**
   * Sets the cache's size in bytes; 0 empties it. ECore keeps it across restarts. Answers {@link
   * CacheResult.Usage} once the least recently used entries past it are removed.
   *
   * @throws IllegalArgumentException if {@code bytes} is negative
   */
  <M extends Message> void limit(long bytes, WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage);

  /** Answers {@link CacheResult.Usage}: the entries, their bytes and the limit now. */
  <M extends Message> void usage(WorkerRef<M> target, Function<CacheResult, ? extends M> toMessage);

  /**
   * Returns {@code key} if it is a valid entry key: as a document key ({@link Documents#checkKey}),
   * lowercase letters, digits, {@code -} and {@code .}, starting with a letter or digit, at most 128
   * characters.
   *
   * @throws IllegalArgumentException otherwise
   */
  static String checkKey(String key) {
    return Documents.checkKey(key);
  }

  /**
   * Returns {@code data} if it may be put: at most {@link #MAX_ENTRY_BYTES}.
   *
   * @throws IllegalArgumentException otherwise
   */
  static Bytes checkData(Bytes data) {
    Objects.requireNonNull(data, "data");
    if (data.size() > MAX_ENTRY_BYTES) {
      throw new IllegalArgumentException("a cache entry is at most " + MAX_ENTRY_BYTES + " bytes: " + data.size());
    }
    return data;
  }
}
