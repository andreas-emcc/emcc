package dev.emcc.plugins.mavlink.vehicle;

import dev.emcc.plugins.mavlink.link.LinkMsg;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.channel.ChannelList;
import dev.emcc.sdk.document.DocumentResult;
import dev.emcc.sdk.http.EndpointRequest;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.store.ChangeOutcome;
import dev.emcc.sdk.store.QueryResult;
import dev.emcc.sdk.worker.WorkerRef;
import java.util.List;

/** The messages of the links' manager, {@link LinksWorker}. */
public sealed interface LinksMsg extends Message {

  /** The link workers, once, from the plugin's init: the manager gives each link one of them. */
  record Slots(List<WorkerRef<LinkMsg>> workers) implements LinksMsg {
    public Slots {
      workers = List.copyOf(workers);
    }
  }

  /** The plugin's settings, at the start and after each change. */
  record SettingsChanged(JsonObject settings) implements LinksMsg {}

  /** A link worker's state for the status. */
  record State(int slot, String linkId, String name, String state, boolean degraded) implements LinksMsg {}

  /** A running link's view for {@code GET vehicles}, once a second from its worker; null when it stopped. */
  record View(int slot, String linkId, @org.jspecify.annotations.Nullable LinkView view) implements LinksMsg {}

  /** {@code GET vehicles}; ECore checked {@code plugin.mavlink.view}. */
  record Vehicles(EndpointRequest request) implements LinksMsg {}

  /** The index of the links that have a document, read or written. */
  record Index(DocumentResult result) implements LinksMsg {}

  /** A removed link's document, read. */
  record RemovedDocument(String linkId, DocumentResult result) implements LinksMsg {}

  /** A removed link's layer and objects, found. */
  record RemovedFound(String linkId, QueryResult result) implements LinksMsg {}

  /** A removed link's object or layer, deleted. */
  record RemovedDeleted(String linkId, boolean layer, ChangeOutcome outcome) implements LinksMsg {}

  /** A document deleted. */
  record DocumentDeleted(DocumentResult result) implements LinksMsg {}

  /** The channels, at the start and after each change: the manager finds {@code uav-simulation}'s camera-control channel. */
  record Channels(ChannelList list) implements LinksMsg {}

  /** {@code POST vehicles/{id}/hand-over} ({@code give}) or {@code take-back}; ECore checked {@code plugin.mavlink.control}. */
  record HandOver(EndpointRequest request, boolean give) implements LinksMsg {}

  /** {@code GET vehicles/{id}/mission}; ECore checked {@code plugin.mavlink.view}. */
  record Mission(EndpointRequest request) implements LinksMsg {}
}
