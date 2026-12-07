package dev.emcc.ecore.json;

import java.util.List;
import java.util.stream.Collectors;

/**
 * One reason why a document is invalid.
 *
 * @param path JSON Pointer into the document, e.g. {@code /data/geometry/coordinates/0}; empty for
 *     the whole document
 * @param problem what is wrong, in English
 */
public record Problem(String path, String problem) {

  /** At most this many problems are named by {@link #summary}. */
  static final int SUMMARY_MAX = 3;

  /** The problems in one line, e.g. {@code /links/0/port: must be at most 65535; …}: the first few, then how many more. */
  public static String summary(List<Problem> problems) {
    String named = problems.stream().limit(SUMMARY_MAX)
        .map(p -> p.path().isEmpty() ? p.problem() : p.path() + ": " + p.problem())
        .collect(Collectors.joining("; "));
    int more = problems.size() - SUMMARY_MAX;
    return more > 0 ? named + "; and " + more + " more" : named;
  }
}
