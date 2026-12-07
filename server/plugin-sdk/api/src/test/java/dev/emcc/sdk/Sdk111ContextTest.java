package dev.emcc.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;

/** SDK 1.11.0 (CR-0059): the context's new calls. */
class Sdk111ContextTest {

  @Test
  void pluginVersionIsAbstractSinceTheFreeze() throws NoSuchMethodException {
    // SDK 1.11.0's freeze (owner AJU A): ECore's context and the test kit's have it.
    Method m = PluginContext.class.getMethod("pluginVersion");
    assertThat(m.isDefault()).isFalse();
    assertThat(Modifier.isAbstract(m.getModifiers())).isTrue();
  }
}
