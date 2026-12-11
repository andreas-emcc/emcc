package dev.emcc.plugins.mavlink.link;

import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.connection.ConnectionRef;
import dev.emcc.sdk.worker.Coalescing;
import java.util.UUID;

/** What goes into a link task's inbox, from the link's worker and from the task's own children. */
public sealed interface LinkInbox extends Message {

  /**
   * One message to send from a vehicle's component. The task gives it its sequence number, encodes
   * it and, with a key, signs it. A later one with the same key replaces it while it waits: the
   * worker keys telemetry by vehicle, component and message, and every answer by a key of its own.
   */
  record Send(int system, int component, MavMessage message, String key) implements LinkInbox, Coalescing {
    @Override
    public Object coalesceKey() {
      return key;
    }
  }

  /** A socket's reader has ended: the run of the same id ends too, and ECore starts the link again. */
  record Closed(UUID run, String reason) implements LinkInbox {}

  /** A TCP controller has connected: the task sends its frames to this writer from now on. */
  record ClientUp(ConnectionRef<LinkInbox> writer, UUID run, String peer) implements LinkInbox {}

  /** One encoded frame for a TCP controller's writer. */
  record Encoded(Bytes frame) implements LinkInbox {}

  /** Asks nothing: its post's result says whether a task still runs. */
  record Probe() implements LinkInbox {}
}
