package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** POST /token of the token server at {@code BASE_URL}, checked like a service would (PROJ-4). */
class TokenEndpointIT {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static HttpClient client = HttpClient.newHttpClient();
  private static String baseUrl = "";

  @BeforeAll
  static void baseUrl() {
    baseUrl = TestClients.baseUrl();
    client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  }

  @AfterAll
  static void close() {
    client.close();
  }

  private static HttpResponse<String> send(HttpRequest request) throws Exception {
    return client.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private record Token(JsonNode header, JsonNode claims) {}

  /** Verifies the signature against the published JWKS and returns header and claims. */
  private static Token verified(String token) throws Exception {
    JWKSet jwks =
        JWKSet.parse(
            send(HttpRequest.newBuilder(URI.create(baseUrl + "/.well-known/jwks.json")).build())
                .body());
    JWSObject jws = JWSObject.parse(token);
    ECKey key = (ECKey) jwks.getKeyByKeyId(jws.getHeader().getKeyID());
    assertThat(key).as("the signing key is published").isNotNull();
    assertThat(jws.verify(new ECDSAVerifier(key))).isTrue();
    assertThat(jws.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.ES256);
    String[] parts = token.split("\\.", -1);
    Base64.Decoder decoder = Base64.getUrlDecoder();
    return new Token(
        JSON.readTree(decoder.decode(parts[0])), JSON.readTree(decoder.decode(parts[1])));
  }

  @Test
  void clientGetsAVerifiableTokenForOneService() throws Exception {
    String id = TestClients.id(1);
    long before = Instant.now().getEpochSecond();

    HttpResponse<String> response =
        send(TestClients.tokenRequest(baseUrl, id, TestClients.secret(id), TestClients.OVA));

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
    JsonNode body = JSON.readTree(response.body());
    assertThat(body.get("token_type").asString()).isEqualTo("Bearer");
    assertThat(body.get("expires_in").asLong()).isEqualTo(900);
    Token token = verified(body.get("access_token").asString());
    JsonNode header = token.header();
    assertThat(header.propertyNames()).containsExactlyInAnyOrder("alg", "kid", "typ");
    assertThat(header.get("typ").asString()).isEqualTo("JWT");
    JsonNode claims = token.claims();
    assertThat(claims.get("iss").asString()).isEqualTo(TestClients.ISSUER);
    assertThat(claims.get("aud").isString()).as("aud is one string").isTrue();
    assertThat(claims.get("aud").asString()).isEqualTo(TestClients.OVA_AUDIENCE);
    assertThat(claims.get("sub").asString()).isEqualTo(id);
    assertThat(claims.get("org").asString()).isEqualTo("e2e-org");
    assertThat(claims.get("roles").get(0).asString()).isEqualTo("ova:evaluate");
    assertThat(claims.get("roles").size()).isEqualTo(1);
    long iat = claims.get("iat").asLong();
    assertThat(iat).isBetween(before - 5, Instant.now().getEpochSecond() + 5);
    assertThat(claims.get("exp").asLong() - iat).isEqualTo(900);
  }

  @Test
  void basicAuthenticationWorksAndPublisherGetsItsLabel() throws Exception {
    String id = TestClients.id(2);
    String basic =
        URLEncoder.encode(id, StandardCharsets.UTF_8)
            + ":"
            + URLEncoder.encode(TestClients.secret(id), StandardCharsets.UTF_8);
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(baseUrl + "/token"))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header(
                "Authorization",
                "Basic "
                    + Base64.getEncoder().encodeToString(basic.getBytes(StandardCharsets.UTF_8)))
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    TestClients.form(
                        "grant_type", "client_credentials", "audience", TestClients.OFC)))
            .build();

    HttpResponse<String> response = send(request);

    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode claims =
        verified(JSON.readTree(response.body()).get("access_token").asString()).claims();
    assertThat(claims.get("sub").asString())
        .as("OFC tokens name the organisation")
        .isEqualTo("local");
    assertThat(claims.get("aud").asString()).isEqualTo(TestClients.OFC_AUDIENCE);
    assertThat(claims.get("label").asString()).isEqualTo("E2E Publisher");
    assertThat(claims.get("roles").get(0).asString()).isEqualTo("ofc:publish");
    assertThat(claims.has("org")).isFalse();
  }

  @Test
  void wrongSecretAndRemovedClientAreRefusedAlike() throws Exception {
    String id = TestClients.id(3);
    HttpResponse<String> wrong =
        send(
            TestClients.tokenRequest(
                baseUrl, id, TestClients.secret(TestClients.id(4)), TestClients.OFE));
    HttpResponse<String> removed =
        send(
            TestClients.tokenRequest(
                baseUrl, "e2e-removed", TestClients.secret("e2e-removed"), TestClients.OFE));

    for (HttpResponse<String> response : java.util.List.of(wrong, removed)) {
      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Basic");
      assertThat(JSON.readTree(response.body()).get("error").asString())
          .isEqualTo("invalid_client");
    }
    assertThat(removed.body()).isEqualTo(wrong.body());
  }

  @Test
  void otherGrantsAndMissingRolesAreRefused() throws Exception {
    String id = TestClients.id(5);
    HttpResponse<String> grant =
        send(
            TestClients.post(
                baseUrl,
                TestClients.form(
                    "grant_type",
                    "password",
                    "client_id",
                    id,
                    "client_secret",
                    TestClients.secret(id),
                    "audience",
                    TestClients.OFE)));
    HttpResponse<String> scope =
        send(TestClients.tokenRequest(baseUrl, id, TestClients.secret(id), TestClients.OVA));

    assertThat(grant.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(grant.body()).get("error").asString())
        .isEqualTo("unsupported_grant_type");
    assertThat(scope.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(scope.body()).get("error").asString()).isEqualTo("invalid_scope");
  }
}
