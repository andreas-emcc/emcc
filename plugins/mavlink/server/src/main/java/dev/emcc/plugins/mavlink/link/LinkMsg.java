package dev.emcc.plugins.mavlink.link;

import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.channel.ChannelId;
import dev.emcc.sdk.connection.ConnectionEvent;
import dev.emcc.sdk.document.DocumentResult;
import dev.emcc.sdk.http.EndpointRequest;
import dev.emcc.sdk.store.ChangeOutcome;
import dev.emcc.sdk.store.QueryResult;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The messages of a link's worker. A worker runs one link at a time; each start of a link is a new
 * {@code session}, and whatever comes from an earlier session (a task's news, a late answer) is
 * ignored.
 */
public sealed interface LinkMsg extends Message {

  /** The link this worker runs from now on, or {@code null} for none: its task stops, its vehicles stay. */
  record Assign(@Nullable LinkConfig link) implements LinkMsg {}

  /** ECore's news of the link's task. */
  record TaskEvent(UUID session, ConnectionEvent event) implements LinkMsg {}

  /** The task's socket is bound (UDP) or listening (TCP). */
  record Up(UUID session, String detail) implements LinkMsg {}

  /** The link names a signing key the server has no usable key for (the brief, function 21): no socket opened. */
  record KeyNotUsable(UUID session) implements LinkMsg {}

  /** The task could not bind its address. */
  record CannotListen(UUID session, String address, String reason) implements LinkMsg {}

  /** A TCP controller connected or went. */
  record Controller(UUID session, boolean connected, String detail) implements LinkMsg {}

  /** One message from the controller, its frame checked. */
  record Received(UUID session, int system, int component, MavMessage message) implements LinkMsg {}

  /** The link's plugin document, read. */
  record DocumentRead(UUID session, DocumentResult result) implements LinkMsg {}

  /** A document written or deleted. */
  record DocumentWritten(DocumentResult result) implements LinkMsg {}

  /** The link's layer and objects, found. */
  record Found(UUID session, QueryResult result) implements LinkMsg {}

  /** The answer to the layer's create or update. */
  record LayerWritten(UUID session, UUID layer, ChangeOutcome outcome) implements LinkMsg {}

  /** The answer to a vehicle's create, update or delete; {@code vehicle} is its item id, or empty for a removed one. */
  record VehicleWritten(UUID session, String vehicle, ChangeOutcome outcome) implements LinkMsg {}

  /** Try again to start the link (no Simulation workspace yet). */
  record Retry(UUID session) implements LinkMsg {}

  /** The telemetry's clock: {@code fast} at 4 Hz, otherwise 1 Hz (the saves too). */
  record Tick(UUID session, boolean fast) implements LinkMsg {}

  /** The flight model's clock, 10 Hz (the brief, function 13). */
  record Step(UUID session) implements LinkMsg {}

  /** The channel that takes {@code uav-simulation.camera-control}, or {@code null} for none (the brief, function 17); kept across the link's sessions. */
  record CameraChannel(@Nullable ChannelId channel) implements LinkMsg {}

  /** The channels that take {@code fmv.vehicle-video}, in the list's order (the brief, function 32); kept across the link's sessions. */
  record VideoChannels(List<ChannelId> channels) implements LinkMsg {
    public VideoChannels {
      channels = List.copyOf(channels);
    }
  }

  /** The video announcements' repeat, every 5 s (function 32, M16); not tied to a session. */
  record VideoTick() implements LinkMsg {}

  /**
   * {@code POST vehicles/{id}/hand-over} or {@code take-back} for one of this link's vehicles, by its
   * item id; the manager checked the permissions. The worker answers the request.
   */
  record HandOver(EndpointRequest request, String vehicle, boolean give) implements LinkMsg {}

  /** A vehicle's mission document ({@code mission.<vehicle id>}), read at the link's start (the brief, function 15). */
  record MissionRead(UUID session, String vehicle, DocumentResult result) implements LinkMsg {}

  /** {@code GET vehicles/{id}/mission} for one of this link's vehicles; the manager checked the permissions. The worker answers. */
  record MissionGet(EndpointRequest request, String vehicle) implements LinkMsg {}
}
