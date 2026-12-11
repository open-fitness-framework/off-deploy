package org.openfitnessframework.off.deploy.token.internal;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;

/** Writes EC P-256 JWKs (RFC 7517, RFC 7518) and their thumbprints (RFC 7638). */
public final class Jwk {

  private static final int COORDINATE_BYTES = 32;

  private Jwk() {}

  /**
   * Encodes a non-negative number as base64url without padding over exactly 32 bytes.
   *
   * @param value a coordinate or private scalar of P-256
   * @return the base64url text
   */
  public static String coordinate(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] fixed = new byte[COORDINATE_BYTES];
    int length = Math.min(raw.length, COORDINATE_BYTES);
    System.arraycopy(raw, raw.length - length, fixed, COORDINATE_BYTES - length, length);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
  }

  /**
   * The RFC 7638 thumbprint of a P-256 public key: SHA-256 over the canonical required members.
   *
   * @param x the x coordinate, base64url
   * @param y the y coordinate, base64url
   * @return the thumbprint, base64url without padding
   */
  public static String thumbprint(String x, String y) {
    JsonObject required =
        new JsonObject(
            Map.of(
                "crv", new JsonString("P-256"),
                "kty", new JsonString("EC"),
                "x", new JsonString(x),
                "y", new JsonString(y)));
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(Jcs.write(required).value());
      return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  /**
   * A public JWK for ES256 signatures.
   *
   * @param x the x coordinate, base64url
   * @param y the y coordinate, base64url
   * @param kid the key id
   * @return the JWK
   */
  public static JsonObject publicKey(String x, String y, String kid) {
    return new JsonObject(members(x, y, kid));
  }

  /**
   * A private JWK for ES256 signatures.
   *
   * @param x the x coordinate, base64url
   * @param y the y coordinate, base64url
   * @param d the private scalar, base64url
   * @param kid the key id
   * @return the JWK
   */
  public static JsonObject privateKey(String x, String y, String d, String kid) {
    Map<String, JsonValue> members = members(x, y, kid);
    members.put("d", new JsonString(d));
    return new JsonObject(members);
  }

  /**
   * Writes a JSON tree of strings, arrays and objects as canonical JSON text.
   *
   * @param value the tree
   * @return the UTF-8 bytes
   */
  public static byte[] write(JsonValue value) {
    return Jcs.write(value).value();
  }

  /**
   * Writes a JSON tree as text.
   *
   * @param value the tree
   * @return the text
   */
  public static String text(JsonValue value) {
    return new String(write(value), StandardCharsets.UTF_8);
  }

  private static Map<String, JsonValue> members(String x, String y, String kid) {
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("kty", new JsonString("EC"));
    members.put("crv", new JsonString("P-256"));
    members.put("x", new JsonString(x));
    members.put("y", new JsonString(y));
    members.put("kid", new JsonString(kid));
    members.put("alg", new JsonString("ES256"));
    members.put("use", new JsonString("sig"));
    return members;
  }
}
