package dev.emcc.ecore.plugin;

import dev.emcc.ecore.runtime.WorkerRuntime;
import dev.emcc.sdk.Plugin;
import dev.emcc.sdk.SettingsUpgrade;
import dev.emcc.sdk.json.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;

/**
 * CR-0069 part 4 (SDK 1.14.0, owner AVG A; ADR-0076 point 4): a plugin's settings hook ({@link SettingsUpgrade}) as
 * ECore calls it, at a start ({@link PluginHost}, on the plugin's lifecycle thread just before {@code init}, QH2 A) and in
 * the upgrade tool's dry run ({@link #dryRun}). What its outcome gives is {@link PluginSettings#start}'s, for both.
 */
public final class SettingsHook {

  private SettingsHook() {}

  /** What came of the hook at a start. */
  public sealed interface Outcome {}

  /** Not called: no stored settings, the stored version is the manifest's, or the entry class has no hook. */
  public record NotCalled() implements Outcome {}

  /**
   * Not called because the plugin did not get as far as its entry class (it was refused, or its class did not load):
   * ECore takes the stored values as before and keeps the stored version, so the hook is called at a later start.
   */
  public record NotReached() implements Outcome {}

  /** The hook returned these values; {@link PluginSettings#start} checks them. */
  public record Upgraded(JsonObject values) implements Outcome {}

  /** The hook threw, returned {@code null} or ran past its budget: the reason, in ECore's words. */
  public record Failed(String reason) implements Outcome {}

  public static final Outcome NOT_CALLED = new NotCalled();
  public static final Outcome NOT_REACHED = new NotReached();

  /** The stored settings and the version that stored them, when the hook is due at a start. */
  public record Due(JsonObject stored, @Nullable String storedVersion) {}

  /**
   * Whether the hook is due: the plugin has stored settings, and the version that stored them differs from the manifest's
   * or is absent (stored by a release before M12).
   */
  public static boolean due(@Nullable JsonObject stored, @Nullable String storedVersion, String version) {
    return stored != null && !version.equals(storedVersion);
  }

  /** Calls {@code entry}'s hook on the caller's thread, if it has one; never throws for the hook's failures. */
  public static Outcome call(Object entry, JsonObject stored, @Nullable String storedVersion) {
    if (!(entry instanceof SettingsUpgrade hook)) {
      return NOT_CALLED;
    }
    JsonObject values;
    try {
      values = hook.upgradeSettings(stored, storedVersion);
    } catch (VirtualMachineError e) {
      if (!(e instanceof StackOverflowError)) {
        throw e;
      }
      return new Failed("it threw " + e);
    } catch (Throwable t) {
      return new Failed("it threw " + t);
    }
    return values == null ? new Failed("it returned null") : new Upgraded(values);
  }

  /** The failure's words for a hook that ran past its budget. */
  static String pastBudget(Duration budget) {
    return "it ran past its " + budget.toMillis() / 1000.0 + " s budget";
  }

  /**
   * The upgrade tool's dry run (CR-0069 part 5): loads the entry class of the plugin in {@code folder} from its {@code
   * server/} jars, makes it and calls its hook, all on one thread of their own within {@code budget}, and writes
   * nothing. No runtime runs there, so this is the one place where a plugin's code runs outside one.
   *
   * @return {@link #NOT_CALLED} for a plugin without a server part or without the hook; {@link #NOT_REACHED} when its
   *     jar or its entry class cannot be loaded or made, as the start would not reach the hook either (it fails there)
   */
  public static Outcome dryRun(Path folder, PluginManifest manifest, JsonObject stored, @Nullable String storedVersion,
      Duration budget) {
    String entryClass = manifest.entryClass();
    if (entryClass == null) {
      return NOT_CALLED;
    }
    List<Path> jars = PluginClassLoader.jarsIn(folder.resolve("server"));
    if (jars.isEmpty()) {
      return NOT_REACHED; // the start would not get as far as the hook: the plugin fails there
    }
    PluginClassLoader loader = new PluginClassLoader(manifest.id(), jars, SettingsHook.class.getClassLoader());
    AtomicReference<@Nullable Outcome> outcome = new AtomicReference<>();
    Thread thread = WorkerRuntime.startDryRunThread("settings-hook-" + manifest.id(), loader, () -> {
      try {
        Class<?> type = Class.forName(entryClass, true, loader);
        if (!Plugin.class.isAssignableFrom(type)) {
          outcome.set(NOT_REACHED);
          return;
        }
        outcome.set(call(type.getConstructor().newInstance(), stored, storedVersion));
      } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
        outcome.set(NOT_REACHED);
      }
    });
    try {
      thread.join(budget);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Failed("the dry run was interrupted");
    }
    try {
      loader.close(); // also past the budget: the jars are let go; a class the hook still needs fails in its daemon thread
    } catch (IOException e) {
      // nothing was written; the tool ends soon after
    }
    if (thread.isAlive()) {
      return new Failed(pastBudget(budget));
    }
    Outcome done = outcome.get();
    return done == null ? new Failed("it ended with an error of the Java machine") : done;
  }
}
