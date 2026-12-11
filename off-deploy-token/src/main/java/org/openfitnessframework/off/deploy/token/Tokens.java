package org.openfitnessframework.off.deploy.token;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.deploy.token.internal.Jwk;

/**
 * Builds the tokens of the services' token contract: ES256 JWTs with exactly the header {@code
 * alg}, {@code kid}, {@code typ} and the claims {@code iss}, {@code aud}, {@code sub}, {@code
 * roles}, {@code iat}, {@code exp}, plus {@code org} for the OVA and {@code label} for the OFC.
 */
public final class Tokens {

  /** The lifetime of a token from {@code POST /token}. */
  public static final Duration CLIENT_TOKEN_LIFETIME = Duration.ofMinutes(15);

  /** The default lifetime of a token from {@code off-deploy token mint}. */
  public static final Duration MINT_DEFAULT_LIFETIME = Duration.ofHours(1);

  /** The longest lifetime of a token from {@code off-deploy token mint}. */
  public static final Duration MINT_MAX_LIFETIME = Duration.ofHours(24);

  private static final Base64.Encoder BASE64URL = Base64.getUrlEncoder().withoutPadding();

  private Tokens() {}

  /**
   * Builds and signs a token.
   *
   * @param account the account; it must have a role for the audience
   * @param audience the service
   * @param settings issuer, audiences and the stack's organisation
   * @param key the signing key
   * @param now the time of issue
   * @param lifetime how long the token is valid, whole seconds
   * @return the token in compact form
   * @throws IllegalArgumentException if the account has no role for the audience or the lifetime is
   *     not positive
   */
  public static String mint(
      Account account,
      Audience audience,
      TokenSettings settings,
      SigningKeys.Key key,
      Instant now,
      Duration lifetime) {
    List<Role> roles = account.rolesFor(audience);
    if (roles.isEmpty()) {
      throw new IllegalArgumentException("the account has no role for " + audience.id());
    }
    if (lifetime.toSeconds() < 1) {
      throw new IllegalArgumentException("the lifetime must be at least one second");
    }
    String org = account.organisation(settings.stackOrg());
    long iat = now.getEpochSecond();
    Map<String, JsonValue> claims = new LinkedHashMap<>();
    claims.put("iss", new JsonString(settings.issuer()));
    claims.put("aud", new JsonString(settings.audience(audience)));
    claims.put("sub", new JsonString(audience == Audience.OVA ? account.id() : org));
    claims.put(
        "roles",
        new JsonArray(roles.stream().map(r -> (JsonValue) new JsonString(r.id())).toList()));
    claims.put("iat", new JsonNumber(Long.toString(iat)));
    claims.put("exp", new JsonNumber(Long.toString(iat + lifetime.toSeconds())));
    if (audience == Audience.OVA) {
      claims.put("org", new JsonString(org));
    }
    String label = account.label();
    if (audience == Audience.OFC && label != null) {
      claims.put("label", new JsonString(label));
    }
    Map<String, JsonValue> header = new LinkedHashMap<>();
    header.put("alg", new JsonString("ES256"));
    header.put("kid", new JsonString(key.kid()));
    header.put("typ", new JsonString("JWT"));
    String signingInput =
        BASE64URL.encodeToString(Jwk.write(new JsonObject(header)))
            + "."
            + BASE64URL.encodeToString(Jwk.write(new JsonObject(claims)));
    byte[] signature = key.signer().sign(signingInput.getBytes(StandardCharsets.US_ASCII));
    return signingInput + "." + BASE64URL.encodeToString(signature);
  }
}
