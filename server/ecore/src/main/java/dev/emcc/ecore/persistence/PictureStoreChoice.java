package dev.emcc.ecore.persistence;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * Where an admin keeps the picture (ADR-0068 points 2, 3 and 7): the file store, the default, or
 * PostgreSQL. With the file store, {@code copyBackFrom} names a database to copy the picture from
 * at a start with an empty file store: the one-off copy back.
 *
 * @param database the database when PostgreSQL is chosen; null for the file store
 * @param copyBackFrom the database to copy back from; only with the file store
 * @param maxBacklog with PostgreSQL: the changes that may wait before saved changes are refused (point 9)
 * @param maxAway with PostgreSQL: how long writes may fail before saved changes are refused
 */
public record PictureStoreChoice(
    @Nullable PostgresSettings database, @Nullable PostgresSettings copyBackFrom, int maxBacklog, Duration maxAway) {

  /** The file store, with no copy back: what ECore does unless an admin chooses otherwise. */
  public static final PictureStoreChoice FILES = new PictureStoreChoice(null, null);

  public PictureStoreChoice {
    if (database != null && copyBackFrom != null) {
      throw new IllegalArgumentException("the copy back is into the file store: it cannot be set with PostgreSQL chosen");
    }
    if (maxBacklog < 1 || maxAway.isNegative() || maxAway.isZero()) {
      throw new IllegalArgumentException("the picture's limits must be positive: " + maxBacklog + " changes, " + maxAway);
    }
  }

  /** With the default limits: 100 000 changes, 5 minutes. */
  public PictureStoreChoice(@Nullable PostgresSettings database, @Nullable PostgresSettings copyBackFrom) {
    this(database, copyBackFrom, PictureHealth.DEFAULT_MAX_BACKLOG, PictureHealth.DEFAULT_MAX_AWAY);
  }

  /** The same choice with other limits. */
  public PictureStoreChoice withLimits(int backlog, Duration away) {
    return new PictureStoreChoice(database, copyBackFrom, backlog, away);
  }

  public static PictureStoreChoice postgres(PostgresSettings database) {
    return new PictureStoreChoice(database, null);
  }

  public static PictureStoreChoice filesCopiedBackFrom(PostgresSettings database) {
    return new PictureStoreChoice(null, database);
  }
}
