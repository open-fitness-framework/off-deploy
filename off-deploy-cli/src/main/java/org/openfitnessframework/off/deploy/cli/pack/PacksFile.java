package org.openfitnessframework.off.deploy.cli.pack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The deployment folder's {@code packs.yaml}: the installed packs, and the definitions of removed
 * or replaced ones that the OVA still supports. Everything in {@code packs/} can be rebuilt from
 * it.
 *
 * @param header the comment lines at the top of the file
 * @param packs the installed packs
 * @param kept the definitions kept from other versions
 */
public record PacksFile(String header, List<Pack> packs, List<Kept> kept) {

  /** The file in the deployment folder. */
  public static final String FILE = "packs.yaml";

  /** The comment of a new file. */
  static final String HEADER =
      """
      # The check packs of this stack, written by off-deploy pack install and pack remove.
      # Keep it in git: off-deploy up downloads and verifies exactly these releases again (sha256sums
      # is the SHA-256 of the release's SHA256SUMS). kept lists definitions of removed or replaced
      # packs that the evaluator still supports, so that earlier reports stay evaluable.
      """;

  private static final YAMLMapper MAPPER =
      YAMLMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

  /** Copies the lists. */
  public PacksFile {
    packs = List.copyOf(packs);
    kept = List.copyOf(kept);
  }

  /**
   * One release of a pack.
   *
   * @param name the pack
   * @param version the version
   * @param sums the SHA-256 of the release's {@code SHA256SUMS}, hexadecimal
   */
  public record Pack(PackName name, String version, String sums) {

    boolean sameRelease(Pack other) {
      return name.key().equals(other.name.key()) && version.equals(other.version);
    }

    /** A name for files, unique per release. */
    String key() {
      return name.key() + "@" + version;
    }

    @Override
    public String toString() {
      return name + "@" + version;
    }
  }

  /**
   * A definition.
   *
   * @param id its id
   * @param sha256 the SHA-256 of its bytes, hexadecimal
   */
  public record Definition(String id, String sha256) {}

  /**
   * Definitions kept from a release that is no longer installed.
   *
   * @param pack the release
   * @param definitions the definitions
   */
  public record Kept(Pack pack, List<Definition> definitions) {
    /** Copies the list. */
    public Kept {
      definitions = List.copyOf(definitions);
    }
  }

  /** The file breaks a rule. */
  public static final class InvalidException extends Exception {
    private static final long serialVersionUID = 1L;
    private final transient List<String> problems;

    InvalidException(List<String> problems) {
      super(String.join("; ", problems));
      this.problems = List.copyOf(problems);
    }

    /**
     * Every rule broken, naming the entry.
     *
     * @return the problems
     */
    public List<String> problems() {
      return problems;
    }
  }

  /**
   * A file without packs.
   *
   * @return the file
   */
  public static PacksFile empty() {
    return new PacksFile(HEADER, List.of(), List.of());
  }

  /**
   * Reads a file; a missing one lists no pack.
   *
   * @param file the file
   * @return the packs
   * @throws InvalidException if it breaks a rule
   */
  public static PacksFile read(Path file) throws InvalidException {
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      return empty();
    }
    byte[] bytes;
    try {
      bytes = Files.readAllBytes(file);
    } catch (IOException e) {
      throw new InvalidException(List.of("the file cannot be read"));
    }
    return parse(bytes);
  }

  static PacksFile parse(byte[] bytes) throws InvalidException {
    JsonNode root;
    try {
      root = MAPPER.readTree(bytes);
    } catch (JacksonException e) {
      throw new InvalidException(List.of("it is not valid YAML"));
    }
    if (root == null || !root.isObject()) {
      throw new InvalidException(List.of("it must be a mapping with the key \"packs\""));
    }
    List<String> problems = new ArrayList<>();
    keys(root, Set.of("packs", "kept"), "", problems);
    if (!root.has("packs")) {
      problems.add("\"packs\" is missing (a file without packs has packs: [])");
    }
    List<Pack> packs = new ArrayList<>();
    Set<String> names = new HashSet<>();
    int position = 0;
    for (JsonNode node : list(root, "packs", "", problems)) {
      position++;
      Pack pack = pack(node, "pack " + position, Set.of(), problems);
      if (pack != null) {
        if (names.add(pack.name().key())) {
          packs.add(pack);
        } else {
          problems.add("pack " + position + " (" + pack.name() + "): the pack is listed twice");
        }
      }
    }
    List<Kept> kept = new ArrayList<>();
    Set<String> releases = new HashSet<>();
    position = 0;
    for (JsonNode node : list(root, "kept", "", problems)) {
      position++;
      String where = "kept entry " + position;
      Pack pack = pack(node, where, Set.of("definitions"), problems);
      if (pack == null) {
        continue;
      }
      where += " (" + pack + ")";
      if (!releases.add(pack.key()) || packs.stream().anyMatch(pack::sameRelease)) {
        problems.add(where + ": the version is listed twice");
      }
      List<Definition> definitions = definitions(node, where, problems);
      if (definitions.isEmpty()) {
        problems.add(where + ": \"definitions\" must list at least one definition");
      }
      kept.add(new Kept(pack, definitions));
    }
    if (!problems.isEmpty()) {
      throw new InvalidException(problems);
    }
    return new PacksFile(leadingComment(new String(bytes, StandardCharsets.UTF_8)), packs, kept);
  }

  private static void keys(JsonNode node, Set<String> known, String where, List<String> problems) {
    for (String key : node.propertyNames()) {
      if (!known.contains(key)) {
        problems.add(where + "\"" + key + "\" is not a known key");
      }
    }
  }

  private static List<JsonNode> list(
      JsonNode node, String key, String where, List<String> problems) {
    JsonNode value = node.get(key);
    if (value == null) {
      return List.of();
    }
    if (!value.isArray()) {
      problems.add(where + "\"" + key + "\" must be a list");
      return List.of();
    }
    List<JsonNode> entries = new ArrayList<>();
    value.forEach(entries::add);
    return entries;
  }

  private static String text(JsonNode node, String key) {
    JsonNode value = node.get(key);
    return value != null && value.isString() ? value.asString() : "";
  }

  private static @Nullable Pack pack(
      JsonNode node, String where, Set<String> more, List<String> problems) {
    if (!node.isObject()) {
      problems.add(where + ": it must be a mapping with name, version and sha256sums");
      return null;
    }
    PackName name = PackName.parseFull(text(node, "name"));
    String place = where + (name == null ? "" : " (" + name + ")") + ": ";
    int before = problems.size();
    Set<String> known = new HashSet<>(Set.of("name", "version", "sha256sums"));
    known.addAll(more);
    keys(node, known, place, problems);
    if (name == null) {
      problems.add(place + "\"name\" must be the pack's repository as owner/name");
    }
    String version = text(node, "version");
    if (!PackName.validVersion(version)) {
      problems.add(place + "\"version\" must be a version such as \"1.2.3\"");
    }
    String sums = text(node, "sha256sums");
    if (!Documents.validSha256(sums)) {
      problems.add(place + "\"sha256sums\" must be 64 hexadecimal digits in lower case");
    }
    return name == null || problems.size() > before ? null : new Pack(name, version, sums);
  }

  private static List<Definition> definitions(JsonNode node, String where, List<String> problems) {
    List<Definition> definitions = new ArrayList<>();
    for (JsonNode entry : list(node, "definitions", where + ": ", problems)) {
      String id = text(entry, "id");
      String sha256 = text(entry, "sha256");
      if (!entry.isObject()
          || entry.size() != 2
          || !Documents.validId(id)
          || !Documents.validSha256(sha256)) {
        problems.add(where + ": a definition must have exactly an \"id\" and its \"sha256\"");
      } else {
        definitions.add(new Definition(id, sha256));
      }
    }
    return definitions;
  }

  private static String leadingComment(String text) {
    StringBuilder header = new StringBuilder();
    for (String line : text.split("\r?\n", -1)) {
      if (!line.startsWith("#")) {
        break;
      }
      header.append(line).append('\n');
    }
    return header.toString();
  }

  /**
   * The file's content.
   *
   * @return the YAML text in UTF-8
   */
  public byte[] content() {
    StringBuilder text = new StringBuilder(header);
    if (packs.isEmpty()) {
      text.append("packs: []\n");
    } else {
      text.append("packs:\n");
      for (Pack pack : packs) {
        append(text, pack);
      }
    }
    if (!kept.isEmpty()) {
      text.append("kept:\n");
      for (Kept entry : kept) {
        append(text, entry.pack());
        text.append("    definitions:\n");
        for (Definition definition : entry.definitions()) {
          text.append("      - id: ").append(quote(definition.id())).append('\n');
          text.append("        sha256: \"").append(definition.sha256()).append("\"\n");
        }
      }
    }
    return text.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static void append(StringBuilder text, Pack pack) {
    text.append("  - name: ").append(quote(pack.name().toString())).append('\n');
    text.append("    version: ").append(quote(pack.version())).append('\n');
    text.append("    sha256sums: ").append(quote(pack.sums())).append('\n');
  }

  private static String quote(String value) {
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }

  /** The installed version of a pack. */
  Optional<Pack> find(PackName name) {
    return packs.stream().filter(p -> p.name().key().equals(name.key())).findFirst();
  }

  /** What is known about a release, installed or kept. */
  Optional<Pack> release(PackName name, String version) {
    List<Pack> all = new ArrayList<>(packs);
    kept.forEach(k -> all.add(k.pack()));
    return all.stream()
        .filter(p -> p.name().key().equals(name.key()) && p.version().equals(version))
        .findFirst();
  }

  /** Every release whose files are needed. */
  List<Pack> releases() {
    List<Pack> all = new ArrayList<>(packs);
    kept.forEach(k -> all.add(k.pack()));
    return all;
  }

  /**
   * With a pack installed: it replaces another version, whose definitions it does not have are
   * kept; what it has again is no longer kept.
   */
  PacksFile with(Pack pack, List<Definition> provided, List<Definition> replaced) {
    List<Pack> newPacks = new ArrayList<>();
    boolean placed = false;
    for (Pack other : packs) {
      boolean same = other.name().key().equals(pack.name().key());
      newPacks.add(same ? pack : other);
      placed |= same;
    }
    if (!placed) {
      newPacks.add(pack);
    }
    PacksFile kept = find(pack.name()).map(old -> keeping(old, replaced)).orElse(this);
    List<Kept> newKept = new ArrayList<>();
    for (Kept entry : kept.kept()) {
      List<Definition> left =
          entry.pack().name().key().equals(pack.name().key())
              ? entry.definitions().stream().filter(d -> !provided.contains(d)).toList()
              : entry.definitions();
      if (!left.isEmpty()) {
        newKept.add(new Kept(entry.pack(), left));
      }
    }
    return new PacksFile(header, newPacks, newKept);
  }

  /** Without a pack, all of whose definitions are kept. */
  PacksFile without(Pack pack, List<Definition> definitions) {
    return new PacksFile(
        header,
        packs.stream().filter(p -> !p.equals(pack)).toList(),
        keeping(pack, definitions).kept());
  }

  private PacksFile keeping(Pack pack, List<Definition> definitions) {
    List<Kept> all = new ArrayList<>(kept);
    if (!definitions.isEmpty()) {
      all.add(new Kept(pack, definitions));
    }
    return new PacksFile(header, packs, all);
  }

  /** Whether both list the same packs and definitions, whatever their comments. */
  boolean sameAs(PacksFile other) {
    return packs.equals(other.packs) && kept.equals(other.kept);
  }
}
