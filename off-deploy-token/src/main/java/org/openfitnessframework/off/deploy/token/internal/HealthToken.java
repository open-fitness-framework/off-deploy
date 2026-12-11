package org.openfitnessframework.off.deploy.token.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * The token for {@code /health}. Only its SHA-256 digest is kept; a presented token is hashed the
 * same way and compared in constant time, so neither its content nor its length leaks through
 * timing. {@link #toString()} never shows the token.
 */
public final class HealthToken {

  private static final String BEARER = "bearer ";

  private final byte @Nullable [] digest;

  private HealthToken(byte @Nullable [] digest) {
    this.digest = digest;
  }

  /**
   * No token: every request is refused.
   *
   * @return the token
   */
  public static HealthToken none() {
    return new HealthToken(null);
  }

  /**
   * A token.
   *
   * @param token the expected token, not empty
   * @return the token
   */
  public static HealthToken of(String token) {
    if (token.isEmpty()) {
      throw new IllegalArgumentException("the health token must not be empty");
    }
    return new HealthToken(sha256(token));
  }

  /**
   * Whether a request carries this token as {@code Authorization: Bearer <token>}.
   *
   * @param authorization the value of the {@code Authorization} header, or null
   * @return true only for the right token
   */
  public boolean accepts(@Nullable String authorization) {
    if (digest == null
        || authorization == null
        || authorization.length() <= BEARER.length()
        || !authorization.substring(0, BEARER.length()).toLowerCase(Locale.ROOT).equals(BEARER)) {
      return false;
    }
    String presented = authorization.substring(BEARER.length()).strip();
    return MessageDigest.isEqual(digest, sha256(presented));
  }

  private static byte[] sha256(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  @Override
  public String toString() {
    return digest == null ? "HealthToken[none]" : "HealthToken[set]";
  }
}
