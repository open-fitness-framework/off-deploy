package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.deploy.token.internal.HealthComponent;
import org.openfitnessframework.off.deploy.token.internal.HealthComponent.Outcome;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class HealthEndpointTest {

  private static final String TOKEN = "test-health-token";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @TempDir Path folder;

  private final HttpClient client = HttpClient.newHttpClient();
  private final List<TokenServer> servers = new ArrayList<>();
  private TokenServerSettings settings;
  private Path tokenFile;

  @BeforeEach
  void files() throws Exception {
    settings = TokenServerSettings.of(Map.of(), folder).withPort(0);
    TestFiles.rotate(settings.keysFile(), TestFiles.seededRandom("health"));
    TestFiles.emptyAccounts(settings);
    tokenFile = Files.writeString(folder.resolve("health-token"), TOKEN + "\n");
  }

  @AfterEach
  void stop() {
    servers.forEach(TokenServer::close);
    client.close();
  }

  private HealthSettings health(Map<String, String> environment) throws SettingsException {
    Map<String, String> all = new java.util.HashMap<>(environment);
    all.putIfAbsent("HEALTH_TOKEN_FILE", tokenFile.toString());
    return HealthSettings.of(all);
  }

  private TokenServer start(HealthSettings health) throws SettingsException {
    TokenServer server = TokenServer.start(settings, TestFiles.TOKENS, health);
    servers.add(server);
    return server;
  }

  private TokenServer start(HealthSettings health, List<HealthComponent> components)
      throws SettingsException {
    TokenServer server =
        TokenServer.start(
            settings, TestFiles.TOKENS, health, components, java.time.Clock.systemUTC());
    servers.add(server);
    return server;
  }

  private HttpResponse<String> get(TokenServer server, String path, @Nullable String authorization)
      throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + path));
    if (authorization != null) {
      request.header("Authorization", authorization);
    }
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void withoutTheRightTokenTheAnswerIs401WithoutDetails() throws Exception {
    TokenServer server = start(health(Map.of()));

    for (String authorization :
        new String[] {null, "Bearer wrong", "Basic " + TOKEN, TOKEN, "Bearer "}) {
      HttpResponse<String> response = get(server, "/health", authorization);

      assertThat(response.statusCode()).as(String.valueOf(authorization)).isEqualTo(401);
      assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
      assertThat(response.body())
          .isEqualTo("{\"type\":\"about:blank\",\"title\":\"Unauthorized\",\"status\":401}")
          .doesNotContain("signing-key", "accounts", "jwks", TOKEN);
    }
  }

  @Test
  void withoutATokenFileHealthIsAlways401ButTheServerRuns() throws Exception {
    TokenServer server = start(HealthSettings.none());

    assertThat(get(server, "/health", "Bearer " + TOKEN).statusCode()).isEqualTo(401);
    assertThat(get(server, "/health", "Bearer ").statusCode()).isEqualTo(401);
    assertThat(get(server, "/livez", null).statusCode()).isEqualTo(200);
    assertThat(get(server, "/readyz", null).statusCode()).isEqualTo(200);
  }

  @Test
  void withTheTokenEveryComponentIsReported() throws Exception {
    TokenServer server =
        start(
            health(
                Map.of(
                    "APP_VERSION", "1.2.3",
                    "GIT_COMMIT", "0123456789abcdef0123456789abcdef01234567")));

    HttpResponse<String> response = get(server, "/health", "Bearer " + TOKEN);

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/json"));
    assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
    JsonNode body = JSON.readTree(response.body());
    assertThat(body.propertyNames()).containsExactly("status", "version", "commit", "checks");
    assertThat(body.get("status").asString()).isEqualTo("degraded");
    assertThat(body.get("version").asString()).isEqualTo("1.2.3");
    assertThat(body.get("commit").asString()).isEqualTo("0123456789abcdef0123456789abcdef01234567");
    JsonNode checks = body.get("checks");
    assertThat(checks.propertyNames()).containsExactly("signing-key", "accounts", "jwks-published");
    for (String name : List.of("signing-key", "accounts")) {
      assertThat(checks.get(name).propertyNames())
          .containsExactly("status", "critical", "latencyMs");
      assertThat(checks.get(name).get("status").asString()).isEqualTo("up");
      assertThat(checks.get(name).get("critical").asBoolean()).isTrue();
      assertThat(checks.get(name).get("latencyMs").asLong()).isNotNegative();
    }
    JsonNode published = checks.get("jwks-published");
    assertThat(published.propertyNames()).containsExactly("status", "critical", "error");
    assertThat(published.get("status").asString()).isEqualTo("down");
    assertThat(published.get("critical").asBoolean()).isFalse();
    assertThat(published.get("error").asString()).isEqualTo("not configured");
  }

  @Test
  void aCriticalComponentDownIsDownWith503() throws Exception {
    TokenServer server = start(health(Map.of()));
    Files.writeString(settings.accountsFile(), "accounts: [");

    HttpResponse<String> response = get(server, "/health", "Bearer " + TOKEN);

    assertThat(response.statusCode()).isEqualTo(503);
    JsonNode body = JSON.readTree(response.body());
    assertThat(body.get("status").asString()).isEqualTo("down");
    assertThat(body.get("checks").get("accounts").get("error").asString())
        .isEqualTo("accounts not loadable");
    assertThat(body.get("checks").get("signing-key").get("status").asString()).isEqualTo("up");
    assertThat(response.body()).doesNotContain(folder.toString());

    HttpResponse<String> readyz = get(server, "/readyz", null);
    assertThat(readyz.statusCode()).isEqualTo(503);
    assertThat(readyz.body()).isEqualTo("not ready");
    assertThat(get(server, "/livez", null).statusCode()).isEqualTo(200);
  }

  @Test
  void aMissingSigningKeyIsReportedWithoutDetails() throws Exception {
    Files.delete(settings.keysFile());
    TokenServer server = start(health(Map.of()));

    HttpResponse<String> response = get(server, "/health", "Bearer " + TOKEN);

    assertThat(response.statusCode()).isEqualTo(503);
    JsonNode checks = JSON.readTree(response.body()).get("checks");
    assertThat(checks.get("signing-key").get("error").asString()).isEqualTo("key not loadable");
    assertThat(checks.get("jwks-published").get("error").asString()).isEqualTo("not configured");
  }

  @Test
  void thePublishedJwksIsComparedWithTheOwnKeys() throws Exception {
    try (TestTls tls = TestTls.start(Files.createDirectory(folder.resolve("tls")))) {
      tls.answer(
          "/.well-known/jwks.json",
          TestTls.Answer.ok(SigningKeys.read(settings.keysFile()).jwksText()));
      TokenServer server =
          start(
              health(
                  Map.of(
                      "OFF_DEPLOY_PUBLIC_JWKS_URL", tls.url("/.well-known/jwks.json"),
                      "OFF_DEPLOY_CA_FILE", tls.caFile().toString())));

      HttpResponse<String> response = get(server, "/health", "Bearer " + TOKEN);

      assertThat(response.statusCode()).isEqualTo(200);
      JsonNode body = JSON.readTree(response.body());
      assertThat(body.get("status").asString()).isEqualTo("up");
      assertThat(body.get("checks").get("jwks-published").get("status").asString()).isEqualTo("up");
    }
  }

  @Test
  void ownKeysThatDoNotLoadAlsoFailJwksPublished() throws Exception {
    try (TestTls tls = TestTls.start(Files.createDirectory(folder.resolve("tls")))) {
      Files.delete(settings.keysFile());
      TokenServer server =
          start(
              health(
                  Map.of(
                      "OFF_DEPLOY_PUBLIC_JWKS_URL", tls.url("/.well-known/jwks.json"),
                      "OFF_DEPLOY_CA_FILE", tls.caFile().toString())));

      JsonNode checks =
          JSON.readTree(get(server, "/health", "Bearer " + TOKEN).body()).get("checks");

      assertThat(checks.get("jwks-published").get("error").asString())
          .isEqualTo("own keys not loadable");
    }
  }

  @Test
  void aComponentThatDoesNotRespondIsATimeoutWithinFiveSeconds() throws Exception {
    CountDownLatch never = new CountDownLatch(1);
    HealthComponent.Probe hanging =
        () -> {
          try {
            never.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          return Outcome.UP;
        };
    TokenServer server =
        start(
            health(Map.of()),
            List.of(
                new HealthComponent("signing-key", true, hanging),
                new HealthComponent("accounts", true, () -> Outcome.UP),
                new HealthComponent("jwks-published", false, hanging)));

    long start = System.nanoTime();
    HttpResponse<String> health = get(server, "/health", "Bearer " + TOKEN);
    long healthMs = (System.nanoTime() - start) / 1_000_000;
    start = System.nanoTime();
    HttpResponse<String> readyz = get(server, "/readyz", null);
    long readyzMs = (System.nanoTime() - start) / 1_000_000;

    assertThat(health.statusCode()).isEqualTo(503);
    JsonNode checks = JSON.readTree(health.body()).get("checks");
    assertThat(checks.get("signing-key").get("error").asString()).isEqualTo("timeout");
    assertThat(checks.get("jwks-published").get("error").asString()).isEqualTo("timeout");
    assertThat(checks.get("accounts").get("status").asString()).isEqualTo("up");
    assertThat(readyz.statusCode()).isEqualTo(503);
    // AC-6: down after at most 3 s, the endpoint answers within at most 5 s
    assertThat(healthMs).isBetween(2_900L, 5_000L);
    assertThat(readyzMs).isLessThan(5_000L);
  }

  @Test
  void aNamedTokenFileMustHoldAToken() throws Exception {
    Files.writeString(tokenFile, " \n");
    assertThatThrownBy(() -> start(health(Map.of())))
        .isInstanceOfSatisfying(
            SettingsException.class,
            e -> {
              assertThat(e.code()).isEqualTo("HEALTH_TOKEN_FILE_INVALID");
              assertThat(e.getMessage()).contains("is empty").contains("HEALTH_TOKEN_FILE");
            });

    Files.delete(tokenFile);
    assertThatThrownBy(() -> start(health(Map.of())))
        .isInstanceOfSatisfying(
            SettingsException.class,
            e -> {
              assertThat(e.code()).isEqualTo("HEALTH_TOKEN_FILE_INVALID");
              assertThat(e.getMessage()).contains("cannot be read");
            });
  }

  @Test
  void neitherTheTokenNorKeyMaterialReachesTheLog() throws Exception {
    try (LogCapture log = new LogCapture()) {
      TokenServer server = start(health(Map.of()));
      get(server, "/health", "Bearer " + TOKEN);
      get(server, "/health", "Bearer wrong-token-value");
      Files.writeString(settings.accountsFile(), "accounts: [");
      Files.writeString(settings.keysFile(), "{\"keys\":[]}");
      Thread.sleep(2_100);
      HttpResponse<String> down = get(server, "/health", "Bearer " + TOKEN);
      get(server, "/readyz", null);

      String text = log.text();
      assertThat(down.statusCode()).isEqualTo(503);
      assertThat(text).contains("health component accounts is down");
      assertThat(text).contains("health component signing-key is down");
      assertThat(text).doesNotContain(TOKEN, "wrong-token-value", "\"d\"");
      assertThat(down.body()).doesNotContain(TOKEN, "\"d\"", "\"x\"");
    }
  }
}
