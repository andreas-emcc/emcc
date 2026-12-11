package dev.emcc.ecore.persistence;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.store.PictureSnapshot;
import dev.emcc.ecore.store.PictureState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Opens the store an admin chose for the picture (ADR-0068), and makes the copies between the
 * stores at a start (point 7). Neither copy writes into a store that is not empty, and neither
 * changes the store it copies from.
 */
public final class PictureStores {

  private static final Logger LOG = LoggerFactory.getLogger(PictureStores.class);

  private PictureStores() {}

  /**
   * The chosen store, not yet loaded. With PostgreSQL and an empty database, the file store's
   * picture in {@code dataDirectory} is copied in first; with the file store, an empty one, and a
   * database to copy back from, that database's picture is copied into the files first. A copy
   * whose counts or contents do not match throws, so that ECore does not start.
   */
  public static PictureStore open(PictureStoreChoice choice, @Nullable Path dataDirectory, ModelJson json, Clock clock) {
    PostgresSettings database = choice.database();
    if (database != null) {
      PostgresPictureStore store = new PostgresPictureStore(database, json, clock, choice.maxBacklog(), choice.maxAway());
      try {
        if (store.isEmpty() && dataDirectory != null && holdsAPicture(dataDirectory)) {
          copyIn(store, dataDirectory, json, clock);
        }
      } catch (RuntimeException e) {
        store.close();
        throw e;
      }
      return store;
    }
    if (dataDirectory == null) {
      return new MemoryStore();
    }
    PostgresSettings from = choice.copyBackFrom();
    if (from != null) {
      if (holdsAPicture(dataDirectory)) {
        LOG.warn("The picture is not copied back from {}: the file store in {} is not empty. Remove the copy-back setting",
            from, dataDirectory);
      } else {
        copyBack(from, dataDirectory, json, clock);
      }
    }
    return new FileStore(dataDirectory, json);
  }

  private static boolean holdsAPicture(Path dataDirectory) {
    return Files.exists(dataDirectory.resolve(FileStore.SNAPSHOT)) || Files.exists(dataDirectory.resolve(FileStore.JOURNAL));
  }

  private static void copyIn(PostgresPictureStore store, Path dataDirectory, ModelJson json, Clock clock) {
    long started = System.nanoTime();
    PictureSnapshot files;
    try (FileStore source = new FileStore(dataDirectory, json)) {
      files = picture(source.load());
    }
    // Compared inside the copy's transaction: a mismatch rolls it back, so the database stays empty
    // and the next start copies again rather than taking an unchecked copy (C3).
    PictureSnapshot copied = store.copyIn(files, clock.instant(), read -> check("in", files, read));
    LOG.info("Copied the picture into {}: {} layers and {} objects, in {} ms; the file store in {} is left as it was",
        store.settingsText(), copied.layers().size(), copied.objects().size(), (System.nanoTime() - started) / 1_000_000,
        dataDirectory);
  }

  private static void copyBack(PostgresSettings from, Path dataDirectory, ModelJson json, Clock clock) {
    copyBack(from, dataDirectory, json, clock, (database, copied) -> check("back", database, copied));
  }

  /** The copy back with its check given, so that a test can make it fail. */
  static void copyBack(PostgresSettings from, Path dataDirectory, ModelJson json, Clock clock,
      BiConsumer<PictureSnapshot, PictureSnapshot> check) {
    long started = System.nanoTime();
    PictureSnapshot database;
    try (PostgresPictureStore source = new PostgresPictureStore(from, json, clock)) {
      database = source.load().snapshot();
    }
    PictureSnapshot copied;
    try (FileStore files = new FileStore(dataDirectory, json)) {
      files.load();
      files.replaceWith(database);
      copied = files.load().snapshot();
    }
    try {
      check.accept(database, copied);
    } catch (RuntimeException e) {
      removeCopy(dataDirectory);
      throw e;
    }
    LOG.info("Copied the picture back from {} into the file store in {}: {} layers and {} objects, in {} ms; the database "
        + "is left as it was. Remove the copy-back setting", from, dataDirectory, copied.layers().size(), copied.objects().size(),
        (System.nanoTime() - started) / 1_000_000);
  }

  /**
   * A copy back that does not match leaves no picture behind (C3): the folder held neither file
   * before it, so the next start copies again rather than taking an unchecked copy.
   */
  private static void removeCopy(Path dataDirectory) {
    for (String name : List.of(FileStore.SNAPSHOT, FileStore.JOURNAL)) {
      try {
        Files.deleteIfExists(dataDirectory.resolve(name));
      } catch (IOException e) {
        LOG.error("The copy back that did not match could not be removed: delete {} in {} before the next start", name,
            dataDirectory, e);
      }
    }
  }

  private static PictureSnapshot picture(PictureStore.Stored stored) {
    PictureState state = PictureState.of(stored.snapshot());
    stored.journal().forEach(state::apply);
    return state.snapshot();
  }

  private static void check(String direction, PictureSnapshot from, PictureSnapshot to) {
    if (from.layers().size() != to.layers().size() || from.objects().size() != to.objects().size()) {
      throw new IllegalStateException("The picture's copy " + direction + " does not match: " + from.layers().size()
          + " layers and " + from.objects().size() + " objects copied, " + to.layers().size() + " layers and "
          + to.objects().size() + " objects read back");
    }
    if (!new HashSet<>(from.layers()).equals(new HashSet<>(to.layers())) || !new HashSet<>(from.objects()).equals(new HashSet<>(to.objects()))) {
      throw new IllegalStateException("The picture's copy " + direction + " does not match: the counts are equal, but not every "
          + "layer and object read back equals the one copied");
    }
  }
}
