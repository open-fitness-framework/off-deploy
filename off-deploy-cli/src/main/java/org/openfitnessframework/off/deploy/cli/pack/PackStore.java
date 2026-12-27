package org.openfitnessframework.off.deploy.cli.pack;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.FileOwners;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.pack.PacksFile.Definition;
import org.openfitnessframework.off.deploy.cli.pack.PacksFile.Pack;

/**
 * The folder {@code packs/} of a deployment folder. {@code store/} holds the verified files of each
 * release as downloaded; {@code sets/} holds, per combination of packs, the plug-in, artifact and
 * definition directories the services mount. A set in use is never changed: another combination is
 * another directory, so the previous one is still there for a rollback. Everything can be rebuilt
 * from {@code packs.yaml}.
 */
final class PackStore {

  /** The folder in the deployment folder. */
  static final String FOLDER = "packs";

  static final String STORE = "store";
  static final String SETS = "sets";
  static final String PLUGINS = "plugins";
  static final String ARTIFACTS = "artifacts";
  static final String DEFINITIONS = "definitions";

  private static final String TEMP = ".tmp-";
  private static final Set<PosixFilePermission> DIRECTORY_MODE =
      PosixFilePermissions.fromString("rwxr-xr-x");
  private static final Set<PosixFilePermission> FILE_MODE =
      PosixFilePermissions.fromString("rw-r--r--");
  private static final Pattern SUM = Pattern.compile("([0-9a-fA-F]{64}) [ *](.+)");

  private final Path root;
  private final FileOwners owners;
  private final FileOwners.@Nullable Owner operator;
  private final PackTools tools;
  private final PackSource source;
  private final long maxDownload;
  private final long maxUnpacked;

  PackStore(Path folder, FileOwners owners, FileOwners.@Nullable Owner operator, PackTools tools) {
    this(folder, owners, operator, tools, PackSource.MAX_DOWNLOAD, ArtifactsArchive.MAX_UNPACKED);
  }

  PackStore(
      Path folder,
      FileOwners owners,
      FileOwners.@Nullable Owner operator,
      PackTools tools,
      long maxDownload,
      long maxUnpacked) {
    this.root = folder.resolve(FOLDER);
    this.owners = owners;
    this.operator = operator;
    this.tools = tools;
    this.source = new PackSource(tools.api(), tools.web());
    this.maxDownload = maxDownload;
    this.maxUnpacked = maxUnpacked;
  }

  static PackException notWritable(Path path) {
    return PackException.usage(
        "FOLDER_NOT_WRITABLE",
        path
            + " cannot be written. Make the deployment folder writable, check the free disk space"
            + " and run the command again");
  }

  /**
   * A release whose files are in the store and match its {@code SHA256SUMS}.
   *
   * @param pack the release
   * @param descriptor its descriptor
   * @param sums the digests of the files it names
   * @param dir the directory with the files
   * @param definitions its definitions, in the descriptor's order
   */
  record Stored(
      Pack pack,
      Descriptor descriptor,
      Map<String, String> sums,
      Path dir,
      List<Definition> definitions) {

    String sum(String file) {
      return java.util.Objects.requireNonNull(sums.get(file));
    }
  }

  /**
   * The directories the services mount for one combination of packs.
   *
   * @param id the name of the set's directory, derived from its content
   * @param dir the set's directory
   * @param allowlist the SHA-256 of each plug-in JAR
   * @param artifacts the names of the artifact directories
   * @param definitions whether there are definitions
   */
  record PackSet(
      String id, Path dir, List<String> allowlist, List<String> artifacts, boolean definitions) {}

  // reading the store

  /** The release from the store, or null if it is missing or differs from {@code packs.yaml}. */
  @Nullable Stored local(Pack pack) {
    Path dir = root.resolve(STORE).resolve(pack.key());
    if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    try {
      byte[] sums = small(dir.resolve(Descriptor.SUMS));
      if (sums == null || !Documents.sha256(sums).equals(pack.sums())) {
        return null;
      }
      return read(pack, dir, sums(sums));
    } catch (PackException | IOException e) {
      return null; // whatever is wrong with it, it is downloaded again
    }
  }

  private static byte @Nullable [] small(Path file) throws IOException {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    try (InputStream in = Files.newInputStream(file)) {
      byte[] bytes = in.readNBytes(Documents.MAX_BYTES + 1);
      return bytes.length > Documents.MAX_BYTES ? null : bytes;
    }
  }

  private static Map<String, String> sums(byte[] bytes) {
    Map<String, String> sums = new LinkedHashMap<>();
    for (String line : new String(bytes, StandardCharsets.UTF_8).split("\r?\n", -1)) {
      Matcher matcher = SUM.matcher(line);
      if (matcher.matches()) {
        String sum = matcher.group(1).toLowerCase(java.util.Locale.ROOT);
        String before = sums.put(matcher.group(2), sum);
        if (before != null && !before.equals(sum)) {
          sums.put(matcher.group(2), ""); // two digests for one file match nothing
        }
      }
    }
    return sums;
  }

  private static String digest(Path file) throws IOException {
    MessageDigest digest = Documents.sha256();
    try (InputStream in = Files.newInputStream(file)) {
      byte[] buffer = new byte[64 * 1024];
      int count = in.read(buffer);
      while (count >= 0) {
        digest.update(buffer, 0, count);
        count = in.read(buffer);
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  private static void checkSum(Pack pack, Path dir, String file, Map<String, String> sums)
      throws PackException, IOException {
    String expected = sums.get(file);
    if (expected == null || !expected.equals(digest(dir.resolve(file)))) {
      throw PackException.failed(
          "PACK_CHECKSUM_MISMATCH",
          pack
              + " is not used: its file "
              + file
              + (expected == null ? " is not listed in" : " differs from")
              + " the release's "
              + Descriptor.SUMS
              + ". Do not use this release; tell the pack's author");
    }
  }

  static PackException invalid(Object pack, String problem) {
    return PackException.failed(
        "PACK_INVALID",
        pack
            + " cannot be used: "
            + problem
            + ". Only the pack's author can fix this, in a new release");
  }

  private static Descriptor descriptor(Pack pack, Path dir) throws PackException, IOException {
    byte[] bytes = small(dir.resolve(Descriptor.FILE));
    if (bytes == null) {
      throw invalid(pack, "its descriptor " + Descriptor.FILE + " is larger than 1 MiB");
    }
    Descriptor descriptor;
    try {
      descriptor = Descriptor.parse(bytes);
    } catch (Descriptor.InvalidException e) {
      throw invalid(pack, "its descriptor " + Descriptor.FILE + ": " + e.getMessage());
    }
    if (!descriptor.name().key().equals(pack.name().key())
        || !descriptor.version().equals(pack.version())) {
      throw invalid(pack, "its descriptor names " + descriptor.name() + "@" + descriptor.version());
    }
    return descriptor;
  }

  /** Checks the files in a directory against the digests and reads the definitions' ids. */
  private static Stored read(Pack pack, Path dir, Map<String, String> sums)
      throws PackException, IOException {
    checkSum(pack, dir, Descriptor.FILE, sums);
    Descriptor descriptor = descriptor(pack, dir);
    for (String file : descriptor.files()) {
      if (!Files.isRegularFile(dir.resolve(file), LinkOption.NOFOLLOW_LINKS)) {
        throw invalid(pack, "its file " + file + " is missing");
      }
      checkSum(pack, dir, file, sums);
    }
    List<Definition> definitions = new ArrayList<>();
    for (String file : descriptor.definitions()) {
      byte[] bytes = small(dir.resolve(file));
      String id = bytes == null ? null : Documents.id(bytes);
      if (bytes == null || id == null) {
        throw invalid(
            pack, "its definition " + file + " is not a JSON object with an id of at most 1 MiB");
      }
      definitions.add(new Definition(id, Documents.sha256(bytes)));
    }
    return new Stored(pack, descriptor, sums, dir, List.copyOf(definitions));
  }

  // downloading

  /**
   * Downloads a release, checks its attestation, its digests, its descriptor and its archive, and
   * puts it into the store. Whatever is refused leaves no file behind.
   *
   * @param expected the digest of {@code SHA256SUMS} in {@code packs.yaml}, or null for a new pack
   */
  Stored fetch(PackName name, String version, @Nullable String expected) throws PackException {
    Path temp = temporary();
    try {
      Path files = temp.resolve("files");
      Files.createDirectory(files);
      Stored fetched = download(name, version, expected, temp, files);
      check(fetched, temp);
      permissions(files);
      Path target = root.resolve(STORE).resolve(fetched.pack().key());
      delete(target);
      Files.move(files, target, StandardCopyOption.ATOMIC_MOVE);
      return new Stored(
          fetched.pack(), fetched.descriptor(), fetched.sums(), target, fetched.definitions());
    } catch (PackSource.TooLargeException e) {
      throw invalid(
          name + "@" + version, "its downloads exceed " + maxDownload / (1024 * 1024) + " MiB");
    } catch (IOException e) {
      throw notWritable(root);
    } finally {
      delete(temp);
    }
  }

  private Stored download(
      PackName name, String version, @Nullable String expected, Path temp, Path files)
      throws PackException, PackSource.TooLargeException, IOException {
    String release = name + "@" + version;
    PackSource.Budget budget = new PackSource.Budget(maxDownload);
    Path sumsFile = files.resolve(Descriptor.SUMS);
    if (!source.download(name, version, Descriptor.SUMS, sumsFile, budget)) {
      if (source.releaseExists(name, version, temp.resolve("release"))) {
        throw PackException.failed(
            "PACK_NOT_ATTESTED",
            release
                + " cannot be used: the release has no "
                + Descriptor.SUMS
                + ", so nothing proves who built it. Ask the pack's author for a release with an"
                + " attested "
                + Descriptor.SUMS);
      }
      throw PackException.failed(
          "PACK_NOT_FOUND",
          "GitHub has no public release v"
              + version
              + " of "
              + name
              + ". Check the name and the version; packs from private repositories are not"
              + " supported");
    }
    byte[] sumsBytes = small(sumsFile);
    if (sumsBytes == null) {
      throw invalid(release, "its " + Descriptor.SUMS + " is larger than 1 MiB");
    }
    String digest = Documents.sha256(sumsBytes);
    if (expected != null && !expected.equals(digest)) {
      throw PackException.failed(
          "PACK_CHANGED",
          "the release "
              + release
              + " is not the one "
              + PacksFile.FILE
              + " records: its "
              + Descriptor.SUMS
              + " has another digest, so its files were replaced after it was installed. Nothing"
              + " was started or changed. Ask the pack's author; if you trust the new files,"
              + " remove the entry from "
              + PacksFile.FILE
              + " and install the pack again");
    }
    new AttestationVerifier(tools.trust().apply(temp.resolve("trust")))
        .verify(
            name,
            version,
            HexFormat.of().parseHex(digest),
            source.attestations(name, digest, temp.resolve("attestations")));
    Pack pack = new Pack(name, version, digest);
    Map<String, String> sums = sums(sumsBytes);
    if (!source.download(name, version, Descriptor.FILE, files.resolve(Descriptor.FILE), budget)) {
      throw invalid(
          pack,
          "the release has no descriptor "
              + Descriptor.FILE
              + ", so it is not a pack off-deploy can install");
    }
    checkSum(pack, files, Descriptor.FILE, sums);
    Descriptor descriptor = descriptor(pack, files);
    for (String file : descriptor.files()) {
      if (!source.download(name, version, file, files.resolve(file), budget)) {
        throw invalid(
            pack, "its descriptor names the file " + file + ", which is not in the release");
      }
      checkSum(pack, files, file, sums);
    }
    return read(pack, files, sums);
  }

  /** Unpacks the archive once, to refuse a bad one before anything is changed. */
  private void check(Stored stored, Path temp) throws PackException, IOException {
    if (stored.descriptor().artifacts() != null) {
      Path scratch = temp.resolve("unpacked");
      unpack(stored, scratch);
      profiles(stored);
      delete(scratch);
    }
  }

  // archives

  /**
   * Unpacks a pack's archive: the directory with {@code artifacts.json} or {@code sha-256/}, which
   * is the archive's top or its only top-level directory, becomes the target.
   */
  private void unpack(Stored stored, Path target) throws PackException, IOException {
    Path raw = target.resolveSibling(target.getFileName() + ".raw");
    Files.createDirectories(raw);
    try {
      archive(stored)
          .visit(
              new ArtifactsArchive.Visitor() {
                @Override
                public void directory(List<String> path) throws IOException {
                  Files.createDirectories(resolve(raw, path));
                }

                @Override
                public void file(List<String> path, ArtifactsArchive.Content content)
                    throws IOException, ArtifactsArchive.InvalidException {
                  Path file = resolve(raw, path);
                  Path parent = file.getParent();
                  if (parent != null) {
                    Files.createDirectories(parent);
                  }
                  try (OutputStream out =
                      Files.newOutputStream(file, StandardOpenOption.CREATE_NEW)) {
                    byte[] buffer = new byte[64 * 1024];
                    int count = content.read(buffer);
                    while (count >= 0) {
                      out.write(buffer, 0, count);
                      count = content.read(buffer);
                    }
                  }
                }
              });
    } catch (ArtifactsArchive.InvalidException e) {
      throw invalid(stored.pack(), e.getMessage() == null ? "" : e.getMessage());
    } catch (FileAlreadyExistsException e) {
      throw invalid(stored.pack(), "its archive has a file and a directory of the same name");
    }
    Path top = raw;
    if (!artifactDirectory(top)) {
      List<Path> children = children(raw);
      if (children.size() != 1 || !artifactDirectory(children.get(0))) {
        throw invalid(
            stored.pack(),
            "its archive has no artifacts.json or sha-256/ at its top or in its only top-level"
                + " directory");
      }
      top = children.get(0);
    }
    Files.move(top, target, StandardCopyOption.ATOMIC_MOVE);
    delete(raw);
  }

  private ArtifactsArchive archive(Stored stored) {
    return new ArtifactsArchive(
        stored.dir().resolve(java.util.Objects.requireNonNull(stored.descriptor().artifacts())),
        maxUnpacked);
  }

  private static Path resolve(Path base, List<String> path) {
    Path resolved = base;
    for (String part : path) {
      resolved = resolved.resolve(part);
    }
    return resolved;
  }

  private static boolean artifactDirectory(Path dir) {
    return Files.isRegularFile(dir.resolve("artifacts.json"), LinkOption.NOFOLLOW_LINKS)
        || Files.isDirectory(dir.resolve("sha-256"), LinkOption.NOFOLLOW_LINKS);
  }

  private static List<Path> children(Path dir) throws IOException {
    try (Stream<Path> children = Files.list(dir)) {
      return children.sorted().toList();
    }
  }

  /**
   * A document to publish.
   *
   * @param id its id
   * @param bytes its bytes, exactly as released
   */
  @SuppressWarnings("ArrayRecordComponent") // passed on, never compared
  record Document(String id, byte[] bytes) {}

  /** The definitions' bytes, in the descriptor's order. */
  List<Document> definitions(Stored stored) throws PackException {
    List<Document> documents = new ArrayList<>();
    try {
      for (int i = 0; i < stored.definitions().size(); i++) {
        documents.add(
            new Document(
                stored.definitions().get(i).id(),
                Files.readAllBytes(
                    stored.dir().resolve(stored.descriptor().definitions().get(i)))));
      }
    } catch (IOException e) {
      throw notWritable(stored.dir());
    }
    return documents;
  }

  /** The profiles the descriptor lists, in its order, read from the archive. */
  List<Document> profiles(Stored stored) throws PackException {
    List<String> wanted = stored.descriptor().profiles();
    if (wanted.isEmpty()) {
      return List.of();
    }
    Map<String, byte[]> found = new LinkedHashMap<>();
    try {
      archive(stored)
          .visit(
              new ArtifactsArchive.Visitor() {
                @Override
                public void directory(List<String> path) {}

                @Override
                public void file(List<String> path, ArtifactsArchive.Content content)
                    throws ArtifactsArchive.InvalidException {
                  String name = String.join("/", path);
                  boolean keep = wanted.contains(name);
                  java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                  byte[] buffer = new byte[64 * 1024];
                  int count = content.read(buffer);
                  while (count >= 0) {
                    if (keep && bytes.size() <= Documents.MAX_BYTES) {
                      bytes.write(buffer, 0, count);
                    }
                    count = content.read(buffer);
                  }
                  if (keep) {
                    found.put(name, bytes.toByteArray());
                  }
                }
              });
    } catch (ArtifactsArchive.InvalidException e) {
      throw invalid(stored.pack(), e.getMessage() == null ? "" : e.getMessage());
    } catch (IOException e) {
      throw notWritable(stored.dir());
    }
    List<Document> documents = new ArrayList<>();
    for (String profile : wanted) {
      byte[] bytes = found.get(profile);
      if (bytes == null) {
        throw invalid(stored.pack(), "its profile " + profile + " is not in its artifacts archive");
      }
      String id = bytes.length > Documents.MAX_BYTES ? null : Documents.id(bytes);
      if (id == null) {
        throw invalid(
            stored.pack(),
            "its profile " + profile + " is not a JSON object with an id of at most 1 MiB");
      }
      documents.add(new Document(id, bytes));
    }
    return documents;
  }

  // sets

  /**
   * The set for a combination of packs, or null for none: built if it is missing or if any of its
   * files differs from the store.
   *
   * @param installed the installed packs
   * @param definitions the definitions the OVA supports, by digest: the file in the store
   */
  @Nullable PackSet set(List<Stored> installed, Map<String, Path> definitions)
      throws PackException {
    PackSet set = describe(installed, definitions);
    if (set == null) {
      return null;
    }
    try {
      if (!matches(set, installed, definitions)) {
        build(set, installed, definitions);
      }
      return set;
    } catch (IOException e) {
      throw notWritable(root);
    }
  }

  /** The set without looking at its files; null for no pack at all. */
  @Nullable PackSet describe(List<Stored> installed, Map<String, Path> definitions) {
    if (installed.isEmpty() && definitions.isEmpty()) {
      return null;
    }
    TreeSet<String> lines = new TreeSet<>();
    TreeSet<String> allowlist = new TreeSet<>();
    List<String> artifacts = new ArrayList<>();
    for (Stored stored : installed) {
      String plugin = stored.descriptor().plugin();
      lines.add("pack " + stored.pack().key() + " " + stored.pack().sums());
      if (plugin != null) {
        allowlist.add(stored.sum(plugin));
      }
      if (stored.descriptor().artifacts() != null) {
        artifacts.add(stored.pack().key());
      }
    }
    definitions.keySet().forEach(sha256 -> lines.add("definition " + sha256));
    String id =
        Documents.sha256(String.join("\n", lines).getBytes(StandardCharsets.UTF_8))
            .substring(0, 16);
    artifacts.sort(null);
    return new PackSet(
        id,
        root.resolve(SETS).resolve(id),
        List.copyOf(allowlist),
        List.copyOf(artifacts),
        !definitions.isEmpty());
  }

  private void build(PackSet set, List<Stored> installed, Map<String, Path> definitions)
      throws PackException, IOException {
    Path temp = temporary();
    try {
      Path dir = temp.resolve("set");
      for (String part : List.of(PLUGINS, ARTIFACTS, DEFINITIONS)) {
        Files.createDirectories(dir.resolve(part));
      }
      for (Stored stored : installed) {
        String plugin = stored.descriptor().plugin();
        if (plugin != null) {
          Files.copy(
              stored.dir().resolve(plugin),
              dir.resolve(PLUGINS).resolve(stored.pack().key() + ".jar"));
        }
        if (stored.descriptor().artifacts() != null) {
          unpack(stored, dir.resolve(ARTIFACTS).resolve(stored.pack().key()));
        }
      }
      for (Map.Entry<String, Path> definition : definitions.entrySet()) {
        Files.copy(
            definition.getValue(), dir.resolve(DEFINITIONS).resolve(definition.getKey() + ".json"));
      }
      permissions(dir);
      delete(set.dir());
      Files.move(dir, set.dir(), StandardCopyOption.ATOMIC_MOVE);
    } finally {
      delete(temp);
    }
  }

  /** Whether the set's directory holds exactly the files it should, compared byte by byte. */
  private boolean matches(PackSet set, List<Stored> installed, Map<String, Path> definitions)
      throws PackException, IOException {
    if (!Files.isDirectory(set.dir(), LinkOption.NOFOLLOW_LINKS)) {
      return false;
    }
    Map<String, String> actual = tree(set.dir());
    Map<String, String> expected = new TreeMap<>();
    for (String part : List.of(PLUGINS, ARTIFACTS, DEFINITIONS)) {
      expected.put(part, "");
    }
    definitions
        .keySet()
        .forEach(sha256 -> expected.put(DEFINITIONS + "/" + sha256 + ".json", sha256));
    for (Stored stored : installed) {
      String plugin = stored.descriptor().plugin();
      if (plugin != null) {
        expected.put(PLUGINS + "/" + stored.pack().key() + ".jar", stored.sum(plugin));
      }
      if (stored.descriptor().artifacts() != null) {
        Path temp = temporary();
        try {
          Path unpacked = temp.resolve("unpacked");
          unpack(stored, unpacked);
          String prefix = ARTIFACTS + "/" + stored.pack().key();
          expected.put(prefix, "");
          tree(unpacked).forEach((path, sum) -> expected.put(prefix + "/" + path, sum));
        } finally {
          delete(temp);
        }
      }
    }
    return actual.equals(expected);
  }

  /** Every path under a directory: files with their digest, directories with "". */
  private static Map<String, String> tree(Path dir) throws IOException {
    Map<String, String> tree = new TreeMap<>();
    List<Path> paths;
    try (Stream<Path> walked = Files.walk(dir)) {
      paths = walked.filter(p -> !p.equals(dir)).toList();
    }
    for (Path path : paths) {
      String name = dir.relativize(path).toString();
      if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
        tree.put(name, "");
      } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
        tree.put(name, digest(path));
      } else {
        tree.put(name, "special");
      }
    }
    return tree;
  }

  // housekeeping

  /** A new directory for work in progress, on the same file system as the store. */
  private Path temporary() throws PackException {
    try {
      for (Path dir : List.of(root, root.resolve(STORE), root.resolve(SETS))) {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
          Files.createDirectory(dir);
          own(dir, DIRECTORY_MODE);
        }
      }
      return Files.createTempDirectory(root, TEMP);
    } catch (IOException e) {
      throw notWritable(root);
    }
  }

  private void permissions(Path dir) throws IOException {
    List<Path> paths;
    try (Stream<Path> walked = Files.walk(dir)) {
      paths = walked.toList();
    }
    for (Path path : paths) {
      own(path, Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) ? DIRECTORY_MODE : FILE_MODE);
    }
  }

  private void own(Path path, Set<PosixFilePermission> mode) throws IOException {
    Files.setPosixFilePermissions(path, mode);
    if (operator != null) {
      owners.setOwner(path, operator);
    }
  }

  /** Deletes a directory tree without following links. */
  static void delete(Path dir) {
    if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    try (Stream<Path> paths = Files.walk(dir)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    } catch (IOException e) {
      // what is left is removed by the next command, or replaced
    }
  }

  /** Removes what an interrupted command left, and every release and set not named. */
  void prune(List<Pack> releases, Set<String> sets) throws PackException {
    Set<String> keys = new HashSet<>();
    releases.forEach(pack -> keys.add(pack.key()));
    try {
      if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
        return;
      }
      for (Path child : children(root)) {
        if (child.getFileName().toString().startsWith(TEMP)) {
          delete(child);
        }
      }
      for (Map.Entry<String, Set<String>> part : Map.of(STORE, keys, SETS, sets).entrySet()) {
        Path dir = root.resolve(part.getKey());
        if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
          for (Path child : children(dir)) {
            if (!part.getValue().contains(child.getFileName().toString())) {
              delete(child);
            }
          }
        }
      }
    } catch (IOException e) {
      throw notWritable(root);
    }
  }

  /** A note in {@code packs/}, or null. */
  @Nullable String note(String name) {
    try {
      return Files.readString(root.resolve(name), StandardCharsets.UTF_8);
    } catch (IOException e) {
      return null;
    }
  }

  /** Writes or, with null, removes a note. */
  void note(String name, byte @Nullable [] content) throws PackException {
    Path file = root.resolve(name);
    try {
      if (content == null) {
        Files.deleteIfExists(file);
        return;
      }
      Path temp = temporary();
      try {
        Path written = temp.resolve("note");
        Files.write(written, content);
        own(written, FILE_MODE);
        Files.move(
            written, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        delete(temp);
      }
    } catch (IOException e) {
      throw notWritable(file);
    }
  }

  /** A warning that a kept definition's release is gone. */
  static Finding keptMissing(PacksFile.Kept kept, PackException cause) {
    return Finding.warning(
        "PACK_DEFINITIONS_MISSING",
        "the evaluator no longer supports "
            + String.join(", ", kept.definitions().stream().map(Definition::id).toList())
            + ", kept from the removed "
            + kept.pack()
            + ", because its files are missing and cannot be downloaded again ("
            + cause.finding().line()
            + ")");
  }
}
