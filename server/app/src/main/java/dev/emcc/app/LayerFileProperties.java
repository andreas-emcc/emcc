package dev.emcc.app;

import dev.emcc.ecore.layers.LayerFileLimits;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * The layer files' limits (ADR-0074 point 9, M12 C4), from {@code emc2.layer-files.*}:
 *
 * <ul>
 *   <li>{@code max-size}: the largest file an import reads, {@code 64MB} by default; a larger upload is refused before it
 *       is read;
 *   <li>{@code max-objects}: the most objects in a file, {@code 100000} by default and at most;
 *   <li>{@code max-depth}: how deep the file's JSON may nest, {@code 64} by default, 16 to 500;
 *   <li>{@code max-values}: the most JSON values (values, names and brackets) in a file, {@code 10000000} by default, at
 *       least 1000; ECore reads at most what half its heap holds, shared by the imports at once (SEC-062);
 *   <li>{@code imports-per-user} and {@code imports-on-server}: the imports that run at once, {@code 1} and {@code 2} by default.
 * </ul>
 *
 * A wrong value stops the start.
 */
@ConfigurationProperties("emc2.layer-files")
record LayerFileProperties(@Nullable DataSize maxSize, @Nullable Integer maxObjects, @Nullable Integer maxDepth,
    @Nullable Long maxValues, @Nullable Integer importsPerUser, @Nullable Integer importsOnServer) {

  /** ECore's limits; throws {@link IllegalStateException} naming the settings. */
  LayerFileLimits limits() {
    LayerFileLimits d = LayerFileLimits.DEFAULT;
    try {
      return new LayerFileLimits(maxSize == null ? d.maxBytes() : maxSize.toBytes(), maxObjects == null ? d.maxObjects() : maxObjects,
          maxDepth == null ? d.maxDepth() : maxDepth, maxValues == null ? d.maxValues() : maxValues,
          importsPerUser == null ? d.perUser() : importsPerUser, importsOnServer == null ? d.onServer() : importsOnServer);
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException("emc2.layer-files.*: " + e.getMessage(), e);
    }
  }
}
