package dev.emcc.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;

/**
 * The ETag of a served file: a hash of its content (owner AKH A, 2026-11-29).
 *
 * <p>The web client's and the plugins' files keep their URLs from release to release ({@code
 * /index.html}, {@code /plugins/<id>/web/index.js} and the modules it imports). They are served
 * with {@code no-cache}, so a browser asks again on every load. Asked by date alone ({@code
 * If-Modified-Since}), the server answers "not modified" whenever the installed file is not newer
 * than the browser's copy, for example after a copy from another install or build on the same
 * address: the browser keeps the old web part. A content hash differs whenever the content does,
 * so these files are served with this tag and without a date ({@code setUseLastModified(false)}).
 * A browser that still holds a copy validated by date then gets the file again.
 *
 * <p>The tag is weak ({@code W/}): it stays true of a compressed answer, whose bytes differ (a
 * strong tag names exact bytes), and a weak tag is all {@code If-None-Match} compares. Each
 * file is hashed again only when its date or size changes, as writing a new file changes its date.
 * A file replaced by one of the same size and the same date (a copy that keeps dates, from a build
 * made within the same second) keeps its old tag until the server restarts.
 */
final class ContentTags implements Function<Resource, @Nullable String> {

  private record Tag(long modified, long length, String value) {}

  /** The last tag of each file, by its URL; one entry per served file, so it stays small. */
  private final Map<String, Tag> tags = new ConcurrentHashMap<>();

  @Override
  public @Nullable String apply(Resource resource) {
    try {
      String key = resource.getURL().toString();
      long modified = resource.lastModified();
      long length = resource.contentLength();
      Tag known = tags.get(key);
      if (known != null && known.modified() == modified && known.length() == length) {
        return known.value();
      }
      String value = "W/\"" + hash(resource) + "\"";
      tags.put(key, new Tag(modified, length, value));
      return value;
    } catch (IOException e) {
      return null; // no tag: the browser cannot revalidate and gets the file each time
    }
  }

  /** The first 128 bits of the content's SHA-256, in hex. */
  static String hash(Resource resource) throws IOException {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every Java runtime has SHA-256", e);
    }
    try (InputStream in = new DigestInputStream(resource.getInputStream(), digest)) {
      in.transferTo(OutputStream.nullOutputStream());
    }
    return HexFormat.of().formatHex(digest.digest(), 0, 16);
  }
}
