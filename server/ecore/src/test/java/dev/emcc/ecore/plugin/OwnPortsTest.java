package dev.emcc.ecore.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.runtime.RuntimeConfig;
import dev.emcc.ecore.runtime.WorkerRuntime;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.connection.ConnectionEvent;
import dev.emcc.sdk.connection.ConnectionRef;
import dev.emcc.sdk.connection.ConnectionSpec;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Owner AMK A (2026-12-02): no plugin's link takes the server's own HTTP or HTTPS port. The links' tasks wait until the
 * web server holds its ports; a TCP listener on one of them is then refused, and a bind the operating system refuses
 * names them.
 */
class OwnPortsTest {

  record Item(String what) implements Message {}

  record Event(ConnectionEvent event) implements Message {}

  private final WorkerRuntime runtime = WorkerRuntime.start(RuntimeConfig.defaults());
  private final TaskEngine engine = new TaskEngine("gmti", null, runtime, 4, Clock.systemUTC(), TaskEngine.Watch.NONE);
  private final OwnPorts ports = OwnPorts.pending();
  private final PluginConnections connections = new PluginConnections("gmti", runtime, engine, ListenerConfig.DEFAULT.withOwnPorts(ports));
  private final PluginWorkers workers = new PluginWorkers("gmti", runtime.owner("gmti"), getClass().getClassLoader());
  private final LinkedBlockingQueue<Event> events = new LinkedBlockingQueue<>();
  private final WorkerRef<Event> recorder = workers.spawn(WorkerSpec.of("links", Event.class, () -> (message, ctx) -> events.add(message)));

  @AfterEach
  void close() {
    engine.stopAll();
    runtime.close();
  }

  private ConnectionEvent next() throws InterruptedException {
    Event e = events.poll(10, TimeUnit.SECONDS);
    assertThat(e).as("within 10 s").isNotNull();
    return e.event();
  }

  /** The reason of the task's end, after its Running event. */
  private String failure() throws InterruptedException {
    assertThat(next()).isInstanceOf(ConnectionEvent.Running.class);
    ConnectionEvent end = next();
    assertThat(end).isInstanceOf(ConnectionEvent.Failed.class);
    return ((ConnectionEvent.Failed) end).reason();
  }

  private static int freePort() throws IOException {
    try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return s.getLocalPort();
    }
  }

  @Test
  void aLinksTaskWaitsUntilTheWebServerHoldsItsPortsAndOneStoppedMeanwhileNeverRuns() throws Exception {
    CountDownLatch ran = new CountDownLatch(1);
    AtomicBoolean stoppedRan = new AtomicBoolean();
    connections.start(ConnectionSpec.of("listen", Item.class), () -> task -> ran.countDown());
    ConnectionRef<Item> stopped = connections.start(ConnectionSpec.of("gone", Item.class), () -> task -> stoppedRan.set(true));
    stopped.stop();
    assertThat(ran.await(300, TimeUnit.MILLISECONDS)).as("not before the web server").isFalse();
    assertThat(ports.isOpen()).isFalse();

    ports.open(List.of(8080));
    assertThat(ran.await(10, TimeUnit.SECONDS)).as("then at once").isTrue();
    assertThat(ports.ports()).containsExactly(8080);
    assertThat(stoppedRan).as("a task stopped while it waited never runs").isFalse();
    assertThat(OwnPorts.none().isOpen()).as("ECore without a web server: no wait").isTrue();
  }

  @Test
  void aTcpListenerOnTheServersOwnPortIsRefusedWithItsSocketClosedEvenIfThePluginCatchesIt() throws Exception {
    int port = freePort();
    ports.open(List.of(port, freePort())); // as the HTTPS port and its redirect port
    AtomicBoolean closed = new AtomicBoolean();
    connections.start(ConnectionSpec.of("tcp-in", Item.class), () -> task -> {
      ServerSocket server = task.closeOnStop(new ServerSocket());
      server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
      try {
        task.listening(server.getLocalSocketAddress());
      } catch (RuntimeException e) { // a plugin that goes on as if nothing happened
        closed.set(server.isClosed());
        task.take();
      }
    }, recorder, Event::new);

    assertThat(failure()).isEqualTo("port " + port + " is emcc's own port");
    assertThat(closed).as("its socket closed before the plugin went on").isTrue();
    try (ServerSocket again = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
      assertThat(again.getLocalPort()).as("the port is free for the web server").isEqualTo(port);
    }
  }

  @Test
  void aUdpSocketOnTheSameNumberTakesNothingFromTheWebServerAndIsNotRefused() throws Exception {
    int port = freePort();
    ports.open(List.of(port));
    CountDownLatch listening = new CountDownLatch(1);
    ConnectionRef<Item> ref = connections.start(ConnectionSpec.of("udp-in", Item.class), () -> task -> {
      DatagramSocket socket = task.closeOnStop(new DatagramSocket(null));
      socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
      task.listening(socket.getLocalSocketAddress());
      listening.countDown();
      task.take();
    }, recorder, Event::new);
    assertThat(listening.await(10, TimeUnit.SECONDS)).isTrue();
    assertThat(next()).isInstanceOf(ConnectionEvent.Running.class);
    ref.stop();
    assertThat(next()).isInstanceOf(ConnectionEvent.Stopped.class);
  }

  @Test
  void aBindTheSystemRefusesNamesTheServersOwnPorts() throws Exception {
    try (ServerSocket webServer = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      int port = webServer.getLocalPort();
      ports.open(List.of(port));
      connections.start(ConnectionSpec.of("tcp-in", Item.class), () -> task -> {
        ServerSocket server = task.closeOnStop(new ServerSocket());
        server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
        task.take();
      }, recorder, Event::new);

      assertThat(failure()).startsWith("java.net.BindException: ").endsWith(" (emcc's own port: " + port + ")");
      assertThat(webServer.isClosed()).isFalse();
    }
  }
}
