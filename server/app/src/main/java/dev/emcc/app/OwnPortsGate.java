package dev.emcc.app;

import dev.emcc.ecore.plugin.OwnPorts;
import java.util.ArrayList;
import java.util.List;
import org.apache.catalina.connector.Connector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Owner AMK A (2026-12-02): opens ECore's {@link OwnPorts} once the web server holds its ports, so that no plugin's
 * link takes the server's own HTTP or HTTPS port and stops emcc's start. ECore starts before the web server ({@link
 * ECoreLifecycle#PHASE}); the links' connection tasks wait until this runs, just after it. The ports are every
 * connector's: the HTTP or HTTPS port, and with HTTPS the redirect port. Without a web server (a test's mock
 * environment) the tasks start with no ports.
 */
@Component
class OwnPortsGate implements SmartLifecycle {

  private static final Logger LOG = LoggerFactory.getLogger(OwnPortsGate.class);
  static final int PHASE = WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE + 1;

  private final ApplicationContext context;
  private final OwnPorts ports;
  private volatile boolean running;

  OwnPortsGate(ApplicationContext context, ECoreLifecycle ecore) {
    this.context = context;
    this.ports = ecore.ownPorts();
  }

  @Override
  public void start() {
    List<Integer> held = context instanceof WebServerApplicationContext web ? held(web.getWebServer()) : List.of();
    ports.open(held);
    running = true;
    if (!held.isEmpty()) {
      LOG.info("The links' connection tasks start; no link may listen on emcc's own ports {}", ports.ports());
    }
  }

  /** The ports the web server listens on: each connector's, else its one port. */
  static List<Integer> held(@org.jspecify.annotations.Nullable WebServer server) {
    List<Integer> out = new ArrayList<>();
    if (server instanceof TomcatWebServer tomcat) {
      for (Connector c : tomcat.getTomcat().getService().findConnectors()) {
        if (c.getLocalPort() > 0) {
          out.add(c.getLocalPort());
        }
      }
    } else if (server != null && server.getPort() > 0) {
      out.add(server.getPort());
    }
    return out;
  }

  @Override
  public void stop() {
    running = false; // the tasks stop with their plugins (ECoreLifecycle)
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  @Override
  public int getPhase() {
    return PHASE;
  }
}
