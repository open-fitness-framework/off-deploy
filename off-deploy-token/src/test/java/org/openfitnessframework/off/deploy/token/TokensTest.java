package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Tokens checked with Nimbus JOSE+JWT against the JWKS, as the services check them. */
class TokensTest {

  static final Instant NOW = Instant.parse("2026-12-11T10:00:00Z");

  private final SigningKeys keys = SigningKeys.first(NOW, TestFiles.seededRandom("tokens"));

  /** Verifies a token like a service with the given audience whose clock is at {@code at}. */
  static JWTClaimsSet verify(String token, String jwks, String audience, Instant at)
      throws Exception {
    DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
    processor.setJWSTypeVerifier(new DefaultJOSEObjectTypeVerifier<>(JOSEObjectType.JWT));
    processor.setJWSKeySelector(
        new JWSVerificationKeySelector<>(
            JWSAlgorithm.ES256, new ImmutableJWKSet<>(JWKSet.parse(jwks))));
    processor.setJWTClaimsSetVerifier(
        new DefaultJWTClaimsVerifier<>(
            audience,
            new JWTClaimsSet.Builder().issuer(TestFiles.TOKENS.issuer()).build(),
            Set.of("iss", "aud", "sub", "roles", "iat", "exp")) {
          @Override
          protected Date currentTime() {
            return Date.from(at);
          }
        });
    return processor.process(token, null);
  }

  private String mint(Account account, Audience audience) {
    return Tokens.mint(
        account,
        audience,
        TestFiles.TOKENS,
        keys.signingKey(NOW),
        NOW,
        Tokens.CLIENT_TOKEN_LIFETIME);
  }

  // AC-10

  @Test
  void ofeTokenHasExactlyTheContractsClaims() throws Exception {
    Account account =
        new Account("ci-acme", "acme", List.of(Role.OFE_SUBMIT, Role.OVA_EVALUATE), null, false);
    String token = mint(account, Audience.OFE);

    JWTClaimsSet claims = verify(token, keys.jwksText(), "https://ofe.example.org/", NOW);
    assertThat(claims.getClaims().keySet())
        .containsExactlyInAnyOrder("iss", "aud", "sub", "roles", "iat", "exp");
    assertThat(claims.getIssuer()).isEqualTo("https://auth.example.org/");
    assertThat(claims.getAudience()).containsExactly("https://ofe.example.org/");
    assertThat(SignedJWT.parse(token).getPayload().toString())
        .contains("\"aud\":\"https://ofe.example.org/\"")
        .contains("\"roles\":[\"ofe:submit\"]");
    assertThat(claims.getSubject()).isEqualTo("acme");
    assertThat(claims.getStringListClaim("roles")).containsExactly("ofe:submit");
    assertThat(claims.getIssueTime().toInstant()).isEqualTo(NOW);
    assertThat(claims.getExpirationTime().toInstant()).isEqualTo(NOW.plusSeconds(900));
    SignedJWT jwt = SignedJWT.parse(token);
    assertThat(jwt.getHeader().toJSONObject().keySet())
        .containsExactlyInAnyOrder("alg", "kid", "typ");
    assertThat(jwt.getHeader().getKeyID()).isEqualTo(keys.signingKey(NOW).kid());
    assertThat(jwt.getHeader().getType()).isEqualTo(JOSEObjectType.JWT);
  }

  @Test
  void ovaTokenNamesTheAccountAndItsOrganisation() throws Exception {
    Account account =
        new Account(
            "ci-acme",
            null,
            List.of(Role.OVA_POLICY_ADMIN, Role.OFE_SUBMIT, Role.OVA_EVALUATE),
            null,
            false);

    JWTClaimsSet claims =
        verify(mint(account, Audience.OVA), keys.jwksText(), "https://ova.example.org/", NOW);

    assertThat(claims.getClaims().keySet())
        .containsExactlyInAnyOrder("iss", "aud", "sub", "roles", "iat", "exp", "org");
    assertThat(claims.getSubject()).isEqualTo("ci-acme");
    assertThat(claims.getStringClaim("org")).isEqualTo("example.org");
    assertThat(claims.getStringListClaim("roles"))
        .containsExactly("ova:policy-admin", "ova:evaluate");
  }

  @Test
  void ofcTokenCarriesTheLabelOnlyWhenTheAccountHasOne() throws Exception {
    Account labelled =
        new Account(
            "pub", "acme", List.of(Role.OFC_PUBLISH, Role.OVA_EVALUATE), "Acme \"Data\" ü", false);
    Account plain = new Account("pub2", "acme", List.of(Role.OFC_PUBLISH), null, false);

    JWTClaimsSet withLabel =
        verify(mint(labelled, Audience.OFC), keys.jwksText(), "https://ofc.example.org/", NOW);
    JWTClaimsSet without =
        verify(mint(plain, Audience.OFC), keys.jwksText(), "https://ofc.example.org/", NOW);
    JWTClaimsSet ova =
        verify(mint(labelled, Audience.OVA), keys.jwksText(), "https://ova.example.org/", NOW);

    assertThat(withLabel.getStringClaim("label")).isEqualTo("Acme \"Data\" ü");
    assertThat(withLabel.getSubject()).isEqualTo("acme");
    assertThat(without.getClaims()).doesNotContainKey("label");
    assertThat(ova.getClaims()).doesNotContainKey("label");
  }

  // AC-11

  @Test
  void aTokenForOneServiceIsRefusedByAnother() {
    Account account =
        new Account(
            "c", null, List.of(Role.OFE_SUBMIT, Role.OFC_PUBLISH, Role.OVA_EVALUATE), null, false);
    String ofe = mint(account, Audience.OFE);

    for (String other : List.of("https://ofc.example.org/", "https://ova.example.org/")) {
      assertThatThrownBy(() -> verify(ofe, keys.jwksText(), other, NOW))
          .isInstanceOf(BadJOSEException.class)
          .hasMessageContaining("aud claim rejected");
    }
  }

  @Test
  void expiredTokensAndOtherKeysFail() {
    Account account = new Account("c", null, List.of(Role.OFE_SUBMIT), null, false);
    String token = mint(account, Audience.OFE);
    SigningKeys other = SigningKeys.first(NOW, TestFiles.seededRandom("other"));

    assertThatThrownBy(() ->
            verify(
                token,
                keys.jwksText(),
                "https://ofe.example.org/",
                NOW.plus(Duration.ofMinutes(20))))
        .isInstanceOf(BadJOSEException.class);
    assertThatThrownBy(() -> verify(token, other.jwksText(), "https://ofe.example.org/", NOW))
        .isInstanceOf(BadJOSEException.class);
  }

  @Test
  void mintRefusesAnAudienceWithoutRoleAndNoLifetime() {
    Account account = new Account("c", null, List.of(Role.OFE_SUBMIT), null, false);
    SigningKeys.Key key = keys.signingKey(NOW);

    assertThatThrownBy(() ->
            Tokens.mint(account, Audience.OVA, TestFiles.TOKENS, key, NOW, Duration.ofHours(1)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> Tokens.mint(account, Audience.OFE, TestFiles.TOKENS, key, NOW, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
