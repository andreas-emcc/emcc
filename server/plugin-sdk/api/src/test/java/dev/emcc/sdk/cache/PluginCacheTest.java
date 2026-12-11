package dev.emcc.sdk.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.document.Documents;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

/** SDK 1.13.0 (CR-0062 part 1): the plugin cache's constants, checks and answers. */
class PluginCacheTest {

  @Test
  void theConstantsAreTheCrs() {
    assertThat(PluginCache.MAX_ENTRY_BYTES).isEqualTo(4 * 1024 * 1024);
    assertThat(PluginCache.DEFAULT_LIMIT).isEqualTo(256L * 1024 * 1024);
    assertThat(PluginCache.DRIVE_RESERVE_BYTES).isEqualTo(1024L * 1024 * 1024);
    assertThat(PluginCache.ANSWER_WITHIN).isEqualTo(Documents.ANSWER_WITHIN);
  }

  @Test
  void keysAreDocumentKeys() {
    assertThat(PluginCache.checkKey("wms-tile-cache.3857-z16-256-b8979-4531")).isEqualTo("wms-tile-cache.3857-z16-256-b8979-4531");
    assertThatThrownBy(() -> PluginCache.checkKey("Upper")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> PluginCache.checkKey("a".repeat(129))).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> PluginCache.checkKey("../x")).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void dataIsAtMost4Mib() {
    Bytes max = Bytes.of(new byte[PluginCache.MAX_ENTRY_BYTES]);
    assertThat(PluginCache.checkData(max)).isSameAs(max);
    assertThat(PluginCache.checkData(Bytes.empty()).isEmpty()).isTrue();
    assertThatThrownBy(() -> PluginCache.checkData(Bytes.of(new byte[PluginCache.MAX_ENTRY_BYTES + 1]))).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void usageIsNotNegative() {
    assertThat(new CacheResult.Usage(0, 0, 0, false).limit()).isZero();
    assertThatThrownBy(() -> new CacheResult.Usage(-1, 0, 0, false)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new CacheResult.Usage(0, -1, 0, false)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new CacheResult.Usage(0, 0, -1, false)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theContextsCacheIsAbstractSinceECoreGivesIt() throws Exception {
    Method cache = PluginContext.class.getMethod("cache");
    assertThat(cache.isDefault()).isFalse(); // ECore gives it since C8
    assertThat(cache.getReturnType()).isEqualTo(PluginCache.class);
  }
}
