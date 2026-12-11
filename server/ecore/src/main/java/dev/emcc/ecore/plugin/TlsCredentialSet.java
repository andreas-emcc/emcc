package dev.emcc.ecore.plugin;

import java.util.AbstractMap;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListMap;
import org.jspecify.annotations.Nullable;

/**
 * The server's TLS credentials by name (ADR-0062), sorted: a live, read-only map for its readers (the links, the
 * Monitor, the TLS credential field's names), to which only {@link #install} adds or replaces (CR-0064 point 9: an
 * imported credential applies without a restart). No lock: the map is a concurrent one, and each credential keeps its
 * own leaf lock (rule C4).
 */
public final class TlsCredentialSet extends AbstractMap<String, TlsCredentials> {

  private final ConcurrentSkipListMap<String, TlsCredentials> all = new ConcurrentSkipListMap<>();

  public TlsCredentialSet(Map<String, TlsCredentials> initial) {
    all.putAll(initial);
  }

  @Override
  public Set<Entry<String, TlsCredentials>> entrySet() {
    return Collections.unmodifiableSet(all.entrySet());
  }

  @Override
  public @Nullable TlsCredentials get(@Nullable Object name) {
    return name == null ? null : all.get(name);
  }

  @Override
  public boolean containsKey(@Nullable Object name) {
    return name != null && all.containsKey(name);
  }

  /**
   * CR-0064 point 9: new files under a name, read now. An existing credential is replaced in place, so that what a link
   * already holds uses them at its next handshake; a new name is added. Files that cannot be used change nothing.
   *
   * @return what reading the files gave; {@link TlsCredentials.Unreadable} names why, and nothing changed
   */
  public TlsCredentials.Read install(String name, TlsCredentials.Store trust, TlsCredentials.@Nullable Identity identity) {
    Objects.requireNonNull(name, "name");
    String setting = "emc2.tls." + name;
    TlsCredentials known = all.get(name);
    if (known != null) {
      return known.replace(setting, trust, identity);
    }
    TlsCredentials fresh = new TlsCredentials(setting, trust, identity);
    TlsCredentials.Read read = fresh.read();
    if (read instanceof TlsCredentials.Usable) {
      TlsCredentials raced = all.putIfAbsent(name, fresh);
      if (raced != null) { // another install of the same name came first: replace it in place
        return raced.replace(setting, trust, identity);
      }
    }
    return read;
  }
}
