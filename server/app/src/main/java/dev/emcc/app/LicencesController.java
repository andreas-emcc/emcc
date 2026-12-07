package dev.emcc.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The release's third-party notices at {@code /licences} (M10 C3; owner, in the CDA's session): its {@code
 * THIRD-PARTY-NOTICES.txt} as plain text, for the shell's help menu, which opens it in a new tab. Open without login,
 * as the manual is; GET and HEAD only; revalidated on every load. Without the file (a developer run) it answers 404,
 * and {@code GET /api/health}'s {@code licences} is false. The path is fixed: nothing of the request names a file.
 */
@RestController
class LicencesController {

  static final String PATH = "/licences";

  private static final MediaType TEXT = new MediaType("text", "plain", StandardCharsets.UTF_8);

  private final ReleaseInfo release;

  LicencesController(ReleaseInfo release) {
    this.release = release;
  }

  @GetMapping(PATH)
  ResponseEntity<Resource> licences() {
    Path file = release.noticesFile();
    if (!Files.isRegularFile(file)) {
      return ResponseEntity.notFound().build();
    }
    return ResponseEntity.ok().contentType(TEXT).cacheControl(CacheControl.noCache()).body(new FileSystemResource(file));
  }
}
