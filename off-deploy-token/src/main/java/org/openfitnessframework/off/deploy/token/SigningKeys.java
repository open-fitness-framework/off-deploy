package org.openfitnessframework.off.deploy.token;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.jose.Signer;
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
 * <p>The file is a JSON object with the single member {@code keys}: a list of objects with exactly
 * {@code jwk} (a private EC P-256 JWK with a {@code kid}) and {@code signsFrom} (an RFC 3339 time
 * in UTC). At a given time the key with the latest {@code signsFrom} that has passed signs; a key
 * whose {@code signsFrom} is still ahead is the next key (published, not signing); the keys before
 * the signing one are previous keys, each of which stopped signing at the {@code signsFrom} of the
 * key after it. Every key in the file is published in the JWKS.
 *
 * <p>The PROJ-2 format (a list of one or two bare JWKs, current first) is still read: its first key
 * signs, the second is a previous key. {@link #rotate(Instant, SecureRandom)} turns it into the new
 * format.
 *
 * <p>No method, message or {@link #toString()} reveals private key material.
 */
public final class SigningKeys {

  /** How long a new key is published before it signs: two JWKS refreshes of the services. */
  public static final Duration NEXT_KEY_DELAY = Duration.ofMinutes(10);

  /** How long a previous key stays published after it stopped signing. */
  public static final Duration RETENTION = Duration.ofHours(24).plusSeconds(60);

  private static final int LEGACY_MAX_KEYS = 2;

  /**
   * A key of the file.
   *
   * @param kid the key id, the RFC 7638 thumbprint of the public key
   * @param signsFrom from when it signs
   * @param signer signs with the private key; never reveals it
   */
  public record Key(String kid, Instant signsFrom, Signer signer) {
    @Override
    public String toString() {
      return "Key[" + kid + ", signs from " + signsFrom + "]";
    }
  }

  private record Entry(Key key, JsonObject privateJwk, String x, String y) {}

  /**
   * What a rotation did.
   *
   * @param keys the keys after the rotation
   * @param added the key added, or null if none was added
   * @param waiting the next key that was already waiting, so none was added; or null
   * @param removed the ids of the previous keys removed
   * @param kept the previous keys kept, with the time after which a rotation removes them
   * @param changed whether the file has to be written
   */
  public record Rotation(
      SigningKeys keys,
      @Nullable Key added,
      @Nullable Key waiting,
      List<String> removed,
      Map<String, Instant> kept,
      boolean changed) {

    /** Copies the lists. */
    public Rotation {
      removed = List.copyOf(removed);
      kept = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(kept));
    }
  }

  /** Ordered by {@code signsFrom}, earliest first. */
  private final List<Entry> entries;

  private final boolean legacy;

  private SigningKeys(List<Entry> entries, boolean legacy) {
    List<Entry> sorted = new ArrayList<>(entries);
    sorted.sort(Comparator.comparing(e -> e.key.signsFrom()));
    this.entries = List.copyOf(sorted);
    this.legacy = legacy;
  }

  /**
   * Reads and checks the key file.
   *
   * @param file the key file
   * @return the keys
   * @throws TokenFileException if the file is missing, unreadable or not a valid key file
   */
  public static SigningKeys read(Path file) throws TokenFileException {
    return parse(TokenFiles.read(file, "signing-key"), file.toString());
  }

  /**
   * Parses and checks the content of a key file, in the new or the PROJ-2 format.
   *
   * @param bytes the content
   * @param name the file's name for messages
   * @return the keys
   * @throws TokenFileException if it is not a valid key file
   */
  public static SigningKeys parse(byte[] bytes, String name) throws TokenFileException {
    Validation<JsonValue> tree = OffJson.parse(bytes);
    if (!tree.isValid()
        || !(tree.value() instanceof JsonObject root)
        || !root.members().keySet().equals(Set.of("keys"))
        || !(root.members().get("keys") instanceof JsonArray array)) {
      throw invalid(name, "it must be a JSON object with the single member \"keys\" (a list)");
    }
    List<JsonValue> elements = array.elements();
    if (elements.isEmpty()) {
      throw invalid(name, "it must hold at least one key");
    }
    boolean legacy =
        elements.get(0) instanceof JsonObject first && !first.members().containsKey("jwk");
    if (legacy && elements.size() > LEGACY_MAX_KEYS) {
      throw invalid(name, "it must hold one or " + LEGACY_MAX_KEYS + " keys");
    }
    List<Entry> entries = new ArrayList<>();
    Set<String> kids = new HashSet<>();
    Set<Instant> times = new HashSet<>();
    for (int i = 0; i < elements.size(); i++) {
      int position = i + 1;
      JsonValue element = elements.get(i);
      JsonValue jwk;
      Instant signsFrom;
      if (legacy) {
        jwk = element;
        // the PROJ-2 format: the first key signs, the second one is the previous key
        signsFrom = Instant.EPOCH.plusSeconds(elements.size() - i);
      } else {
        if (!(element instanceof JsonObject wrapper)
            || !wrapper.members().keySet().equals(Set.of("jwk", "signsFrom"))
            || !(wrapper.members().get("signsFrom") instanceof JsonString time)) {
          throw invalid(
              name, "key " + position + " must be an object with exactly jwk and signsFrom");
        }
        jwk = wrapper.members().get("jwk");
        try {
          signsFrom = Instant.parse(time.value());
        } catch (DateTimeParseException e) {
          throw invalid(
              name, "key " + position + ": signsFrom must be a time such as 2026-01-31T12:00:00Z");
        }
      }
      if (!times.add(signsFrom)) {
        throw invalid(name, "key " + position + " signs from the same time as another key");
      }
      entries.add(entry(name, position, jwk, signsFrom, kids));
    }
    return new SigningKeys(entries, legacy);
  }

  private static Entry entry(
      String name, int position, @Nullable JsonValue element, Instant signsFrom, Set<String> kids)
      throws TokenFileException {
    if (!(element instanceof JsonObject jwk)
        || !(jwk.members().get("kid") instanceof JsonString kid)
        || kid.value().isEmpty()) {
      throw invalid(name, "key " + position + " is not a JWK object with a kid");
    }
    if (!kids.add(kid.value())) {
      throw invalid(name, "key " + position + " repeats the kid of another key");
    }
    SoftwareSigner signer;
    try {
      signer = SoftwareSigner.fromJwk(Jwk.text(jwk));
    } catch (IllegalArgumentException e) {
      // off-core's messages name members and rules only, never key material
      throw invalid(name, "key " + position + ": " + e.getMessage());
    }
    return new Entry(
        new Key(kid.value(), signsFrom, signer),
        jwk,
        signer.p256PublicKey().x(),
        signer.p256PublicKey().y());
  }

  private static TokenFileException invalid(String name, String reason) {
    return new TokenFileException("the signing-key file " + name + " is not valid: " + reason);
  }

  /**
   * The keys of a new key file: one key that signs from {@code now}.
   *
   * @param now the time
   * @param random the source of randomness for the key
   * @return the keys
   */
  public static SigningKeys first(Instant now, SecureRandom random) {
    return new SigningKeys(List.of(generate(random, seconds(now))), false);
  }

  /**
   * The content of a new key file with one key that signs at once, for a folder that has no key
   * file yet.
   *
   * @param random the source of randomness for the key
   * @param now the time
   * @return the file content in UTF-8; it holds private key material
   */
  public static byte[] newKeyFile(SecureRandom random, Instant now) {
    return first(now, random).content();
  }

  /**
   * The keys after an emergency rotation: one new key that signs from {@code now}; every other key
   * is gone, so every token signed before stops verifying.
   *
   * @param now the time
   * @param random the source of randomness for the key
   * @return the keys
   */
  public static SigningKeys emergency(Instant now, SecureRandom random) {
    return first(now, random);
  }

  /**
   * A normal rotation at {@code now}: previous keys that stopped signing more than {@link
   * #RETENTION} ago are removed; unless a next key is already waiting, a new key is added that
   * signs {@link #NEXT_KEY_DELAY} from now. A file in the PROJ-2 format is turned into the new
   * format, and its previous key is kept for {@link #RETENTION} from now.
   *
   * @param now the time
   * @param random the source of randomness for a new key
   * @return what the rotation did
   */
  public Rotation rotate(Instant now, SecureRandom random) {
    Instant at = seconds(now);
    List<Entry> list = legacy ? converted(at) : entries;
    int current = signingIndex(list, at);
    List<Entry> result = new ArrayList<>();
    List<String> removed = new ArrayList<>();
    Map<String, Instant> kept = new LinkedHashMap<>();
    for (int i = 0; i < list.size(); i++) {
      Entry entry = list.get(i);
      if (i < current) {
        Instant until = list.get(i + 1).key.signsFrom().plus(RETENTION);
        if (at.isAfter(until)) {
          removed.add(entry.key.kid());
          continue;
        }
        kept.put(entry.key.kid(), until);
      }
      result.add(entry);
    }
    Key waiting = null;
    Key added = null;
    if (current + 1 < list.size()) {
      waiting = list.get(current + 1).key;
    } else {
      Entry next = generate(random, at.plus(NEXT_KEY_DELAY));
      result.add(next);
      added = next.key;
    }
    return new Rotation(
        new SigningKeys(result, false),
        added,
        waiting,
        removed,
        kept,
        legacy || added != null || !removed.isEmpty());
  }

  private List<Entry> converted(Instant at) {
    // entries are ordered earliest first: [previous,] current
    List<Entry> list = new ArrayList<>();
    for (int i = 0; i < entries.size(); i++) {
      Entry entry = entries.get(i);
      Instant signsFrom = at.minusSeconds(entries.size() - 1L - i);
      list.add(
          new Entry(
              new Key(entry.key.kid(), signsFrom, entry.key.signer()),
              entry.privateJwk,
              entry.x,
              entry.y));
    }
    return list;
  }

  private static Instant seconds(Instant now) {
    return now.truncatedTo(ChronoUnit.SECONDS);
  }

  private static int signingIndex(List<Entry> list, Instant now) {
    int index = 0;
    for (int i = 0; i < list.size(); i++) {
      if (!list.get(i).key.signsFrom().isAfter(now)) {
        index = i;
      }
    }
    return index;
  }

  private static Entry generate(SecureRandom random, Instant signsFrom) {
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
    JsonObject privateJwk = Jwk.privateKey(x, y, d, kid);
    return new Entry(
        new Key(kid, signsFrom, SoftwareSigner.fromJwk(Jwk.text(privateJwk))), privateJwk, x, y);
  }

  /**
   * The file content in the new format, earliest key first.
   *
   * @return the content in UTF-8; it holds private key material
   */
  public byte[] content() {
    List<JsonValue> list = new ArrayList<>();
    for (Entry entry : entries) {
      list.add(
          new JsonObject(
              Map.of(
                  "jwk",
                  entry.privateJwk,
                  "signsFrom",
                  new JsonString(entry.key.signsFrom().toString()))));
    }
    byte[] json = Jwk.write(new JsonObject(Map.of("keys", new JsonArray(list))));
    byte[] content = new byte[json.length + 1];
    System.arraycopy(json, 0, content, 0, json.length);
    content[json.length] = '\n';
    return content;
  }

  /**
   * The key that signs at {@code now}: the one with the latest {@code signsFrom} that has passed;
   * if none has passed (the clock is behind every key), the earliest key.
   *
   * @param now the time
   * @return the key
   */
  public Key signingKey(Instant now) {
    return entries.get(signingIndex(entries, now)).key;
  }

  /**
   * The key with the given id.
   *
   * @param kid the key id
   * @return the key, or empty if it is not in the file
   */
  public Optional<Key> key(String kid) {
    return entries.stream().map(Entry::key).filter(k -> k.kid().equals(kid)).findFirst();
  }

  /**
   * Every key, earliest {@code signsFrom} first.
   *
   * @return the keys
   */
  public List<Key> keys() {
    return entries.stream().map(Entry::key).toList();
  }

  /**
   * Whether the file is still in the PROJ-2 format.
   *
   * @return true for the PROJ-2 format
   */
  public boolean legacy() {
    return legacy;
  }

  /**
   * The number of keys.
   *
   * @return the number of keys
   */
  public int size() {
    return entries.size();
  }

  /**
   * The RFC 7638 thumbprints of all public keys, computed from the keys (not taken from {@code
   * kid}).
   *
   * @return the thumbprints
   */
  public Set<String> thumbprints() {
    Set<String> result = new HashSet<>();
    for (Entry entry : entries) {
      result.add(Jwk.thumbprint(entry.x, entry.y));
    }
    return Set.copyOf(result);
  }

  /**
   * The public JWKS of all keys, latest {@code signsFrom} first, as JSON text.
   *
   * @return the JWKS in UTF-8, without private members
   */
  public byte[] jwks() {
    List<JsonValue> publicKeys = new ArrayList<>();
    for (int i = entries.size() - 1; i >= 0; i--) {
      Entry entry = entries.get(i);
      publicKeys.add(Jwk.publicKey(entry.x, entry.y, entry.key.kid()));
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
    return "SigningKeys" + keys();
  }
}
