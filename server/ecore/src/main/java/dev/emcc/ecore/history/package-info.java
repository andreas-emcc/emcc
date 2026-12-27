/**
 * Thinning out old history (ADR-0073): ECore's history worker, which copies the moves to keep of an
 * old day of the PostgreSQL event table into a new table and swaps it for the day's partition. It
 * has the second database connection, for old partitions only (ADR-0068 point 8). The statements
 * and the measurements are in {@code server/docs/history-thinning.md}.
 * Everything is non-null unless marked {@code @Nullable}.
 */
@NullMarked
package dev.emcc.ecore.history;

import org.jspecify.annotations.NullMarked;
