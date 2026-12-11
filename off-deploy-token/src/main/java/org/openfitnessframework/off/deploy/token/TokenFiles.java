package org.openfitnessframework.off.deploy.token;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/** Reads the token server's files. */
final class TokenFiles {

  private TokenFiles() {}

  /**
   * Reads a file whole.
   *
   * @param file the file
   * @param kind what it is, e.g. {@code signing-key}, for messages
   * @return the content
   * @throws TokenFileException if it is missing or cannot be read
   */
  static byte[] read(Path file, String kind) throws TokenFileException {
    try {
      return Files.readAllBytes(file);
    } catch (NoSuchFileException e) {
      throw new TokenFileException("the " + kind + " file " + file + " is missing");
    } catch (AccessDeniedException e) {
      throw new TokenFileException("the " + kind + " file " + file + " cannot be read: no access");
    } catch (IOException e) {
      throw new TokenFileException("the " + kind + " file " + file + " cannot be read");
    }
  }

  /** Parses a file's content. */
  @FunctionalInterface
  interface Parser<T> {
    T parse(byte[] bytes, String name) throws TokenFileException;
  }

  /**
   * A file read on every call and parsed again only when its bytes changed, so that a change
   * applies on the next call without parsing the same content again and again.
   */
  static final class Cached<T> {

    private static final class Snapshot<T> {
      final byte[] bytes;
      final @Nullable T value;
      final @Nullable TokenFileException error;

      Snapshot(byte[] bytes, @Nullable T value, @Nullable TokenFileException error) {
        this.bytes = bytes;
        this.value = value;
        this.error = error;
      }
    }

    private final Path file;
    private final String kind;
    private final Parser<T> parser;
    private volatile @Nullable Snapshot<T> last;

    Cached(Path file, String kind, Parser<T> parser) {
      this.file = file;
      this.kind = kind;
      this.parser = parser;
    }

    T get() throws TokenFileException {
      byte[] bytes = read(file, kind);
      Snapshot<T> snapshot = last;
      if (snapshot == null || !Arrays.equals(snapshot.bytes, bytes)) {
        try {
          snapshot = new Snapshot<>(bytes, parser.parse(bytes, file.toString()), null);
        } catch (TokenFileException e) {
          snapshot = new Snapshot<>(bytes, null, e);
        }
        last = snapshot;
      }
      TokenFileException error = snapshot.error;
      if (error != null) {
        throw error;
      }
      return java.util.Objects.requireNonNull(snapshot.value);
    }
  }
}
