package dev.emcc.app;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The upgrade tool's step for {@code settings/emcc.properties} (ADR-0076 point 2, A3): the admin's file is kept, and the keys
 * the new release's template names that the admin's file names nowhere, neither set nor commented, are added at its end as
 * commented lines with their defaults, each under its comment from the template, in one block marked with the new release's
 * name. Nothing the admin wrote is changed or moved.
 *
 * <p>One kind of key is added set, not commented (ADR-0076 point 3, amended): a {@link Forced} one, whose default in the
 * new release would change what the old installation does. From M11 that is {@code emc2.history.thinning.enabled}, set
 * to {@code false} (ADR-0073 point 8).
 */
final class UpgradeProperties {

  /** A setting's line: {@code key=value}, or the same commented out with {@code #} and at most one space. */
  private static final Pattern KEY_LINE = Pattern.compile("^(#\\s?)?([A-Za-z][A-Za-z0-9._\\-\\[\\]]*)\\s*=(.*)$");
  /** A comment line that marks a section of the template: kept out of the copied comments. */
  private static final Pattern RULE = Pattern.compile("^#\\s*-{10,}\\s*$");

  /**
   * The merge's result.
   *
   * @param text the new file's text: the admin's file unchanged when nothing is added
   * @param added the keys added, in the template's order
   * @param setInTemplate the added keys the template sets rather than comments out: added commented, as every added key
   *     but a forced one
   * @param forced the added keys the upgrade set to a value of its own, not commented
   */
  record Merged(String text, List<String> added, List<String> setInTemplate, List<String> forced) {}

  /**
   * A key the upgrade adds set to {@code value}, not as a commented default, when the admin's file does not name it.
   *
   * @param note comment lines, each starting with {@code #}, written above it: why the upgrade set it
   */
  record Forced(String value, List<String> note) {
    Forced {
      note = List.copyOf(note);
    }
  }

  private UpgradeProperties() {}

  /** The keys a settings file names, set or commented out. */
  static Set<String> keys(String text) {
    Set<String> keys = new LinkedHashSet<>();
    for (String line : text.split("\\r?\\n", -1)) {
      Matcher m = KEY_LINE.matcher(line);
      if (m.matches()) {
        keys.add(m.group(2));
      }
    }
    return keys;
  }

  /**
   * The admin's file with the template's missing keys added.
   *
   * @param admin the old folder's {@code settings/emcc.properties}
   * @param template the new release's {@code settings/emcc.properties}, as it ships
   * @param release the new release's name, e.g. {@code M12}
   * @param date the day of the upgrade, {@code YYYY-MM-DD}
   */
  static Merged merge(String admin, String template, String release, String date) {
    return merge(admin, template, release, date, Map.of());
  }

  /**
   * The admin's file with the template's missing keys added, the {@code forced} ones of them set.
   *
   * @param forced the keys to add set, with their values and notes
   */
  static Merged merge(String admin, String template, String release, String date, Map<String, Forced> forced) {
    Set<String> known = keys(admin);
    String eol = admin.contains("\r\n") ? "\r\n" : "\n";
    String[] lines = template.split("\\r?\\n", -1);
    List<String> out = new ArrayList<>();
    List<String> added = new ArrayList<>();
    List<String> set = new ArrayList<>();
    List<String> setByUpgrade = new ArrayList<>();
    Set<Integer> commentsDone = new HashSet<>();
    for (int i = 0; i < lines.length; i++) {
      Matcher m = KEY_LINE.matcher(lines[i]);
      if (!m.matches() || known.contains(m.group(2)) || added.contains(m.group(2))) {
        continue;
      }
      int start = commentStart(lines, i);
      if (commentsDone.add(start)) {
        out.add("");
        for (int j = start; j < i; j++) {
          if (!KEY_LINE.matcher(lines[j]).matches()) {
            out.add(lines[j]);
          }
        }
      }
      Forced force = forced.get(m.group(2));
      if (force != null) {
        out.addAll(force.note());
        out.add(m.group(2) + "=" + force.value());
        setByUpgrade.add(m.group(2));
      } else if (m.group(1) == null) {
        set.add(m.group(2));
        out.add("# " + lines[i]);
      } else {
        out.add(lines[i]);
      }
      added.add(m.group(2));
    }
    if (added.isEmpty()) {
      return new Merged(admin, List.of(), List.of(), List.of());
    }
    String rule = "# " + "-".repeat(117);
    List<String> block = new ArrayList<>();
    block.add("");
    block.add(rule);
    block.add("# Added by the upgrade to " + release + " (" + date + "): the settings " + release
        + " reads that this file did not name,");
    block.add("# with their defaults and comments from " + release + "'s own settings/emcc.properties. Each is commented out,"
        + " so nothing");
    block.add("# changed: remove the # in front of one and change its value to set it.");
    if (!setByUpgrade.isEmpty()) {
      block.add("# Not commented out: " + String.join(", ", setByUpgrade) + ", set by the upgrade; the note above "
          + (setByUpgrade.size() == 1 ? "it" : "each") + " says why.");
    }
    block.add(rule);
    block.addAll(out);
    block.add("");
    StringBuilder text = new StringBuilder(admin);
    if (!admin.isEmpty() && !admin.endsWith("\n")) {
      text.append(eol);
    }
    text.append(String.join(eol, block)); // its first line is empty: a blank line after the admin's last one
    return new Merged(text.toString(), List.copyOf(added), List.copyOf(set), List.copyOf(setByUpgrade));
  }

  /**
   * The first line of line {@code i}'s paragraph: the lines right above it, comments and other settings, up to a blank line
   * or a section's rule. Its comment lines say what the setting is.
   */
  private static int commentStart(String[] lines, int i) {
    int start = i;
    while (start > 0) {
      String previous = lines[start - 1];
      boolean part = previous.startsWith("#") ? !RULE.matcher(previous).matches() : KEY_LINE.matcher(previous).matches();
      if (!part) {
        break;
      }
      start--;
    }
    return start;
  }
}
