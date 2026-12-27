package dev.emcc.ecore.live;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.sdk.model.ChangeEvent;
import java.util.concurrent.atomic.AtomicReferenceArray;
import tools.jackson.databind.util.RawValue;

/**
 * Each change event's JSON, made once and shared by every live session and subscription (the review's ARK-2): the hub
 * hands the same events to every session, which would otherwise each build the same tree and text again. A small ring of
 * the latest events, by sequence number, holds the texts; an entry counts only for the very event it was made from, so a
 * miss or a race costs one more serialisation, never a wrong text. Lock-free and bounded.
 */
final class EventTexts {

  /** Entries: about the hub's batches of a second at the simulator's 1 000 changes a second. */
  static final int SIZE = 2048;

  private record Entry(ChangeEvent event, RawValue text) {}

  private final ModelJson json;
  private final AtomicReferenceArray<Entry> ring = new AtomicReferenceArray<>(SIZE);

  EventTexts(ModelJson json) {
    this.json = json;
  }

  /** The event's JSON, to add to a message as it is. */
  RawValue of(ChangeEvent event) {
    int slot = (int) (event.sequenceNo() & (SIZE - 1));
    Entry entry = ring.get(slot);
    if (entry != null && entry.event == event) {
      return entry.text;
    }
    RawValue text = new RawValue(json.write(event));
    ring.set(slot, new Entry(event, text));
    return text;
  }
}
