package org.openfitnessframework.off.deploy.token;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.openfitnessframework.off.core.jose.SoftwareSigner;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.deploy.token.internal.Jwk;

/**
 * The token signing keys from the key file ({@code secrets/token-keys} in the deployment folder).
 *
 * <p>The file is a JSON object with the single member {@code keys}: a list of one or two private EC
 * P-256 JWKs, each with a {@code kid}. The first key is the current one, a second one the previous
 * key kept during a rotation. Only {@link #rotate(Path, SecureRandom)} writes the file; {@link
 * #newKeyFile(SecureRandom)} gives the content of a first file for {@code off-deploy setup}, which
 * creates the file only when it is missing.
 *
 * <p>No method, message or {@link #toString()} reveals private key material.
 */
public final class SigningKeys {

  /** The most keys a key file holds: the current one and the previous one. */
  public static final int MAX_KEYS = 2;

  private final List<Entry> keys;

  private record Entry(String kid, JsonObject privateJwk, P256PublicKey publicKey) {}

  private SigningKeys(List<Entry> keys) {
    this.keys = List.copyOf(keys);
  }

  /**
   * Reads and checks the key file.
   *
   * @param file the key file
   * @return the keys
   * @throws TokenFileException if the file is missing, unreadable or not a valid key file
   */
  public static SigningKeys read(Path file) throws TokenFileException {
    byte[] bytes;
    try {
      bytes = Files.readAllBytes(file);
    } catch (NoSuchFileException e) {
      throw new TokenFileException("the signing-key file " + file + " is missing");
    } catch (AccessDeniedException e) {
      throw new TokenFileException("the signing-key file " + file + " cannot be read: no access");
    } catch (IOException e) {
      throw new TokenFileException("the signing-key file " + file + " cannot be read");
    }
    Validation<JsonValue> tree = OffJson.parse(bytes);
    if (!tree.isValid()
        || !(tree.value() instanceof JsonObject root)
        || !root.members().keySet().equals(Set.of("keys"))
        || !(root.members().get("keys") instanceof JsonArray array)) {
      throw invalid(file, "it must be a JSON object with the single member \"keys\" (a list)");
    }
    List<JsonValue> elements = array.elements();
    if (elements.isEmpty() || elements.size() > MAX_KEYS) {
      throw invalid(file, "it must hold one or " + MAX_KEYS + " keys");
    }
    List<Entry> entries = new ArrayList<>();
    Set<String> kids = new HashSet<>();
    for (int i = 0; i < elements.size(); i++) {
      entries.add(entry(file, i + 1, elements.get(i), kids));
    }
    return new SigningKeys(entries);
  }

  private static Entry entry(Path file, int position, JsonValue element, Set<String> kids)
      throws TokenFileException {
    if (!(element instanceof JsonObject jwk)
        || !(jwk.members().get("kid") instanceof JsonString kid)
        || kid.value().isEmpty()) {
      throw invalid(file, "key " + position + " is not a JWK object with a kid");
    }
    if (!kids.add(kid.value())) {
      throw invalid(file, "key " + position + " repeats the kid of another key");
    }
    SoftwareSigner signer;
    try {
      signer = SoftwareSigner.fromJwk(Jwk.text(jwk));
    } catch (IllegalArgumentException e) {
      // off-core's messages name members and rules only, never key material
      throw invalid(file, "key " + position + ": " + e.getMessage());
    }
    return new Entry(kid.value(), jwk, signer.p256PublicKey());
  }

  private static TokenFileException invalid(Path file, String reason) {
    return new TokenFileException("the signing-key file " + file + " is not valid: " + reason);
  }

  /**
   * Creates a new current signing key. Without a key file, the file is created with this one key;
   * otherwise the previous current key is kept as the second key and an older one is dropped.
   *
   * <p>The file is written with mode {@code 0600}, a missing folder is created with mode {@code
   * 0700}, and the file is replaced atomically.
   *
   * @param file the key file
   * @param random the source of randomness for the new key
   * @return the keys now in the file
   * @throws TokenFileException if an existing file is not valid or the file cannot be written
   */
  public static SigningKeys rotate(Path file, SecureRandom random) throws TokenFileException {
    List<Entry> entries = new ArrayList<>();
    entries.add(generate(random));
    if (Files.exists(file)) {
      entries.add(read(file).keys.get(0));
    }
    SigningKeys keys = new SigningKeys(entries);
    keys.write(file);
    return keys;
  }

  /**
   * The content of a new key file with one new key, for a folder that has no key file yet.
   *
   * @param random the source of randomness for the key
   * @return the file content in UTF-8; it holds private key material
   */
  public static byte[] newKeyFile(SecureRandom random) {
    return new SigningKeys(List.of(generate(random))).fileContent();
  }

  private byte[] fileContent() {
    return Jwk.write(
        new JsonObject(
            Map.of(
                "keys", new JsonArray(keys.stream().map(e -> (JsonValue) e.privateJwk).toList()))));
  }

  private static Entry generate(SecureRandom random) {
    KeyPair pair;
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec("secp256r1"), random);
      pair = generator.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("the JDK cannot generate P-256 keys", e);
    }
    ECPublicKey publicKey = (ECPublicKey) pair.getPublic();
    String x = Jwk.coordinate(publicKey.getW().getAffineX());
    String y = Jwk.coordinate(publicKey.getW().getAffineY());
    String d = Jwk.coordinate(((ECPrivateKey) pair.getPrivate()).getS());
    String kid = Jwk.thumbprint(x, y);
    return new Entry(kid, Jwk.privateKey(x, y, d, kid), P256PublicKey.of(publicKey));
  }

  private void write(Path file) throws TokenFileException {
    Path folder = file.toAbsolutePath().getParent();
    try {
      Files.createDirectories(
          folder,
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
      Path temp =
          Files.createTempFile(
              folder,
              ".token-keys-",
              ".tmp",
              PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
      try {
        Files.write(temp, fileContent());
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(temp);
      }
    } catch (IOException e) {
      throw new TokenFileException("the signing-key file " + file + " cannot be written");
    }
  }

  /**
   * The number of keys, 1 or 2.
   *
   * @return the number of keys
   */
  public int size() {
    return keys.size();
  }

  /**
   * The key id of the current key.
   *
   * @return the kid
   */
  public String currentKid() {
    return keys.get(0).kid;
  }

  /**
   * The RFC 7638 thumbprints of all public keys, computed from the keys (not taken from {@code
   * kid}).
   *
   * @return the thumbprints
   */
  public Set<String> thumbprints() {
    Set<String> result = new HashSet<>();
    for (Entry entry : keys) {
      result.add(Jwk.thumbprint(entry.publicKey.x(), entry.publicKey.y()));
    }
    return Set.copyOf(result);
  }

  /**
   * The public JWKS of all keys, current key first, as JSON text.
   *
   * @return the JWKS in UTF-8, without private members
   */
  public byte[] jwks() {
    List<JsonValue> publicKeys = new ArrayList<>();
    for (Entry entry : keys) {
      publicKeys.add(Jwk.publicKey(entry.publicKey.x(), entry.publicKey.y(), entry.kid));
    }
    return Jwk.write(new JsonObject(Map.of("keys", new JsonArray(publicKeys))));
  }

  /**
   * The JWKS as text, see {@link #jwks()}.
   *
   * @return the JWKS text
   */
  public String jwksText() {
    return new String(jwks(), StandardCharsets.UTF_8);
  }

  @Override
  public String toString() {
    return "SigningKeys[" + keys.stream().map(Entry::kid).toList() + "]";
  }
}
