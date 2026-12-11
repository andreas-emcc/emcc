package dev.emcc.sdk.cache;

import dev.emcc.sdk.Bytes;
import java.util.Objects;

/**
 * SDK 1.13.0 (CR-0062 part 1): the answer to a {@link PluginCache} call. Exactly one arrives,
 * always delivered: {@link Found} or {@link Missing} for a get, {@link Written} or {@link Failed}
 * for a put or a delete, {@link Usage} for a limit or a usage; {@link Failed} for any call that
 * ECore could not carry out.
 *
 * <pre>{@code
 * switch (result) {
 *   case CacheResult.Found f -> draw(f.data());
 *   case CacheResult.Missing m -> fetch(m.key());
 *   case CacheResult.Written w -> {}
 *   case CacheResult.Failed f -> log.warn("cache {}: {} ({})", f.key(), f.reason(), f.message());
 *   case CacheResult.Usage u -> status.cache(u.entries(), u.bytes(), u.limit());
 * }
 * }</pre>
 */
public sealed interface CacheResult
    permits CacheResult.Found, CacheResult.Missing, CacheResult.Written, CacheResult.Failed, CacheResult.Usage {

  /** The entry is there; the get counts as a use. */
  record Found(String key, Bytes data) implements CacheResult {
    public Found {
      Objects.requireNonNull(key, "key");
      Objects.requireNonNull(data, "data");
    }
  }

  /** There is no entry with this key: never put, removed for the limit, deleted, or lost. */
  record Missing(String key) implements CacheResult {
    public Missing {
      Objects.requireNonNull(key, "key");
    }
  }

  /** A put or delete was applied. */
  record Written(String key) implements CacheResult {
    public Written {
      Objects.requireNonNull(key, "key");
    }
  }

  /** Why a call failed. */
  enum Reason {
    /** The data is larger than the cache's limit. */
    TOO_LARGE,
    /** The data folder's drive has less than {@link PluginCache#DRIVE_RESERVE_BYTES} free. */
    DRIVE_RESERVE,
    /** Anything else: too many outstanding asks, a read or write that failed, no answer in time. */
    OTHER
  }

  /**
   * The call failed; nothing changed. {@code key} is the entry's, or empty for a limit or a usage.
   *
   * @param message what happened, in English, for the log
   */
  record Failed(String key, Reason reason, String message) implements CacheResult {
    public Failed {
      Objects.requireNonNull(key, "key");
      Objects.requireNonNull(reason, "reason");
      Objects.requireNonNull(message, "message");
    }
  }

  /**
   * The cache now.
   *
   * @param entries how many entries it holds
   * @param bytes their data's bytes together
   * @param limit the cache's size, in bytes
   * @param driveReserve whether the last put was refused at the drive's reserve
   */
  record Usage(long entries, long bytes, long limit, boolean driveReserve) implements CacheResult {
    public Usage {
      if (entries < 0 || bytes < 0 || limit < 0) {
        throw new IllegalArgumentException("entries, bytes and limit are not negative");
      }
    }
  }
}
