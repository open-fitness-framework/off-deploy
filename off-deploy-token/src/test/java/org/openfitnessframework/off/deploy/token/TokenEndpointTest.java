package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code POST /token} through HTTP, with the token checked like a service checks it. */
class TokenEndpointTest {

  private static final Instant T0 = Instant.parse("2026-12-11T10:00:00Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String HEALTH_TOKEN = "test-health-token-for-the-endpoint-test";

  @TempDir Path folder;

  private final HttpClient client = HttpClient.newHttpClient();
  private final TestClock clock = new TestClock(T0);
  private TokenServerSettings settings;
  private TokenServer server;
  private String acmeSecret = "";
  private String publisherSecret = "";
  private String removedSecret = "";

  @BeforeEach
  void start() throws Exception {
    settings = TokenServerSettings.of(Map.of(), folder).withPort(0);
    Files.createDirectories(settings.keysFile().getParent());
    Files.write(settings.keysFile(), SigningKeys.newKeyFile(TestFiles.seededRandom("keys"), T0));
    acmeSecret = ClientSecrets.newSecret(TestFiles.seededRandom("acme"));
    publisherSecret = ClientSecrets.newSecret(TestFiles.seededRandom("publisher"));
    removedSecret = ClientSecrets.newSecret(TestFiles.seededRandom("removed"));
    Files.writeString(
        settings.accountsFile(),
        """
        accounts:
          - id: ci-acme
            org: acme
            roles: [ofe:submit, ova:evaluate]
          - id: publisher
            roles: [ofc:publish]
            label: Acme Data
          - id: old
            roles: [ofe:submit]
            removed: true
        """);
    Files.write(
        settings.clientSecretsFile(),
        ClientSecrets.parse(ClientSecrets.EMPTY.getBytes(StandardCharsets.UTF_8), "x")
            .withSecret("ci-acme", acmeSecret)
            .withSecret("publisher", publisherSecret)
            .content());
    Path healthToken = Files.writeString(folder.resolve("health-token"), HEALTH_TOKEN);
    server =
        TokenServer.start(
            settings,
            TestFiles.TOKENS,
            HealthSettings.of(Map.of("HEALTH_TOKEN_FILE", healthToken.toString())),
            null,
            clock);
  }

  @AfterEach
  void stop() {
    server.close();
    client.close();
  }

  private URI uri(String path) {
    return URI.create("http://localhost:" + server.port() + path);
  }

  private static String form(String... pairs) {
    StringBuilder body = new StringBuilder();
    for (int i = 0; i < pairs.length; i += 2) {
      if (body.length() > 0) {
        body.append('&');
      }
      body.append(URLEncoder.encode(pairs[i], StandardCharsets.UTF_8))
          .append('=')
          .append(URLEncoder.encode(pairs[i + 1], StandardCharsets.UTF_8));
    }
    return body.toString();
  }

  private HttpResponse<String> post(String body, @Nullable String authorization, String type)
      throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(uri("/token"))
            .header("Content-Type", type)
            .POST(HttpRequest.BodyPublishers.ofString(body));
    if (authorization != null) {
      request.header("Authorization", authorization);
    }
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> post(String body) throws Exception {
    return post(body, null, "application/x-www-form-urlencoded");
  }

  private HttpResponse<String> token(String id, String secret, String audience) throws Exception {
    return post(
        form(
            "grant_type", "client_credentials",
            "audience", audience,
            "client_id", id,
            "client_secret", secret));
  }

  private HttpResponse<String> get(String path) throws Exception {
    return client.send(
        HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
  }

  private static String basic(String id, String secret) {
    return "Basic "
        + Base64.getEncoder().encodeToString((id + ":" + secret).getBytes(StandardCharsets.UTF_8));
  }

  private JWTClaimsSet verify(HttpResponse<String> response, String audience) throws Exception {
    String token = JSON.readTree(response.body()).get("access_token").asString();
    return TokensTest.verify(token, get(TokenServer.JWKS_PATH).body(), audience, clock.instant());
  }

  private static String kid(HttpResponse<String> response) throws Exception {
    return SignedJWT.parse(JSON.readTree(response.body()).get("access_token").asString())
        .getHeader()
        .getKeyID();
  }

  private static JsonNode body(HttpResponse<String> response) {
    return JSON.readTree(response.body());
  }

  // AC-9, AC-10

  @Test
  void clientCredentialsInTheBodyGiveAFifteenMinuteToken() throws Exception {
    HttpResponse<String> response = token("ci-acme", acmeSecret, "ofe");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(t -> assertThat(t).startsWith("application/json"));
    JsonNode body = body(response);
    assertThat(body.propertyNames()).containsExactly("access_token", "token_type", "expires_in");
    assertThat(body.get("token_type").asString()).isEqualTo("Bearer");
    assertThat(body.get("expires_in").asInt()).isEqualTo(900);
    JWTClaimsSet claims = verify(response, "https://ofe.example.org/");
    assertThat(claims.getSubject()).isEqualTo("acme");
    assertThat(claims.getStringListClaim("roles")).containsExactly("ofe:submit");
    assertThat(claims.getExpirationTime().toInstant()).isEqualTo(T0.plusSeconds(900));
  }

  @Test
  void clientCredentialsWithHttpBasicWork() throws Exception {
    HttpResponse<String> response =
        post(
            form("grant_type", "client_credentials", "audience", "ova", "client_id", "ci-acme"),
            basic("ci-acme", acmeSecret),
            "application/x-www-form-urlencoded; charset=UTF-8");

    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JWTClaimsSet claims = verify(response, "https://ova.example.org/");
    assertThat(claims.getSubject()).isEqualTo("ci-acme");
    assertThat(claims.getStringClaim("org")).isEqualTo("acme");
    assertThat(claims.getStringListClaim("roles")).containsExactly("ova:evaluate");
  }

  @Test
  void ofcTokenCarriesTheLabelAndTheStackOrganisation() throws Exception {
    JWTClaimsSet claims =
        verify(token("publisher", publisherSecret, "ofc"), "https://ofc.example.org/");

    assertThat(claims.getSubject()).isEqualTo("example.org");
    assertThat(claims.getStringClaim("label")).isEqualTo("Acme Data");
  }

  // AC-12, AC-23

  @Test
  void wrongSecretUnknownAndRemovedClientsGetTheSame401() throws Exception {
    try (LogCapture log = new LogCapture()) {
      List<HttpResponse<String>> refused =
          List.of(
              token("ci-acme", publisherSecret, "ofe"),
              token("nobody", acmeSecret, "ofe"),
              token("old", removedSecret, "ofe"),
              post(
                  form("grant_type", "client_credentials", "audience", "ofe"),
                  basic("ci-acme", "wrong"),
                  "application/x-www-form-urlencoded"));

      for (HttpResponse<String> response : refused) {
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Basic");
        assertThat(response.body()).isEqualTo(refused.get(0).body()).contains("invalid_client");
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
      }
      String text = log.text();
      String requestId = refused.get(1).headers().firstValue("X-Request-Id").orElseThrow();
      assertThat(text)
          .contains("event=client_refused client_id=ci-acme request_id=")
          .contains("client_id=nobody request_id=" + requestId + " reason=unknown_client")
          .contains("client_id=old request_id=")
          .contains("reason=wrong_secret")
          .contains("reason=removed_client")
          .doesNotContain(acmeSecret)
          .doesNotContain(publisherSecret)
          .doesNotContain(removedSecret);
      HttpResponse<String> ok = token("ci-acme", acmeSecret, "ofe");
      String jwt = body(ok).get("access_token").asString();
      assertThat(log.text()).contains("event=token_issued client_id=ci-acme").doesNotContain(jwt);
    }
  }

  @Test
  void missingCredentialsAndBrokenAuthorizationAreInvalidClient() throws Exception {
    try (LogCapture log = new LogCapture()) {
      assertThat(post(form("grant_type", "client_credentials", "audience", "ofe")).statusCode())
          .isEqualTo(401);
      assertThat(
              post(
                      form(
                          "grant_type",
                          "client_credentials",
                          "audience",
                          "ofe",
                          "client_id",
                          "A B"),
                      null,
                      "application/x-www-form-urlencoded")
                  .statusCode())
          .isEqualTo(401);
      for (String header :
          List.of(
              "Bearer abc",
              "Basic %%%",
              "Basic "
                  + Base64.getEncoder()
                      .encodeToString("no-colon".getBytes(StandardCharsets.UTF_8)))) {
        HttpResponse<String> response =
            post(
                form("grant_type", "client_credentials", "audience", "ofe"),
                header,
                "application/x-www-form-urlencoded");
        assertThat(response.statusCode()).as(header).isEqualTo(401);
      }
      assertThat(log.text()).contains("(not a valid client id)").doesNotContain("A B");
    }
  }

  // AC-13

  @Test
  void grantTypeAudienceAndScopeErrors() throws Exception {
    HttpResponse<String> noGrant =
        post(form("audience", "ofe", "client_id", "ci-acme", "client_secret", acmeSecret));
    HttpResponse<String> otherGrant =
        post(
            form(
                "grant_type", "password",
                "audience", "ofe",
                "client_id", "ci-acme",
                "client_secret", acmeSecret));
    HttpResponse<String> noAudience =
        post(
            form(
                "grant_type", "client_credentials",
                "client_id", "ci-acme",
                "client_secret", acmeSecret));
    HttpResponse<String> unknownAudience = token("ci-acme", acmeSecret, "OFE");
    HttpResponse<String> noRole = token("ci-acme", acmeSecret, "ofc");

    assertThat(noGrant.statusCode()).isEqualTo(400);
    assertThat(body(noGrant).get("error").asString()).isEqualTo("unsupported_grant_type");
    assertThat(body(otherGrant).get("error").asString()).isEqualTo("unsupported_grant_type");
    assertThat(noAudience.statusCode()).isEqualTo(400);
    assertThat(body(noAudience).get("error").asString()).isEqualTo("invalid_request");
    assertThat(body(unknownAudience).get("error").asString()).isEqualTo("invalid_request");
    assertThat(noRole.statusCode()).isEqualTo(400);
    assertThat(body(noRole).get("error").asString()).isEqualTo("invalid_scope");
  }

  // EC-4, EC-6, repeated parameters

  @Test
  void malformedRequestsAreInvalidRequest() throws Exception {
    String valid =
        form(
            "grant_type", "client_credentials",
            "audience", "ofe",
            "client_id", "ci-acme",
            "client_secret", acmeSecret);
    HttpResponse<String> large = post(valid + "&pad=" + "x".repeat(8 * 1024));
    HttpResponse<String> json = post("{}", null, "application/json");
    HttpResponse<String> noType =
        client.send(
            HttpRequest.newBuilder(uri("/token"))
                .POST(HttpRequest.BodyPublishers.ofString(valid))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    HttpResponse<String> repeated = post(valid + "&audience=ova");
    HttpResponse<String> undecodable = post(valid + "&x=%zz");
    HttpResponse<String> otherClient =
        post(
            form("grant_type", "client_credentials", "audience", "ofe", "client_id", "publisher"),
            basic("ci-acme", acmeSecret),
            "application/x-www-form-urlencoded");
    HttpResponse<String> twoSecrets =
        post(
            form(
                "grant_type", "client_credentials",
                "audience", "ofe",
                "client_secret", acmeSecret),
            basic("ci-acme", acmeSecret),
            "application/x-www-form-urlencoded");

    assertThat(large.statusCode()).isEqualTo(413);
    assertThat(body(large).get("error").asString()).isEqualTo("invalid_request");
    for (HttpResponse<String> response :
        List.of(json, noType, repeated, undecodable, otherClient, twoSecrets)) {
      assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
      assertThat(body(response).get("error").asString()).isEqualTo("invalid_request");
    }
    assertThat(post("&&" + valid).statusCode()).isEqualTo(200);
  }

  @Test
  void aLargeChunkedBodyIsRefusedToo() throws Exception {
    byte[] large = new byte[9 * 1024];
    java.util.Arrays.fill(large, (byte) 'a');
    HttpResponse<String> response =
        client.send(
            HttpRequest.newBuilder(uri("/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(
                    HttpRequest.BodyPublishers.ofInputStream(
                        () -> new java.io.ByteArrayInputStream(large)))
                .build(),
            HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(413);
  }

  // EC-5

  @Test
  void otherMethodsAreNotAllowed() throws Exception {
    for (String method : List.of("GET", "PUT", "PATCH", "DELETE")) {
      HttpResponse<String> response =
          client.send(
              HttpRequest.newBuilder(uri("/token"))
                  .method(method, HttpRequest.BodyPublishers.noBody())
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).as(method).isEqualTo(405);
      assertThat(response.headers().firstValue("Allow")).hasValue("POST");
    }
  }

  @Test
  void requestIdsAreTakenOverOrGenerated() throws Exception {
    HttpResponse<String> given =
        client.send(
            HttpRequest.newBuilder(uri("/livez")).header("X-Request-Id", "abc.DEF_1-2").build(),
            HttpResponse.BodyHandlers.ofString());
    HttpResponse<String> invalid =
        client.send(
            HttpRequest.newBuilder(uri("/livez")).header("X-Request-Id", "a b").build(),
            HttpResponse.BodyHandlers.ofString());

    assertThat(given.headers().firstValue("X-Request-Id")).hasValue("abc.DEF_1-2");
    assertThat(invalid.headers().firstValue("X-Request-Id"))
        .hasValueSatisfying(id -> assertThat(id).hasSize(36));
  }

  // AC-5, AC-8

  @Test
  void changedFilesApplyOnTheNextRequest() throws Exception {
    assertThat(token("ci-acme", acmeSecret, "ofe").statusCode()).isEqualTo(200);
    String fresh = ClientSecrets.newSecret(TestFiles.seededRandom("fresh"));
    Files.write(
        settings.clientSecretsFile(),
        ClientSecrets.read(settings.clientSecretsFile()).withSecret("ci-acme", fresh).content());

    assertThat(token("ci-acme", acmeSecret, "ofe").statusCode()).isEqualTo(401);
    assertThat(token("ci-acme", fresh, "ofe").statusCode()).isEqualTo(200);

    Files.writeString(
        settings.accountsFile(),
        Files.readString(settings.accountsFile()).replace("org: acme", "org: beta"));
    assertThat(verify(token("ci-acme", fresh, "ofe"), "https://ofe.example.org/").getSubject())
        .isEqualTo("beta");
  }

  // EC-3

  @Test
  void anInvalidFileStopsTokensUntilItIsValidAgain() throws Exception {
    String accounts = Files.readString(settings.accountsFile());
    Files.writeString(settings.accountsFile(), accounts + "  - id: [\n");

    HttpResponse<String> response = token("ci-acme", acmeSecret, "ofe");
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(t -> assertThat(t).startsWith("application/problem+json"));
    assertThat(response.body()).doesNotContain(folder.toString());
    assertThat(get("/readyz").statusCode()).isEqualTo(503);

    Files.writeString(settings.accountsFile(), accounts);
    assertThat(token("ci-acme", acmeSecret, "ofe").statusCode()).isEqualTo(200);
  }

  // AC-21

  @Test
  void accountsAndSecretsThatDifferAreReported() throws Exception {
    Files.write(
        settings.clientSecretsFile(),
        ClientSecrets.read(settings.clientSecretsFile()).without("publisher").content());

    try (LogCapture log = new LogCapture()) {
      HttpResponse<String> health =
          client.send(
              HttpRequest.newBuilder(uri("/health"))
                  .header("Authorization", "Bearer " + HEALTH_TOKEN)
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(health.statusCode()).isEqualTo(503);
      JsonNode accounts = body(health).get("checks").get("accounts");
      assertThat(accounts.get("status").asString()).isEqualTo("down");
      assertThat(accounts.get("error").asString()).isEqualTo(TokenServer.ACCOUNTS_DIFFER);
      assertThat(get("/readyz").statusCode()).isEqualTo(503);
      assertThat(log.text()).contains("accounts and secrets differ").contains("publisher");
    }
    assertThat(token("ci-acme", acmeSecret, "ofe").statusCode()).isEqualTo(200);
    assertThat(token("publisher", publisherSecret, "ofc").statusCode()).isEqualTo(401);
  }

  // AC-16, AC-17, EC-1

  @Test
  void theNextKeySignsTenMinutesAfterTheRotationWithoutRestart() throws Exception {
    String first = kid(token("ci-acme", acmeSecret, "ofe"));
    clock.advance(Duration.ofHours(1));
    SigningKeys.Rotation rotation =
        SigningKeys.read(settings.keysFile())
            .rotate(clock.instant(), TestFiles.seededRandom("next"));
    Files.write(settings.keysFile(), rotation.keys().content());
    String next = java.util.Objects.requireNonNull(rotation.added()).kid();

    assertThat(get(TokenServer.JWKS_PATH).body()).contains(first).contains(next);
    assertThat(kid(token("ci-acme", acmeSecret, "ofe"))).isEqualTo(first);
    clock.advance(Duration.ofMinutes(10).minusSeconds(1));
    assertThat(kid(token("ci-acme", acmeSecret, "ofe"))).isEqualTo(first);
    clock.advance(Duration.ofSeconds(1));
    HttpResponse<String> after = token("ci-acme", acmeSecret, "ofe");
    assertThat(kid(after)).isEqualTo(next);
    assertThat(verify(after, "https://ofe.example.org/").getSubject()).isEqualTo("acme");
    assertThat(get(TokenServer.JWKS_PATH).body()).contains(first);

    clock.advance(Duration.ofMinutes(-5));
    assertThat(kid(token("ci-acme", acmeSecret, "ofe")))
        .as("a clock that went back never brings back the older key")
        .isEqualTo(next);
  }
}
