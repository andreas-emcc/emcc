package dev.emcc.ecore.store;

import dev.emcc.sdk.model.ChangeRejection;
import org.jspecify.annotations.Nullable;

/**
 * The answer to {@link StoreMsg.ImportBatch} (ADR-0074 point 6, M12 C4): how many of the batch's
 * requests were applied, in order, and the rejection that stopped it, if one did. Immutable.
 */
public record ImportOutcome(int applied, @Nullable ChangeRejection rejection) {}
