package dev.emcc.ecore.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** CR-0061 part 5: connection tasks' {@code keyedSha256}, with keys from {@code settings/credentials/}. */
class SigningKeysTest {

  private static final String KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";

  @Test
  void hashesTheKeysBytesFollowedByTheData() {
    SigningKeys keys = SigningKeys.of(Map.of("uav-1", " " + KEY.toUpperCase() + " "), e -> { });

    byte[] hash = keys.keyedSha256("uav-1", "MAVLink".getBytes(StandardCharsets.US_ASCII));

    assertThat(HexFormat.of().formatHex(hash)).as("as Node's crypto computes it")
        .isEqualTo("ec40b60e6cc4d3e0f80ea0159be8688f829dee018190f1f936e9d2ac7a219c0a");
    assertThat(keys.names()).containsExactly("uav-1");
    assertThat(keys.toString()).doesNotContain(KEY).doesNotContain(KEY.substring(0, 8));
  }

  @Test
  void aWrongKeyIsLoggedByItsSettingAndFailsOnlyWhoAsksForIt() {
    Map<String, String> secrets = new LinkedHashMap<>();
    secrets.put("short", KEY.substring(2));
    secrets.put("not-hex", KEY.substring(2) + "zz");
    secrets.put("bad name!", KEY);
    secrets.put("empty", null);
    secrets.put("good", KEY);
    List<String> errors = new ArrayList<>();

    SigningKeys keys = SigningKeys.of(secrets, errors::add);

    assertThat(errors).hasSize(4).allSatisfy(e -> assertThat(e).doesNotContain(KEY.substring(2, 20)))
        .anySatisfy(e -> assertThat(e).startsWith("The signing key emc2.keys.short.secret is not 32 bytes as 64 hex digits"))
        .anySatisfy(e -> assertThat(e).startsWith("The signing key emc2.keys.empty.secret is missing"))
        .anySatisfy(e -> assertThat(e).contains("emc2.keys.bad name!.secret has a bad name"));
    assertThat(keys.names()).containsExactly("good");
    assertThatThrownBy(() -> keys.keyedSha256("not-hex", new byte[0])).isInstanceOf(IllegalArgumentException.class)
        .hasMessage("the signing key emc2.keys.not-hex.secret is not 32 bytes as 64 hex digits");
    assertThatThrownBy(() -> keys.keyedSha256("other", new byte[0])).isInstanceOf(IllegalArgumentException.class)
        .hasMessage("no signing key other (emc2.keys.other.secret in settings/credentials/key-other.properties)");
    assertThat(keys.keyedSha256("good", new byte[0])).hasSize(32);
    assertThat(SigningKeys.none().names()).isEmpty();
  }
}
