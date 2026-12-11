package org.openfitnessframework.off.deploy.token;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;

/**
 * The SHA-256 hashes of the client secrets ({@code secrets/client-secrets} in the deployment
 * folder): a JSON object with the single member {@code clients}, a list of objects with exactly
 * {@code id} and {@code sha256} (64 lower-case hex digits).
 *
 * <p>No method, message or {@link #toString()} reveals a hash or a secret.
 */
public final class ClientSecrets {

  /** The content of a file without clients. */
  public static final String EMPTY = "{\"clients\":[]}\n";

  /** The number of random bytes in a client secret: 256 bits. */
  public static final int SECRET_BYTES = 32;

  private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

  private static final byte[] NO_HASH = new byte[32];

  private final Map<String, byte[]> hashes;

  private ClientSecrets(Map<String, byte[]> hashes) {
    this.hashes = hashes;
  }

  /**
   * Reads and checks the hashes file.
   *
   * @param file the file
   * @return the hashes
   * @throws TokenFileException if it is missing, unreadable or not valid
   */
  public static ClientSecrets read(Path file) throws TokenFileException {
    return parse(TokenFiles.read(file, "client-secrets"), file.toString());
  }

  /**
   * Parses and checks the content of a hashes file.
   *
   * @param bytes the content
   * @param name the file's name for messages
   * @return the hashes
   * @throws TokenFileException if it is not valid; the message never holds a hash
   */
  public static ClientSecrets parse(byte[] bytes, String name) throws TokenFileException {
    Validation<JsonValue> tree = OffJson.parse(bytes);
    if (!tree.isValid()
        || !(tree.value() instanceof JsonObject root)
        || !root.members().keySet().equals(Set.of("clients"))
        || !(root.members().get("clients") instanceof JsonArray clients)) {
      throw invalid(name, "it must be a JSON object with the single member \"clients\" (a list)");
    }
    Map<String, byte[]> hashes = new LinkedHashMap<>();
    List<JsonValue> elements = clients.elements();
    for (int i = 0; i < elements.size(); i++) {
      if (!(elements.get(i) instanceof JsonObject entry)
          || !entry.members().keySet().equals(Set.of("id", "sha256"))
          || !(entry.members().get("id") instanceof JsonString id)
          || !(entry.members().get("sha256") instanceof JsonString hash)) {
        throw invalid(name, "entry " + (i + 1) + " must be an object with exactly id and sha256");
      }
      if (!Account.validId(id.value())) {
        throw invalid(name, "entry " + (i + 1) + " has an id that is not a valid client id");
      }
      if (!HASH.matcher(hash.value()).matches()) {
        throw invalid(
            name,
            "entry " + (i + 1) + " (" + id.value() + "): sha256 must be 64 lower-case hex digits");
      }
      if (hashes.put(id.value(), HexFormat.of().parseHex(hash.value())) != null) {
        throw invalid(name, "the client " + id.value() + " is listed twice");
      }
    }
    return new ClientSecrets(hashes);
  }

  private static TokenFileException invalid(String name, String reason) {
    return new TokenFileException(
        "the client-secrets file " + name + " is not valid: " + reason, List.of(reason));
  }

  /**
   * A new client secret: 256 random bits, base64url without padding.
   *
   * @param random the source of randomness
   * @return the secret; shown once, never stored
   */
  public static String newSecret(SecureRandom random) {
    byte[] bytes = new byte[SECRET_BYTES];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private static byte[] sha256(String secret) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  /**
   * Whether a client's secret matches its stored hash. Compares in constant time, and hashes the
   * secret even for an unknown client, so the time taken does not tell the cases apart.
   *
   * @param id the client id
   * @param secret the secret as sent
   * @return true if the client has a hash and the secret matches it
   */
  public boolean matches(String id, String secret) {
    byte[] stored = hashes.get(id);
    boolean equal = MessageDigest.isEqual(sha256(secret), stored == null ? NO_HASH : stored);
    return stored != null && equal;
  }

  /**
   * Whether the client has a hash.
   *
   * @param id the client id
   * @return true if it has one
   */
  public boolean contains(String id) {
    return hashes.containsKey(id);
  }

  /**
   * The client ids with a hash, in the order of the file.
   *
   * @return the ids
   */
  public List<String> ids() {
    return List.copyOf(hashes.keySet());
  }

  /**
   * The hashes with the secret of one client set or replaced.
   *
   * @param id the client id
   * @param secret the new secret
   * @return the new hashes
   */
  public ClientSecrets withSecret(String id, String secret) {
    Map<String, byte[]> copy = new LinkedHashMap<>(hashes);
    copy.put(id, sha256(secret));
    return new ClientSecrets(copy);
  }

  /**
   * The hashes without one client.
   *
   * @param id the client id
   * @return the new hashes
   */
  public ClientSecrets without(String id) {
    Map<String, byte[]> copy = new LinkedHashMap<>(hashes);
    copy.remove(id);
    return new ClientSecrets(copy);
  }

  /**
   * The ids where the accounts and the hashes differ: active accounts without a hash and hashes
   * without an active account.
   *
   * @param accounts the accounts
   * @return the ids, sorted; empty when they agree
   */
  public List<String> differences(Accounts accounts) {
    List<String> active = accounts.activeIds();
    List<String> ids = new ArrayList<>();
    for (String id : active) {
      if (!hashes.containsKey(id)) {
        ids.add(id);
      }
    }
    for (String id : hashes.keySet()) {
      if (!active.contains(id)) {
        ids.add(id);
      }
    }
    return ids.stream().sorted().toList();
  }

  /**
   * The file content, one client per line.
   *
   * @return the content in UTF-8; it holds the hashes
   */
  public byte[] content() {
    if (hashes.isEmpty()) {
      return EMPTY.getBytes(StandardCharsets.UTF_8);
    }
    List<String> lines = new ArrayList<>();
    hashes.forEach((id, hash) ->
        // ids are 1 to 64 characters of [a-z0-9._-]: nothing to escape
        lines.add("{\"id\":\"" + id + "\",\"sha256\":\"" + HexFormat.of().formatHex(hash) + "\"}"));
    return ("{\"clients\":[\n" + String.join(",\n", lines) + "\n]}\n")
        .getBytes(StandardCharsets.UTF_8);
  }

  /**
   * An empty hashes file's content, for {@code off-deploy setup}.
   *
   * @param random not used: the file holds no secret yet
   * @return the content
   */
  public static byte[] newFile(SecureRandom random) {
    return EMPTY.getBytes(StandardCharsets.UTF_8);
  }

  @Override
  public String toString() {
    return "ClientSecrets" + hashes.keySet();
  }
}
