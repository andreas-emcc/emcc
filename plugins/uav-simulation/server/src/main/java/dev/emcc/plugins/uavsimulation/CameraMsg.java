package dev.emcc.plugins.uavsimulation;

import dev.emcc.sdk.Message;
import dev.emcc.sdk.channel.ChannelItem;
import dev.emcc.sdk.channel.ChannelList;
import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.document.DocumentResult;
import dev.emcc.sdk.http.EndpointRequest;
import dev.emcc.sdk.store.QueryResult;
import dev.emcc.sdk.store.StoreUpdate;
import java.util.UUID;

/** The messages of the {@code cameras} worker, which owns the cameras and their state. */
sealed interface CameraMsg extends Message {

  /**
   * The store subscription on the cameras' platforms and targets in Simulation (M10's V6, function 20):
   * a snapshot, or changes. {@code generation} names the subscription; an older one's are ignored.
   */
  record Updated(long generation, StoreUpdate update) implements CameraMsg {}

  /**
   * The subscription on all of Simulation for the tracks' record (brief function 21), held while a
   * camera with the 3D models checkbox on runs; {@code generation} names it, and an older one's are ignored.
   */
  record Tracks(long generation, StoreUpdate update) implements CameraMsg {}

  /** The output channels on offer, from {@code channels().watch}: the current list, then each change (brief function 9). */
  record Outputs(ChannelList list) implements CameraMsg {}

  /**
   * An item of the camera-control channel (M11, brief functions 27 to 29): {@code uav-simulation.camera-control},
   * its id the platform's object id; ECore has checked it against the kind's schema.
   */
  record Control(DeclaredItem item) implements CameraMsg {}

  /** One of the SDK's items on the camera-control channel, which takes none (function 27): never sent, ignored. */
  record NotControl(ChannelItem item) implements CameraMsg {}

  /** The answer to the query made when changes come before any snapshot, for subscription {@code generation}. */
  record Found(long generation, QueryResult result) implements CameraMsg {}

  /** What a request waited for a query for (function 20): New camera, a change, or an import. */
  enum Check {
    CREATE,
    CHANGE,
    IMPORT,
    /** M11's V2: a scenario's cameras, whose platforms and targets are looked up by id. */
    SCENARIO
  }

  /**
   * The answer to the query a request waited for: the objects it names that the worker does not follow,
   * or, for an import, Simulation's. {@code due} is when the request must have its answer (from its
   * deadline, less a margin for the reply); an answer handled later is taken as none.
   */
  record Checked(EndpointRequest request, Check check, java.time.Instant due, QueryResult result) implements CameraMsg {}

  /** A running camera's frame timer (brief function 7). */
  record Tick(UUID camera) implements CameraMsg {}

  /** The status timer: once a minute, for the per-minute counts (brief function 10). */
  record Report() implements CameraMsg {}

  /** The answer to a read or write of a plugin document. */
  record Document(DocumentResult result) implements CameraMsg {}

  /** {@code GET /cameras}. */
  record Get(EndpointRequest request) implements CameraMsg {}

  /** {@code GET /footprints}: the running cameras' fields of view (M10's V4, brief function 18). */
  record Footprints(EndpointRequest request) implements CameraMsg {}

  /** {@code GET /cameras/export}: the cameras' file (M10's V5, brief function 19). */
  record Export(EndpointRequest request) implements CameraMsg {}

  /** {@code POST /cameras/import}: a cameras' file, whose cameras are added (M10's V5, brief function 19). */
  record Import(EndpointRequest request) implements CameraMsg {}

  /** {@code POST /cameras/scenario}: a scenario's cameras' part, with its old-to-new ids (M11's V2, brief function 33). */
  record Scenario(EndpointRequest request) implements CameraMsg {}

  /** {@code POST /cameras}: a new camera. */
  record Create(EndpointRequest request) implements CameraMsg {}

  /** {@code POST /cameras/{id}}: a change. */
  record Change(EndpointRequest request) implements CameraMsg {}

  /** {@code POST /cameras/{id}/remove}. */
  record Remove(EndpointRequest request) implements CameraMsg {}

  /** {@code POST /cameras/{id}/start}. */
  record Start(EndpointRequest request) implements CameraMsg {}

  /** {@code POST /cameras/{id}/stop}. */
  record Stop(EndpointRequest request) implements CameraMsg {}
}
