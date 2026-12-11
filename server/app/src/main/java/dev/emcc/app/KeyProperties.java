package dev.emcc.app;

import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code emc2.keys.*}: the secret keys of connection tasks' {@code keyedSha256} (SDK 1.12.0, CR-0061 part 5), by the
 * name a link's settings give, e.g. a MAVLink link's signing key (ADR-0069 point 2). They go in a credentials file only
 * ({@code settings/credentials/key-<name>.properties}, ADR-0060, whose permissions are checked as every credentials
 * file's) or an environment variable, never in the settings or the repository:
 *
 * <pre>
 * emc2.keys.uav-1.secret=...                 (32 bytes as 64 hex digits)
 * emc2.keys[uav.2].secret=...                (a name with a dot goes in brackets)
 * EMC2_KEYS_UAV1_SECRET=...                  (an environment variable, for a name of letters and digits only: uav1)
 * </pre>
 *
 * <p>A wrong key does not stop the start (owner, in the CDA's session, 2026-12-07): ECore logs it as an error, naming
 * the setting, and the links that use it fail. The keys are never shown.
 *
 * @param keys the keys by name
 */
@ConfigurationProperties("emc2")
record KeyProperties(@Nullable Map<String, Key> keys) {

  /** One name's key. */
  record Key(@Nullable String secret) {

    /** Never shows the key. */
    @Override
    public String toString() {
      return "Key[not shown]";
    }
  }

  /** The secrets by name, as configured (a missing one null), for ECore's checks. */
  Map<String, @Nullable String> secrets() {
    Map<String, @Nullable String> secrets = new LinkedHashMap<>();
    if (keys != null) {
      keys.forEach((name, key) -> secrets.put(name, key == null ? null : key.secret()));
    }
    return secrets;
  }

  /** Never shows the keys. */
  @Override
  public String toString() {
    return "KeyProperties[keys=" + (keys == null ? "[]" : keys.keySet()) + ", not shown]";
  }
}
