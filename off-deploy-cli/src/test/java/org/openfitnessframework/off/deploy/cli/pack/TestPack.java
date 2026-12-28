package org.openfitnessframework.off.deploy.cli.pack;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.openfitnessframework.off.deploy.cli.pack.TestSigstore.Identity;
import tools.jackson.databind.json.JsonMapper;

/** A pack release made by a test: its files, descriptor, checksums and attestation. */
public final class TestPack {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  final String name;
  final String version;
  private final Map<String, byte[]> files = new LinkedHashMap<>();
  private final Map<String, Object> descriptor = new LinkedHashMap<>();
  private final List<String> definitions = new ArrayList<>();
  private final List<String> unlisted = new ArrayList<>();
  private final List<String> missing = new ArrayList<>();
  private Identity identity;
  private boolean unchanged;

  /**
   * A release without files.
   *
   * @param name {@code owner/name}
   * @param version the version
   */
  public TestPack(String name, String version) {
    this.name = name;
    this.version = version;
    this.identity = Identity.of(name, "v" + version);
    descriptor.put("formatVersion", 1);
    descriptor.put("name", name);
    descriptor.put("version", version);
    descriptor.put("minimumOfeVersion", "0.3.0");
  }

  /**
   * A release that was made elsewhere: its files stay as they are, including its own descriptor and
   * SHA256SUMS; only the attestation is new.
   *
   * @param name {@code owner/name}
   * @param version the version
   * @param files every file of the release by name
   * @return the pack
   */
  public static TestPack released(String name, String version, Map<String, byte[]> files) {
    TestPack pack = new TestPack(name, version);
    pack.files.putAll(files);
    pack.unchanged = true;
    return pack;
  }

  static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /** A definition or profile with the given id. */
  static byte[] document(String id) {
    return bytes("{\n  \"id\" : \"" + id + "\", \"spacing\": [ 1,2 ]\n}\n");
  }

  /**
   * Adds the plug-in JAR.
   *
   * @param file the file name
   * @param content the bytes
   * @return this
   */
  public TestPack plugin(String file, byte[] content) {
    files.put(file, content);
    descriptor.put("plugin", file);
    return this;
  }

  /**
   * Adds the artifacts archive.
   *
   * @param file the file name
   * @param content the bytes
   * @return this
   */
  public TestPack artifacts(String file, byte[] content) {
    files.put(file, content);
    descriptor.put("artifacts", file);
    return this;
  }

  /**
   * Adds a definition.
   *
   * @param file the file name
   * @param content the bytes
   * @return this
   */
  public TestPack definition(String file, byte[] content) {
    files.put(file, content);
    definitions.add(file);
    descriptor.put("definitions", List.copyOf(definitions));
    return this;
  }

  /**
   * Names the profiles to publish.
   *
   * @param paths their paths in the archive
   * @return this
   */
  public TestPack profiles(String... paths) {
    descriptor.put("profiles", List.of(paths));
    return this;
  }

  /**
   * Changes a member of the descriptor.
   *
   * @param member the member
   * @param value its value, or null to remove it
   * @return this
   */
  public TestPack describe(String member, @org.jspecify.annotations.Nullable Object value) {
    if (value == null) {
      descriptor.remove(member);
    } else {
      descriptor.put(member, value);
    }
    return this;
  }

  /**
   * Lets somebody else sign.
   *
   * @param other who signs
   * @return this
   */
  public TestPack signedBy(Identity other) {
    this.identity = other;
    return this;
  }

  /**
   * Leaves a file out of SHA256SUMS.
   *
   * @param file the file
   * @return this
   */
  public TestPack unlisted(String file) {
    unlisted.add(file);
    return this;
  }

  /**
   * Leaves files out of the release.
   *
   * @param file the files
   * @return this
   */
  public TestPack missing(String... file) {
    missing.addAll(List.of(file));
    return this;
  }

  /** A complete release: its files by name, and the attestation of its SHA256SUMS. */
  public record Release(Map<String, byte[]> files, String attestation) {
    /**
     * The SHA-256 of {@code SHA256SUMS}.
     *
     * @return the digest, hexadecimal
     */
    public String sums() {
      return Documents.sha256(java.util.Objects.requireNonNull(files.get(Descriptor.SUMS)));
    }
  }

  /**
   * Makes the release.
   *
   * @param sigstore who attests it
   * @return the release
   */
  public Release release(TestSigstore sigstore) {
    return release(sigstore, UnaryOperator.identity());
  }

  Release release(TestSigstore sigstore, UnaryOperator<String> sums) {
    Map<String, byte[]> all = new LinkedHashMap<>(files);
    if (unchanged) {
      byte[] own = java.util.Objects.requireNonNull(all.get(Descriptor.SUMS));
      return new Release(all, sigstore.attest(Descriptor.SUMS, own, identity));
    }
    all.put(Descriptor.FILE, JSON.writeValueAsBytes(descriptor));
    StringBuilder lines = new StringBuilder();
    all.forEach((file, content) -> {
      if (!unlisted.contains(file)) {
        lines.append(Documents.sha256(content)).append("  ").append(file).append('\n');
      }
    });
    byte[] sumsFile = bytes(sums.apply(lines.toString()));
    all.put(Descriptor.SUMS, sumsFile);
    missing.forEach(all::remove);
    return new Release(all, sigstore.attest(Descriptor.SUMS, sumsFile, identity));
  }

  /** Writes entries into an archive. */
  @FunctionalInterface
  interface Entries {
    void write(TarArchiveOutputStream tar) throws IOException;
  }

  static byte[] archive(Entries entries) {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(bytes);
        TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
      tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
      entries.write(tar);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    return bytes.toByteArray();
  }

  /**
   * An archive of plain files with an {@code artifacts.json} in one top-level directory.
   *
   * @param top the top-level directory
   * @param more adds files by path below it
   * @return the archive
   */
  public static byte[] artifacts(String top, Consumer<Map<String, byte[]>> more) {
    Map<String, byte[]> files = new LinkedHashMap<>();
    files.put("artifacts.json", bytes("{\"artifacts\":[]}"));
    more.accept(files);
    return archive(tar -> {
      for (Map.Entry<String, byte[]> file : files.entrySet()) {
        put(tar, new TarArchiveEntry(top + "/" + file.getKey()), file.getValue());
      }
    });
  }

  static void put(TarArchiveOutputStream tar, TarArchiveEntry entry, byte[] content)
      throws IOException {
    entry.setSize(content.length);
    tar.putArchiveEntry(entry);
    tar.write(content);
    tar.closeArchiveEntry();
  }
}
