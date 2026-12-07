package dev.emcc.sdk.model3d;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.model.Symbol;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * SDK 1.11.0 (CR-0059 part 1 point 3; ADR-0067): the models ECore ships, from {@code
 * context.models()} or a compute task's {@code models()}. Every call is a look-up in memory: it
 * never reads a file and never blocks.
 *
 * <pre>{@code
 * Model3d model = context.models().forSymbol(track.symbol());   // null: the track gets no model
 * Mesh mesh = model == null ? null : model.coarse();
 * }</pre>
 *
 * <p>In 1.11.0 the library holds the shipped models only, {@link ModelTable#SHIPPED_IDS}; an admin's
 * models folder comes in M11 with its own change request. The test kit's {@code FakeModelLibrary}
 * gives the four as boxes of their sizes.
 */
public interface ModelLibrary {

  /** The model the table gives the symbol ({@link ModelTable}), or {@code null}: no model. */
  @Nullable Model3d forSymbol(Symbol symbol);

  /** The model with this id, or {@code null}. */
  @Nullable Model3d model(String id);

  /** The library's ids, in a fixed order: {@code tank}, {@code truck}, {@code helicopter}, {@code fighter} in 1.11.0. */
  List<String> ids();

  /**
   * The model's GLB file as the library holds it, converted to one convention (Y up, the front
   * towards +Z, metres, scaled to the model's real length; ADR-0067 point 1), read-only; {@code
   * null} for an unknown id. For a viewer that draws the file itself, e.g. a later 3D map view.
   */
  @Nullable Bytes glb(String id);
}
