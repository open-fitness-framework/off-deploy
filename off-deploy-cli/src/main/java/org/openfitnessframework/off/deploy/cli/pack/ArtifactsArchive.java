package org.openfitnessframework.off.deploy.cli.pack;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.jspecify.annotations.Nullable;

/**
 * Reads a pack's artifacts archive ({@code .tar.gz}) and passes on only plain files and directories
 * with relative paths; anything else, and too much of it, refuses the whole archive.
 */
final class ArtifactsArchive {

  /** The largest size of all files together. */
  static final long MAX_UNPACKED = 1024L * 1024 * 1024;

  /** The most entries; the first real pack has 20. */
  static final int MAX_ENTRIES = 100_000;

  private final Path file;
  private final long maxUnpacked;

  ArtifactsArchive(Path file) {
    this(file, MAX_UNPACKED);
  }

  ArtifactsArchive(Path file, long maxUnpacked) {
    this.file = file;
    this.maxUnpacked = maxUnpacked;
  }

  /** The archive cannot be used; the message says why. */
  static final class InvalidException extends Exception {
    private static final long serialVersionUID = 1L;

    InvalidException(String message) {
      super(message);
    }
  }

  /** Receives the archive's entries. */
  interface Visitor {
    /** A directory; may be left out by an archive that has files in it. */
    void directory(List<String> path) throws IOException;

    /** A file; its content must be read through the reader. */
    void file(List<String> path, Content content) throws IOException, InvalidException;
  }

  /** The content of the current file. */
  interface Content {
    /** Reads like {@link InputStream#read(byte[])}. */
    int read(byte[] buffer) throws InvalidException;
  }

  void visit(Visitor visitor) throws IOException, InvalidException {
    try (InputStream raw = Files.newInputStream(file);
        Tar tar = open(raw)) {
      Set<List<String>> files = new HashSet<>();
      long[] left = {maxUnpacked};
      int entries = 0;
      while (true) {
        TarArchiveEntry entry = next(tar);
        if (entry == null) {
          return;
        }
        if (++entries > MAX_ENTRIES) {
          throw new InvalidException("the archive has more than " + MAX_ENTRIES + " entries");
        }
        List<String> path = path(entry.getName());
        if (entry.isDirectory()) {
          visitor.directory(path);
          continue;
        }
        if (!plainFile(entry)) {
          throw new InvalidException(
              "the archive's entry "
                  + printable(entry.getName())
                  + " is a link or a special file; only plain files and directories are allowed");
        }
        if (path.isEmpty() || !files.add(path)) {
          throw new InvalidException(
              "the archive has the entry " + printable(entry.getName()) + " twice");
        }
        visitor.file(path, buffer -> read(tar, buffer, left));
      }
    }
  }

  /**
   * The library removes a leading {@code /} from names in extended headers without a trace, and
   * reads those headers into memory whatever their size; this sees both.
   */
  private static final class Tar extends TarArchiveInputStream {
    private static final int MAX_HEADERS = 1024 * 1024;
    private static final Pattern ABSOLUTE = Pattern.compile("[0-9]+ path=/");

    private final ByteArrayOutputStream headers = new ByteArrayOutputStream();
    private boolean inHeaders;
    private boolean absolute;

    Tar(InputStream in) {
      super(in, "UTF-8");
    }

    /** The next entry; the current one must have been read to its end. */
    @Nullable TarArchiveEntry next() throws IOException, InvalidException {
      headers.reset();
      inHeaders = true;
      TarArchiveEntry entry = getNextEntry();
      inHeaders = false;
      if (absolute || ABSOLUTE.matcher(headers.toString(StandardCharsets.ISO_8859_1)).find()) {
        throw unsafe("/" + (entry == null ? "" : entry.getName()));
      }
      return entry;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      int count = super.read(buffer, offset, length);
      if (inHeaders && count > 0) {
        headers.write(buffer, offset, count);
        if (headers.size() > MAX_HEADERS) {
          throw new IOException("too large headers");
        }
      }
      return count;
    }

    @Override
    protected byte[] getLongNameData() throws IOException {
      byte[] name = super.getLongNameData();
      absolute |= name != null && name.length > 0 && name[0] == '/';
      return name;
    }
  }

  private static Tar open(InputStream raw) throws InvalidException {
    try {
      return new Tar(
          GzipCompressorInputStream.builder()
              .setInputStream(new java.io.BufferedInputStream(raw))
              .setDecompressConcatenated(true)
              .get());
    } catch (IOException e) {
      throw new InvalidException("the archive is not a .tar.gz file");
    }
  }

  private static @Nullable TarArchiveEntry next(Tar tar) throws InvalidException {
    try {
      return tar.next();
    } catch (IOException | RuntimeException e) {
      throw new InvalidException("the archive cannot be read as .tar.gz");
    }
  }

  private int read(TarArchiveInputStream tar, byte[] buffer, long[] left) throws InvalidException {
    int count;
    try {
      count = tar.read(buffer);
    } catch (IOException | RuntimeException e) {
      throw new InvalidException("the archive cannot be read as .tar.gz");
    }
    if (count > 0) {
      left[0] -= count;
      if (left[0] < 0) {
        throw new InvalidException(
            "its unpacked files exceed "
                + (maxUnpacked % (1024 * 1024) == 0
                    ? maxUnpacked / (1024 * 1024) + " MiB"
                    : maxUnpacked + " bytes"));
      }
    }
    return count;
  }

  private static boolean plainFile(TarArchiveEntry entry) {
    // isFile() is also true for types the library does not know, so the type byte decides
    byte type = entry.getLinkFlag();
    return (type == '0' || type == 0) && !entry.isSparse();
  }

  /** The names in the path; empty for the archive's own root. */
  static List<String> path(String name) throws InvalidException {
    if (name.startsWith("/") || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) {
      throw unsafe(name);
    }
    List<String> path = new java.util.ArrayList<>();
    for (String part : name.split("/", -1)) {
      if (part.isEmpty() || part.equals(".")) {
        continue;
      }
      if (part.equals("..")) {
        throw unsafe(name);
      }
      path.add(part);
    }
    return List.copyOf(path);
  }

  private static InvalidException unsafe(String name) {
    return new InvalidException(
        "the archive's entry "
            + printable(name)
            + " has an absolute path or one that leads out of its directory");
  }

  private static String printable(String name) {
    String clean = name.replaceAll("[^\\x20-\\x7e]", "?");
    return clean.length() > 120 ? clean.substring(0, 120) + "…" : clean;
  }
}
