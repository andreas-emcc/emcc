package dev.emcc.ecore.layers;

/**
 * The layer files' limits (ADR-0074 point 9; {@code emc2.layer-files.*}): the largest file in bytes,
 * the most objects, how deep its JSON may nest, the most JSON values (SEC-062), and the imports that
 * run at once per user and on the server.
 */
public record LayerFileLimits(long maxBytes, int maxObjects, int maxDepth, long maxValues, int perUser, int onServer) {

  /**
   * 64 MiB, 100 000 objects, 64 deep, 10 million values, one import per user and two on the server (ADR-0074 point 9;
   * the values, owner in the CDA's session, 2026-12-21).
   */
  public static final LayerFileLimits DEFAULT = new LayerFileLimits(64L * 1024 * 1024, 100_000, 64, 10_000_000, 1, 2);

  /** The largest {@code maxObjects}: the schema's own limit. */
  public static final int MAX_OBJECTS = 100_000;

  /**
   * SEC-062: the heap a file's tree takes per JSON value, rounded up: 100 000 ordinary objects are 7.2 million values
   * and a tree of 428 MB, 62 bytes a value.
   */
  public static final int BYTES_PER_VALUE = 64;

  public LayerFileLimits {
    if (maxBytes < 1024) {
      throw new IllegalArgumentException("max-bytes must be at least 1024: " + maxBytes);
    }
    if (maxObjects < 1 || maxObjects > MAX_OBJECTS) {
      throw new IllegalArgumentException("max-objects must be 1 to " + MAX_OBJECTS + ": " + maxObjects);
    }
    if (maxDepth < 16 || maxDepth > 500) {
      throw new IllegalArgumentException("max-depth must be 16 to 500: " + maxDepth);
    }
    if (maxValues < 1000) {
      throw new IllegalArgumentException("max-values must be at least 1000: " + maxValues);
    }
    if (perUser < 1 || onServer < perUser) {
      throw new IllegalArgumentException("imports per user must be at least 1 and at most those on the server: " + perUser + ", "
          + onServer);
    }
  }

  /**
   * SEC-062: the most JSON values one file may hold on a heap of {@code heapBytes}: {@link #maxValues}, but at most
   * what half the heap holds at {@value #BYTES_PER_VALUE} bytes a value when {@link #onServer} files are read at once
   * (owner in the CDA's session, 2026-12-21), and never fewer than 1000.
   */
  public long valuesOnHeap(long heapBytes) {
    return Math.max(1000, Math.min(maxValues, heapBytes / 2 / onServer / BYTES_PER_VALUE));
  }
}
