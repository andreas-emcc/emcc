package dev.emcc.plugins.terrain;

import org.jspecify.annotations.Nullable;

/**
 * What a WMS answer (an HTTP result, a plugin cache result or a timer) is about: it travels with the
 * call through ECore and comes back in a {@link HeightsMsg}, so that {@link WmsSource} knows which call it
 * answers. {@code epoch} counts the changes of the server's settings: an answer of an older epoch is
 * ignored, as the question it answered is no longer asked.
 *
 * @param kind what the call was
 * @param tile the tile a tile call is about, else {@code null}
 * @param epoch the source's epoch when the call was made
 */
record WmsOp(Kind kind, WmsGrid.@Nullable Tile tile, long epoch) {

  /** The calls and timers the source makes. */
  enum Kind {
    /** {@code GetCapabilities}. */
    CAPABILITIES,
    /** {@code GetMap} of a tile. */
    FETCH,
    /** A tile read from the plugin cache. */
    TILE_GET,
    /** A tile written to the plugin cache. */
    TILE_PUT,
    /** The layer's bounds read from the plugin cache at start. */
    LAYER_GET,
    /** The layer's bounds written to the plugin cache. */
    LAYER_PUT,
    /** The cache's size set. */
    LIMIT,
    /** The cache's usage asked. */
    USAGE,
    /** A timer: more fetches may start (the rate). */
    RATE_TICK,
    /** A timer: ask the cache's usage. */
    USAGE_TICK,
    /** A timer: read the capabilities again (every hour). */
    CAPABILITIES_TICK
  }

  static WmsOp of(Kind kind, long epoch) {
    return new WmsOp(kind, null, epoch);
  }

  static WmsOp of(Kind kind, WmsGrid.Tile tile, long epoch) {
    return new WmsOp(kind, tile, epoch);
  }
}
