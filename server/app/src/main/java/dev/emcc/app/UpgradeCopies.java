package dev.emcc.app;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The upgrade tool's copies (ADR-0076 point 2): whole folders copied, or linked where emcc never writes. They only read
 * the old folder, and never replace a file in the new one unless told to.
 *
 * <p><b>Links are never followed</b> (SEC-055, the SRA's S3 for M12): the service account may write in the old {@code
 * data/} and {@code settings/credentials/}, and can make a junction there without any privilege, so a folder that is a
 * junction or a symbolic link, and an entry that is not a regular file, are skipped and named, never entered or copied.
 * Each file is copied with {@code NOFOLLOW_LINKS}. {@link #skipped} lists them for the dry run, writing nothing.
 */
final class UpgradeCopies {

  /**
   * What a copy did: files copied, files linked, files left as they were because the new folder has them, and the links,
   * junctions and other entries that are not regular files, skipped (paths relative to the folder, with {@code /}).
   */
  record Count(int copied, int linked, List<String> kept, List<String> skipped) {
    Count {
      kept = List.copyOf(kept);
      skipped = List.copyOf(skipped);
    }

    @Override
    public String toString() {
      return copied + " copied" + (linked > 0 ? ", " + linked + " linked" : "") + (kept.isEmpty() ? "" : ", " + kept.size()
          + " kept as the new release has them") + (skipped.isEmpty() ? "" : ", " + skipped.size() + " skipped (links or "
          + "junctions, not followed: " + String.join(", ", skipped) + ")");
    }
  }

  private UpgradeCopies() {}

  /**
   * Copies the folder {@code from} into {@code to}.
   *
   * @param skip names right below {@code from} that are not copied
   * @param replace whether a file the new folder has already is replaced; otherwise it is kept and counted
   */
  static Count copy(Path from, Path to, Set<String> skip, boolean replace) throws IOException {
    return walk(from, to, skip, replace, false, false, false);
  }

  /**
   * As {@link #copy(Path, Path, Set, boolean)}; {@code attributes} copies each file with its attributes, on POSIX its mode,
   * so a credentials file is never readable by others, not even for a moment (not on Windows, whose ACLs the tool copies
   * through {@link UpgradeSystem#copyPermissions}).
   */
  static Count copy(Path from, Path to, Set<String> skip, boolean replace, boolean attributes) throws IOException {
    return walk(from, to, skip, replace, false, attributes, false);
  }

  /**
   * Links each file of {@code from} into {@code to} as a hard link, where both are on one drive, and copies it otherwise
   * (ADR-0076 point 2, A2: the declared folders, which emcc never writes). A file the new folder has already is kept.
   */
  static Count link(Path from, Path to) throws IOException {
    return walk(from, to, Set.of(), false, true, false, false);
  }

  /** What a copy of {@code from} would skip, as links or junctions, writing nothing: for the dry run (SEC-055). */
  static List<String> skipped(Path from, Set<String> skip) throws IOException {
    return walk(from, from, skip, false, false, false, true).skipped();
  }

  /** Whether {@code path} is a symbolic link, a junction or another entry that is no plain file or folder, not followed. */
  static boolean isLink(Path path) throws IOException {
    BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    return a.isSymbolicLink() || a.isOther();
  }

  private static Count walk(Path from, Path to, Set<String> skip, boolean replace, boolean link, boolean attributes,
      boolean dry) throws IOException {
    if (isLink(from)) {
      return new Count(0, 0, List.of(), List.of(from.getFileName() + "/"));
    }
    int[] counts = new int[2];
    List<String> kept = new ArrayList<>();
    List<String> skipped = new ArrayList<>();
    Files.walkFileTree(from, new SimpleFileVisitor<>() { // without FOLLOW_LINKS: a symbolic link comes as a file
      @Override
      public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
        if (!dir.equals(from) && dir.getParent().equals(from) && skip.contains(dir.getFileName().toString())) {
          return FileVisitResult.SKIP_SUBTREE;
        }
        if (!dir.equals(from) && (attrs.isOther() || attrs.isSymbolicLink())) { // Java reports a junction as a folder
          skipped.add(relative(dir) + "/");
          return FileVisitResult.SKIP_SUBTREE;
        }
        if (!dry) {
          Files.createDirectories(to.resolve(from.relativize(dir).toString()));
        }
        return FileVisitResult.CONTINUE;
      }

      @Override
      public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
        if (file.getParent().equals(from) && skip.contains(file.getFileName().toString())) {
          return FileVisitResult.CONTINUE;
        }
        String relative = relative(file);
        if (!attrs.isRegularFile() || attrs.isSymbolicLink() || attrs.isOther()) {
          skipped.add(relative);
          return FileVisitResult.CONTINUE;
        }
        if (dry) {
          return FileVisitResult.CONTINUE;
        }
        Path target = to.resolve(from.relativize(file).toString());
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !replace) {
          kept.add(relative);
          return FileVisitResult.CONTINUE;
        }
        if (link && !Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
          try {
            Files.createLink(target, file);
            counts[1]++;
            return FileVisitResult.CONTINUE;
          } catch (FileAlreadyExistsException e) {
            throw e;
          } catch (IOException | UnsupportedOperationException e) {
            // another drive, or a file system without hard links: copied instead
          }
        }
        if (attributes) {
          Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS);
        } else {
          Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        }
        counts[0]++;
        return FileVisitResult.CONTINUE;
      }

      private String relative(Path p) {
        return from.relativize(p).toString().replace('\\', '/');
      }
    });
    return new Count(counts[0], counts[1], kept, skipped);
  }
}
