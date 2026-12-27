package dev.emcc.ecore.live;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.sdk.model.Actor;
import dev.emcc.sdk.model.ChangeEvent;
import dev.emcc.sdk.model.EntityType;
import dev.emcc.sdk.model.Extensions;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.LayerContent;
import dev.emcc.sdk.model.Meta;
import dev.emcc.sdk.model.Operation;
import dev.emcc.sdk.model.SecurityLabel;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** The review's ARK-2: a change event's JSON is made once and shared, and never given for another event. */
class EventTextsTest {

  private static final SecurityLabel LABEL = SecurityLabel.of("NATO", "UNCLASSIFIED");
  private static final Actor BY = Actor.plugin("layer-panel");
  private static final Instant AT = Instant.parse("2026-10-07T10:00:00.123Z");

  private final ModelJson json = new ModelJson();
  private final EventTexts texts = new EventTexts(json);

  private static ChangeEvent layerCreated(long sequenceNo, String name) {
    UUID id = UUID.randomUUID();
    Layer layer = new Layer(id, 1, new LayerContent(name, sequenceNo, true, LABEL, Extensions.empty()),
        new Meta(new Meta.Audit(AT, BY), new Meta.Audit(AT, BY), null));
    return new ChangeEvent(sequenceNo, UUID.randomUUID(), EntityType.LAYER, Operation.CREATE, id, 1, null, null, layer,
        LABEL, AT, BY);
  }

  @Test
  void anEventsTextIsMadeOnceAndIsTheModelsJson() {
    ChangeEvent event = layerCreated(7, "Seven");
    assertThat(texts.of(event)).as("the same text for every session").isSameAs(texts.of(event));
    assertThat(texts.of(event).rawValue().toString()).isEqualTo(json.write(event));
  }

  @Test
  void anotherEventInTheSameSlotGetsItsOwnText() {
    ChangeEvent first = layerCreated(5, "First");
    ChangeEvent same = layerCreated(5, "Same number, another event");
    ChangeEvent ringAround = layerCreated(5 + EventTexts.SIZE, "A ring later");
    texts.of(first);
    assertThat(texts.of(same).rawValue().toString()).contains("Same number, another event");
    assertThat(texts.of(ringAround).rawValue().toString()).contains("A ring later");
    assertThat(texts.of(first).rawValue().toString()).contains("First");
  }

  @Test
  void aMessageCarriesTheTextAsJsonNotAsAString() {
    ChangeEvent event = layerCreated(9, "Nine");
    ObjectNode message = new ObjectMapper().createObjectNode().put("type", "changes");
    message.putArray("events").addRawValue(texts.of(event));

    JsonNode parsed = new ObjectMapper().readTree(message.toString());
    assertThat(parsed.get("events").get(0).get("sequenceNo").asLong()).isEqualTo(9);
    assertThat(parsed.get("events").get(0)).isEqualTo(new ObjectMapper().readTree(json.write(event)));
  }
}
