package dev.emcc.app;

import dev.emcc.ecore.SettingsTransfer;
import dev.emcc.ecore.json.Problem;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ADR-0065 (M10 C2): an installation's settings exported to a file and imported from one ({@link
 * SettingsTransfer}). Both need {@code settings.admin}, checked before anything else; the import is
 * a change, so the Origin check applies to it as to every change.
 *
 * <ul>
 *   <li>{@code GET /api/settings/export}: the file as a download, {@code emcc-settings-<date>.json}.
 *   <li>{@code POST /api/settings/import} with the file: {@code 200} with the report, {@code
 *       {"applied": n, "skipped": [{"where", "setting", "reason", "detail"}], "warnings": [...]}};
 *       {@code 400 {"problems": [...]}} for a file refused whole (not a settings file, another or a
 *       newer format, nested more than {@value SettingsTransfer#MAX_DEPTH} deep, not UTF-8); {@code
 *       413} over {@value #MAX_BODY} bytes.
 *   <li>{@code 401} without login, {@code 403} without the permission.
 * </ul>
 */
@RestController
class SettingsTransferController {

  static final String EXPORT_PATH = "/api/settings/export";
  static final String IMPORT_PATH = "/api/settings/import";
  /** The import's body limit (the owner's A3): far above what an installation's settings take. */
  static final int MAX_BODY = 1024 * 1024;

  /** A skipped unit as the report shows it. */
  record SkipJson(String where, String setting, String reason, String detail) {}

  /** The import's report (ADR-0065 point 3). */
  record ReportJson(int applied, List<SkipJson> skipped, List<String> warnings) {}

  private final ECoreLifecycle ecore;
  private final CurrentUser currentUser;
  private final AdminAccess admin;
  private final LabelingDefinitions labelingDefinitions;
  private final ReleaseInfo release;
  private final Clock clock;

  SettingsTransferController(ECoreLifecycle ecore, CurrentUser currentUser, AdminAccess admin,
      LabelingDefinitions labelingDefinitions, ReleaseInfo release) {
    this.ecore = ecore;
    this.currentUser = currentUser;
    this.admin = admin;
    this.labelingDefinitions = labelingDefinitions;
    this.release = release;
    this.clock = Clock.systemUTC();
  }

  @GetMapping(EXPORT_PATH)
  ResponseEntity<?> export(HttpServletRequest request) {
    ResponseEntity<?> denied = admin.denied(request);
    if (denied != null) {
      return denied;
    }
    Map<String, String> emcc = new LinkedHashMap<>();
    for (String key : List.of("name", "commit")) {
      Object value = release.version().get(key);
      if (value != null) {
        emcc.put(key, value.toString());
      }
    }
    String file = ecore.core().settingsTransfer().export(emcc).toString();
    String fileName = "emcc-settings-" + LocalDate.now(clock.withZone(ZoneOffset.UTC)) + ".json";
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON)
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(fileName).build().toString())
        .body(file);
  }

  @PostMapping(IMPORT_PATH)
  ResponseEntity<?> importFile(HttpServletRequest request) throws IOException {
    ResponseEntity<?> denied = admin.denied(request);
    if (denied != null) {
      return denied;
    }
    byte[] bytes = request.getInputStream().readNBytes(MAX_BODY + 1);
    if (bytes.length > MAX_BODY) {
      return refused(HttpStatus.CONTENT_TOO_LARGE, "the file has more than " + MAX_BODY + " bytes");
    }
    String text;
    try {
      text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    } catch (CharacterCodingException e) {
      return refused(HttpStatus.BAD_REQUEST, "the file is not UTF-8");
    }
    User user = Objects.requireNonNull(currentUser.of(request));
    SettingsTransfer.Report report;
    try {
      report = ecore.core().settingsTransfer().importFile(text, PluginController.sdkUser(user, currentUser.mode()).id(),
          labelingDefinitions.classificationsByPolicy());
    } catch (SettingsTransfer.RefusedFile e) {
      return refused(HttpStatus.BAD_REQUEST, String.valueOf(e.getMessage()));
    }
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ReportJson(report.applied(),
        report.skipped().stream().map(s -> new SkipJson(s.where(), s.setting(), s.reason().name().toLowerCase(java.util.Locale.ROOT)
            .replace('_', '-'), s.detail())).toList(), report.warnings()));
  }

  private static ResponseEntity<?> refused(HttpStatus status, String why) {
    return ResponseEntity.status(status).body(new SettingsController.Refused(List.of(new Problem("", why))));
  }
}
