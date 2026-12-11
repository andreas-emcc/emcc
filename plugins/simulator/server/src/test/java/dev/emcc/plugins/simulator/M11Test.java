package dev.emcc.plugins.simulator;

import static dev.emcc.plugins.simulator.Routes.TWO_LEGS;
import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.DataType;
import dev.emcc.sdk.DeclaredField;
import dev.emcc.sdk.channel.ChannelItem;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.model.Actor;
import dev.emcc.sdk.model.Extensions;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.LayerContent;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.ObjectProperties;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import dev.emcc.sdk.store.Change;
import dev.emcc.sdk.testkit.FakeHttpExchange;
import dev.emcc.sdk.testkit.FakePluginContext;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** M11's N1: {@code mavlink}'s vehicles in Simulation (brief function 53; criteria 82, 83, 85 and 86). */
class M11Test {

  /** {@code mavlink}'s declared field (its brief, function 7), read only for others. */
  static final DeclaredField VEHICLE = new DeclaredField("mavlink", "vehicle", DeclaredField.Type.TEXT, "Vehicle", null, null, null, null, null,
      false, List.of(), false, List.of());
  private static final String POINTS = "[{\"speed\": 100}, {\"speed\": 100}, {\"speed\": 100}]";
  private static final String STEADY = "{\"points\": " + POINTS + "}";
  /** Latitude ≠ longitude. */
  private static final Position SKY = Position.of(17.2, 58.1);

  private final Rig rig = new Rig(VEHICLE);

  /** A layer of Simulation that {@code mavlink} made, as its link makes one. */
  static Layer mavlinkLayer(FakePluginContext ctx) {
    UUID id = UUID.randomUUID();
    Rig.applied(ctx.store().applyAs(Actor.plugin(Picture.MAVLINK),
        Change.createLayer(id, new LayerContent("MAVLink sitl", 2, true, ctx.defaultLabel(), Extensions.empty(), Picture.WORKSPACE))));
    return ctx.store().layers().stream().filter(l -> l.id().equals(id)).findFirst().orElseThrow();
  }

  private static MapObjectContent vehicleContent(FakePluginContext ctx, Layer in, Position at) {
    JsonObject own = JsonObject.builder().put("vehicle", JsonString.of("sitl/1")).build();
    return new MapObjectContent(MapObjectContent.SYMBOL, DataType.GENERAL, MapObjectContent.MANUAL, null, in.id(), new Geometry.Point(at),
        new Symbol(SymbolStandard.APP_6D, Rig.SIDC, null), null, new ObjectProperties("Copter 1", null), ctx.defaultLabel(),
        Extensions.empty().with(Picture.MAVLINK, own));
  }

  /** A vehicle as {@code mavlink} writes it. */
  private UUID vehicle(Layer in, Position at) {
    UUID id = UUID.randomUUID();
    Rig.applied(rig.ctx.store().applyAs(Actor.plugin(Picture.MAVLINK), Change.createObject(id, vehicleContent(rig.ctx, in, at))));
    return id;
  }

  /** {@code mavlink} moves its vehicle, as its link does with each position. */
  private void fly(UUID vehicle, Position to) {
    MapObject current = rig.object(vehicle);
    Rig.applied(rig.ctx.store().applyAs(Actor.plugin(Picture.MAVLINK),
        Change.updateObject(current, vehicleContent(rig.ctx, rig.ctx.store().layers().stream()
            .filter(l -> l.id().equals(current.content().layerId())).findFirst().orElseThrow(), to))));
    rig.ctx.runUntilIdle();
  }

  private static String routeWith(UUID... objects) {
    var list = new StringBuilder();
    for (UUID o : objects) {
      list.append(list.isEmpty() ? "" : ", ").append("{\"id\": \"").append(o).append("\"}");
    }
    return "{\"points\": [{\"speed\": 100}, {\"speed\": 100}, {\"speed\": 100}], \"groups\": [{\"kind\": \"convoy\", \"spacing\": 50, \"objects\": [" + list + "]}]}";
  }

  private List<ChannelItem.Update> sentFor(UUID id, int from) {
    List<ChannelItem> all = rig.sentToTak();
    return all.subList(from, all.size()).stream().filter(ChannelItem.Update.class::isInstance).map(ChannelItem.Update.class::cast)
        .filter(u -> u.id().equals(id)).toList();
  }

  @Test
  @DisplayName("Criterion 82: a symbol with extensions.mavlink.vehicle is a vehicle, one of the data type mavlink.vehicle without it is not; a layer mavlink made is a mavlink layer, layer-panel's is not")
  void whichAreVehicles() {
    Layer flown = mavlinkLayer(rig.ctx);
    MapObject vehicle = rig.object(vehicle(flown, SKY));
    assertThat(Picture.isVehicle(vehicle)).isTrue();
    MapObjectContent bare = new MapObjectContent(MapObjectContent.SYMBOL, "mavlink.vehicle", MapObjectContent.MANUAL, null, flown.id(),
        new Geometry.Point(SKY), new Symbol(SymbolStandard.APP_6D, Rig.SIDC, null), null, null, rig.ctx.defaultLabel(), Extensions.empty());
    assertThat(Picture.isVehicle(new MapObject(vehicle.id(), vehicle.version(), bare, vehicle.meta()))).isFalse();
    assertThat(Picture.isVehicle(rig.object(rig.symbol(SKY)))).isFalse();
    assertThat(Picture.isMavlinkLayer(flown)).isTrue();
    assertThat(Picture.isMavlinkLayer(rig.layer)).isFalse();
  }

  @Test
  @DisplayName("Criterion 83: the endpoint refuses a request naming a vehicle, whole, by its name, and nothing changes; a route listing a vehicle runs its other objects and never writes the vehicle")
  void neverMoved() {
    UUID a = rig.symbol(TWO_LEGS.getFirst());
    UUID b = rig.symbol(Position.of(17.01, 58.0));
    UUID v = vehicle(mavlinkLayer(rig.ctx), SKY);
    UUID route = rig.route(TWO_LEGS, STEADY);
    rig.started();
    String before = rig.object(route).content().extensions().toString();
    FakeHttpExchange put = rig.post("/put-on-route", "{\"route\": \"" + route + "\", \"kind\": \"single\", \"objects\": " + Rig.ids(a, v, b) + "}");
    assertThat(put.reply().status()).isEqualTo(409);
    assertThat(put.reply().body().toUtf8()).contains("Copter 1");
    rig.seconds(1);
    assertThat(rig.object(route).content().extensions().toString()).as("nothing changed").isEqualTo(before);

    // A list written by hand that names the vehicle between two tracks.
    rig.editRoute(route, TWO_LEGS, routeWith(a, v, b));
    long version = rig.object(v).version();
    Position start = rig.position(a);
    rig.control(route, "start");
    rig.seconds(10);
    assertThat(rig.position(a)).isNotEqualTo(start);
    assertThat(rig.position(b)).isNotEqualTo(Position.of(17.01, 58.0));
    assertThat(rig.object(v).version()).as("no write by the simulator").isEqualTo(version);
    assertThat(rig.position(v)).isEqualTo(SKY);
    assertThat(rig.extension(route).toString()).as("the vehicle stays on the list").contains(v.toString());
    rig.control(route, "pause");
    assertThat(rig.object(v).version()).as("a pause does not stop it either").isEqualTo(version);
  }

  @Test
  @DisplayName("Criterion 85: with only a mavlink layer in Simulation, a start makes the layer \"Simulation\"; with a user's layer too, none")
  void theFirstLayer() {
    FakePluginContext ctx = FakePluginContext.builder(Manifest.id()).settings(Manifest.settingDefaults()).dataTypes(Rig.ROUTE)
        .workspaces(Rig.SIMULATION).declaredFields(VEHICLE).build();
    mavlinkLayer(ctx);
    SimulatorPlugin plugin = new SimulatorPlugin(new Rig.FakeClock(ctx));
    plugin.init(ctx);
    plugin.start();
    ctx.runUntilIdle();
    assertThat(ctx.store().layers()).extracting(l -> l.content().name()).containsExactlyInAnyOrder("MAVLink sitl", "Simulation");

    // The Rig has a user's layer, "Blue force".
    mavlinkLayer(rig.ctx);
    rig.started();
    assertThat(rig.ctx.store().layers()).extracting(l -> l.content().name()).doesNotContain("Simulation");
  }

  @Test
  @DisplayName("Criterion 86: while running, a vehicle mavlink moves between ticks goes out each tick at its last written position with the tick's expiry; paused, nothing, and no last state")
  void theOutputsCarryIt() {
    UUID track = rig.symbol(TWO_LEGS.getFirst());
    UUID v = vehicle(mavlinkLayer(rig.ctx), SKY);
    UUID route = rig.route(TWO_LEGS, Rig.single(track, POINTS));
    rig.started();
    rig.chooseTak();
    rig.control(route, "start");
    int from = rig.sentToTak().size();
    Position moved = Position.of(17.25, 58.12);
    rig.ctx.advance(Duration.ofMillis(300));
    fly(v, moved);
    rig.ctx.advance(Duration.ofMillis(700)); // the next tick
    List<ChannelItem.Update> sent = sentFor(v, from);
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst().content().geometry()).isEqualTo(new Geometry.Point(moved));
    assertThat(sent.getFirst().content().time().expires()).isEqualTo(rig.ctx.clock().plusSeconds(5));
    rig.seconds(2);
    assertThat(sentFor(v, from)).hasSize(3);
    int paused = rig.sentToTak().size();
    rig.ctx.advance(Duration.ofMillis(400));
    rig.control(route, "pause");
    assertThat(sentFor(v, paused)).as("a pause's last state is a route's, never a vehicle's").isEmpty();
    assertThat(sentFor(track, paused)).hasSize(1);
    fly(v, SKY);
    rig.seconds(3);
    assertThat(sentFor(v, paused)).as("nothing while paused").isEmpty();
  }

  @Test
  @DisplayName("Criterion 86: a ground radar detects a vehicle as any track")
  void aRadarDetectsIt() {
    UUID platform = rig.symbol(SensorsTest.HERE);
    UUID v = vehicle(mavlinkLayer(rig.ctx), dev.emcc.sdk.geo.Geodesy.direct(SensorsTest.HERE, 90, 50_000));
    rig.started();
    var vista = new dev.emcc.sdk.channel.ChannelId("gmti", "vista-out");
    rig.ctx.channels().addOther(dev.emcc.sdk.channel.ChannelInfo.of("gmti", dev.emcc.sdk.channel.ChannelSpec.of("vista-out", "VISTA (out)", "gmti")
        .kinds(java.util.Set.of(dev.emcc.sdk.channel.ChannelKind.SENSOR_REPORTS))));
    rig.ctx.runUntilIdle();
    Rig.ok(rig.post("/sensors", "{\"platform\": \"" + platform + "\", \"create\": true, \"detectionProbability\": 1, " + SensorsTest.WHOLE
        + ", \"outputs\": [\"gmti/vista-out\"]}"));
    UUID route = rig.route(TWO_LEGS, STEADY);
    rig.ctx.runUntilIdle();
    rig.control(route, "start");
    rig.seconds(1);
    var reports = rig.ctx.channels().sent(vista).stream().filter(ChannelItem.SensorReport.class::isInstance).map(ChannelItem.SensorReport.class::cast).toList();
    assertThat(reports).isNotEmpty();
    assertThat(reports.getLast().detections()).extracting(ChannelItem.Detection::objectId).contains(v);
  }
}
