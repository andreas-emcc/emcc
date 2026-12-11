package dev.emcc.plugins.mavlink.link;

import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.connection.Backoff;
import dev.emcc.sdk.connection.ConnectionRef;
import dev.emcc.sdk.connection.ConnectionSpec;
import dev.emcc.sdk.connection.ConnectionTask;
import dev.emcc.sdk.connection.Restart;
import dev.emcc.sdk.worker.Overflow;
import dev.emcc.sdk.worker.WorkerRef;
import java.time.Duration;
import java.time.InstantSource;
import java.util.UUID;
import java.util.function.Supplier;

/** Starts a link's connection task, named after the link (the brief, function 2). */
public final class LinkTasks {

  /** The task's inbox: the newest telemetry per vehicle and message, every answer. */
  static final int INBOX = 2_000;
  /** A run that ends starts again after 1 s, then up to 30 s. */
  static final Backoff RESTART = Backoff.exponential(Duration.ofSeconds(1), Duration.ofSeconds(30));

  private LinkTasks() {}

  /**
   * The link's {@link Sender}, signing with the task's {@code keyedSha256} when the link names a key;
   * null when the key is not usable (the brief, function 21: checked once, before the socket opens).
   */
  static @org.jspecify.annotations.Nullable Sender sender(LinkConfig link, dev.emcc.sdk.connection.TaskContext<?> task, InstantSource clock) {
    String key = link.signingKey();
    if (key.isEmpty()) {
      return new Sender();
    }
    try {
      task.keyedSha256(key, new byte[0]);
    } catch (IllegalArgumentException noUsableKey) {
      return null;
    }
    return new Sender(data -> task.keyedSha256(key, data), link.signingLinkId(), clock);
  }

  /** The key the readers check signatures with, or null on a link without one. */
  static @org.jspecify.annotations.Nullable String checkKey(LinkConfig link) {
    return link.signingKey().isEmpty() ? null : link.signingKey();
  }

  /**
   * @throws IllegalArgumentException a task of that name runs
   * @throws IllegalStateException at the plugin's cap of tasks
   */
  public static ConnectionRef<LinkInbox> start(PluginContext context, LinkConfig link, UUID session, WorkerRef<LinkMsg> worker, InstantSource clock) {
    Supplier<ConnectionTask<LinkInbox>> factory = switch (link.transport()) {
      case UDP -> () -> new UdpLinkTask(link, session, worker, clock);
      case TCP -> () -> new TcpLinkTask(link, session, worker, clock);
    };
    ConnectionSpec<LinkInbox> spec = ConnectionSpec.of(link.name(), LinkInbox.class).inbox(INBOX, Overflow.coalesceByKey()).restart(Restart.always(RESTART));
    return context.connections().start(spec, factory, worker, e -> new LinkMsg.TaskEvent(session, e));
  }
}
