package dev.emcc.app;

import dev.emcc.ecore.ECore;
import dev.emcc.ecore.ECoreConfig;
import dev.emcc.ecore.history.ThinningSettings;
import dev.emcc.ecore.persistence.PictureStoreChoice;
import dev.emcc.ecore.persistence.ReleaseMarker;
import dev.emcc.ecore.monitor.OtlpExport;
import dev.emcc.ecore.plugin.ComputeHub;
import dev.emcc.ecore.plugin.ConversionLimits;
import dev.emcc.ecore.plugin.ListenerConfig;
import dev.emcc.ecore.plugin.SigningKeys;
import dev.emcc.ecore.plugin.OwnPorts;
import dev.emcc.ecore.plugin.StreamLimits;
import dev.emcc.ecore.plugin.TlsCredentials;
import dev.emcc.ecore.plugin.model3d.ModelFolder;
import dev.emcc.ecore.runtime.OwnerLimits;
import dev.emcc.sdk.model.SecurityLabel;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Starts ECore together with the application context and stops it when the context closes.
 *
 * <p>ECore runs in an earlier phase than the web server, so it is running before the first
 * request arrives and keeps running until the web server has stopped.
 */
@Component
@EnableConfigurationProperties({ListenerProperties.class, TlsProperties.class, ClassificationProperties.class, LabelingProperties.class,
    HttpProperties.class, KeyProperties.class, PictureProperties.class, HistoryProperties.class, LayerFileProperties.class})
class ECoreLifecycle implements SmartLifecycle {

  private static final Logger LOG = LoggerFactory.getLogger(ECoreLifecycle.class);

  static final int PHASE = WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE - 1;

  private final ECore core;
  /** Owner AMK A: the server's own ports; the links' tasks wait for them ({@link OwnPortsGate}). */
  private final OwnPorts ownPorts = OwnPorts.pending();

  ECoreLifecycle(
      @Value("${emc2.data.directory}") String dataDirectory,
      @Value("${emc2.plugins.directory}") String pluginsDirectory,
      @Value("${emc2.models.directory:}") String modelsDirectory,
      @Value("${emc2.live.max-sessions}") int liveSessions,
      @Value("${emc2.live.max-budget}") int liveBudget,
      @Value("${emc2.plugins.max-outstanding-asks}") int pluginAsks,
      @Value("${emc2.plugins.max-active-timers}") int pluginTimers,
      @Value("${emc2.connections.max-per-plugin}") int connectionTasks,
      @Value("${emc2.channels.max-per-plugin}") int channels,
      @Value("${emc2.default-label.policy}") String labelPolicy,
      @Value("${emc2.default-label.classification}") String labelClassification,
      @Value("${emc2.monitor.allocation}") boolean allocationSampling,
      @Value("${emc2.streams.start-buffer-bytes}") long streamStartBuffer,
      @Value("${emc2.streams.viewer-queue-bytes}") long streamViewerQueue,
      @Value("${emc2.streams.viewers-per-stream}") int streamViewersPerStream,
      @Value("${emc2.streams.viewers}") int streamViewers,
      @Value("${emc2.conversions.max}") int conversionsMax,
      @Value("${emc2.conversions.input-queue-bytes}") long conversionInputQueue,
      @Value("${emc2.conversions.ffmpeg:}") String conversionFfmpeg,
      @Value("${emc2.conversions.max-pixels}") long conversionMaxPixels,
      @Value("${emc2.conversions.restart-seconds}") int conversionRestartSeconds,
      @Value("${emc2.conversions.openh264}") boolean conversionOpenh264,
      @Value("${emc2.compute.max-threads:}") String computeMaxThreads,
      @Value("${emc2.telemetry.otlp.endpoint:}") String otlpEndpoint,
      @Value("${emc2.telemetry.otlp.interval:30s}") String otlpInterval,
      @Value("${emc2.dev.cache-free-bytes:}") String cacheFreeBytes,
      Environment environment,
      ReleaseInfo release,
      ListenerProperties listeners,
      TlsProperties tls,
      ClassificationProperties classifications,
      HttpProperties http,
      KeyProperties keys,
      PictureProperties picture,
      HistoryProperties history,
      LayerFileProperties layerFiles) {
    if (connectionTasks < 1) {
      throw new IllegalStateException("emc2.connections.max-per-plugin must be at least 1: " + connectionTasks);
    }
    if (channels < 1) {
      throw new IllegalStateException("emc2.channels.max-per-plugin must be at least 1: " + channels);
    }
    StreamLimits streams;
    try {
      streams = new StreamLimits(streamStartBuffer, streamViewerQueue, streamViewersPerStream, streamViewers);
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException("emc2.streams.*: " + e.getMessage(), e);
    }
    ConversionLimits conversions;
    try { // SDK 1.8.0 (CR-0044 E2, T-211): empty ffmpeg is the release's tools/ffmpeg/
      conversions = new ConversionLimits(conversionsMax, conversionInputQueue,
          conversionFfmpeg.isBlank() ? ConversionLimits.DEFAULT.ffmpeg() : Path.of(conversionFfmpeg.strip()), conversionMaxPixels,
          conversionRestartSeconds, conversionOpenh264);
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException("emc2.conversions.*: " + e.getMessage(), e);
    }
    int computeCap; // SDK 1.9.0 (ADR-0064 point 4): empty is the cores minus one, at least one
    try {
      computeCap = computeMaxThreads.isBlank() ? ComputeHub.defaultCap() : Integer.parseInt(computeMaxThreads.strip());
    } catch (NumberFormatException e) {
      throw new IllegalStateException("emc2.compute.max-threads is not a whole number: " + computeMaxThreads, e);
    }
    if (computeCap < 1 || computeCap > 1024) {
      throw new IllegalStateException("emc2.compute.max-threads must be 1 to 1024: " + computeCap);
    }
    OtlpExport.Settings otlp = otlp(otlpEndpoint, otlpInterval, release); // M10 C6: a wrong value stops the start
    PictureStoreChoice pictureChoice = picture.choice(); // ADR-0068: a wrong value stops the start
    ThinningSettings thinning = thinning(history, pictureChoice); // ADR-0073: with PostgreSQL, a wrong value stops the start
    Long devCacheFreeBytes = devCacheFreeBytes(cacheFreeBytes, environment.matchesProfiles(LoginConfiguration.DEV_PROFILE));
    ListenerConfig listenerConfig = listeners.toConfig(tls.credentials(), LOG::warn) // a missing key or file stops the start
        .withMaxTasksPerPlugin(connectionTasks).withHttpTokens(http.tokens()) // a wrong token stops the start
        .withOwnPorts(ownPorts)
        .withSigningKeys(SigningKeys.of(keys.secrets(), LOG::error)); // CR-0061 part 5: a wrong key fails its links only
    readTlsCredentials(listenerConfig);
    SecurityLabel defaultLabel = SecurityLabel.of(labelPolicy, labelClassification);
    // An admin may run emcc on a Java of their own (M9 C5): which one runs, for the log and support
    LOG.info("Java {} ({}) at {}", Runtime.version(), System.getProperty("java.vendor", "?"), System.getProperty("java.home", "?"));
    this.core = new ECore(ECoreConfig.defaults()
        .dataDirectory(Path.of(dataDirectory))
        .pluginsDirectory(Path.of(pluginsDirectory))
        .liveSessions(liveSessions)
        .liveMaxBudget(liveBudget)
        .pluginLimits(new OwnerLimits(pluginAsks, pluginTimers))
        .defaultLabel(defaultLabel)
        .listeners(listenerConfig)
        .classificationOrders(classifications.checkedForPlugins(defaultLabel)) // a wrong order stops the start
        .maxChannelsPerPlugin(channels)
        .allocationSampling(allocationSampling)
        .streams(streams) // SDK 1.8.0 (CR-0044 E1)
        .conversions(conversions) // SDK 1.8.0 (CR-0044 E2, T-211)
        .computeCap(computeCap) // SDK 1.9.0 (ADR-0064)
        .otlp(otlp) // M10 C6
        .picture(pictureChoice) // ADR-0068 (M11 C1)
        .cacheFreeBytes(devCacheFreeBytes) // M11 C8: development only
        .models(modelsFolder(modelsDirectory)) // CR-0063
        .release(release(release)) // ADR-0076 (M12 C6): data/release.json
        .thinning(thinning) // ADR-0073 (M12 C2)
        .layerFiles(layerFiles.limits())); // ADR-0074 (M12 C4): a wrong value stops the start
  }

  /**
   * ADR-0073 point 1 (M12 C2): {@code emc2.history.thinning.*} count only with the picture in PostgreSQL. With the file
   * store they are not checked, and the log says that they are ignored when an admin set one.
   */
  static ThinningSettings thinning(HistoryProperties history, PictureStoreChoice picture) {
    ZoneId zone = ZoneId.systemDefault();
    if (picture.database() != null) {
      return history.settings(zone);
    }
    if (history.anySet()) {
      LOG.info("emc2.history.thinning.* is ignored: the picture is kept in files, which keep no history to thin out");
    }
    return ThinningSettings.defaults(zone);
  }

  /** ADR-0076 (M12 C6): the release that starts, from {@code version.properties} ("dev" without it), for the marker. */
  static ReleaseMarker.Release release(ReleaseInfo release) {
    Object name = release.version().get("name");
    Object date = release.version().get("date");
    return new ReleaseMarker.Release(name == null ? "unknown" : name.toString(), date == null ? null : date.toString());
  }

  /** CR-0063: {@code emc2.models.directory}; empty is {@value #DEFAULT_MODELS}, where a missing folder is no problem. */
  static ModelFolder.Choice modelsFolder(String value) {
    return value.isBlank() ? new ModelFolder.Choice(Path.of(DEFAULT_MODELS), false) : new ModelFolder.Choice(Path.of(value.strip()), true);
  }

  /** CR-0063: the admin's 3D models folder when {@code emc2.models.directory} is empty. */
  static final String DEFAULT_MODELS = "settings/models";

  /**
   * M11 C8, for the integration tests: {@code emc2.dev.cache-free-bytes}, the free bytes the plugin cache sees on the
   * data folder's drive, so a test can make it look nearly full. Empty: the real free space. Set without the profile
   * {@code dev} (so in every release), the start is refused.
   */
  static @Nullable Long devCacheFreeBytes(String value, boolean devProfile) {
    if (value.isBlank()) {
      return null;
    }
    if (!devProfile) {
      throw new IllegalStateException("emc2.dev.cache-free-bytes is a development aid and needs the profile '"
          + LoginConfiguration.DEV_PROFILE + "'; remove it from the settings.");
    }
    long bytes;
    try {
      bytes = Long.parseLong(value.strip());
    } catch (NumberFormatException e) {
      throw new IllegalStateException("emc2.dev.cache-free-bytes is not a whole number: " + value, e);
    }
    if (bytes < 0) {
      throw new IllegalStateException("emc2.dev.cache-free-bytes must not be negative: " + bytes);
    }
    LOG.warn("*** DEVELOPMENT *** emc2.dev.cache-free-bytes={}: the plugin cache sees that many bytes free on the "
        + "data folder's drive, not the real free space.", bytes);
    return bytes;
  }

  /** M10 C6: the OTLP export's settings, or null while the endpoint is empty. */
  static OtlpExport.@Nullable Settings otlp(String endpoint, String interval, ReleaseInfo release) {
    if (endpoint.isBlank()) {
      return null;
    }
    Duration every;
    try {
      every = DurationStyle.detectAndParse(interval.strip());
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException("emc2.telemetry.otlp.interval is not a duration such as 30s: " + interval, e);
    }
    URI uri;
    try {
      uri = new URI(endpoint.strip());
    } catch (URISyntaxException e) {
      throw new IllegalStateException("emc2.telemetry.otlp.endpoint is not a URL: " + e.getReason(), e);
    }
    Object name = release.version().get("name");
    try {
      return new OtlpExport.Settings(uri, every, name == null ? "dev" : name.toString());
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException("emc2.telemetry.otlp.*: " + e.getMessage(), e);
    }
  }

  /** Owner AMK A: the server's own ports, opened by {@link OwnPortsGate}. */
  OwnPorts ownPorts() {
    return ownPorts;
  }

  ECore core() {
    return core;
  }

  /**
   * ADR-0062 (M9 C3): every TLS credential is read at start, so that the log says at once which cannot be read or
   * expires soon; the server starts all the same (owner, C3), and the Monitor shows the same.
   */
  private static void readTlsCredentials(ListenerConfig config) {
    Instant now = Instant.now();
    new TreeMap<>(config.credentials()).forEach((name, credential) -> {
      switch (credential.read()) {
        case TlsCredentials.Unreadable u -> LOG.warn("TLS credential {} cannot be used: {}", name, u.reason());
        case TlsCredentials.Usable u -> {
          if (!u.identity().isEmpty()) {
            Instant notAfter = u.identity().getFirst().getNotAfter().toInstant();
            if (notAfter.isBefore(now)) {
              LOG.warn("TLS credential {}: its certificate expired on {}", name, notAfter);
            } else if (notAfter.isBefore(now.plus(Duration.ofDays(TlsCredentials.EXPIRY_WARNING_DAYS)))) {
              LOG.warn("TLS credential {}: its certificate expires on {}", name, notAfter);
            }
          }
          LOG.info("TLS credential {} read from {}.*", name, credential.setting());
        }
      }
    });
  }

  @Override
  public void start() {
    core.start();
  }

  @Override
  public void stop() {
    core.stop();
  }

  @Override
  public boolean isRunning() {
    return core.state() == ECore.State.RUNNING;
  }

  @Override
  public int getPhase() {
    return PHASE;
  }
}
