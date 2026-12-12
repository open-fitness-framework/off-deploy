package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The OFE's issuer signing key in the format {@code ofe keys generate} writes: one private P-256
 * JWK with {@code kty}, {@code crv}, {@code x}, {@code y}, {@code d}, {@code kid} and {@code alg},
 * its {@code kid} {@code <issuer>#key-<yyyymmdd>-<4 hex digits>} (the OFE refuses a key whose
 * {@code kid} does not start with its issuer).
 */
public final class OfeSigningKey {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final DateTimeFormatter DAY =
      DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);
  private static final int COORDINATE_BYTES = 32;

  private OfeSigningKey() {}

  /**
   * A new key.
   *
   * @param issuer the OFE's issuer, e.g. {@code https://ofe.example.org/}
   * @param random the source of randomness
   * @param now the time; its UTC date is part of the {@code kid}
   * @return the JWK as JSON bytes; never logged or printed
   */
  public static byte[] generate(String issuer, SecureRandom random, Instant now) {
    KeyPair pair;
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec("secp256r1"), random);
      pair = generator.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("P-256 keys are not available", e);
    }
    ECPublicKey publicKey = (ECPublicKey) pair.getPublic();
    ECPrivateKey privateKey = (ECPrivateKey) pair.getPrivate();
    byte[] suffix = new byte[2];
    random.nextBytes(suffix);
    Map<String, String> jwk = new LinkedHashMap<>();
    jwk.put("alg", "ES256");
    jwk.put("crv", "P-256");
    jwk.put("d", coordinate(privateKey.getS()));
    jwk.put("kid", issuer + "#key-" + DAY.format(now) + "-" + HexFormat.of().formatHex(suffix));
    jwk.put("kty", "EC");
    jwk.put("x", coordinate(publicKey.getW().getAffineX()));
    jwk.put("y", coordinate(publicKey.getW().getAffineY()));
    return (JSON.writeValueAsString(jwk) + "\n").getBytes(StandardCharsets.UTF_8);
  }

  private static String coordinate(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] fixed = new byte[COORDINATE_BYTES];
    int length = Math.min(raw.length, COORDINATE_BYTES);
    System.arraycopy(raw, raw.length - length, fixed, COORDINATE_BYTES - length, length);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
  }

  /**
   * The {@code kid} of a key file, read without keeping or showing any key material.
   *
   * @param file the key file
   * @return the {@code kid}, or null if the file is not a JWK with a {@code kid}
   * @throws IOException if it cannot be read
   */
  public static @Nullable String kid(Path file) throws IOException {
    byte[] bytes = Files.readAllBytes(file);
    try {
      JsonNode node = JSON.readTree(bytes);
      String kid = node.path("kid").asString("");
      return node.isObject() && !kid.isEmpty() ? kid : null;
    } catch (JacksonException e) {
      return null;
    } finally {
      java.util.Arrays.fill(bytes, (byte) 0);
    }
  }

  /**
   * Whether a {@code kid} belongs to an issuer, as the OFE checks it.
   *
   * @param kid the key id
   * @param issuer the issuer
   * @return true if the kid starts with {@code <issuer>#}
   */
  public static boolean belongsTo(String kid, String issuer) {
    return kid.startsWith(issuer + "#");
  }

  /**
   * The issuer a {@code kid} names: the part before the last {@code #}.
   *
   * @param kid the key id
   * @return the issuer, or the kid itself without a {@code #}
   */
  public static String issuerOf(String kid) {
    int hash = kid.lastIndexOf('#');
    return hash < 0 ? kid : kid.substring(0, hash);
  }
}
