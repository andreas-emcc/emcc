package dev.emcc.ecore.persistence;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Renames that survive a power cut (the review's KOD-4): a file written and forced to disk replaces another by a rename,
 * and the rename itself is made durable by forcing its folder. On Linux (ext4, xfs) a rename is only durable once the
 * folder is, so without it a later step, such as emptying the journal after a new snapshot, could reach the disk before
 * the rename and lose what lay between.
 */
public final class DurableFiles {

  private static final Logger LOG = LoggerFactory.getLogger(DurableFiles.class);
  /** Windows cannot open a folder as a channel; NTFS logs a rename in its own journal. */
  static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

  private DurableFiles() {}

  /**
   * Renames {@code from} over {@code to}, in one step where the file system can (else with a warning), then forces the
   * folder of {@code to}.
   */
  public static void replace(Path from, Path to) throws IOException {
    try {
      Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      LOG.warn("The file system of {} cannot rename in one step: {} replaces it in two", to, from.getFileName());
      Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
    }
    Path folder = to.toAbsolutePath().getParent();
    try {
      forceFolder(folder);
    } catch (IOException e) {
      // Some file systems refuse to force a folder: the rename stands, only its durability is the file system's then.
      // Throwing would refuse every snapshot there, and the journal would grow without end.
      if (!warned) {
        warned = true;
        LOG.warn("The file system of {} cannot force a folder to disk ({}): a rename there is as durable as it makes it",
            folder, e.toString());
      }
    }
  }

  /** Whether the warning above was logged: once per run. */
  private static volatile boolean warned;

  /** Makes the entries of {@code folder} (its renames, new and deleted files) durable; nothing on Windows. */
  public static void forceFolder(Path folder) throws IOException {
    if (WINDOWS) {
      return;
    }
    try (FileChannel channel = FileChannel.open(folder, StandardOpenOption.READ)) {
      channel.force(true);
    }
  }
}
