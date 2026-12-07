package dev.emcc.plugins.uavsimulation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.store.StoreUpdate;
import dev.emcc.sdk.worker.WorkerRef;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** M10's V6, brief function 20 (criteria 34 and 35; CR-0056 part 4, G27): the platforms and targets followed by id. */
class FollowByIdTest {

  private static final Position AT = Position.of(17.3, 62.4);

  @Test
  @DisplayName("Criterion 34: two cameras' subscription names their two platforms and one target; a new camera subscribes anew; other tracks' updates never reach the worker; the last camera's removal ends it")
  void followsTheCamerasTracks() {
    StoreSpy spy = new StoreSpy();
    Rig rig = new Rig().started(spy);
    assertThat(spy.subscriptions).as("no camera, no subscription").isEmpty();
    UUID hawk = rig.track(rig.layer, AT, null, null, "Hawk 1");
    UUID eagle = rig.track(rig.layer, Position.of(17.4, 62.5), null, null, "Eagle 2");
    UUID boat = rig.track(rig.layer, Position.of(17.35, 62.45), null, null, "Boat");
    UUID other = rig.track(rig.layer, Position.of(17.5, 62.6), null, null, "Other");
    UUID a = rig.camera(hawk, "\"mode\": \"trackObject\", \"target\": \"" + boat + "\"");
    UUID b = rig.camera(eagle, "");
    List<StoreSpy.Subscription> active = spy.active();
    assertThat(active).hasSize(1);
    StoreSpy.Subscription now = active.get(0);
    assertThat(now.query.ids()).containsExactlyInAnyOrder(hawk, eagle, boat);
    assertThat(now.query.workspaces()).containsExactly(SimulationCopy.WORKSPACE);
    assertThat(spy.subscriptions).as("one per new set, each earlier one ended").hasSize(2).allSatisfy(s -> assertThat(s == now || s.cancelled).isTrue());
    assertThat(now.delivered.get(0)).isInstanceOf(StoreUpdate.Snapshot.class);
    assertThat(((StoreUpdate.Snapshot) now.delivered.get(0)).objects()).hasSize(3);
    assertThat(rig.ctx.effectiveStatus().detail()).contains("following 3 tracks");

    int before = now.delivered.size();
    rig.move(other, Position.of(17.51, 62.61), 90.0, 10.0);
    assertThat(now.delivered).as("another track's update never reaches the worker").hasSize(before);
    rig.move(hawk, Position.of(17.31, 62.41), 90.0, 10.0);
    assertThat(now.delivered).as("the platform's does").hasSize(before + 1);

    UUID c = rig.camera(other, "");
    StoreSpy.Subscription third = spy.active().get(0);
    assertThat(spy.active()).hasSize(1);
    assertThat(now.cancelled).isTrue();
    assertThat(third.query.ids()).containsExactlyInAnyOrder(hawk, eagle, boat, other);

    for (UUID id : List.of(a, b, c)) {
      Rig.answer(rig.post("/cameras/" + id + "/remove", "{}"), 200);
    }
    assertThat(spy.active()).as("the last camera's removal ends the subscription").isEmpty();
    assertThat(rig.ctx.effectiveStatus().detail()).contains("following 0 tracks");
    assertThat(((JsonArray) rig.get().get("cameras")).size()).isZero();
  }

  @Test
  @DisplayName("Function 20: a camera's new target subscribes anew; a set that stays the same keeps its subscription")
  void newTarget() {
    StoreSpy spy = new StoreSpy();
    Rig rig = new Rig().started(spy);
    UUID hawk = rig.track(AT);
    UUID boat = rig.track(rig.layer, Position.of(17.35, 62.45), null, null, "Boat");
    UUID id = rig.camera(hawk, "");
    StoreSpy.Subscription first = spy.active().get(0);
    Rig.answer(rig.post("/cameras/" + id, "{\"azimuth\": 30}"), 200);
    assertThat(spy.active()).containsExactly(first);
    JsonObject tracking = Rig.answer(rig.post("/cameras/" + id, "{\"mode\": \"trackObject\", \"target\": \"" + boat + "\"}"), 200);
    assertThat(tracking.getString("targetName")).as("checked by a query by id, then followed").isEqualTo("Boat");
    assertThat(spy.active().get(0).query.ids()).containsExactlyInAnyOrder(hawk, boat);
    Rig.answer(rig.post("/cameras/" + id + "/start", "{}"), 200);
    assertThat(rig.camera(id).getString("state")).isEqualTo("running");
  }

  @Test
  @DisplayName("Criterion 35: New camera on a Simulation track the worker does not follow is checked by one query by id and accepted; an id that is not there, or a View object, is refused")
  void newCameraWithoutTheRecord() {
    StoreSpy spy = new StoreSpy();
    Rig rig = new Rig().started(spy);
    UUID hawk = rig.track(AT);
    UUID ship = rig.track(rig.viewLayer, Position.of(17.33, 62.38), null, null, "Ship");
    UUID id = rig.camera(hawk, "");
    assertThat(spy.queries).hasSize(1);
    assertThat(spy.queries.get(0).ids()).containsExactly(hawk);
    assertThat(spy.queries.get(0).workspaces()).containsExactly(SimulationCopy.WORKSPACE);
    assertThat(rig.camera(id).getString("platformName")).isEqualTo("Hawk 1");
    CamerasTest.assertField(rig.post("/cameras", "{\"platform\": \"" + UUID.randomUUID() + "\"}"), 404, "platform");
    CamerasTest.assertField(rig.post("/cameras", "{\"platform\": \"" + ship + "\"}"), 404, "platform");
    assertThat(spy.queries).hasSize(3);
    assertThat(spy.active().get(0).query.ids()).as("a refused track is not followed").containsExactly(hawk);
  }

  @Test
  @DisplayName("Function 20: an update of a subscription already replaced is ignored")
  void oldSubscriptionIgnored() {
    Rig rig = new Rig().started();
    UUID hawk = rig.track(AT);
    UUID id = rig.camera(hawk, "");
    @SuppressWarnings("unchecked")
    WorkerRef<CameraMsg> worker = (WorkerRef<CameraMsg>) rig.ctx.worker("cameras");
    worker.send(new CameraMsg.Updated(Long.MIN_VALUE, new StoreUpdate.Snapshot(List.of(), rig.ctx.store().layers(), Long.MAX_VALUE)));
    rig.ctx.runUntilIdle();
    assertThat(rig.camera(id).getString("state")).as("an old, empty snapshot does not make the platform gone").isEqualTo("stopped");
    Rig.answer(rig.post("/cameras/" + id + "/start", "{}"), 200);
  }

  @Test
  @DisplayName("Function 20: the import searches one query of Simulation's objects; a query without an answer adds nothing")
  void importQueries() {
    StoreSpy spy = new StoreSpy();
    Rig rig = new Rig().started(spy);
    UUID hawk = rig.track(AT);
    rig.camera(hawk, "");
    FakeFile file = new FakeFile(rig);
    StoreSpy otherSpy = new StoreSpy();
    Rig other = new Rig().started(otherSpy);
    UUID otherHawk = other.track(other.layer, AT, null, null, "Hawk 1");
    other.ctx.store().timeOutNextQuery();
    var timedOut = other.ctx.post("/cameras/import", file.json);
    // The query has the time left to the deadline less the margin; its answer comes when that ends.
    other.ctx.advance(UavSimulationPlugin.ENDPOINT_TIMEOUT.minus(CameraWorker.REPLY_MARGIN));
    assertThat(Rig.answer(timedOut, 503).getString("error")).contains("did not answer");
    assertThat(((JsonArray) other.get().get("cameras")).size()).as("nothing added").isZero();
    var call = other.ctx.post("/cameras/import", file.json);
    other.ctx.runUntilIdle();
    Rig.answer(call, 200);
    var search = otherSpy.queries.get(otherSpy.queries.size() - 1);
    assertThat(search.ids()).as("Simulation's objects, not by id").isEmpty();
    assertThat(search.workspaces()).containsExactly(SimulationCopy.WORKSPACE);
    assertThat(search.limit()).isEqualTo(CameraWorker.IMPORT_LIMIT);
    assertThat(Set.copyOf(otherSpy.active().get(0).query.ids())).as("found by name, then followed by id").containsExactly(otherHawk);
    assertThat(hawk).isNotEqualTo(otherHawk);
  }

  @Test
  @DisplayName("Function 20: with more than 10 000 objects in Simulation the import's search fails: refused with 409, nothing added")
  void importSearchTooLarge() {
    Rig source = new Rig().started();
    source.camera(source.track(AT), "");
    JsonObject file = new FakeFile(source).json();
    Rig rig = new Rig().started();
    for (int i = 0; i <= CameraWorker.IMPORT_LIMIT; i++) {
      rig.ctx.store().applyAs(dev.emcc.sdk.model.Actor.plugin("draw-symbols"), dev.emcc.sdk.store.Change.createObject(UUID.randomUUID(),
          Rig.content(rig.layer, Position.of(17 + (i % 100) * 0.001, 62 + (i / 100) * 0.001), null, null, "Track " + i, rig.ctx.defaultLabel())));
    }
    rig.ctx.runUntilIdle();
    var call = rig.ctx.post("/cameras/import", file);
    rig.ctx.runUntilIdle();
    assertThat(Rig.answer(call, 409).getString("error")).contains("at most 10000 are searched; nothing was imported");
    assertThat(((JsonArray) rig.get().get("cameras")).size()).isZero();
  }

  @Test
  @DisplayName("Function 20: a check answered after its camera was removed changes nothing and answers 404")
  void checkAfterTheCameraIsGone() {
    Rig rig = new Rig().started();
    UUID hawk = rig.track(AT);
    UUID boat = rig.track(rig.layer, Position.of(17.35, 62.45), null, null, "Boat");
    UUID id = rig.camera(hawk, "");
    // Both requests are in the mailbox before the change's query is answered.
    var change = rig.ctx.post("/cameras/" + id, dev.emcc.sdk.testkit.TestJson.parse("{\"mode\": \"trackObject\", \"target\": \"" + boat + "\"}"));
    var remove = rig.ctx.post("/cameras/" + id + "/remove", dev.emcc.sdk.testkit.TestJson.parse("{}"));
    rig.ctx.runUntilIdle();
    Rig.answer(remove, 200);
    assertThat(Rig.answer(change, 404).getString("error")).isEqualTo("no such camera");
    assertThat(((JsonArray) rig.get().get("cameras")).size()).isZero();
    assertThat(rig.ctx.effectiveStatus().detail()).contains("following 0 tracks");
  }

  @Test
  @DisplayName("CR-0059 part 7: a request's query has the time left to its deadline, less the margin for the answer")
  void deadline() {
    StoreSpy spy = new StoreSpy();
    Rig rig = new Rig().started(spy);
    UUID hawk = rig.track(AT);
    Rig.answer(rig.post("/cameras", "{\"platform\": \"" + hawk + "\"}"), 200);
    assertThat(spy.queries.getLast().ids()).containsExactly(hawk);
    // The test kit sets the deadline at the call, on its clock, plus the endpoint's timeout; the worker handles it at once.
    assertThat(spy.timeouts.getLast()).isEqualTo(UavSimulationPlugin.ENDPOINT_TIMEOUT.minus(CameraWorker.REPLY_MARGIN));
  }

  /** The exported file of {@code rig}'s cameras. */
  private record FakeFile(JsonObject json) {
    FakeFile(Rig rig) {
      this(exported(rig));
    }

    private static JsonObject exported(Rig rig) {
      var call = rig.ctx.call("/cameras/export");
      rig.ctx.runUntilIdle();
      return Rig.answer(call, 200);
    }
  }
}
