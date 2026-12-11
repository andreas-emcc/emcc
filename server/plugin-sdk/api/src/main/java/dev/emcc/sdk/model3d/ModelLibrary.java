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
 * <p>In 1.11.0 the library holds the shipped models only, {@link ModelTable#SHIPPED_IDS}. <b>From
 * SDK 1.13.0 (CR-0063)</b> it also holds an admin's models, from the folder an admin sets ({@code
 * <id>.glb}; one with a shipped id replaces that model), and {@link #forSymbol} reads the admin's
 * {@code models.json} rules before the shipped table ({@link ModelTable#modelId(List,
 * dev.emcc.sdk.model.Symbol)}). ECore reads them once at its start, so the library is fixed while
 * the server runs. Plugins see no difference: they ask the library, never a file or the table. The
 * test kit's {@code FakeModelLibrary} gives the four as boxes of their sizes, and takes a test's
 * own models ({@code put}) and rules ({@code rules}).
 */
public interface ModelLibrary {

  /** The model the table gives the symbol ({@link ModelTable}), or {@code null}: no model. */
  @Nullable Model3d forSymbol(Symbol symbol);

  /** The model with this id, or {@code null}. */
  @Nullable Model3d model(String id);

  /**
   * The library's ids, in a fixed order: the shipped ones, {@code tank}, {@code truck}, {@code
   * helicopter}, {@code fighter}; from 1.13.0 then an admin's new ids, sorted by name (an admin's
   * model with a shipped id keeps that id's place).
   */
  List<String> ids();

  /**
   * The model's GLB file as the library holds it, converted to one convention (Y up, the front
   * towards +Z, metres, scaled to the model's real length; ADR-0067 point 1), read-only; {@code
   * null} for an unknown id. For a viewer that draws the file itself, e.g. a later 3D map view.
   */
  @Nullable Bytes glb(String id);
}
