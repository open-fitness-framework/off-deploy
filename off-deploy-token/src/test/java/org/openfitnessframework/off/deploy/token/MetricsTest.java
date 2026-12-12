package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.deploy.token.internal.TokenMetrics;

/** The token server's /metrics on its management port (PROJ-6, AC-26). */
class MetricsTest {

  @TempDir Path folder;

  private final HttpClient client = HttpClient.newHttpClient();

  private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void settingsAreReadAndChecked() throws Exception {
    assertThat(MetricsSettings.of(Map.of(), 8080)).isEqualTo(new MetricsSettings(false, 9464));
    assertThat(
            MetricsSettings.of(
                Map.of(
                    MetricsSettings.ENABLED_VARIABLE, " true ",
                    MetricsSettings.PORT_VARIABLE, "9100"),
                8080))
        .isEqualTo(new MetricsSettings(true, 9100));
    assertThat(MetricsSettings.of(Map.of(MetricsSettings.PORT_VARIABLE, "8080"), 8080).enabled())
        .isFalse();
    assertThatThrownBy(
            () -> MetricsSettings.of(Map.of(MetricsSettings.ENABLED_VARIABLE, "yes"), 8080))
        .hasMessageContaining("must be true or false");
    assertThatThrownBy(() -> MetricsSettings.of(Map.of(MetricsSettings.PORT_VARIABLE, "x"), 8080))
        .hasMessageContaining("from 1 to 65535");
    assertThatThrownBy(
            () -> MetricsSettings.of(Map.of(MetricsSettings.PORT_VARIABLE, "70000"), 8080))
        .hasMessageContaining("from 1 to 65535");
    assertThatThrownBy(() ->
            MetricsSettings.of(
                Map.of(
                    MetricsSettings.ENABLED_VARIABLE, "true",
                    MetricsSettings.PORT_VARIABLE, "8080"),
                8080))
        .hasMessageContaining("API port");
    assertThat(MetricsSettings.off().enabled()).isFalse();
  }

  @Test
  void metricsCountRequestsRefusalsAndTokensOnTheManagementPortOnly() throws Exception {
    TokenServerSettings settings = TokenServerSettings.of(Map.of(), folder).withPort(0);
    try (TokenServer server =
        TokenServer.start(
            settings, TestFiles.TOKENS, HealthSettings.none(), new MetricsSettings(true, 0))) {
      String api = "http://localhost:" + server.port();
      assertThat(server.metricsPort()).isPositive().isNotEqualTo(server.port());

      assertThat(send(HttpRequest.newBuilder(URI.create(api + "/livez"))).statusCode())
          .isEqualTo(200);
      send(HttpRequest.newBuilder(URI.create(api + "/livez")).header("X-Request-Id", "warm-up"));
      assertThat(
              send(HttpRequest.newBuilder(URI.create(api + "/token"))
                      .header("Content-Type", "application/x-www-form-urlencoded")
                      .POST(
                          HttpRequest.BodyPublishers.ofString(
                              "grant_type=client_credentials&audience=ofc")))
                  .statusCode())
          .isEqualTo(401);
      send(HttpRequest.newBuilder(URI.create(api + "/somewhere/else")));
      assertThat(send(HttpRequest.newBuilder(URI.create(api + "/metrics"))).statusCode())
          .isEqualTo(404);

      HttpResponse<String> metrics =
          send(
              HttpRequest.newBuilder(
                  URI.create("http://localhost:" + server.metricsPort() + "/metrics")));

      assertThat(metrics.statusCode()).isEqualTo(200);
      assertThat(metrics.body())
          .contains(
              "off_deploy_http_requests_total{method=\"GET\",route=\"/livez\",status=\"200\"} 1.0",
              "off_deploy_clients_refused_total{reason=\"no_credentials\"} 1.0",
              "route=\"unmatched\"",
              "off_deploy_build_info{",
              "jvm_memory_used_bytes");
    }
  }

  @Test
  void aTakenManagementPortStopsTheStart() throws Exception {
    TokenServerSettings settings = TokenServerSettings.of(Map.of(), folder).withPort(0);
    try (ServerSocket taken = new ServerSocket(0)) {
      assertThatThrownBy(() ->
              TokenServer.start(
                  settings,
                  TestFiles.TOKENS,
                  HealthSettings.none(),
                  new MetricsSettings(true, taken.getLocalPort())))
          .isInstanceOf(SettingsException.class)
          .hasMessageContaining(Integer.toString(taken.getLocalPort()));
    }
  }

  @Test
  @SuppressWarnings("try") // closed twice on purpose
  void issuedTokensAndOtherMethodsAreCounted() throws Exception {
    try (TokenMetrics metrics = new TokenMetrics("1.0.0", "abc")) {
      assertThat(metrics.port()).isEqualTo(-1);
      metrics.issued("ofc");
      metrics.request("/token", "BREW", 405);
      metrics.serve(0);
      HttpResponse<String> response =
          send(
              HttpRequest.newBuilder(
                  URI.create("http://localhost:" + metrics.port() + "/metrics")));
      assertThat(response.body())
          .contains(
              "off_deploy_tokens_issued_total{audience=\"ofc\"} 1.0",
              "method=\"OTHER\",route=\"/token\",status=\"405\"",
              "version=\"1.0.0\"");
      metrics.close();
      assertThat(metrics.port()).isEqualTo(-1);
    }
  }
}
