package dev.emcc.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** CR-0061 part 5: the signing keys of {@code keyedSha256}, as a credentials file gives them. */
class KeyPropertiesTest {

  private static final String KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";

  @Test
  void aKeyFilesSettingBindsByNameAndIsNeverShown() {
    Binder binder = new Binder(new MapConfigurationPropertySource(Map.of("emc2.keys.uav-1.secret", KEY, "emc2.keys.uav-2.other", "x", "emc2.keys[uav.3].secret", KEY)));

    KeyProperties properties = binder.bind("emc2", KeyProperties.class).get();

    assertThat(properties.secrets()).as("a name with only a misspelt setting binds nothing: its links find no key")
        .containsOnly(Map.entry("uav-1", KEY), Map.entry("uav.3", KEY));
    assertThat(properties.toString()).contains("uav-1").doesNotContain(KEY.substring(0, 16));
    assertThat(new KeyProperties.Key(KEY).toString()).doesNotContain(KEY.substring(0, 16));
    assertThat(new KeyProperties(null).secrets()).isEmpty();
  }
}
