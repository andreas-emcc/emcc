package dev.emcc.ecore;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.plugin.CertificateDetails;
import dev.emcc.ecore.plugin.PluginHost;
import dev.emcc.ecore.plugin.PluginManifest;
import dev.emcc.ecore.plugin.PluginSettings;
import dev.emcc.ecore.plugin.TlsCredentials;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * Owner AQI (M11): the server's TLS credentials for the Settings' read-only Certificates panel, each with its
 * certificates' details and the plugins' settings that name it. Never a path or a password.
 */
public final class Certificates {

  /**
   * A TLS credential.
   *
   * @param name its name, which a link picks
   * @param setting the keys it was read from
   * @param error why its files cannot be read, or null
   * @param identity the client's chain, its own certificate first; empty without an identity or with an error
   * @param trusted the trust store's certificates
   * @param usedBy the places in the plugins' settings that name it
   */
  public record Credential(String name, String setting, @Nullable String error, List<CertificateDetails> identity,
      List<CertificateDetails> trusted, List<Use> usedBy) {

    public Credential {
      identity = List.copyOf(identity);
      trusted = List.copyOf(trusted);
      usedBy = List.copyOf(usedBy);
    }
  }

  /**
   * A place in a plugin's settings that names a credential, in a field that is enabled (C11: a disabled one is ignored).
   *
   * @param pluginId the plugin
   * @param plugin its name, as its manifest gives it (its id without one)
   * @param at the setting, a JSON pointer such as {@code /links/0/credential}
   * @param item the {@code name} of the list item it is in (a link's), or empty
   * @param implicit the field is empty and so names the item's own name (data model 1.9.0, "empty for the link's name")
   */
  public record Use(String pluginId, String plugin, String at, String item, boolean implicit) {}

  private final PluginHost plugins;
  private final ModelJson json;

  public Certificates(PluginHost plugins, ModelJson json) {
    this.plugins = Objects.requireNonNull(plugins, "plugins");
    this.json = Objects.requireNonNull(json, "json");
  }

  /** Every TLS credential by name, read now (the files are read once, by the credential itself). */
  public List<Credential> credentials(Instant now) {
    List<SettingsWalk.Named> named = named();
    List<Credential> out = new ArrayList<>();
    plugins.tlsCredentials().forEach((name, credential) -> {
      List<Use> uses = named.stream().filter(n -> n.value().equals(name))
          .map(n -> new Use(n.pluginId(), pluginName(n.pluginId()), n.at(), n.item(), n.implicit())).toList();
      out.add(switch (credential.read()) {
        case TlsCredentials.Unreadable u -> new Credential(name, credential.setting(), u.reason(), List.of(), List.of(), uses);
        case TlsCredentials.Usable u -> new Credential(name, credential.setting(), null,
            u.identity().stream().map(x -> CertificateDetails.of(x, now)).toList(),
            u.trusted().stream().map(x -> CertificateDetails.of(x, now)).toList(), uses);
      });
    });
    return out;
  }

  /** The credentials' names in every plugin's current settings. */
  private List<SettingsWalk.Named> named() {
    List<SettingsWalk.Named> named = new ArrayList<>();
    for (PluginHost.PluginInfo p : plugins.plugins()) {
      PluginSettings.View view = plugins.settings().view(p.id());
      JsonNode schema = view == null ? null : view.schema();
      if (schema != null) {
        SettingsWalk.walk(p.id(), schema, schema, json.toNode(view.values()), "", "", named);
      }
    }
    return named.stream().filter(n -> n.credential() && n.enabled()).toList(); // a disabled field: the plugin ignores it
  }

  private String pluginName(String pluginId) {
    for (PluginHost.PluginInfo p : plugins.plugins()) {
      PluginManifest m = p.manifest();
      if (p.id().equals(pluginId) && m != null) {
        return m.name();
      }
    }
    return pluginId;
  }
}
