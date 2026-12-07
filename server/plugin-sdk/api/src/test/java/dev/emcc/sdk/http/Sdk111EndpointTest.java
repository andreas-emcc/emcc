package dev.emcc.sdk.http;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.worker.HandleId;
import dev.emcc.sdk.User;
import dev.emcc.sdk.UserTime;
import dev.emcc.sdk.json.JsonObject;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** SDK 1.11.0 (CR-0059 part 7, owner AIN A): an endpoint request's deadline. */
class Sdk111EndpointTest {

  private static final ResponseHandle HANDLE = new ResponseHandle() {
    @Override
    public HandleId id() {
      return new HandleId("response-1");
    }

    @Override
    public void respond(HttpReply reply) {}
  };

  @Test
  void theCanonicalFormCarriesTheDeadline() {
    Instant deadline = Instant.parse("2026-11-27T10:00:10Z");
    var request = new EndpointRequest("/cameras", Map.of(), Map.of(), Headers.empty(), User.noLoginUser(), HANDLE, "GET", null,
        UserTime.now(), null, Caller.user("127.0.0.1"), deadline);
    assertThat(request.deadline()).isEqualTo(deadline);
  }

  @Test
  void theOlderConstructorsGiveNoDeadline() {
    var v16 = new EndpointRequest("/import", Map.of(), Map.of(), Headers.empty(), User.noLoginUser(), HANDLE, "POST", null,
        UserTime.now(), Bytes.utf8("<a/>"), Caller.user("127.0.0.1"));
    var v14 = new EndpointRequest("/start", Map.of(), Map.of(), Headers.empty(), User.noLoginUser(), HANDLE, "POST", JsonObject.empty(), UserTime.now());
    var v12 = new EndpointRequest("/start", Map.of(), Map.of(), Headers.empty(), User.noLoginUser(), HANDLE, "POST", JsonObject.empty());
    var v11 = new EndpointRequest("/tiles", Map.of(), Map.of(), Headers.empty(), User.noLoginUser(), HANDLE);
    assertThat(v16.deadline()).as("the 1.6.0 form, eleven components").isNull();
    assertThat(v14.deadline()).isNull();
    assertThat(v12.deadline()).isNull();
    assertThat(v11.deadline()).isNull();
    assertThat(v16.rawBody()).isEqualTo(Bytes.utf8("<a/>"));
  }

  @Test
  void theDeadlineTakesPartInEquality() {
    var a = new EndpointRequest("/a", Map.of(), Map.of(), Headers.empty(), User.noLoginUser(), HANDLE, "GET", null, UserTime.now(), null,
        Caller.user("x"), Instant.EPOCH);
    var b = new EndpointRequest("/a", Map.of(), Map.of(), Headers.empty(), User.noLoginUser(), HANDLE, "GET", null, a.userTime(), null,
        Caller.user("x"), null);
    assertThat(a).isNotEqualTo(b);
  }
}
