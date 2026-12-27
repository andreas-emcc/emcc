package dev.emcc.sdk.testkit;

import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.service.ServiceData;
import dev.emcc.sdk.service.Services;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * SDK 1.14.0 (CR-0067 part 4; ADR-0071 point 10): the contract check of a server service. An
 * asker's test checks the requests it builds, and a provider's test checks its answers, against
 * the provider's own declaration (its {@code serverServices.provides} entry), so the two plugins'
 * records stay alike although they share no code.
 *
 * <pre>{@code
 * ServiceContract heights = ServiceContract.read(Path.of("../../terrain/plugin.json"), "heights");
 * assertThat(heights.requestProblem(GroundRequest.of(box).toData())).isNull();
 * assertThat(heights.answerProblem(new ServiceData(header, Bytes.of(posts)))).isNull();
 * }</pre>
 *
 * <p><b>The keywords checked</b> are {@link PayloadCheck}'s subset (owner SQ1 A), so the test kit
 * gains no dependency: {@code type} (also a list of types), {@code properties}, {@code required},
 * {@code additionalProperties}, {@code items}, the bounds, {@code enum}, {@code const} and a local
 * {@code $ref}. <b>ECore checks the whole schema</b>, so a request or an answer that passes here
 * may still be refused there. The sizes are checked too: the JSON at most {@link
 * Services#MAX_JSON_BYTES} as compact UTF-8, and the bytes at most the declared {@code
 * requestBytes} or {@code answerBytes} (absent: 0). {@link FakeServices} runs the same checks.
 */
public final class ServiceContract {

  private final String providerId;
  private final String name;
  private final String version;
  private final JsonObject declaration;
  private final JsonObject request;
  private final JsonObject answer;
  private final long requestBytes;
  private final long answerBytes;

  private ServiceContract(String providerId, JsonObject declaration) {
    this.providerId = Objects.requireNonNull(providerId, "providerId");
    this.declaration = Objects.requireNonNull(declaration, "declaration");
    this.name = Services.checkName(text(declaration, "name"));
    this.version = text(declaration, "version");
    this.request = schema(declaration, "request");
    this.answer = schema(declaration, "answer");
    this.requestBytes = bytes(declaration, "requestBytes", Services.MAX_REQUEST_BYTES);
    this.answerBytes = bytes(declaration, "answerBytes", Services.MAX_ANSWER_BYTES);
    Services.checkId(id());
  }

  /**
   * The contract of {@code name} in the {@code serverServices.provides} of the manifest at {@code
   * pluginJson}, e.g. {@code plugins/terrain/plugin.json} in the same repository, or a copy that an
   * outside plugin keeps.
   *
   * @throws IllegalArgumentException if the manifest does not provide {@code name}, or its entry is
   *     not a well-formed declaration
   * @throws UncheckedIOException if the file cannot be read
   */
  public static ServiceContract read(Path pluginJson, String name) {
    String text;
    try {
      text = Files.readString(pluginJson, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read " + pluginJson, e);
    }
    if (!(TestJson.parse(text) instanceof JsonObject manifest)) {
      throw new IllegalArgumentException(pluginJson + " is not a JSON object");
    }
    String id = text(manifest, "id");
    for (JsonObject entry : provides(manifest.get("serverServices"))) {
      if (name.equals(text(entry, "name"))) {
        return new ServiceContract(id, entry);
      }
    }
    throw new IllegalArgumentException(pluginJson + " does not provide the server service " + name);
  }

  /**
   * The contract of one {@code provides} entry, {@code declaration}, of the plugin {@code
   * providerId}: e.g. a fake provider's, as {@link FakeServices#provider} takes it.
   *
   * @throws IllegalArgumentException if {@code declaration} is not a well-formed entry
   */
  public static ServiceContract of(String providerId, JsonObject declaration) {
    return new ServiceContract(providerId, declaration);
  }

  /** The {@code provides} entries of a manifest's {@code serverServices} (none if it has none). */
  static java.util.List<JsonObject> provides(@Nullable JsonValue serverServices) {
    if (serverServices == null) {
      return java.util.List.of();
    }
    if (!(serverServices instanceof JsonObject o)) {
      throw new IllegalArgumentException("serverServices is not an object");
    }
    return entries(o, "provides");
  }

  /** The {@code uses} entries of a manifest's {@code serverServices} (none if it has none). */
  static java.util.List<JsonObject> uses(@Nullable JsonValue serverServices) {
    if (serverServices == null) {
      return java.util.List.of();
    }
    if (!(serverServices instanceof JsonObject o)) {
      throw new IllegalArgumentException("serverServices is not an object");
    }
    return entries(o, "uses");
  }

  private static java.util.List<JsonObject> entries(JsonObject serverServices, String key) {
    JsonValue value = serverServices.get(key);
    if (value == null) {
      return java.util.List.of();
    }
    if (!(value instanceof JsonArray a)) {
      throw new IllegalArgumentException("serverServices." + key + " is not an array");
    }
    var out = new java.util.ArrayList<JsonObject>();
    for (JsonValue v : a.values()) {
      if (!(v instanceof JsonObject o)) {
        throw new IllegalArgumentException("serverServices." + key + " holds a value that is not an object");
      }
      out.add(o);
    }
    return java.util.List.copyOf(out);
  }

  /** The service's id, {@code <provider-id>.<name>}. */
  public String id() {
    return providerId + "." + name;
  }

  /** The service's name in its provider's manifest. */
  public String name() {
    return name;
  }

  /** The service's declared version. */
  public String version() {
    return version;
  }

  /** The whole {@code provides} entry. */
  public JsonObject declaration() {
    return declaration;
  }

  /** The declared {@code requestBytes}; 0 when absent. */
  public long requestBytes() {
    return requestBytes;
  }

  /** The declared {@code answerBytes}; 0 when absent. */
  public long answerBytes() {
    return answerBytes;
  }

  /** The first problem of {@code request} against the declaration, as {@code <JSON pointer>: <problem>}, or {@code null}. */
  public @Nullable String requestProblem(ServiceData request) {
    return problem(request, this.request, requestBytes, "requestBytes");
  }

  /** The first problem of {@code answer} against the declaration, as {@code <JSON pointer>: <problem>}, or {@code null}. */
  public @Nullable String answerProblem(ServiceData answer) {
    return problem(answer, this.answer, answerBytes, "answerBytes");
  }

  private static @Nullable String problem(ServiceData data, JsonObject schema, long maxBytes, String key) {
    Objects.requireNonNull(data, "data");
    int size = PayloadCheck.size(data.json());
    if (size > Services.MAX_JSON_BYTES) {
      return "/: the JSON is " + size + " bytes, over " + Services.MAX_JSON_BYTES;
    }
    if (data.bytes().size() > maxBytes) {
      return "/: " + data.bytes().size() + " bytes beside the JSON, over " + key + " " + maxBytes;
    }
    return PayloadCheck.problem(schema, data.json());
  }

  private static String text(JsonObject o, String key) {
    if (o.get(key) instanceof JsonString s) {
      return s.value();
    }
    throw new IllegalArgumentException("a server service declaration without the text " + key);
  }

  private static JsonObject schema(JsonObject declaration, String key) {
    if (!(declaration.get(key) instanceof JsonObject schema)) {
      throw new IllegalArgumentException("a server service declaration without the schema " + key);
    }
    if (!(schema.get("type") instanceof JsonString t) || !t.value().equals("object")) {
      throw new IllegalArgumentException("the " + key + " schema is not an object schema");
    }
    String remote = PayloadCheck.remoteRef(schema);
    if (remote != null) {
      throw new IllegalArgumentException("the " + key + " schema refers outside itself: " + remote + " (model rule 25)");
    }
    return schema;
  }

  private static long bytes(JsonObject declaration, String key, long max) {
    JsonValue value = declaration.get(key);
    if (value == null) {
      return 0;
    }
    if (!(value instanceof JsonNumber n)) {
      throw new IllegalArgumentException(key + " is not a number");
    }
    long bytes;
    try {
      bytes = n.longValueExact();
    } catch (ArithmeticException e) {
      throw new IllegalArgumentException(key + " is not a whole number: " + n.text(), e);
    }
    if (bytes < 0 || bytes > max) {
      throw new IllegalArgumentException(key + " is 0 to " + max + ": " + bytes);
    }
    return bytes;
  }

  @Override
  public String toString() {
    return "ServiceContract[" + id() + " " + version + "]";
  }
}
