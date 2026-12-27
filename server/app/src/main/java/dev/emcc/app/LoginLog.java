package dev.emcc.app;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/**
 * The log lines of logins (the review's FORM-20): a login, a logout, a login that did not succeed and a login session that
 * ended, each with the user's subject, the session and the caller's address (behind a trusted proxy the browser's, from
 * Tomcat's forwarded headers). The session appears as a short hash: its id is the cookie that carries the login, so it
 * never goes into a log. In the server's log, logger {@code dev.emcc.app.LoginLog}; no new settings.
 */
final class LoginLog {

  private static final Logger LOG = LoggerFactory.getLogger(LoginLog.class);

  private LoginLog() {}

  static void loggedIn(HttpServletRequest request, Authentication login) {
    LOG.info("Login: user {}, session {}, from {}", subject(login), session(request), request.getRemoteAddr());
  }

  static void loggedOut(HttpServletRequest request, @Nullable Authentication login) {
    LOG.info("Logout: user {}, session {}, from {}", login == null ? "-" : subject(login), session(request), request.getRemoteAddr());
  }

  static void loginFailed(HttpServletRequest request, String why) {
    // The IAM's text may carry what a caller sent: no line breaks of its own in the log.
    LOG.info("A login did not succeed: {}; session {}, from {}", String.valueOf(why).replaceAll("[\\r\\n]", " "),
        session(request), request.getRemoteAddr());
  }

  static void ended(HttpServletRequest request, @Nullable Authentication login, String why) {
    LOG.info("Ending a login session: {}; user {}, session {}, from {}", why, login == null ? "-" : subject(login),
        session(request), request.getRemoteAddr());
  }

  /** The IAM's subject ({@code sub}), the user's id in emcc. */
  static String subject(Authentication login) {
    return login.getPrincipal() instanceof OidcUser user ? user.getSubject() : login.getName();
  }

  /** The request's session as a hash for the log: the first 48 bits of its id's SHA-256; "-" without one. */
  static String session(HttpServletRequest request) {
    HttpSession session = request.getSession(false);
    if (session == null) {
      return "-";
    }
    try {
      return reference(session.getId());
    } catch (IllegalStateException invalidated) {
      return "-";
    }
  }

  static String reference(String sessionId) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(sessionId.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash, 0, 6);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every Java runtime has SHA-256", e);
    }
  }
}
