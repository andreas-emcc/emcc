package dev.emcc.plugins.mavlink.vehicle;

import dev.emcc.sdk.http.EndpointRequest;
import dev.emcc.sdk.http.HttpReply;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;

/** The endpoints' answers: JSON, never cached. */
final class Replies {

  private Replies() {}

  static void json(EndpointRequest request, int status, JsonObject body) {
    HttpReply reply = HttpReply.json(status, body);
    request.response().respond(new HttpReply(reply.status(), reply.headers().with("Cache-Control", "no-store"), reply.body()));
  }

  static void error(EndpointRequest request, int status, String message) {
    json(request, status, JsonObject.builder().put("error", JsonString.of(message)).build());
  }
}
