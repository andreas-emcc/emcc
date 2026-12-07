/**
 * ECore's model library (ADR-0067 point 1, CR-0059 part 1): the shipped 3D models, read from
 * ECore's own resources once, before any plugin starts, by ECore's own GLB reader, and served to
 * plugins through the SDK's {@link dev.emcc.sdk.model3d.ModelLibrary}. Plugins never parse model
 * files. Everything is non-null unless marked {@code @Nullable}.
 */
@NullMarked
package dev.emcc.ecore.plugin.model3d;

import org.jspecify.annotations.NullMarked;
