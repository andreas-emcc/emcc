package dev.emcc.ecore.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The review's KOD-4: a rename replaces the file and is made durable by forcing its folder. */
class DurableFilesTest {

  @TempDir Path folder;

  @Test
  void aRenameReplacesTheFileAndForcesItsFolder() throws IOException {
    Path target = Files.writeString(folder.resolve("snapshot.json"), "old");
    Path temporary = Files.writeString(folder.resolve("snapshot.json.tmp"), "new");

    DurableFiles.replace(temporary, target);

    assertThat(Files.readString(target)).isEqualTo("new");
    assertThat(temporary).doesNotExist();
  }

  @Test
  void forcingAFolderReallyOpensItOffWindows() throws IOException {
    assumeFalse(DurableFiles.WINDOWS, "Windows cannot open a folder as a channel: there it does nothing");
    DurableFiles.forceFolder(folder);
    assertThatThrownBy(() -> DurableFiles.forceFolder(folder.resolve("missing"))).isInstanceOf(IOException.class);
  }
}
