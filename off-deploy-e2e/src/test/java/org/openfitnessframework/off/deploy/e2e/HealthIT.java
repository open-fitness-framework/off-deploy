package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end tests of {@code /livez}, {@code /readyz} and {@code /health} (PROJ-3) against the test
 * environment of {@code deploy/compose.test.yml}:
 *
 * <ul>
 *   <li>{@code BASE_URL}: the token server with valid files; {@code jwks-published} is not
 *       configured there, so it is a failed non-critical component;
 *   <li>{@code BROKEN_BASE_URL} (default {@code http://localhost:8081}): the same image with an
 *       {@code accounts.yaml} that does not parse, a failed critical component.
 * </ul>
 *
 * <p>The health token is the recognisable test value of the test environment ({@code
 * E2E_HEALTH_TOKEN} overrides it). When {@code GITHUB_SHA} is set (in CI, where the image is built
 * with {@code GIT_COMMIT=$GITHUB_SHA}), the reported commit must equal it.
 */
class HealthIT {

  private static final List<String> COMPONENTS =
      List.of("signing-key", "accounts", "jwks-published");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static HttpClient client = HttpClient.newHttpClient();
  private static String baseUrl = "";
  private static String brokenUrl = "";
  private static String token = "";

  @BeforeAll
  static void urls() throws Exception {
    String value = System.getenv("BASE_URL");
    assertThat(value).as("BASE_URL names the token server under test").isNotBlank();
    baseUrl = value.replaceAll("/+$", "");
    brokenUrl = env("BROKEN_BASE_URL", "http://localhost:8081").replaceAll("/+$", "");
    token = env("E2E_HEALTH_TOKEN", "test-health-token");
    client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    // the broken instance never becomes ready, so the pipeline does not wait for it
    for (int attempt = 0; attempt < 60; attempt++) {
      try {
        if (get(brokenUrl, "/livez", null).statusCode() == 200) {
          return;
        }
      } catch (java.io.IOException e) {
        // not up yet
      }
      Thread.sleep(1_000);
    }
  }

  private static String env(String name, String fallback) {
    String value = System.getenv(name);
    return value == null || value.isBlank() ? fallback : value;
  }

  @AfterAll
  static void close() {
    client.close();
  }

  private static HttpResponse<String> get(String base, String path, @Nullable String authorization)
      throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10));
    if (authorization != null) {
      request.header("Authorization", authorization);
    }
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private static void assertNoDetails(String body) {
    assertThat(body).doesNotContain(COMPONENTS.toArray(String[]::new)).doesNotContain(token);
  }

  @Test
  void livezAndReadyzAnswer200WithoutDetails() throws Exception {
    HttpResponse<String> livez = get(baseUrl, "/livez", null);
    HttpResponse<String> readyz = get(baseUrl, "/readyz", null);

    assertThat(livez.statusCode()).isEqualTo(200);
    assertThat(readyz.statusCode()).isEqualTo(200);
    assertNoDetails(livez.body());
    assertNoDetails(readyz.body());
  }

  @Test
  void healthWithoutOrWithAWrongTokenIs401WithoutDetails() throws Exception {
    for (String authorization : new String[] {null, "Bearer wrong-token", "Basic " + token}) {
      HttpResponse<String> response = get(baseUrl, "/health", authorization);

      assertThat(response.statusCode()).as(String.valueOf(authorization)).isEqualTo(401);
      assertNoDetails(response.body());
    }
  }

  @Test
  void healthWithTheTokenReportsEveryComponent() throws Exception {
    HttpResponse<String> response = get(baseUrl, "/health", "Bearer " + token);

    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode body = JSON.readTree(response.body());
    assertThat(body.propertyNames())
        .containsExactlyInAnyOrder("status", "version", "commit", "checks");
    assertThat(body.get("status").asString()).isEqualTo("degraded");
    assertThat(body.get("version").asString()).isNotBlank().isNotEqualTo("development");
    String sha = System.getenv("GITHUB_SHA");
    if (sha != null && !sha.isBlank()) {
      assertThat(body.get("commit").asString()).isEqualTo(sha);
    } else {
      assertThat(body.get("commit").asString()).isNotBlank();
    }
    JsonNode checks = body.get("checks");
    assertThat(checks.propertyNames()).containsExactlyInAnyOrderElementsOf(COMPONENTS);
    for (String name : List.of("signing-key", "accounts")) {
      assertThat(checks.get(name).get("status").asString()).as(name).isEqualTo("up");
      assertThat(checks.get(name).get("critical").asBoolean()).as(name).isTrue();
      assertThat(checks.get(name).get("latencyMs").isIntegralNumber()).as(name).isTrue();
    }
    JsonNode published = checks.get("jwks-published");
    assertThat(published.get("status").asString()).isEqualTo("down");
    assertThat(published.get("critical").asBoolean()).isFalse();
    assertThat(published.get("error").asString()).isEqualTo("not configured");
    assertThat(response.body()).doesNotContain(token).doesNotContain("\"d\"");
  }

  @Test
  void aFailedCriticalComponentMakesReadyz503AndHealthDown() throws Exception {
    assertThat(get(brokenUrl, "/livez", null).statusCode()).isEqualTo(200);
    HttpResponse<String> readyz = get(brokenUrl, "/readyz", null);
    assertThat(readyz.statusCode()).isEqualTo(503);
    assertNoDetails(readyz.body());
    assertThat(get(brokenUrl, "/health", null).statusCode()).isEqualTo(401);

    HttpResponse<String> response = get(brokenUrl, "/health", "Bearer " + token);

    assertThat(response.statusCode()).isEqualTo(503);
    JsonNode body = JSON.readTree(response.body());
    assertThat(body.get("status").asString()).isEqualTo("down");
    JsonNode accounts = body.get("checks").get("accounts");
    assertThat(accounts.get("status").asString()).isEqualTo("down");
    assertThat(accounts.get("critical").asBoolean()).isTrue();
    assertThat(accounts.get("error").asString()).isEqualTo("accounts not loadable");
    assertThat(body.get("checks").get("signing-key").get("status").asString()).isEqualTo("up");
    assertThat(response.body()).doesNotContain("/deployment");
  }
}
