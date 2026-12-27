package dev.emcc.plugins.fmv.out;

import dev.emcc.plugins.fmv.out.wms.WmsCache;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.cache.CacheResult;
import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.compute.ComputeEvent;
import dev.emcc.sdk.connection.ConnectionEvent;
import dev.emcc.sdk.document.DocumentResult;
import dev.emcc.sdk.folder.FolderResult;
import dev.emcc.sdk.http.HttpResult;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.service.ServiceResult;
import dev.emcc.sdk.service.ServiceState;
import dev.emcc.sdk.stream.ConversionEvent;

/** The messages of the {@link OutputWorker}: one record per message. */
public sealed interface OutputMsg extends Message {

  /** The plugin's settings, at the start and after each accepted change. */
  record SettingsChanged(JsonObject settings) implements OutputMsg {}

  /** A pose from a sender, for the output link {@code link} (its id). */
  record Declared(String link, DeclaredItem item) implements OutputMsg {}

  /** An item of a kind the channel does not take: none come, since it takes declared kinds only. */
  record Ignored() implements OutputMsg {}

  /** ECore's news of a link's compute task. */
  record Compute(String link, ComputeEvent event) implements OutputMsg {}

  /** ECore's news of a link's sender. */
  record Sender(String link, ConnectionEvent event) implements OutputMsg {}

  /** ECore's news of a link's encoder (part U), of the encoder the link started as its {@code generation}th. */
  record Encoder(String link, int generation, ConversionEvent event) implements OutputMsg {}

  /**
   * A folder's answer for a link's imagery reader: {@code folder} is {@code imagery}; {@code readers}
   * is the generation of the link's readers that asked, so that an answer to readers since replaced is
   * dropped (F1).
   */
  record Folder(String link, String folder, FolderResult result, int readers) implements OutputMsg {}

  /** A GeoTIFF call's answer for a link's imagery reader (M10 F8), of the readers' generation {@code readers}. */
  record GeoTiff(String link, dev.emcc.sdk.folder.GeoTiffResult result, int readers) implements OutputMsg {}

  /**
   * The compute task's totals, once a second; the frames with no imagery on their ground and those
   * with it on only part (M11 F1); the bit errors' events and the blocks they damaged (F5).
   */
  record Rendered(String link, long rendered, long late, long encoderDropped, long encoded, long muxed, long noImagery, long partImagery,
      double renderMs,
      long bitErrorEvents, long bitErrorBlocks) implements OutputMsg {}

  /** The sender's totals, once a second: datagrams and bytes sent, and datagrams dropped for want of room. */
  record Sent(String link, long datagrams, long bytes, long dropped) implements OutputMsg {}

  /** A document answer for the WMS cache: from M11's F3 only the move of its old documents (function 50). */
  record WmsDocument(WmsCache.Op op, String key, DocumentResult result) implements OutputMsg {}

  /** A plugin cache answer for the WMS cache (M11's F3, function 50). */
  record WmsCached(WmsCache.Op op, String key, CacheResult result) implements OutputMsg {}

  /** A WMS tile's fetch answer (F2). */
  record WmsFetched(String key, HttpResult result) implements OutputMsg {}

  /** {@code POST /wms/capabilities} (M10 F9): ask the saved server's capabilities and answer with the source. */
  record WmsCapabilitiesAsked(dev.emcc.sdk.http.EndpointRequest request) implements OutputMsg {}

  /** {@code GET /wms/source} (M10 F9): the last capabilities, the tile counts and F3's reason. */
  record WmsSourceAsked(dev.emcc.sdk.http.EndpointRequest request) implements OutputMsg {}

  /** The answer to a GetCapabilities call to {@code url} (M10 F9). */
  record WmsCapabilitiesFetched(String url, HttpResult result) implements OutputMsg {}

  /** The compute task decoded a link's WMS tile: whether it is one colour (M10's F3, "no imagery for the area"). */
  record WmsLooked(String link, String key, boolean oneColour) implements OutputMsg {}

  /** {@code terrain.heights}' state, from {@code watch} (M12, function 51). */
  record GroundState(ServiceState state) implements OutputMsg {}

  /** The result of a link's ask of {@code terrain.heights}, by the ask's id in the link's {@code GroundPlan}. */
  record Heights(String link, long ask, ServiceResult result) implements OutputMsg {}

  /** An item of {@code fmv.vehicle-video} on the channel {@code vehicle-video} (M12's F5, function 63). */
  record VehicleItem(DeclaredItem item) implements OutputMsg {}

  /** {@code GET /vehicle-links} (function 66): the vehicle links for the panel. */
  record VehicleLinksAsked(dev.emcc.sdk.http.EndpointRequest request) implements OutputMsg {}

  /** Twice a second: a camera that stopped frees its link, a refused start is tried again, the readers go on. */
  record Tick() implements OutputMsg {}
}
