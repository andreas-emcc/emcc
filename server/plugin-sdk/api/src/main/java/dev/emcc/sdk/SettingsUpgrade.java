package dev.emcc.sdk;

import dev.emcc.sdk.json.JsonObject;
import org.jspecify.annotations.Nullable;

/**
 * SDK 1.14.0 (CR-0069, owner AVG A; ADR-0076 point 4): a plugin's settings hook, for a release that
 * must change the shape of its stored settings. The plugin's entry class ({@code server.entryClass})
 * implements it beside {@link Plugin} only when it needs one (QH1 A); a plugin without it keeps the
 * behaviour of earlier releases.
 *
 * <p><b>The rule first:</b> a release keeps the previous release's stored settings valid. It adds only
 * optional keys with defaults and never tightens a stored shape (a key renamed, a nested object
 * closed). Only a plugin that must break that rule needs the hook.
 *
 * <p><b>When ECore calls it:</b> ECore keeps the plugin's manifest {@code version} beside its stored
 * settings. At the plugin's start, after creating the entry class and <b>before {@link Plugin#init}</b>
 * and before checking the stored values against the manifest, it calls the hook once when the plugin
 * has stored settings (an admin saved some) and the stored version differs from the manifest's or is
 * absent. So the first start with SDK 1.14.0's ECore (M12) calls it with {@code storedVersion} {@code
 * null}; after that, once per change of the plugin's version.
 *
 * <p><b>Where it runs</b> (QH2 A): on the plugin host's thread that calls {@code init}, in the plugin's
 * class loader, within {@code init}'s budget of 5 s. It must be a <b>pure function</b> of its two
 * arguments: no I/O, no threads, no locks, no SDK service. It gets no {@link PluginContext}.
 *
 * <p><b>What its result gives:</b>
 *
 * <ul>
 *   <li><b>values that pass</b> the manifest's settings schema: ECore stores them with the new version
 *       and starts the plugin with them;
 *   <li><b>a failure</b> (it throws, returns {@code null}, runs past the budget, or its values fail
 *       the schema): ECore keeps the stored values and the stored version unchanged in the file, so a
 *       later release can try again, and goes on as without a hook: the stored values are checked,
 *       and on a mismatch the plugin gets its defaults. It logs the reason, and the plugin's status is
 *       DEGRADED with {@code settings hook failed: <reason>} until an admin saves its settings. The
 *       upgrade tool's dry run stops on a failure before anything is written.
 * </ul>
 *
 * <p>It is not called for an admin's save or a settings import: those are checked against the
 * running release's manifest. Test it with the test kit's {@code SettingsUpgrades}.
 *
 * <pre>{@code
 * public final class AcmePlugin implements Plugin, SettingsUpgrade {
 *   @Override
 *   public JsonObject upgradeSettings(JsonObject stored, @Nullable String storedVersion) {
 *     // 2.0.0 renamed each link's "host" to "address" (both helpers are the plugin's own)
 *     return storedVersion != null && AcmeVersions.atLeast(storedVersion, "2.0.0") ? stored : AcmeLinks.renameHostToAddress(stored);
 *   }
 *   ...
 * }
 * }</pre>
 */
public interface SettingsUpgrade {

  /**
   * The plugin's stored settings, brought from the release that stored them to this one.
   *
   * @param stored the stored values exactly as stored: not checked, hidden values not dropped, no
   *     defaults filled in
   * @param storedVersion the plugin's manifest version that stored them; {@code null} when unknown
   *     (stored by an ECore before SDK 1.14.0, which kept no version)
   * @return the whole settings object for this release; {@code stored} itself when nothing changes
   */
  JsonObject upgradeSettings(JsonObject stored, @Nullable String storedVersion);
}
