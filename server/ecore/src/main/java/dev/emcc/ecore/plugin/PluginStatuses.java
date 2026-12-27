package dev.emcc.ecore.plugin;

import dev.emcc.ecore.runtime.HungCall;
import dev.emcc.ecore.runtime.RuntimeListener;
import dev.emcc.ecore.runtime.WorkerInfo;
import dev.emcc.sdk.PluginState;
import dev.emcc.sdk.PluginStatus;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The status of every plugin: the plugin's own status and the one ECore sets (SDK v0 design,
 * "Plugin context"). The effective status is the worse of the two; a plugin cannot clear what ECore
 * set. Also the runtime listener that turns worker health events into ECore's status.
 */
public final class PluginStatuses implements RuntimeListener {

  private static final PluginStatus OK = new PluginStatus(PluginState.OK, "");

  private final Map<String, PluginStatus> own = new ConcurrentHashMap<>();
  private final Map<String, PluginStatus> ecore = new ConcurrentHashMap<>();
  /** CR-0069 part 4: a failed settings hook, until an admin saves the plugin's settings. */
  private final Map<String, PluginStatus> settingsHook = new ConcurrentHashMap<>();
  private final Set<String> plugins = ConcurrentHashMap.newKeySet();

  /** Starts tracking a plugin; worker events of other owners (ECore's own) are ignored. */
  void register(String pluginId) {
    plugins.add(pluginId);
  }

  /** The effective status of a plugin; {@code OK} for an unknown one. */
  public PluginStatus of(String pluginId) {
    return own.getOrDefault(pluginId, OK).worse(ecore.getOrDefault(pluginId, OK)).worse(settingsHook.getOrDefault(pluginId, OK));
  }

  /** Sets the plugin's own status. */
  void setOwn(String pluginId, PluginState state, String detail) {
    own.put(pluginId, new PluginStatus(state, truncate(detail)));
  }

  /** Sets ECore's status of the plugin, unless it is already worse. */
  void setByEcore(String pluginId, PluginState state, String detail) {
    if (!plugins.contains(pluginId)) {
      return;
    }
    ecore.merge(pluginId, new PluginStatus(state, truncate(detail)), PluginStatus::worse);
  }

  /**
   * CR-0069 part 4: the plugin's settings hook failed at its start, so it is DEGRADED with {@code detail} until an admin
   * saves its settings ({@link #settingsSaved}).
   */
  void settingsHookFailed(String pluginId, String detail) {
    settingsHook.put(pluginId, new PluginStatus(PluginState.DEGRADED, truncate(detail)));
  }

  /** CR-0069 part 4: an admin saved the plugin's settings (or imported some): a failed settings hook no longer shows. */
  void settingsSaved(String pluginId) {
    settingsHook.remove(pluginId);
  }

  private static String truncate(String detail) {
    return detail.length() <= PluginStatus.MAX_DETAIL ? detail : detail.substring(0, PluginStatus.MAX_DETAIL - 1) + "…";
  }

  // ---- RuntimeListener: worker health of plugin workers (owner = plugin id) ----------------------

  @Override
  public void workerHung(WorkerInfo worker, Duration elapsed, boolean restarting, HungCall call) {
    if (!restarting) {
      setByEcore(worker.owner(), PluginState.DEGRADED,
          "worker " + worker.name() + " hung (" + elapsed.toMillis() + " ms) and is not restarted"); // the log names the call
    }
  }

  @Override
  public void workerFailed(WorkerInfo worker, Throwable error) {
    setByEcore(worker.owner(), PluginState.DEGRADED,
        "worker " + worker.name() + " could not be restarted: " + error);
    also.workerFailed(worker, error);
  }

  @Override
  public void workerRestarted(WorkerInfo worker, long restarts) {
    also.workerRestarted(worker, restarts);
  }

  /**
   * SDK 1.14.0: the plugin host's server services hear of restarts and failed restarts too (ADR-0071,
   * SQ2 A). The runtime is made before the plugin host, with this as its listener, so the host joins here.
   */
  void also(RuntimeListener listener) {
    also = listener;
  }

  private volatile RuntimeListener also = RuntimeListener.NONE;
}
