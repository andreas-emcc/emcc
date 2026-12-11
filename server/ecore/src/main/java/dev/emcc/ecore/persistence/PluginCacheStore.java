package dev.emcc.ecore.persistence;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plugins' own caches of binary entries (SDK 1.13.0 {@code PluginCache}; CR-0062 part 1, owner APP A, APQ A; ADR-0024):
 * per plugin, a key maps to at most {@value #MAX_ENTRY_BYTES} bytes. <b>A cache, not a store:</b> a plugin works
 * without its entries, so ECore may lose them.
 *
 * <ul>
 *   <li><b>The size:</b> the plugin's limit ({@link #DEFAULT_LIMIT} until it sets one) is the only one. After a
 *       put, and at once after a lower limit, the least recently used entries go until the cache is within it. A get that
 *       finds an entry is a use; a put that is written makes its entry the most recently used.
 *   <li><b>The drive's reserve</b> (APQ A): a put is refused with {@code DRIVE_RESERVE} while the data folder's drive has
 *       less than {@link #DRIVE_RESERVE_BYTES} free; nothing is removed for it. It is checked first, then the
 *       size; a refused put changes nothing.
 *   <li><b>The files:</b> with a data directory, each entry is {@code cache/p-<plugin-id>/e-<key>.bin}, replaced
 *       atomically, and the plugin's limit is {@code cache/p-<plugin-id>/limit} (owner, in the CDA's session, 2026-12-08:
 *       emptying {@code cache/} resets it too). A plugin's index (its keys, sizes and order of use) is built from its
 *       folder at its first call; the order of use across a restart comes from the files' times, which a find updates at
 *       most once a {@link #TOUCH_EVERY_MILLIS minute}. An entry that cannot be read is removed and answers {@code
 *       Missing}. Without a data directory (tests, the memory store), entries live in memory only.
 *   <li><b>The Monitor</b> reads each plugin's {@link #usage(String)}, published after every change.
 * </ul>
 *
 * <p>Not thread-safe: owned by one worker (rule C2), which answers the plugins' calls; only {@link #usage(String)} is read
 * by others.
 */
public final class PluginCacheStore {

  public static final String FOLDER = "cache";

  /** The SDK's {@code PluginCache} figures; ECore's plugin host checks that they are the same (ECore outside it keeps to its own types). */
  public static final int MAX_ENTRY_BYTES = 4 * 1024 * 1024;
  public static final long DEFAULT_LIMIT = 256L * 1024 * 1024;
  public static final long DRIVE_RESERVE_BYTES = 1024L * 1024 * 1024;

  /** Why a put is refused. */
  public enum Reason { TOO_LARGE, DRIVE_RESERVE, OTHER }

  /** The answer to a get, put or delete. */
  public sealed interface Result {
    /** The entry's data, never changed: the plugin host copies it into the SDK's {@code Bytes}. */
    record Found(byte[] data) implements Result {}

    record Missing() implements Result {}

    record Written() implements Result {}

    record Refused(Reason reason, String message) implements Result {}
  }

  /**
   * A plugin's cache now.
   *
   * @param driveReserve whether its last put was refused at the drive's reserve
   */
  public record Usage(long entries, long bytes, long limit, boolean driveReserve) {}

  /** How often a find writes an entry's last use to its file, at most. */
  static final long TOUCH_EVERY_MILLIS = 60_000;

  private static final String LIMIT_FILE = "limit";
  private static final Logger LOG = LoggerFactory.getLogger(PluginCacheStore.class);

  /** One entry in a plugin's index. */
  private static final class Entry {
    final long size;
    long touched; // the last use written to its file, in epoch milliseconds

    Entry(long size, long touched) {
      this.size = size;
      this.touched = touched;
    }
  }

  /** One plugin's cache. */
  private static final class Cache {
    /** In order of use, the least recently used first. */
    final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    /** Without a data directory: the data itself. */
    final Map<String, byte[]> memory = new HashMap<>();
    long bytes;
    long limit = DEFAULT_LIMIT;
    boolean lastPutAtReserve;
  }

  private final @Nullable Path directory;
  private final ToLongFunction<Path> freeBytes;
  private final LongSupplier nowMillis;
  private final Map<String, Cache> caches = new HashMap<>();
  private final Map<String, Usage> published = new ConcurrentHashMap<>();

  /** @param dataDirectory the data directory, or null to keep entries in memory only */
  public PluginCacheStore(@Nullable Path dataDirectory) {
    this(dataDirectory, PluginCacheStore::usableSpace, System::currentTimeMillis);
  }

  /**
   * @param dataDirectory the data directory, or null to keep entries in memory only
   * @param freeBytes development only (M11 C8, {@code emc2.dev.cache-free-bytes}): the drive's free bytes to see
   *     instead of the real ones; null: the real ones
   */
  public static PluginCacheStore of(@Nullable Path dataDirectory, @Nullable Long freeBytes) {
    if (freeBytes == null) {
      return new PluginCacheStore(dataDirectory);
    }
    long fixed = freeBytes;
    return new PluginCacheStore(dataDirectory, path -> fixed, System::currentTimeMillis);
  }

  /** With the drive's free bytes and the time from elsewhere (tests). */
  PluginCacheStore(@Nullable Path dataDirectory, ToLongFunction<Path> freeBytes, LongSupplier nowMillis) {
    this.directory = dataDirectory == null ? null : dataDirectory.toAbsolutePath().normalize().resolve(FOLDER);
    this.freeBytes = Objects.requireNonNull(freeBytes, "freeBytes");
    this.nowMillis = Objects.requireNonNull(nowMillis, "nowMillis");
  }

  public Result get(String pluginId, String key) {
    Cache cache = cache(pluginId);
    Entry entry = cache.entries.get(key); // access order: a find is a use
    if (entry == null) {
      return new Result.Missing();
    }
    if (directory == null) {
      return new Result.Found(Objects.requireNonNull(cache.memory.get(key)));
    }
    Path file = file(pluginId, key);
    byte[] data;
    try {
      data = Files.readAllBytes(file);
    } catch (IOException e) {
      data = null;
      LOG.warn("Cannot read cache entry {} of plugin {}; it is removed: {}", key, pluginId, e.toString());
    }
    if (data == null || data.length != entry.size) {
      if (data != null) {
        LOG.warn("Cache entry {} of plugin {} has {} bytes, not {}; it is removed", key, pluginId, data.length, entry.size);
      }
      remove(pluginId, cache, key);
      publish(pluginId, cache);
      return new Result.Missing();
    }
    long now = nowMillis.getAsLong();
    if (now - entry.touched >= TOUCH_EVERY_MILLIS) {
      try {
        Files.setLastModifiedTime(file, FileTime.fromMillis(now));
        entry.touched = now;
      } catch (IOException e) {
        LOG.debug("Cannot note the use of cache entry {} of plugin {}: {}", key, pluginId, e.toString());
      }
    }
    return new Result.Found(data);
  }

  public Result put(String pluginId, String key, byte[] data) {
    Cache cache = cache(pluginId);
    if (directory != null) {
      long free = freeBytes.applyAsLong(directory);
      if (free < DRIVE_RESERVE_BYTES) {
        if (!cache.lastPutAtReserve) {
          LOG.warn("Plugin {}'s cache put is refused: the data folder's drive has {} bytes free, less than the reserve of {}",
              pluginId, free, DRIVE_RESERVE_BYTES);
        }
        cache.lastPutAtReserve = true;
        publish(pluginId, cache);
        return new Result.Refused(Reason.DRIVE_RESERVE,
            "the data folder's drive has less than " + DRIVE_RESERVE_BYTES + " bytes free");
      }
    }
    cache.lastPutAtReserve = false;
    if (data.length > cache.limit) {
      publish(pluginId, cache);
      return new Result.Refused(Reason.TOO_LARGE,
          "the entry's " + data.length + " bytes are more than the limit of " + cache.limit);
    }
    long now = nowMillis.getAsLong();
    if (directory == null) {
      cache.memory.put(key, data);
    } else {
      try {
        write(file(pluginId, key), data);
      } catch (IOException e) {
        LOG.error("Cannot write cache entry {} of plugin {}", key, pluginId, e);
        publish(pluginId, cache);
        return new Result.Refused(Reason.OTHER, "the entry cannot be stored: " + e.getMessage());
      }
    }
    Entry old = cache.entries.remove(key); // put again, so it is the most recently used
    cache.entries.put(key, new Entry(data.length, now));
    cache.bytes += data.length - (old == null ? 0 : old.size);
    trim(pluginId, cache);
    publish(pluginId, cache);
    return new Result.Written();
  }

  public Result delete(String pluginId, String key) {
    Cache cache = cache(pluginId);
    if (cache.entries.containsKey(key)) {
      remove(pluginId, cache, key);
      publish(pluginId, cache);
    }
    return new Result.Written();
  }

  public Usage limit(String pluginId, long bytes) {
    if (bytes < 0) {
      throw new IllegalArgumentException("a cache's limit is not negative: " + bytes);
    }
    Cache cache = cache(pluginId);
    cache.limit = bytes;
    if (directory != null) {
      try {
        write(folder(pluginId).resolve(LIMIT_FILE), Long.toString(bytes).getBytes(StandardCharsets.US_ASCII));
      } catch (IOException e) { // in force until the next start
        LOG.error("Cannot keep plugin {}'s cache limit of {} bytes for the next start", pluginId, bytes, e);
      }
    }
    trim(pluginId, cache);
    return publish(pluginId, cache);
  }

  public Usage usage(String pluginId) {
    return publish(pluginId, cache(pluginId));
  }

  /** For the Monitor, from any thread: each plugin's cache that has been used since the start, as last changed. */
  public Map<String, Usage> published() {
    return Map.copyOf(published);
  }

  /** For tests: the plugin's keys, the least recently used first. */
  List<String> keysOf(String pluginId) {
    return List.copyOf(cache(pluginId).entries.keySet());
  }

  private Usage publish(String pluginId, Cache cache) {
    Usage usage = new Usage(cache.entries.size(), cache.bytes, cache.limit, cache.lastPutAtReserve);
    published.put(pluginId, usage);
    return usage;
  }

  /** Removes the least recently used entries until the cache is within its limit. */
  private void trim(String pluginId, Cache cache) {
    List<String> gone = new ArrayList<>();
    long bytes = cache.bytes;
    // Through the entries, not get: on an access-ordered map a get is a use, and would reorder it while it is walked.
    for (Iterator<Map.Entry<String, Entry>> it = cache.entries.entrySet().iterator(); bytes > cache.limit && it.hasNext(); ) {
      Map.Entry<String, Entry> e = it.next();
      bytes -= e.getValue().size;
      gone.add(e.getKey());
    }
    gone.forEach(key -> remove(pluginId, cache, key));
  }

  private void remove(String pluginId, Cache cache, String key) {
    Entry old = cache.entries.remove(key);
    if (old == null) {
      return;
    }
    cache.bytes -= old.size;
    if (directory == null) {
      cache.memory.remove(key);
      return;
    }
    try {
      Files.deleteIfExists(file(pluginId, key));
    } catch (IOException e) { // read again at the next start, and removed then if the cache is over its limit
      LOG.warn("Cannot remove cache entry {} of plugin {}: {}", key, pluginId, e.toString());
    }
  }

  private Cache cache(String pluginId) {
    Cache cache = caches.get(pluginId);
    if (cache == null) {
      cache = load(pluginId);
      caches.put(pluginId, cache);
      trim(pluginId, cache);
      publish(pluginId, cache);
    }
    return cache;
  }

  /** The plugin's index from its folder: its entries in the order of their files' times, and its limit. */
  private Cache load(String pluginId) {
    Cache cache = new Cache();
    if (directory == null) {
      return cache;
    }
    Path folder = folder(pluginId);
    if (!Files.isDirectory(folder)) {
      return cache;
    }
    record OnDisk(String key, long size, long time) {}
    List<OnDisk> found = new ArrayList<>();
    List<Path> files;
    try (Stream<Path> listed = Files.list(folder)) {
      files = listed.toList();
    } catch (IOException e) { // a cache, not a store: the plugin starts without its entries
      LOG.error("Cannot list plugin {}'s cache in {}; it starts empty", pluginId, folder, e);
      return cache;
    }
    for (Path f : files) { // each file on its own: one that cannot be read leaves the others in the index
      String name = f.getFileName().toString();
      try {
        if (name.endsWith(".tmp")) {
          Files.deleteIfExists(f); // a write that did not finish
        } else if (name.equals(LIMIT_FILE)) {
          cache.limit = readLimit(pluginId, f);
        } else if (name.startsWith("e-") && name.endsWith(".bin") && validKey(name.substring(2, name.length() - 4))) {
          found.add(new OnDisk(name.substring(2, name.length() - 4), Files.size(f), Files.getLastModifiedTime(f).toMillis()));
        }
      } catch (IOException e) {
        LOG.warn("Cannot read {} of plugin {}'s cache; it is left out: {}", f, pluginId, e.toString());
      }
    }
    found.sort(Comparator.comparingLong(OnDisk::time).thenComparing(OnDisk::key)); // a tie in a set order
    for (OnDisk f : found) {
      cache.entries.put(f.key(), new Entry(f.size(), f.time()));
      cache.bytes += f.size();
    }
    LOG.info("Plugin {}'s cache: {} entries, {} bytes, limit {} bytes", pluginId, cache.entries.size(), cache.bytes, cache.limit);
    return cache;
  }

  private static long readLimit(String pluginId, Path file) {
    try {
      long limit = Long.parseLong(Files.readString(file, StandardCharsets.US_ASCII).strip());
      if (limit >= 0) {
        return limit;
      }
    } catch (IOException | NumberFormatException e) {
      // the default below
    }
    LOG.warn("Plugin {}'s cache limit in {} cannot be read; the default of {} bytes holds until the plugin sets one",
        pluginId, file, DEFAULT_LIMIT);
    return DEFAULT_LIMIT;
  }

  /** The SDK's cache keys are its document keys ({@code PluginCache.checkKey}). */
  private static boolean validKey(String key) {
    return PluginDocumentStore.checkKey(key) == null;
  }

  private Path folder(String pluginId) {
    return Objects.requireNonNull(directory).resolve("p-" + pluginId);
  }

  private Path file(String pluginId, String key) {
    return folder(pluginId).resolve("e-" + key + ".bin");
  }

  /** The drive's usable bytes; 0 when it cannot be read, so a put is refused rather than fill an unknown drive. */
  private static long usableSpace(Path folder) {
    try {
      Path existing = folder;
      while (existing != null && !Files.exists(existing)) {
        existing = existing.getParent();
      }
      return existing == null ? 0 : Files.getFileStore(existing).getUsableSpace();
    } catch (IOException e) {
      LOG.warn("Cannot read the free space of the drive of {}: {}", folder, e.toString());
      return 0;
    }
  }

  /** Writes {@code data} to a temporary file, makes it durable, then renames it over {@code target}. */
  private static void write(Path target, byte[] data) throws IOException {
    Files.createDirectories(target.getParent());
    Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
    try (FileOutputStream out = new FileOutputStream(temporary.toFile())) {
      out.write(data);
      out.getChannel().force(true);
    }
    try {
      Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }
}
