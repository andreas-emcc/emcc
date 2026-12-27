package dev.emcc.plugins.terrain;

import dev.emcc.sdk.Message;
import dev.emcc.sdk.cache.CacheResult;
import dev.emcc.sdk.http.HttpResult;
import dev.emcc.sdk.folder.FolderResult;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.http.EndpointRequest;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.service.ServiceCall;
import dev.emcc.sdk.worker.Reply;

/** The messages of the {@code heights} worker, which owns the index, the cache and who is computing. */
sealed interface HeightsMsg extends Message {

  /** The plugin has started: read the settings and make the index. */
  record Begin() implements HeightsMsg {}

  /** An accepted settings change, complete. */
  record SettingsChanged(JsonObject settings) implements HeightsMsg {}

  /** The answer to a folder call made in {@code generation} of the index. */
  record FolderDone(long generation, Work work, FolderResult result) implements HeightsMsg {}

  /** The answer to a GeoTIFF call (function 13) made in {@code generation} of the index. */
  record GeoTiffDone(long generation, Work work, GeoTiffResult result) implements HeightsMsg {}

  /** A call was answered {@code BUSY} with none of ours in progress: ask again. */
  record RetryPump(long generation) implements HeightsMsg {}

  /** The answer to an outbound HTTP call of the WMS source (function 14). */
  record WmsHttp(WmsOp op, HttpResult result) implements HeightsMsg {}

  /** The answer to a plugin cache call of the WMS source. */
  record WmsCacheDone(WmsOp op, CacheResult result) implements HeightsMsg {}

  /** A timer of the WMS source fired. */
  record WmsTimer(WmsOp op) implements HeightsMsg {}

  /** {@code POST /wms/capabilities} (an admin presses Get layers). */
  record WmsCapabilitiesAsk(EndpointRequest request) implements HeightsMsg {}

  /** {@code GET /wms/source}. */
  record WmsSourceAsk(EndpointRequest request) implements HeightsMsg {}

  /** A request has waited as long as it waits for WMS tiles (2 s before its timeout): it goes on without those that have not come. */
  record WmsDeadline(long requestId) implements HeightsMsg {}

  /** {@code POST /viewshed}. */
  record Viewshed(EndpointRequest request) implements HeightsMsg {}

  /** {@code POST /heightmap}. */
  record HeightMap(EndpointRequest request) implements HeightsMsg {}

  /** A compute worker's answer for a height map request. */
  record MapReply(long requestId, Reply<MapComputed> reply) implements HeightsMsg {}

  /** A call of the service {@code terrain.heights} (function 15). */
  record Call(ServiceCall call) implements HeightsMsg {}

  /** A compute worker's answer for a service call. */
  record HeightsReply(long requestId, Reply<HeightsComputed> reply) implements HeightsMsg {}

  /** {@code GET /heights} (function 18). */
  record Lookup(EndpointRequest request) implements HeightsMsg {}

  /** A compute worker's answer for a lookup. */
  record PointsReply(long requestId, Reply<PointsComputed> reply) implements HeightsMsg {}

  /** {@code GET /status}. */
  record Status(EndpointRequest request) implements HeightsMsg {}

  /** A compute worker's answer for a request. */
  record ComputeReply(long requestId, Reply<Computed> reply) implements HeightsMsg {}

  /** A request has taken as long as the setting allows. */
  record RequestTimeout(long requestId) implements HeightsMsg {}
}
