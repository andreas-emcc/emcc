package dev.emcc.app;

import dev.emcc.ecore.LayerFiles;
import dev.emcc.ecore.json.Problem;
import dev.emcc.ecore.layers.ImportGate;
import dev.emcc.ecore.layers.ImportPreview;
import dev.emcc.ecore.layers.LayerFile;
import dev.emcc.ecore.layers.LayerFileReader;
import dev.emcc.ecore.layers.LayerImportPlan;
import dev.emcc.ecore.layers.LayerImports;
import dev.emcc.ecore.store.LayerContents;
import dev.emcc.ecore.store.Requester;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * ADR-0074 (M12 C4): layer files. Every endpoint needs a login; what is in a workspace the user may not
 * see is "not found". The imports are changes, so the Origin check applies to them as to every POST.
 *
 * <ul>
 *   <li>{@code GET /api/layers/{id}/export/summary}: {@code {name, fileName, objects, highestClassification}}, what
 *       the export dialog shows first; {@code 404}.
 *   <li>{@code GET /api/layers/{id}/export}: the file, streamed, as {@code <layer name>.emcc-layer.json}; {@code 404}.
 *   <li>{@code POST /api/layers/import/check?workspace=…} with the file: the preview ({@link PreviewJson});
 *       {@code 400 {"problems", "count"}} for a file refused whole; {@code 413} past {@code emc2.layer-files.max-size},
 *       refused before the body is read when its length says so.
 *   <li>{@code POST /api/layers/import?workspace=…&mode=copy|keep-ids} with the file: {@code 202 {job, layerId,
 *       changes}}; {@code 400} as the check; {@code 409 {"problems"}} when the mode is refused; {@code 429} when an
 *       import of the user's runs, or as many as the server allows.
 *   <li>{@code GET /api/layers/import/{job}}: the job's status ({@link JobJson}), for its user only; {@code 404}.
 * </ul>
 */
@RestController
class LayerFilesController {

  static final String LAYERS = "/api/layers";

  /**
   * A refusal's body: the problems, and how many were found (the list holds the first 100); {@code more} (SEC-062) when
   * the check stopped at 100, so that there may be more.
   */
  record Refused(List<Problem> problems, int count, boolean more) {
    Refused(List<Problem> problems, int count) {
      this(problems, count, false);
    }
  }

  /** The export dialog's summary. */
  record SummaryJson(String name, String fileName, int objects, List<LayerFile.Classification> highestClassification) {}

  /** The preview, as {@link ImportPreview}. */
  record PreviewJson(String layerName, int objects, List<LayerFile.Classification> highestClassification, List<String> warnings,
      ImportPreview.Copy copy, ImportPreview.KeepIds keepIds) {}

  /** A started job. */
  record StartedJson(String job, UUID layerId, int changes) {}

  /** A job's status: {@code state} is running, done or failed. */
  record JobJson(String job, String state, String mode, UUID layerId, int total, int applied, int created, int updated,
      int deleted, @Nullable String message) {}

  private final ECoreLifecycle ecore;
  private final CurrentUser currentUser;

  LayerFilesController(ECoreLifecycle ecore, CurrentUser currentUser) {
    this.ecore = ecore;
    this.currentUser = currentUser;
  }

  @GetMapping(LAYERS + "/{id}/export/summary")
  ResponseEntity<?> summary(@PathVariable("id") String id, HttpServletRequest request) {
    Requester.User user = user(request);
    UUID layerId = uuid(id);
    if (user == null) {
      return problem(HttpStatus.UNAUTHORIZED, "not logged in");
    }
    LayerFiles.Summary summary = layerId == null ? null : files().summary(layerId, user);
    if (summary == null) {
      return problem(HttpStatus.NOT_FOUND, "no layer with id " + id);
    }
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SummaryJson(summary.name(),
        LayerFiles.fileName(summary.name()), summary.objects(), summary.highestClassification()));
  }

  @GetMapping(LAYERS + "/{id}/export")
  @Nullable ResponseEntity<?> export(@PathVariable("id") String id, HttpServletRequest request, HttpServletResponse response)
      throws IOException {
    Requester.User user = user(request);
    UUID layerId = uuid(id);
    if (user == null) {
      return problem(HttpStatus.UNAUTHORIZED, "not logged in");
    }
    LayerContents contents = layerId == null ? null : files().contents(layerId, user);
    if (contents == null || contents.layer() == null) {
      return problem(HttpStatus.NOT_FOUND, "no layer with id " + id);
    }
    String name = LayerFiles.fileName(contents.layer().content().name());
    response.setStatus(HttpServletResponse.SC_OK);
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
    response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
        ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString());
    OutputStream out = response.getOutputStream();
    files().export(contents, user, out);
    return null; // written
  }

  @PostMapping(LAYERS + "/import/check")
  ResponseEntity<?> check(@RequestParam("workspace") String workspace, HttpServletRequest request) throws IOException {
    Requester.User user = user(request);
    if (user == null) {
      return problem(HttpStatus.UNAUTHORIZED, "not logged in");
    }
    ResponseEntity<?> early = beforeTheBody(user, workspace);
    if (early != null) {
      return early;
    }
    ImportGate.Pass pass;
    try {
      pass = files().enter(user);
    } catch (LayerFiles.Refused e) {
      return refusal(e);
    }
    try {
      Body body = body(request);
      if (body.refusal() != null) {
        return body.refusal();
      }
      ImportPreview p = files().check(body.text(), user, workspace);
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PreviewJson(p.layerName(), p.objects(),
          p.highestClassification(), p.warnings(), p.copy(), p.keepIds()));
    } catch (LayerFileReader.Refused e) {
      return ResponseEntity.badRequest().body(new Refused(e.problems(), e.count(), e.more()));
    } catch (LayerFiles.Refused e) {
      return refusal(e);
    } finally {
      pass.release();
    }
  }

  /**
   * SEC-062: before a file is read, a user who may not import into {@code workspace} (it must see it and may edit layers
   * and objects there) is refused with 403; null if the user may.
   */
  private @Nullable ResponseEntity<?> beforeTheBody(Requester.User user, String workspace) {
    String refusal = files().importRefusal(user, workspace);
    return refusal == null ? null : problem(HttpStatus.FORBIDDEN, refusal);
  }

  private static ResponseEntity<?> refusal(LayerFiles.Refused e) {
    return problem(switch (e.why()) {
      case BUSY -> HttpStatus.TOO_MANY_REQUESTS;
      case REFUSED -> HttpStatus.CONFLICT;
      case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
    }, String.valueOf(e.getMessage()));
  }

  @PostMapping(LAYERS + "/import")
  ResponseEntity<?> start(@RequestParam("workspace") String workspace, @RequestParam("mode") String mode, HttpServletRequest request) throws IOException {
    Requester.User user = user(request);
    if (user == null) {
      return problem(HttpStatus.UNAUTHORIZED, "not logged in");
    }
    LayerImportPlan.Mode chosen = LayerImportPlan.Mode.fromJson(mode);
    if (chosen == null) {
      return problem(HttpStatus.BAD_REQUEST, "mode is copy or keep-ids");
    }
    ResponseEntity<?> early = beforeTheBody(user, workspace);
    if (early != null) {
      return early;
    }
    ImportGate.Pass pass;
    try {
      pass = files().enter(user);
    } catch (LayerFiles.Refused e) {
      return refusal(e);
    }
    boolean started = false;
    try {
      Body body = body(request);
      if (body.refusal() != null) {
        return body.refusal();
      }
      LayerFiles.Started job = files().start(body.text(), user, workspace, chosen, pass);
      started = true; // the job holds the pass until it ends
      return ResponseEntity.status(HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore())
          .body(new StartedJson(job.jobId(), job.layerId(), job.changes()));
    } catch (LayerFileReader.Refused e) {
      return ResponseEntity.badRequest().body(new Refused(e.problems(), e.count(), e.more()));
    } catch (LayerFiles.Refused e) {
      return refusal(e);
    } finally {
      if (!started) {
        pass.release();
      }
    }
  }

  @GetMapping(LAYERS + "/import/{job}")
  ResponseEntity<?> job(@PathVariable("job") String job, HttpServletRequest request) {
    Requester.User user = user(request);
    if (user == null) {
      return problem(HttpStatus.UNAUTHORIZED, "not logged in");
    }
    LayerImports.JobStatus s;
    try {
      s = files().status(job, user);
    } catch (LayerFiles.Refused e) {
      return problem(HttpStatus.SERVICE_UNAVAILABLE, String.valueOf(e.getMessage()));
    }
    if (s == null) {
      return problem(HttpStatus.NOT_FOUND, "no import " + job);
    }
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new JobJson(s.id(), s.state().json(), s.mode().json(),
        s.layerId(), s.total(), s.applied(), s.created(), s.updated(), s.deleted(), s.message()));
  }

  /** The upload's text, or the refusal: too large (by its length, before reading), or not UTF-8. */
  private record Body(String text, @Nullable ResponseEntity<?> refusal) {}

  private Body body(HttpServletRequest request) throws IOException {
    long max = files().limits().maxBytes();
    if (request.getContentLengthLong() > max) {
      return new Body("", tooLarge(max));
    }
    byte[] bytes = request.getInputStream().readNBytes((int) Math.min(Integer.MAX_VALUE - 8, max + 1));
    if (bytes.length > max) {
      return new Body("", tooLarge(max));
    }
    try {
      return new Body(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(), null);
    } catch (CharacterCodingException e) {
      return new Body("", ResponseEntity.badRequest().body(new Refused(List.of(new Problem("", "the file is not UTF-8")), 1)));
    }
  }

  private static ResponseEntity<?> tooLarge(long max) {
    return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
        .body(new Refused(List.of(new Problem("", "the file has more than " + max + " bytes")), 1));
  }

  private Requester.@Nullable User user(HttpServletRequest request) {
    User user = currentUser.of(request);
    return user == null ? null : LiveWebSocketHandler.requester(user);
  }

  private LayerFiles files() {
    return ecore.core().layerFiles();
  }

  private static @Nullable UUID uuid(String text) {
    try {
      return UUID.fromString(text);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static ResponseEntity<?> problem(HttpStatus status, String why) {
    return ResponseEntity.status(status).body(new Refused(List.of(new Problem("", why)), 1));
  }
}
