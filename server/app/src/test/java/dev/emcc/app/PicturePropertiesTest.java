package dev.emcc.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.ecore.persistence.PictureStoreChoice;
import dev.emcc.ecore.persistence.PostgresSettings;
import org.junit.jupiter.api.Test;

class PicturePropertiesTest {

  private static final PictureProperties.Postgresql DATABASE =
      new PictureProperties.Postgresql("127.0.0.1", 15434, "emcc", "emcc", "not-a-real-password", null, null, null);

  @Test
  void theFileStoreIsTheDefaultAndNeedsNoDatabase() {
    assertThat(new PictureProperties(null, null, null).choice()).isEqualTo(PictureStoreChoice.FILES);
    assertThat(new PictureProperties("files", null, false).choice()).isEqualTo(PictureStoreChoice.FILES);
  }

  @Test
  void postgresqlTakesTheDatabaseAndTheDefaultSchema() {
    PostgresSettings settings = new PictureProperties("PostgreSQL", DATABASE, null).choice().database();

    assertThat(settings).isNotNull();
    assertThat(settings.url()).isEqualTo("jdbc:postgresql://127.0.0.1:15434/emcc");
    assertThat(settings.schema()).isEqualTo(PostgresSettings.DEFAULT_SCHEMA);
  }

  @Test
  void theCopyBackGoesWithTheFileStoreOnly() {
    assertThat(new PictureProperties("files", DATABASE, true).choice().copyBackFrom()).isNotNull();
    assertThatThrownBy(() -> new PictureProperties("postgresql", DATABASE, true).choice())
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("emc2.picture.copy-back");
  }

  @Test
  void wrongValuesStopTheStartNamingTheKey() {
    assertThatThrownBy(() -> new PictureProperties("oracle", DATABASE, null).choice())
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("emc2.picture.store");
    assertThatThrownBy(() -> new PictureProperties("postgresql",
        new PictureProperties.Postgresql("127.0.0.1", 15434, "emcc", "emcc", null, null, null, null), null).choice())
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("emc2.picture.postgresql.password");
    assertThatThrownBy(() -> new PictureProperties("postgresql",
        new PictureProperties.Postgresql("127.0.0.1", 15434, "emcc", "emcc", "x", "Robert'); drop", null, null), null).choice())
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("emc2.picture.postgresql.");
  }

  @Test
  void thePasswordIsNeverShown() {
    PictureProperties properties = new PictureProperties("postgresql", DATABASE, null);

    assertThat(properties.toString()).doesNotContain("not-a-real-password");
    assertThat(properties.choice().database().toString()).doesNotContain("not-a-real-password");
  }

  /** M11 C4: the limits past which saved changes are refused; 100 000 changes and 5 minutes unless set. */
  @Test
  void theLimitsHaveDefaultsAndMustBePositive() {
    PictureStoreChoice defaults = new PictureProperties("postgresql", DATABASE, null).choice();
    assertThat(defaults.maxBacklog()).isEqualTo(100_000);
    assertThat(defaults.maxAway()).isEqualTo(java.time.Duration.ofMinutes(5));

    PictureStoreChoice set = new PictureProperties("postgresql",
        new PictureProperties.Postgresql("127.0.0.1", 15434, "emcc", "emcc", "x", null, 500, java.time.Duration.ofSeconds(30)), null).choice();
    assertThat(set.maxBacklog()).isEqualTo(500);
    assertThat(set.maxAway()).isEqualTo(java.time.Duration.ofSeconds(30));

    assertThatThrownBy(() -> new PictureProperties("postgresql",
        new PictureProperties.Postgresql("127.0.0.1", 15434, "emcc", "emcc", "x", null, 0, null), null).choice())
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("emc2.picture.postgresql.max-backlog");
    assertThatThrownBy(() -> new PictureProperties("postgresql",
        new PictureProperties.Postgresql("127.0.0.1", 15434, "emcc", "emcc", "x", null, null, java.time.Duration.ZERO), null).choice())
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("emc2.picture.postgresql.max-away");
  }
}
