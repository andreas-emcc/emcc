package dev.emcc.app;

import java.io.IOException;
import java.io.OutputStream;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.SecureRandom;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.jspecify.annotations.Nullable;

/**
 * The files the certificate import writes in {@code settings/credentials/} (CR-0064 points 2 and 7): each made private
 * before its content (on POSIX mode 0600; on Windows an ACL for the account emcc runs as and Administrators only, not
 * inherited), written beside its target and moved into place, so a reader never sees half a file.
 */
final class CredentialFiles {

  /** The Administrators group, by its English name: Java looks principals up by name only, not by SID. */
  private static final String ADMINISTRATORS = "BUILTIN\\Administrators";
  private static final SecureRandom RANDOM = new SecureRandom();

  private CredentialFiles() {}

  /** Writes a new private file at {@code target}, a name {@link #freeName} found free (a move would replace one made since). */
  static void writeNew(Path target, byte[] content) throws IOException {
    Path temporary = write(target, content);
    try {
      Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
      if (!Files.isRegularFile(target)) {
        throw new IOException(target.getFileName() + " was not written");
      }
    } catch (IOException e) {
      Files.deleteIfExists(temporary);
      throw e;
    }
  }

  /** Writes a private file at {@code target}, replacing what is there in one step. */
  static void replace(Path target, byte[] content) throws IOException {
    Path temporary = write(target, content);
    try {
      try {
        Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
      }
    } catch (IOException e) {
      Files.deleteIfExists(temporary);
      throw e;
    }
  }

  /** The content in a new private file beside the target, its name hidden and random. */
  private static Path write(Path target, byte[] content) throws IOException {
    byte[] random = new byte[6];
    RANDOM.nextBytes(random);
    Path temporary = target.resolveSibling("." + target.getFileName() + "." + HexFormat.of().formatHex(random) + ".tmp");
    createPrivate(temporary);
    try (OutputStream out = Files.newOutputStream(temporary, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING,
        StandardOpenOption.SYNC)) {
      out.write(content);
    } catch (IOException e) {
      Files.deleteIfExists(temporary);
      throw e;
    }
    return temporary;
  }

  /** An empty file that only emcc's account and the administrators may read, before anything is written to it. */
  static void createPrivate(Path file) throws IOException {
    if (Files.getFileStore(file.getParent()).supportsFileAttributeView("posix")) {
      FileAttribute<?> owner = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
      Files.createFile(file, owner);
      return;
    }
    Files.createFile(file);
    try {
      AclFileAttributeView acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
      if (acl == null) {
        throw new IOException("the file system has neither POSIX permissions nor ACLs");
      }
      UserPrincipal account = Files.getOwner(file); // the account emcc runs as (Administrators when elevated)
      acl.setAcl(administrators(file).map(a -> List.of(all(account), all(a))).orElse(List.of(all(account))));
      if (SettingsFiles.readableByOthers(file)) {
        throw new IOException("its permissions cannot be narrowed");
      }
    } catch (IOException | RuntimeException e) {
      Files.deleteIfExists(file);
      throw e instanceof IOException io ? io : new IOException(e.getMessage(), e);
    }
  }

  /** The Administrators group; none where its name is another language's, and then the account alone has access. */
  private static java.util.Optional<UserPrincipal> administrators(Path file) {
    try {
      return java.util.Optional.of(file.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(ADMINISTRATORS));
    } catch (IOException e) {
      return java.util.Optional.empty();
    }
  }

  private static AclEntry all(UserPrincipal who) {
    return AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(who).setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
  }

  /** Moves a file to {@code <file>.previous}, over an older one; its permissions go with it. */
  static Path keepAsPrevious(Path file) throws IOException {
    Path previous = previous(file);
    Files.move(file, previous, StandardCopyOption.REPLACE_EXISTING);
    return previous;
  }

  static Path previous(Path file) {
    return file.resolveSibling(file.getFileName() + ".previous");
  }

  /** A new file name in the folder, from a stem and an extension; a number is added while one exists. */
  static Path freeName(Path folder, String stem, String extension) throws FileAlreadyExistsException {
    for (int n = 1; n < 100; n++) {
      Path p = folder.resolve(stem + (n == 1 ? "" : "-" + n) + "." + extension);
      if (!Files.exists(p) && !Files.exists(previous(p))) {
        return p;
      }
    }
    throw new FileAlreadyExistsException(stem);
  }

  /** A properties file's keys and values, in the file's order; none when it does not exist. */
  static Map<String, String> read(Path file) throws IOException {
    if (!Files.isRegularFile(file)) {
      return Map.of();
    }
    return parse(Files.readString(file, StandardCharsets.ISO_8859_1));
  }

  static Map<String, String> parse(String text) throws IOException {
    Map<String, String> out = new LinkedHashMap<>();
    Properties p = new Properties() {
      @Override
      public synchronized @Nullable Object put(Object key, Object value) {
        out.put((String) key, (String) value);
        return super.put(key, value);
      }
    };
    try (Reader in = new StringReader(text)) {
      p.load(in);
    }
    return out;
  }

  /** One {@code key=value} line, escaped as a properties file wants: non-ASCII as {@code \}{@code uXXXX}. */
  static String line(String key, String value) {
    return escape(key, true) + "=" + escape(value, false) + "\n";
  }

  private static String escape(String s, boolean key) {
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        case '\f' -> out.append("\\f");
        case '=', ':', '#', '!' -> out.append('\\').append(c);
        case ' ' -> out.append(key || i == 0 ? "\\ " : " ");
        default -> {
          if (c < 0x20 || c > 0x7e) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.toString();
  }
}
