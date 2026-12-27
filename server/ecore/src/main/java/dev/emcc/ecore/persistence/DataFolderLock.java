package dev.emcc.ecore.persistence;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * ADR-0076 point 2 (M12 C6): {@code data/emcc.lock}, held while emcc runs on the data folder, so that a second emcc on
 * it is refused and the upgrade tool can tell a stopped emcc from a running one. The operating system's lock on the
 * file is what counts: it ends with the process, so a file left by a crash holds nothing. The file's text (the process,
 * the release and the start, one {@code key=value} a line) is for the admin and the tool's message only.
 */
public final class DataFolderLock implements AutoCloseable {

  public static final String FILE = "emcc.lock";

  private final Path file;
  private final FileChannel channel;
  private final FileLock lock;

  private DataFolderLock(Path file, FileChannel channel, FileLock lock) {
    this.file = file;
    this.channel = channel;
    this.lock = lock;
  }

  /**
   * Takes the lock on {@code dataFolder}, making the folder if needed.
   *
   * @throws IllegalStateException if another emcc holds it: the start stops, naming what the file says
   * @throws UncheckedIOException if the file cannot be made or locked
   */
  public static DataFolderLock take(Path dataFolder, String release, Instant now) {
    Path file = dataFolder.resolve(FILE);
    FileChannel channel = null;
    try {
      Files.createDirectories(dataFolder);
      channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
      FileLock lock;
      try {
        lock = channel.tryLock();
      } catch (OverlappingFileLockException e) {
        lock = null; // held in this process: another ECore on the same folder
      }
      if (lock == null) {
        String holder = holder(channel);
        channel.close();
        throw new IllegalStateException("Another emcc runs on the data folder " + dataFolder.toAbsolutePath()
            + (holder.isEmpty() ? "" : " (" + holder + ")") + "; stop it first. Its lock is " + FILE + " there.");
      }
      byte[] text = ("pid=" + ProcessHandle.current().pid() + "\nrelease=" + release + "\nstarted=" + now + "\n")
          .getBytes(StandardCharsets.UTF_8);
      channel.truncate(0);
      channel.write(ByteBuffer.wrap(text), 0);
      channel.force(true);
      return new DataFolderLock(file, channel, lock);
    } catch (IOException e) {
      close(channel);
      throw new UncheckedIOException("cannot lock the data folder with " + file, e);
    }
  }

  /** Whether an emcc holds the lock on {@code dataFolder} now (for the upgrade tool's check). */
  public static boolean isHeld(Path dataFolder) {
    Path file = dataFolder.resolve(FILE);
    if (!Files.isRegularFile(file)) {
      return false;
    }
    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
      try (FileLock lock = channel.tryLock()) {
        return lock == null;
      } catch (OverlappingFileLockException e) {
        return true;
      }
    } catch (IOException e) {
      return true; // cannot tell: counted as held, so nothing is copied from a running emcc
    }
  }

  /** The holder's text, on one line, as far as it can be read; empty if not. */
  private static String holder(FileChannel channel) {
    try {
      ByteBuffer buffer = ByteBuffer.allocate(512);
      channel.read(buffer, 0);
      return new String(buffer.array(), 0, buffer.position(), StandardCharsets.UTF_8).strip().replace('\n', ' ')
          .replace("\r", "");
    } catch (IOException e) {
      return ""; // on Windows a locked region cannot be read
    }
  }

  /** The lock's file. */
  public Path file() {
    return file;
  }

  /** Lets the lock go; the file stays. */
  @Override
  public void close() {
    try {
      lock.release();
    } catch (IOException e) {
      // the channel's close below releases it too
    }
    close(channel);
  }

  private static void close(@Nullable FileChannel channel) {
    if (channel != null) {
      try {
        channel.close();
      } catch (IOException e) {
        // nothing more to do: the process's end releases it
      }
    }
  }
}
