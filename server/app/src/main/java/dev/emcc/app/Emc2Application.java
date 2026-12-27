package dev.emcc.app;

import java.nio.file.Path;
import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Launcher of the emc2 server. */
@SpringBootApplication
public class Emc2Application {

  /** The JDK's default timeouts for HTTP clients that set none, milliseconds: 5 s to connect, 10 s to read. */
  static final String CONNECT_TIMEOUT = "sun.net.client.defaultConnectTimeout";
  static final String READ_TIMEOUT = "sun.net.client.defaultReadTimeout";

  public static void main(String[] args) {
    if (args.length > 0 && Upgrade.COMMAND.equals(args[0])) { // ADR-0076: the upgrade tool, without the server
      quietLogs();
      System.exit(Upgrade.main(Arrays.copyOfRange(args, 1, args.length), Path.of(""), UpgradeSystem.real(), System.out));
      return;
    }
    defaultTimeouts();
    SpringApplication.run(Emc2Application.class, args);
  }

  /** The upgrade tool speaks in its report; ECore's readers log their warnings and errors only. */
  private static void quietLogs() {
    if (LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) instanceof ch.qos.logback.classic.Logger root) {
      root.setLevel(ch.qos.logback.classic.Level.WARN);
    }
  }

  /**
   * Timeouts for HTTP clients that set none, unless the operator set them (security review R1).
   * Spring Security checks the IAM's back-channel logout tokens with a client of its own that offers
   * no public setting, so a hung IAM could otherwise hold the request for ever; the edge's own calls
   * to the IAM set their timeouts themselves ({@link OidcConfiguration}). The JDK reads these at its
   * first such connection, so they are set before the application starts.
   */
  static void defaultTimeouts() {
    if (System.getProperty(CONNECT_TIMEOUT) == null) {
      System.setProperty(CONNECT_TIMEOUT, String.valueOf(OidcConfiguration.CONNECT_SECONDS * 1000));
    }
    if (System.getProperty(READ_TIMEOUT) == null) {
      System.setProperty(READ_TIMEOUT, String.valueOf(OidcConfiguration.READ_SECONDS * 1000));
    }
  }
}
