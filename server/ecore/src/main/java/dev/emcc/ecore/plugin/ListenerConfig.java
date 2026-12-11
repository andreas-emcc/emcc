package dev.emcc.ecore.plugin;

import dev.emcc.sdk.connection.Connections;
import dev.emcc.sdk.listener.Listeners;
import java.util.Map;

/**
 * ECore's settings for plugins' listeners (SDK v1, "Listeners") and connection tasks (SDK 1.2.0,
 * ADR-0036). The TLS credentials are shared: a listener and a connection task name them alike
 * (owner, 2026-10-24). From SDK 1.6.0 also the bearer tokens of outbound HTTP calls ({@code
 * HttpCall.credential}; CR-0041 part A), shared by name as the TLS credentials are (owner, 2026-11-12).
 *
 * @param maxPerPlugin the most listeners one plugin may have at a time
 * @param credentials the TLS credentials by name ({@link TlsCredentials}), live: an import adds and replaces (CR-0064)
 * @param maxTasksPerPlugin the most connection tasks one plugin may have at a time, children included
 * @param httpTokens SDK 1.6.0: the bearer tokens by name, from local configuration only; never shown
 * @param ownPorts owner AMK A: the server's own ports, which no link may listen on ({@link OwnPorts})
 * @param signingKeys CR-0061 part 5: the keys of connection tasks' {@code keyedSha256}; never shown
 */
public record ListenerConfig(int maxPerPlugin, TlsCredentialSet credentials, int maxTasksPerPlugin, Map<String, String> httpTokens,
    OwnPorts ownPorts, SigningKeys signingKeys) {

  /** The connection tasks a plugin may have by default (SDK 1.2.0). */
  public static final int DEFAULT_MAX_TASKS = Connections.MAX_TASKS;

  /** 100 listeners and 100 connection tasks per plugin, no TLS credentials. */
  public static final ListenerConfig DEFAULT = new ListenerConfig(Listeners.MAX_LISTENERS, new TlsCredentialSet(Map.of()), DEFAULT_MAX_TASKS, Map.of(), OwnPorts.none(), SigningKeys.none());

  public ListenerConfig {
    if (maxPerPlugin < 1) {
      throw new IllegalArgumentException("maxPerPlugin must be at least 1: " + maxPerPlugin);
    }
    if (maxTasksPerPlugin < 1) {
      throw new IllegalArgumentException("maxTasksPerPlugin must be at least 1: " + maxTasksPerPlugin);
    }
    java.util.Objects.requireNonNull(credentials, "credentials");
    httpTokens = Map.copyOf(httpTokens);
    java.util.Objects.requireNonNull(ownPorts, "ownPorts");
    java.util.Objects.requireNonNull(signingKeys, "signingKeys");
  }

  /** With the default cap of connection tasks, no bearer tokens. */
  public ListenerConfig(int maxPerPlugin, Map<String, TlsCredentials> credentials) {
    this(maxPerPlugin, new TlsCredentialSet(credentials), DEFAULT_MAX_TASKS, Map.of(), OwnPorts.none(), SigningKeys.none());
  }

  public ListenerConfig withMaxTasksPerPlugin(int max) {
    return new ListenerConfig(maxPerPlugin, credentials, max, httpTokens, ownPorts, signingKeys);
  }

  /** SDK 1.6.0: with these bearer tokens by name. */
  public ListenerConfig withHttpTokens(Map<String, String> tokens) {
    return new ListenerConfig(maxPerPlugin, credentials, maxTasksPerPlugin, tokens, ownPorts, signingKeys);
  }

  /** Owner AMK A: with the server's own ports. */
  public ListenerConfig withOwnPorts(OwnPorts ports) {
    return new ListenerConfig(maxPerPlugin, credentials, maxTasksPerPlugin, httpTokens, ports, signingKeys);
  }

  /** CR-0061 part 5: with the signing keys of {@code keyedSha256}. */
  public ListenerConfig withSigningKeys(SigningKeys keys) {
    return new ListenerConfig(maxPerPlugin, credentials, maxTasksPerPlugin, httpTokens, ownPorts, keys);
  }

  /** Never shows the tokens, only their names. */
  @Override
  public String toString() {
    return "ListenerConfig[maxPerPlugin=" + maxPerPlugin + ", credentials=" + credentials.keySet() + ", maxTasksPerPlugin="
        + maxTasksPerPlugin + ", httpTokens=" + new java.util.TreeSet<>(httpTokens.keySet()) + ", ownPorts=" + ownPorts.ports()
        + ", signingKeys=" + signingKeys + "]";
  }
}
