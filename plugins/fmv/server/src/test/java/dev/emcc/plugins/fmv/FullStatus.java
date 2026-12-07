package dev.emcc.plugins.fmv;

import dev.emcc.sdk.PluginStatus;
import dev.emcc.sdk.testkit.FakePluginContext;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the Monitor shows of {@code fmv} (M10): the plugin's short status, then the details of each
 * task, the links' full lines ({@code status}) and the WMS line ({@code wms}). The tests read the
 * counters there. Checks that the status stays within {@link PluginStatus#MAX_DETAIL}.
 */
final class FullStatus {

  private FullStatus() {}

  static String of(FakePluginContext ctx, String detail) {
    assertThat(detail.length()).as("the plugin's status within PluginStatus.MAX_DETAIL").isLessThanOrEqualTo(PluginStatus.MAX_DETAIL);
    StringBuilder b = new StringBuilder(detail);
    for (String name : ctx.compute().names()) {
      var task = ctx.compute().task(name);
      try {
        task.awaitIdle(); // the newest Status item taken
      } catch (RuntimeException | AssertionError stopped) {
        // a stopped task keeps its last details
      }
      append(b, task.details());
    }
    for (String name : ctx.connections().names()) {
      append(b, ctx.connections().task(name).details());
    }
    return b.toString();
  }

  private static void append(StringBuilder b, Map<String, String> details) {
    for (String key : new String[] {"status", "wms"}) {
      String v = details.get(key);
      if (v != null) {
        b.append(" | ").append(v);
      }
    }
  }
}
