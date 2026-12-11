package dev.emcc.app;

import dev.emcc.ecore.Certificates;
import dev.emcc.ecore.plugin.CertificateDetails;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owner AQI (M11): every installed certificate for Settings › Certificates, read only: each TLS credential's client chain
 * and trusted CAs with the links that use it, and the HTTPS server's chain. {@code settings.admin} only, as the
 * Monitor. Never a path or a password.
 */
@RestController
class CertificatesController {

  static final String PATH = "/api/settings/certificates";

  /**
   * The server's HTTPS chain.
   *
   * @param chain its own certificate first
   * @param error why it cannot be read, or null
   */
  record Https(List<CertificateDetails> chain, @Nullable String error) {}

  /**
   * The answer.
   *
   * @param credentials the TLS credentials, by name
   * @param https the HTTPS server's chain, or null over plain HTTP
   */
  record Answer(long atMillis, List<Certificates.Credential> credentials, @Nullable Https https) {}

  private final ECoreLifecycle ecore;
  private final AdminAccess admin;
  private final HttpsConfiguration.ServerCertificate certificate;

  CertificatesController(ECoreLifecycle ecore, AdminAccess admin, HttpsConfiguration.ServerCertificate certificate) {
    this.ecore = ecore;
    this.admin = admin;
    this.certificate = certificate;
  }

  @GetMapping(PATH)
  ResponseEntity<?> certificates(HttpServletRequest request) {
    ResponseEntity<?> denied = admin.denied(request);
    if (denied != null) {
      return denied;
    }
    Instant now = ecore.core().config().clock().instant();
    HttpsConfiguration.ServerCertificate.Chain chain = certificate.chain();
    Https https = chain == null ? null
        : new Https(chain.certificates().stream().map(x -> CertificateDetails.of(x, now)).toList(), chain.error());
    return ResponseEntity.ok().cacheControl(CacheControl.noStore())
        .body(new Answer(now.toEpochMilli(), new Certificates(ecore.core().plugins(), ecore.core().json()).credentials(now), https));
  }
}
