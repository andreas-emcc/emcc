package dev.emcc.ecore.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.persistence.ConfigStore;
import dev.emcc.ecore.persistence.Configuration;
import dev.emcc.ecore.persistence.PluginDocumentStore;
import dev.emcc.ecore.runtime.Probe;
import dev.emcc.ecore.runtime.RuntimeConfig;
import dev.emcc.ecore.runtime.WorkerRuntime;
import dev.emcc.ecore.store.DataTypes;
import dev.emcc.ecore.store.DeclaredFields;
import dev.emcc.ecore.store.Workspaces;
import dev.emcc.sdk.User;
import dev.emcc.sdk.http.Headers;
import dev.emcc.sdk.http.HttpReply;
import dev.emcc.sdk.model.SecurityLabel;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * SDK 1.14.0 (CR-0067, ADR-0071) through real manifests and the test plugin's jar: {@code serverServices} read with the
 * schema and rule 25, the start order, {@code PluginContext.services()} on ECore's hub, the asker's status words and the
 * Monitor's lines.
 */
class ServerServicesHostTest {

  private static final ModelJson JSON = new ModelJson();
  /** The test plugin's service: its provider's id must be {@code provider} (ServiceUser.SERVICE). */
  private static final String SERVICE = "provider.heights";

  @TempDir Path plugins;
  @TempDir Path data;

  private final PluginStatuses statuses = new PluginStatuses();
  private final WorkerRuntime runtime = WorkerRuntime.start(RuntimeConfig.defaults().listener(statuses));
  private PluginHost host;

  @AfterEach
  void close() {
    if (host != null) {
      host.stop();
    }
    runtime.close();
  }

  private static final String PROVIDES = """
      "serverServices": {"provides": [{"name": "heights", "version": "1.0.0", "title": "Heights",
        "description": "Heights at points.",
        "request": {"type": "object", "properties": {"points": {"type": "integer", "minimum": 0}}, "required": ["points"],
                    "additionalProperties": false},
        "answer": {"type": "object", "properties": {"heights": {"type": "array"}}, "required": ["heights"]}}]},""";

  private static String uses(String service, String range) {
    return "\"serverServices\": {\"uses\": [{\"service\": \"" + service + "\", \"version\": \"" + range
        + "\", \"reason\": \"Ground under the video.\"}]},";
  }

  private void install(String id, String mode, String serverServices) {
    new PluginFolders(plugins).install(id, """
        {"id": "%s", "name": "Plugin %s", "version": "0.1.0", "sdkVersion": "^1.14.0", "kind": "general",
         "server": {"entryClass": "%s"}, %s
         "settings": {"type": "object", "properties": {"mode": {"type": "string", "default": "%s"}}}}
        """.formatted(id, id, PluginFolders.ENTRY_CLASS, serverServices, mode), true);
  }

  private void start() {
    host = new PluginHost(plugins, runtime, statuses, SecurityLabel.of("NATO", "UNCLASSIFIED"), JSON, PluginHost.DEFAULT_LIMITS,
        Duration.ofSeconds(2), new PluginHost.Services(null, new PluginDocumentStore(data, JSON), new DataTypes(),
            new Configuration(new ConfigStore(data, JSON)), ListenerConfig.DEFAULT, PluginHost.DEFAULT_CLASSIFICATION_ORDERS,
            PluginHost.DEFAULT_MAX_CHANNELS, new DeclaredFields(), new Workspaces()));
    host.start();
  }

  private String get(String pluginId, String path) {
    Probe<HttpReply> reply = new Probe<>();
    host.endpoints().dispatch(new PluginEndpoints.Request(pluginId, "GET", path, Map.of(), Headers.empty(), User.noLoginUser()),
        reply::add);
    HttpReply r = reply.next();
    return r.status() + " " + r.body().toUtf8();
  }

  private String status(String id) {
    return host.plugins().stream().filter(p -> p.id().equals(id)).findFirst().orElseThrow().status().detail();
  }

  @Test
  void anAskerReachesTheProviderThroughRealManifests() {
    install("provider", "serve", PROVIDES);
    install("fmv", "ask", uses(SERVICE, "^1.0.0"));
    install("newer", "ok", uses(SERVICE, "^2.0.0"));
    install("lost", "ok", uses("gone.heights", "^1.0.0"));
    start();

    assertThat(host.plugins()).allSatisfy(p -> assertThat(p.active()).as(p.id() + ": " + p.status()).isTrue());
    assertThat(get("fmv", "/ask/3")).isEqualTo("200 answered JsonObject{heights=JsonArray[values=[100, 101, 102]]}");
    assertThat(get("fmv", "/ask/0")).isEqualTo("200 REFUSED: no points asked");
    assertThat(get("fmv", "/ask/9")).isEqualTo("200 TIMEOUT: no answer within 500 ms");
    assertThat(get("fmv", "/ask/-1")).startsWith("200 INVALID_REQUEST: /points: ");
    assertThat(get("fmv", "/state")).isEqualTo("200 up 1.0.0");

    assertThat(status("fmv")).isEmpty();
    assertThat(status("newer")).isEqualTo("provider.heights: version 1.0.0 outside ^2.0.0");
    assertThat(status("lost")).isEqualTo("gone.heights: not installed");

    ServiceHub.ServiceStatus heights = host.serverServiceStatuses().stream().filter(s -> s.id().equals(SERVICE))
        .findFirst().orElseThrow();
    assertThat(heights.provider()).isEqualTo("provider");
    assertThat(heights.up()).isTrue();
    assertThat(heights.askers()).extracting(ServiceHub.Asker::plugin).containsExactly("fmv", "newer");
    assertThat(heights.failures()).containsEntry("REFUSED", 1L).containsEntry("TIMEOUT", 1L).containsEntry("INVALID_REQUEST", 1L);
  }

  @Test
  void aProviderLeftOutIsNotRunningAndItsAskerStillStarts() {
    install("provider", "start-throws", PROVIDES);
    install("fmv", "ask", uses(SERVICE, "^1.0.0"));
    start();

    assertThat(host.plugins().stream().filter(p -> p.id().equals("fmv")).findFirst().orElseThrow().active()).isTrue();
    assertThat(status("fmv")).isEqualTo("provider.heights: not running");
    assertThat(get("fmv", "/ask/3")).isEqualTo("200 NO_PROVIDER: not running");
    assertThat(get("fmv", "/state")).isEqualTo("200 NO_PROVIDER: not running");
  }

  @Test
  void rule25RefusesAManifestThatUsesItsOwnService() {
    install("provider", "ok", """
        "serverServices": {"provides": [{"name": "heights", "version": "1.0.0", "title": "Heights", "description": "D",
          "request": {"type": "object"}, "answer": {"type": "object"}}],
          "uses": [{"service": "provider.heights", "version": "^1.0.0", "reason": "Its own."}]},""");
    start();

    assertThat(host.plugins().getFirst().active()).isFalse();
    assertThat(status("provider")).contains("the plugin uses its own service provider.heights");
  }
}
