/**
 * The model library (SDK 1.11.0; ADR-0067, CR-0059 parts 1 and 2): the 3D models that ECore ships,
 * shared by every plugin that draws tracks as models, e.g. {@code fmv}'s simulated camera now and a
 * 3D map view later.
 *
 * <p><b>Where a plugin finds it:</b> {@code context.models()} in a worker, and {@code
 * ComputeContext.models()} in a compute task, both the same {@link ModelLibrary}. No permission.
 *
 * <p><b>Fixed values, no I/O</b> (part 1 point 2): ECore reads the shipped files once at start,
 * before any plugin starts. Every call is then a look-up in memory: it never reads a file, never
 * blocks, and may be called from any worker or compute task. {@link Model3d} and {@link Mesh} are
 * immutable, so a worker may also post them in a message. The package does no I/O ({@code
 * SdkArchitectureTest}).
 *
 * <p><b>Which model a track gets:</b> {@link ModelLibrary#forSymbol}, by the shipped table, {@link
 * ModelTable}. Plugins ask the library, not the table, so models an admin adds later (M11) reach
 * them without a change.
 */
@NullMarked
package dev.emcc.sdk.model3d;

import org.jspecify.annotations.NullMarked;
