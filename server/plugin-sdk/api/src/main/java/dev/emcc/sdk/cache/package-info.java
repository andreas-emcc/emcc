/**
 * SDK 1.13.0 (CR-0062 part 1): the plugin cache, a plugin's own binary entries kept by the
 * persistence manager (ADR-0024), with no size limit of its own: the plugin sets one. A cache, not
 * a store: ECore may lose entries, and a plugin works without them. Every answer arrives later as a
 * message.
 *
 * <pre>{@code
 * context.cache().limit(megabytes * 1_048_576L, self, CacheAnswer::new);
 * context.cache().get("wms-tile-cache.3857-z16-256-b8979-4531", self, CacheAnswer::new);
 * }</pre>
 */
@NullMarked
package dev.emcc.sdk.cache;

import org.jspecify.annotations.NullMarked;
