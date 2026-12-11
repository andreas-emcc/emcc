package dev.emcc.sdk.testkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.sdk.Message;
import dev.emcc.sdk.connection.ConnectionSpec;
import dev.emcc.sdk.connection.ConnectionTask;
import dev.emcc.sdk.connection.TaskContext;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/** SDK 1.12.0 (CR-0061; owner AOQ A, AOR A, AOS A) in the test kit. */
class FakeSdk112Test {

  record Out(String text) implements Message {}

  /** The bytes 0 to 31. */
  private static final byte[] KEY = new byte[TaskContext.KEY_BYTES];

  static {
    for (int i = 0; i < KEY.length; i++) {
      KEY[i] = (byte) i;
    }
  }

  private static final byte[] DATA = "emcc".getBytes(StandardCharsets.US_ASCII);
  /** SHA-256 of the bytes 0 to 31 followed by "emcc", computed outside Java. */
  private static final String EXPECTED = "adb20ff27aa1c252461c7c80aa81bb98f4545c43175b06547df3f3a6c7a9077e";

  @Test
  void aTaskContextHashesWithTheNamedKeyAsECoreDoes() {
    var task = FakeTaskContext.<Out>of("uav-1").key("uav-1", KEY);
    assertThat(HexFormat.of().formatHex(task.keyedSha256("uav-1", DATA))).isEqualTo(EXPECTED);
    assertThat(task.keyedSha256("uav-1", new byte[0])).hasSize(32);
  }

  @Test
  void aTestKeyIsCopiedSoChangingTheArrayChangesNothing() {
    byte[] key = KEY.clone();
    var task = FakeTaskContext.<Out>of("uav-1").key("uav-1", key);
    key[0] = 99;
    assertThat(HexFormat.of().formatHex(task.keyedSha256("uav-1", DATA))).isEqualTo(EXPECTED);
  }

  @Test
  void anUnknownNameABadNameOrALengthOtherThan32FailsAsInECore() {
    var task = FakeTaskContext.<Out>of("uav-1").key("uav-1", KEY);
    assertThatThrownBy(() -> task.keyedSha256("uav-2", DATA)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no key named uav-2");
    assertThatThrownBy(() -> task.keyedSha256("uav 1", DATA)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("1 to 64 letters");
    assertThatThrownBy(() -> task.keyedSha256("x".repeat(65), DATA)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> FakeTaskContext.<Out>of("t").key("k", new byte[31])).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("32 bytes, not 31");
    assertThatThrownBy(() -> FakePluginContext.builder("mavlink").key("k", new byte[33])).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aConnectionTaskOfTheFakePluginContextHashesWithTheBuildersKeys() {
    var ctx = FakePluginContext.builder("mavlink").key("uav-1", KEY).build();
    var seen = new ArrayList<String>();
    ConnectionTask<Out> t = task -> {
      seen.add(HexFormat.of().formatHex(task.keyedSha256("uav-1", DATA)));
      try {
        task.keyedSha256("unknown", DATA);
      } catch (IllegalArgumentException e) {
        seen.add("refused");
      }
    };
    ctx.connections().start(ConnectionSpec.of("link", Out.class), () -> t);
    ctx.connectionTask("link").awaitIdle();
    assertThat(seen).containsExactly(EXPECTED, "refused");
  }

  @Test
  void aSeededLayerHasAVersion7Id() {
    var ctx = FakePluginContext.builder("mavlink").build();
    assertThat(ctx.store().seedLayer("Links").id().version()).isEqualTo(7);
  }
}
