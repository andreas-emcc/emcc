package dev.emcc.app;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ssl.SslBundleRegistry;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * The certificate import's two calls (CR-0064, M11 C11): {@value #CHECK_PATH} checks and writes nothing, {@value
 * #IMPORT_PATH} checks and writes ({@link CertificateImport}). Both need {@code settings.admin} (point 4, owner AQM) and
 * come only over HTTPS, or over plain HTTP from this computer (point 3, owner AQN): the peer is a loopback address and
 * the request has no forwarding header. Behind a reverse proxy ({@code server.forward-headers-strategy=native}) Tomcat
 * replaces the peer's address with the forwarded one, so there only HTTPS counts. The edge's Origin check applies, as
 * to every changing request. The passwords come in the body only, and no answer gives them back.
 */
@RestController
class CertificateImportController {

  static final String CHECK_PATH = "/api/settings/certificates/check";
  static final String IMPORT_PATH = "/api/settings/certificates/import";
  /** Three files of 1 MiB in Base64, and the rest of the request. */
  static final int MAX_BODY = 4 * CertificateImport.MAX_FILE + 64 * 1024;
  private static final List<String> FORWARDING = List.of("forwarded", "x-real-ip");
  /** A missing {@code replace} or {@code confirmSoon} is false. */
  private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(CertificateImport.class);
  private static final JsonMapper JSON = JsonMapper.builder()
      .disable(tools.jackson.databind.DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).build();

  private final AdminAccess admin;
  private final CurrentUser currentUser;
  private final CertificateImport importer;
  private final boolean behindProxy;

  CertificateImportController(AdminAccess admin, CurrentUser currentUser, CertificateImport importer, ConfigurableEnvironment environment) {
    this.admin = admin;
    this.currentUser = currentUser;
    this.importer = importer;
    this.behindProxy = environment.getProperty("server.forward-headers-strategy", "none").strip().equalsIgnoreCase("native");
  }

  @Configuration
  static class Beans {
    @Bean
    CertificateImport certificateImport(ConfigurableEnvironment environment, ECoreLifecycle ecore,
        ObjectProvider<SslBundleRegistry> registry, ObjectProvider<SslBundles> bundles) {
      return new CertificateImport(Path.of(""), environment, () -> ecore.core().plugins(), registry.getIfAvailable(),
          bundles.getIfAvailable(), Clock.systemUTC());
    }
  }

  @PostMapping(CHECK_PATH)
  ResponseEntity<?> check(HttpServletRequest request) throws IOException {
    ResponseEntity<?> refused = gate(request);
    if (refused != null) {
      return refused;
    }
    CertificateImport.Request body = body(request);
    if (body == null) {
      return refused(HttpStatus.BAD_REQUEST, "the request is not the import's JSON, or is larger than " + MAX_BODY + " bytes");
    }
    try {
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(importer.check(body, request.getServerName()));
    } catch (CertificateImport.Refused e) {
      return refused(e.status(), String.valueOf(e.getMessage()));
    }
  }

  @PostMapping(IMPORT_PATH)
  ResponseEntity<?> importNow(HttpServletRequest request) throws IOException {
    ResponseEntity<?> refused = gate(request);
    if (refused != null) {
      return refused;
    }
    CertificateImport.Request body = body(request);
    if (body == null) {
      return refused(HttpStatus.BAD_REQUEST, "the request is not the import's JSON, or is larger than " + MAX_BODY + " bytes");
    }
    User user = Objects.requireNonNull(currentUser.of(request));
    try {
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(importer.importNow(body, request.getServerName(),
          PluginController.sdkUser(user, currentUser.mode()).id()));
    } catch (CertificateImport.Refused e) {
      return refused(e.status(), String.valueOf(e.getMessage()));
    }
  }

  /** {@code settings.admin} first, then point 3: HTTPS, or plain HTTP from this computer. */
  private @Nullable ResponseEntity<?> gate(HttpServletRequest request) {
    ResponseEntity<?> denied = admin.denied(request);
    if (denied != null) {
      return denied;
    }
    String why = transport(request, behindProxy);
    if (why == null) {
      return null;
    }
    User user = currentUser.of(request); // CR-0064 point 10: a refusal here is logged too
    LOG.warn("Certificate import by {}: refused at {}: {}", user == null ? "(no login)" : PluginController.sdkUser(user, currentUser.mode()).id(),
        request.getRequestURI(), why);
    return refused(HttpStatus.FORBIDDEN, why);
  }

  /** Null where the request may carry a certificate's password; else why not. */
  static @Nullable String transport(HttpServletRequest request, boolean behindProxy) {
    if (request.isSecure()) {
      return null;
    }
    String rule = "a certificate is imported over HTTPS only, or over plain HTTP from a browser on the server itself";
    if (behindProxy) {
      return rule + ": behind a reverse proxy, only HTTPS";
    }
    for (String header : Collections.list(request.getHeaderNames())) {
      String h = header.toLowerCase(Locale.ROOT);
      if (FORWARDING.contains(h) || h.startsWith("x-forwarded-")) {
        return rule + ": this request came through a proxy";
      }
    }
    try {
      if (InetAddress.ofLiteral(request.getRemoteAddr()).isLoopbackAddress()) {
        return null;
      }
    } catch (IllegalArgumentException e) {
      // not an address: refused below
    }
    return rule + ": this request came over plain HTTP from another computer";
  }

  private static CertificateImport.@Nullable Request body(HttpServletRequest request) throws IOException {
    byte[] bytes = request.getInputStream().readNBytes(MAX_BODY + 1);
    if (bytes.length > MAX_BODY) {
      return null;
    }
    try {
      return parse(bytes);
    } catch (JacksonException e) { // its message may quote the body: never shown
      return null;
    } finally {
      java.util.Arrays.fill(bytes, (byte) 0);
    }
  }

  /** The request's JSON; Jackson's message may quote the body, so the caller never shows it. */
  static CertificateImport.Request parse(byte[] bytes) {
    return JSON.readValue(bytes, CertificateImport.Request.class);
  }

  private static ResponseEntity<?> refused(HttpStatus status, String why) {
    return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
        .body(new SettingsController.Refused(List.of(new dev.emcc.ecore.json.Problem("", why))));
  }
}
