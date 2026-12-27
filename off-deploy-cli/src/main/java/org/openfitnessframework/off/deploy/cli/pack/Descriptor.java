package org.openfitnessframework.off.deploy.cli.pack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;

/**
 * The descriptor of a pack release ({@value #FILE}). Its format is the JSON Schema {@value
 * #SCHEMA_RESOURCE}, which {@code off-deploy pack schema} prints; the reader here is as strict as
 * the schema.
 *
 * @param name the pack
 * @param version its version
 * @param minimumOfeVersion the lowest OFE version it runs with
 * @param plugin the plug-in JAR's file name, or null
 * @param artifacts the artifacts archive's file name, or null
 * @param definitions the definition documents' file names
 * @param profiles the paths of the profiles to publish, as in the archive
 */
public record Descriptor(
    PackName name,
    String version,
    String minimumOfeVersion,
    @Nullable String plugin,
    @Nullable String artifacts,
    List<String> definitions,
    List<String> profiles) {

  /** The descriptor's file name in a release. */
  public static final String FILE = "off-deploy-pack.json";

  /** The file with the digests of the release's files. */
  static final String SUMS = "SHA256SUMS";

  static final String SCHEMA_RESOURCE = "/pack/off-deploy-pack-1.schema.json";

  /** The only format version there is. */
  static final String FORMAT_VERSION = "1";

  static final int MAX_ENTRIES = 200;

  private static final Set<String> MEMBERS =
      Set.of(
          "$schema",
          "formatVersion",
          "name",
          "version",
          "minimumOfeVersion",
          "plugin",
          "artifacts",
          "definitions",
          "profiles");
  private static final Pattern RELEASE_FILE = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._+-]{0,199}");
  private static final Pattern PROFILE =
      Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._+-]*(/[A-Za-z0-9_][A-Za-z0-9._+-]*)*");
  private static final Pattern OFE_VERSION =
      Pattern.compile("[0-9]{1,9}\\.[0-9]{1,9}\\.[0-9]{1,9}");

  /** Copies the lists. */
  public Descriptor {
    definitions = List.copyOf(definitions);
    profiles = List.copyOf(profiles);
  }

  /** A descriptor that breaks a rule; the message is the rule. */
  static final class InvalidException extends Exception {
    private static final long serialVersionUID = 1L;

    InvalidException(String message) {
      super(message);
    }
  }

  /**
   * The JSON Schema of the format.
   *
   * @return the schema's text
   * @throws IOException if it is missing from the release
   */
  public static String schema() throws IOException {
    try (InputStream in = Descriptor.class.getResourceAsStream(SCHEMA_RESOURCE)) {
      if (in == null) {
        throw new IOException("the schema is missing from the release");
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  /** The release files it names, without itself. */
  List<String> files() {
    List<String> files = new ArrayList<>();
    if (plugin != null) {
      files.add(plugin);
    }
    if (artifacts != null) {
      files.add(artifacts);
    }
    files.addAll(definitions);
    return files;
  }

  static Descriptor parse(byte[] bytes) throws InvalidException {
    JsonObject root = Documents.object(bytes);
    if (root == null) {
      throw new InvalidException("it is not a JSON object");
    }
    // the version first: another format may have other members
    if (!(root.get("formatVersion").orElse(null) instanceof JsonNumber format)
        || !format.text().equals(FORMAT_VERSION)) {
      throw new InvalidException(
          "\"formatVersion\" must be "
              + FORMAT_VERSION
              + ", the only format this release knows (a newer format needs a newer off-deploy)");
    }
    for (String member : root.members().keySet()) {
      if (!MEMBERS.contains(member)) {
        throw new InvalidException("\"" + printable(member) + "\" is not a known member");
      }
    }
    if (root.get("$schema").isPresent()) {
      text(root, "$schema");
    }
    PackName name = PackName.parseFull(required(root, "name"));
    if (name == null) {
      throw new InvalidException("\"name\" must be the pack's repository as owner/name");
    }
    String version = required(root, "version");
    if (!PackName.validVersion(version)) {
      throw new InvalidException("\"version\" must be a version such as 1.2.3");
    }
    String minimum = required(root, "minimumOfeVersion");
    if (!OFE_VERSION.matcher(minimum).matches()) {
      throw new InvalidException("\"minimumOfeVersion\" must be a released version such as 0.3.0");
    }
    String plugin = file(root, "plugin", ".jar");
    String artifacts = file(root, "artifacts", ".tar.gz");
    if (plugin == null && artifacts == null) {
      throw new InvalidException("it needs \"plugin\", \"artifacts\" or both");
    }
    List<String> definitions = list(root, "definitions", RELEASE_FILE, "file names of the release");
    List<String> profiles = list(root, "profiles", PROFILE, "paths in the artifacts archive");
    if (!profiles.isEmpty() && artifacts == null) {
      throw new InvalidException("\"profiles\" needs \"artifacts\", the archive that holds them");
    }
    for (String profile : profiles) {
      if (profile.length() > 500) {
        throw new InvalidException("\"profiles\" has a path of more than 500 characters");
      }
    }
    Descriptor descriptor =
        new Descriptor(name, version, minimum, plugin, artifacts, definitions, profiles);
    Set<String> used = new HashSet<>(Set.of(FILE, SUMS));
    for (String file : descriptor.files()) {
      if (!used.add(file)) {
        throw new InvalidException("it uses the file " + file + " twice");
      }
    }
    return descriptor;
  }

  private static String printable(String text) {
    String clean = text.replaceAll("[^\\x20-\\x7e]", "?");
    return clean.length() > 80 ? clean.substring(0, 80) + "…" : clean;
  }

  private static @Nullable String text(JsonObject root, String member) throws InvalidException {
    JsonValue value = root.get(member).orElse(null);
    if (value == null) {
      return null;
    }
    if (value instanceof JsonString string) {
      return string.value();
    }
    throw new InvalidException("\"" + member + "\" must be a string");
  }

  private static String required(JsonObject root, String member) throws InvalidException {
    String text = text(root, member);
    if (text == null) {
      throw new InvalidException("\"" + member + "\" is missing");
    }
    return text;
  }

  private static @Nullable String file(JsonObject root, String member, String suffix)
      throws InvalidException {
    String name = text(root, member);
    if (name != null && (!RELEASE_FILE.matcher(name).matches() || !name.endsWith(suffix))) {
      throw new InvalidException(
          "\"" + member + "\" must be the name of a " + suffix + " file of the release");
    }
    return name;
  }

  private static List<String> list(JsonObject root, String member, Pattern pattern, String what)
      throws InvalidException {
    JsonValue value = root.get(member).orElse(null);
    if (value == null) {
      return List.of();
    }
    String rule =
        "\"" + member + "\" must be a list of at most " + MAX_ENTRIES + " different " + what;
    if (!(value instanceof JsonArray array) || array.elements().size() > MAX_ENTRIES) {
      throw new InvalidException(rule);
    }
    List<String> texts = new ArrayList<>();
    for (JsonValue element : array.elements()) {
      if (!(element instanceof JsonString string)
          || !pattern.matcher(string.value()).matches()
          || !string.value().endsWith(".json")
          || texts.contains(string.value())) {
        throw new InvalidException(rule + " ending in .json");
      }
      texts.add(string.value());
    }
    return texts;
  }
}
