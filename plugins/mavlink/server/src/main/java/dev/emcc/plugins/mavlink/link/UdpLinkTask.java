package dev.emcc.plugins.mavlink.link;

import dev.emcc.sdk.connection.ConnectionRef;
import dev.emcc.sdk.connection.ConnectionSpec;
import dev.emcc.sdk.connection.ConnectionTask;
import dev.emcc.sdk.connection.TaskContext;
import dev.emcc.sdk.worker.WorkerRef;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.time.InstantSource;
import java.util.UUID;

/**
 * One run of a UDP link (the brief, function 3; ADR-0069 point 7): one socket, bound to the admin's
 * {@code listen} address and port, never a port the system picks, so the controller hears the
 * vehicles from the same port after every restart (the ESA's K1 finding). It sends every frame to the
 * controller's {@code host} and {@code port}, and receives on the same socket in a child. A datagram
 * from another host is dropped and counted; nothing is ever sent to a datagram's source address
 * (ADR-0030).
 */
final class UdpLinkTask implements ConnectionTask<LinkInbox> {

  /** The most bytes of one datagram. */
  static final int MAX_DATAGRAM = 65_507;

  private final LinkConfig link;
  private final UUID session;
  private final WorkerRef<LinkMsg> worker;
  private final InstantSource clock;

  UdpLinkTask(LinkConfig link, UUID session, WorkerRef<LinkMsg> worker, InstantSource clock) {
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
    InetSocketAddress controller = new InetSocketAddress(link.host(), link.port());
    if (controller.isUnresolved()) {
      throw new IOException("cannot find the controller's host " + link.host());
    }
    DatagramSocket socket = task.closeOnStop(new DatagramSocket(null));
    try {
      socket.bind(new InetSocketAddress(InetAddress.getByName(link.listen().address()), link.listen().port()));
    } catch (IOException e) {
      task.send(worker, new LinkMsg.CannotListen(session, link.listen().address() + ":" + link.listen().port(), reason(e)));
      throw e;
    }
    task.listening(socket.getLocalSocketAddress());
    task.peer(controller);
    task.send(worker, new LinkMsg.Up(session, controller.toString()));
    ConnectionRef<LinkInbox> self = task.self();
    task.startChild(ConnectionSpec.of("reader", LinkInbox.class), () -> new Reader(socket, controller.getAddress(), self, run, session, worker, LinkTasks.checkKey(link)));
    try {
      for (LinkInbox item; (item = task.take()) != null; ) {
        switch (item) {
          case LinkInbox.Send send -> {
            byte[] frame = sender.encode(send);
            socket.send(new DatagramPacket(frame, frame.length, controller));
            task.count("frames out", 1);
            task.count("bytes out", frame.length);
          }
          case LinkInbox.Closed closed -> {
            if (closed.run().equals(run)) {
              throw new IOException(closed.reason());
            }
          }
          case LinkInbox.ClientUp up -> { }
          case LinkInbox.Encoded encoded -> { }
          case LinkInbox.Probe probe -> { }
        }
      }
    } catch (SocketException e) {
      if (!task.stopping()) {
        throw e;
      }
    }
  }

  static String reason(Throwable e) {
    return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
  }

  /** Receives on the link's socket; a datagram from another host than the controller's is dropped. */
  private static final class Reader implements ConnectionTask<LinkInbox> {
    private final DatagramSocket socket;
    private final InetAddress controller;
    private final ConnectionRef<LinkInbox> writer;
    private final UUID run;
    private final UUID session;
    private final WorkerRef<LinkMsg> worker;
    private final @org.jspecify.annotations.Nullable String key;

    Reader(DatagramSocket socket, InetAddress controller, ConnectionRef<LinkInbox> writer, UUID run, UUID session, WorkerRef<LinkMsg> worker,
        @org.jspecify.annotations.Nullable String key) {
      this.key = key;
      this.socket = socket;
      this.controller = controller;
      this.writer = writer;
      this.run = run;
      this.session = session;
      this.worker = worker;
    }

    @Override
    public void run(TaskContext<LinkInbox> task) {
      String reason = "the socket was closed";
      var receiver = new Receiver(session, worker, task, writer, key);
      byte[] buffer = new byte[MAX_DATAGRAM];
      try {
        while (!task.stopping()) {
          var packet = new DatagramPacket(buffer, buffer.length);
          socket.receive(packet);
          if (!controller.equals(packet.getAddress())) {
            writer.count("dropped: from another host", 1); // its port is not checked (the brief, function 3)
            continue;
          }
          receiver.datagram(buffer, packet.getLength());
        }
      } catch (IOException e) {
        reason = reason(e);
      } finally {
        if (!task.stopping()) {
          writer.post(new LinkInbox.Closed(run, reason));
        }
      }
    }
  }
}
