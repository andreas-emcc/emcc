package dev.emcc.plugins.mavlink.link;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.connection.ConnectionRef;
import dev.emcc.sdk.connection.ConnectionSpec;
import dev.emcc.sdk.connection.ConnectionTask;
import dev.emcc.sdk.connection.TaskContext;
import dev.emcc.sdk.worker.SendResult;
import dev.emcc.sdk.worker.WorkerRef;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.InstantSource;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One run of a TCP link (the brief, function 4): listens on the admin's address, loopback unless an
 * admin sets another, for one controller. A second connection while one is open is closed at once and
 * counted. This task encodes every frame and passes it to the controller's writer; a child accepts,
 * and each controller has a writer and a reader of its own.
 */
final class TcpLinkTask implements ConnectionTask<LinkInbox> {
  /** A controller silent this long is gone (FW-2): five of QGroundControl's heartbeats, as the link's "heard". */
  static final int READ_TIMEOUT_MILLIS = 5_000;
  /** The acceptor's look at its inbox at each accept: the least a poll waits. */
  private static final java.time.Duration GONE_WAIT = java.time.Duration.ofMillis(1);


  private final LinkConfig link;
  private final UUID session;
  private final WorkerRef<LinkMsg> worker;
  private final InstantSource clock;

  TcpLinkTask(LinkConfig link, UUID session, WorkerRef<LinkMsg> worker, InstantSource clock) {
    this.link = link;
    this.session = session;
    this.worker = worker;
    this.clock = clock;
  }

  @Override
  public void run(TaskContext<LinkInbox> task) throws IOException {
    UUID run = UUID.randomUUID();
    task.detail("status", link.where() + (link.signingKey().isEmpty() ? ", unsigned" : ", signed"));
    Sender sender = LinkTasks.sender(link, task, clock);
    if (sender == null) {
      task.send(worker, new LinkMsg.KeyNotUsable(session)); // no socket opens; the worker stops the task
      return;
    }
    ServerSocket server = task.closeOnStop(new ServerSocket());
    try {
      server.bind(new InetSocketAddress(InetAddress.getByName(link.listen().address()), link.listen().port()));
    } catch (IOException e) {
      task.send(worker, new LinkMsg.CannotListen(session, link.listen().address() + ":" + link.listen().port(), UdpLinkTask.reason(e)));
      throw e;
    }
    task.listening(server.getLocalSocketAddress());
    task.send(worker, new LinkMsg.Up(session, "listening"));
    ConnectionRef<LinkInbox> self = task.self();
    task.startChild(ConnectionSpec.of("accept", LinkInbox.class), () -> new Acceptor(server, self, run, session, worker, LinkTasks.checkKey(link)));
    ConnectionRef<LinkInbox> writer = null;
    try {
      for (LinkInbox item; (item = task.take()) != null; ) {
        switch (item) {
          case LinkInbox.Send send -> {
            if (writer == null) {
              continue; // a TCP link sends while a controller is connected
            }
            if (writer.post(new LinkInbox.Encoded(Bytes.of(sender.encode(send)))) == SendResult.CLOSED) {
              writer = null;
            }
          }
          case LinkInbox.ClientUp up -> {
            writer = up.writer();
            task.send(worker, new LinkMsg.Controller(session, true, up.peer()));
          }
          case LinkInbox.Closed closed -> {
            if (closed.run().equals(run)) {
              throw new IOException(closed.reason());
            }
            writer = null;
            task.send(worker, new LinkMsg.Controller(session, false, closed.reason()));
          }
          case LinkInbox.Encoded encoded -> { }
          case LinkInbox.Probe probe -> { }
        }
      }
    } catch (IOException e) {
      if (!task.stopping()) {
        throw e;
      }
    }
  }

  /** Accepts controllers, one at a time; tells the link's task when the server socket fails. */
  private static final class Acceptor implements ConnectionTask<LinkInbox> {
    private final ServerSocket server;
    private final ConnectionRef<LinkInbox> parent;
    private final UUID run;
    private final UUID session;
    private final WorkerRef<LinkMsg> worker;
    private final @Nullable String key;

    Acceptor(ServerSocket server, ConnectionRef<LinkInbox> parent, UUID run, UUID session, WorkerRef<LinkMsg> worker, @Nullable String key) {
      this.key = key;
      this.server = server;
      this.parent = parent;
      this.run = run;
      this.session = session;
      this.worker = worker;
    }

    @Override
    public void run(TaskContext<LinkInbox> task) {
      String reason = "the server socket was closed";
      int clients = 0;
      @Nullable ConnectionRef<LinkInbox> current = null;
      @Nullable UUID currentRun = null;
      try {
        while (!task.stopping()) {
          Socket client = server.accept();
          // The reader says here first that its controller went, before its writer closes the socket: a station that
          // reconnects at once, while the old tasks are still ending, is then served, not refused as a second one.
          for (LinkInbox item; current != null && (item = task.poll(GONE_WAIT)) != null; ) {
            if (item instanceof LinkInbox.Closed closed && closed.run().equals(currentRun)) {
              current = null;
            }
          }
          if (current != null && current.post(new LinkInbox.Probe()) != SendResult.CLOSED) {
            client.close();
            parent.count("dropped: second controller refused", 1);
            continue;
          }
          try {
            currentRun = UUID.randomUUID();
            current = start(task, client, "controller-" + (++clients), currentRun);
          } catch (IllegalStateException | IOException atTheCapOrFailed) {
            client.close();
            parent.count("dropped: second controller refused", 1);
          }
        }
      } catch (IOException e) {
        reason = UdpLinkTask.reason(e);
      } finally {
        if (!task.stopping()) {
          parent.post(new LinkInbox.Closed(run, reason));
        }
      }
    }

    private ConnectionRef<LinkInbox> start(TaskContext<LinkInbox> task, Socket client, String name, UUID clientRun) throws IOException {
      client.setTcpNoDelay(true);
      // A controller that goes without a FIN or RST (a radio drop, a lost Wi-Fi) leaves the connection half open, and a
      // second one is refused while it lasts (function 4). QGroundControl sends a heartbeat every second, so 5 s of
      // silence ends it and frees the place for its reconnection (the external review's FW-2); keep-alive is the OS's own
      // check on top.
      client.setKeepAlive(true);
      client.setSoTimeout(READ_TIMEOUT_MILLIS);
      ConnectionRef<LinkInbox> writer = task.startChild(ConnectionSpec.of(name, LinkInbox.class).inbox(10_000, dev.emcc.sdk.worker.Overflow.dropNewest()),
          () -> new ClientWriter(client, parent));
      try {
        task.startChild(ConnectionSpec.of(name + "-reader", LinkInbox.class), () -> new ClientReader(client, writer, parent, task.self(), clientRun, session, worker, key));
      } catch (IllegalStateException atTheCap) {
        writer.stop();
        throw atTheCap;
      }
      parent.post(new LinkInbox.ClientUp(writer, clientRun, String.valueOf(client.getRemoteSocketAddress())));
      return writer;
    }
  }

  /** Writes the encoded frames to the controller, until it goes or the task is stopped. */
  private static final class ClientWriter implements ConnectionTask<LinkInbox> {
    private final Socket socket;
    private final ConnectionRef<LinkInbox> link;

    ClientWriter(Socket socket, ConnectionRef<LinkInbox> link) {
      this.socket = socket;
      this.link = link;
    }

    @Override
    public void run(TaskContext<LinkInbox> task) {
      task.closeOnStop(socket);
      task.peer(socket.getRemoteSocketAddress());
      try (socket) {
        OutputStream out = socket.getOutputStream();
        for (LinkInbox item; (item = task.take()) != null; ) {
          if (item instanceof LinkInbox.Encoded e) {
            byte[] frame = e.frame().toArray();
            out.write(frame);
            out.flush();
            link.count("frames out", 1);
            link.count("bytes out", frame.length);
          } else if (item instanceof LinkInbox.Closed) {
            return; // the reader saw the controller go
          }
        }
      } catch (IOException e) {
        // a controller that goes is no failure of the link; its reader reports it
      }
    }
  }

  /** Reads the controller's stream, and tells the writer and the link's task when it goes. */
  private static final class ClientReader implements ConnectionTask<LinkInbox> {
    private final Socket socket;
    private final ConnectionRef<LinkInbox> writer;
    private final ConnectionRef<LinkInbox> link;
    private final ConnectionRef<LinkInbox> acceptor;
    private final UUID run;
    private final UUID session;
    private final WorkerRef<LinkMsg> worker;
    private final @Nullable String key;

    ClientReader(Socket socket, ConnectionRef<LinkInbox> writer, ConnectionRef<LinkInbox> link, ConnectionRef<LinkInbox> acceptor, UUID run,
        UUID session, WorkerRef<LinkMsg> worker, @Nullable String key) {
      this.key = key;
      this.socket = socket;
      this.writer = writer;
      this.link = link;
      this.acceptor = acceptor;
      this.run = run;
      this.session = session;
      this.worker = worker;
    }

    @Override
    public void run(TaskContext<LinkInbox> task) {
      task.closeOnStop(socket);
      String reason = "the controller closed the connection";
      var receiver = new Receiver(session, worker, task, link, key);
      byte[] chunk = new byte[8192];
      try {
        InputStream in = socket.getInputStream();
        for (int n; !task.stopping() && (n = in.read(chunk)) >= 0; ) {
          receiver.stream(chunk, n);
        }
      } catch (SocketTimeoutException e) {
        reason = "nothing heard from the controller for " + READ_TIMEOUT_MILLIS / 1000 + " s";
      } catch (IOException e) {
        reason = UdpLinkTask.reason(e);
      } finally {
        if (!task.stopping()) {
          acceptor.post(new LinkInbox.Closed(run, reason)); // first: the writer's close is what the controller sees
          writer.post(new LinkInbox.Closed(run, reason));
          link.post(new LinkInbox.Closed(run, reason));
        }
      }
    }
  }
}
