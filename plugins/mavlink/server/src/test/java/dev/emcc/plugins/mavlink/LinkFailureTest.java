package dev.emcc.plugins.mavlink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.connection.ConnectionEvent;
import dev.emcc.sdk.connection.Connections;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.worker.WorkerRef;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * A link whose task fails for good (the external review's STPA-6): its vehicles are written once
 * more with speed 0 and the time they were observed, and stand still, so the picture does not show
 * them flying on.
 *
 * <p>The link's task restarts always, so ECore ends it {@code Failed} only when no thread is to be
 * had for a run, which the test kit does not model. The test catches the task's event mapping
 * through a proxy of the context and hands the worker the event ECore would send.
 */
class LinkFailureTest {

  /** The worker and the mapping of the link's task's events, caught at its start. */
  private static final class Caught {
    WorkerRef<?> worker;
    Function<ConnectionEvent, ?> toMessage;
  }

  private static Object delegate(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
    try {
      return method.invoke(target, args);
    } catch (InvocationTargetException e) {
      throw e.getCause();
    }
  }

  @SuppressWarnings("unchecked")
  private static PluginContext catching(PluginContext real, Caught caught) {
    Connections connections = real.connections();
    InvocationHandler onConnections = (proxy, method, args) -> {
      if (method.getName().equals("start") && args != null && args.length == 4) {
        caught.worker = (WorkerRef<?>) args[2];
        caught.toMessage = (Function<ConnectionEvent, ?>) args[3];
      }
      return delegate(connections, method, args);
    };
    Connections caughtConnections = (Connections) Proxy.newProxyInstance(Connections.class.getClassLoader(), new Class<?>[] {Connections.class}, onConnections);
    InvocationHandler onContext = (proxy, method, args) -> method.getName().equals("connections") && (args == null || args.length == 0)
        ? caughtConnections : delegate(real, method, args);
    return (PluginContext) Proxy.newProxyInstance(PluginContext.class.getClassLoader(), new Class<?>[] {PluginContext.class}, onContext);
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  private static void send(Caught caught, ConnectionEvent event) {
    ((WorkerRef) caught.worker).send((Message) caught.toMessage.apply(event));
  }

  private static double altitude(MapObject o) {
    return ((Geometry.Point) o.content().geometry()).coordinates().altitude();
  }

  @Test
  void aFailedTaskWritesItsVehiclesWithSpeedZeroAndTheirTimeAndTheyStandStill() {
    Caught caught = new Caught();
    java.net.DatagramSocket controller = Rig.controllerSocket();
    try (Rig rig = new Rig(Rig.udpLink(Rig.freeUdpPort(), controller.getLocalPort(), FlyingTest.QUAD), controller, true)) {
      rig.plugin.init(catching(rig.ctx, caught));
      rig.plugin.start();
      rig.settle();
      assertThat(caught.toMessage).as("the link's task was started").isNotNull();
      FlyingTest.post(rig, "hand-over", FlyingTest.PILOT);
      FlyingTest.command(rig, Mav.CMD_COMPONENT_ARM_DISARM, 1);
      FlyingTest.command(rig, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, 60);
      rig.seconds(10);
      FlyingTest.command(rig, Mav.CMD_DO_REPOSITION, 10, 0, 0, Double.NaN, 62.45, 17.30, Double.NaN); // north at 10 m/s
      rig.seconds(6.5); // flying: written once a second with its speed, last at a whole second
      MapObject flying = FlyingTest.vehicle(rig);
      assertThat(flying.content().symbol().modifiers().speed()).isGreaterThan(5.0);
      assertThat(flying.content().time()).as("every write has the time it was observed").isNotNull();

      Instant failedAt = rig.ctx.clock(); // half a second after the last write
      send(caught, new ConnectionEvent.Failed("qgc-1", failedAt, "no thread for its run"));
      rig.settle();
      MapObject halted = FlyingTest.vehicle(rig);
      assertThat(halted.content().symbol().modifiers().speed()).isEqualTo(0.0);
      assertThat(halted.content().time().observed()).isEqualTo(failedAt);
      assertThat(rig.status()).contains("Failed (no thread for its run)");

      long version = halted.version();
      rig.seconds(5);
      MapObject later = FlyingTest.vehicle(rig);
      assertThat(later.version()).as("nothing more is written").isEqualTo(version);
      assertThat(altitude(later)).isCloseTo(altitude(halted), within(1e-9));
      assertThat(((Geometry.Point) halted.content().geometry()).coordinates().latitude())
          .as("written where it was when the task failed, past the last save")
          .isGreaterThan(((Geometry.Point) flying.content().geometry()).coordinates().latitude());
    }
  }
}
