package dev.emcc.sdk.service;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.json.JsonObject;
import java.util.Objects;

/**
 * SDK 1.14.0 (CR-0067 part 2; ADR-0071 point 5): a server service's request or answer: a JSON
 * object and the bytes it carries beside it, both immutable. No shared arrays.
 *
 * <p><b>ECore checks it, not this constructor</b> (which only refuses {@code null}): the JSON
 * against the provider's {@code request} or {@code answer} schema and at most {@link
 * Services#MAX_JSON_BYTES} as compact UTF-8, and the bytes against the declared {@code
 * requestBytes} or {@code answerBytes}. Each plugin maps the JSON to records of its own: plugins
 * share no code, and the provider's brief or documentation fixes the shapes.
 *
 * <pre>{@code
 * ServiceData request = ServiceData.of(JsonObject.builder().put("west", JsonNumber.of(17.25)).build());
 * ServiceData answer = new ServiceData(header, Bytes.of(heights));
 * }</pre>
 *
 * @param json the JSON part
 * @param bytes the bytes beside it; {@link Bytes#empty()} for none
 */
public record ServiceData(JsonObject json, Bytes bytes) implements Message {

  public ServiceData {
    Objects.requireNonNull(json, "json");
    Objects.requireNonNull(bytes, "bytes");
  }

  /** The JSON alone, with no bytes. */
  public static ServiceData of(JsonObject json) {
    return new ServiceData(json, Bytes.empty());
  }
}
