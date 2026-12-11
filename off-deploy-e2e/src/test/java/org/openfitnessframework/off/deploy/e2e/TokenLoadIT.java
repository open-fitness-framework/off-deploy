package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * AC-24: 1,000 token requests from 20 parallel clients over 100 accounts, against the token server
 * with the limits of docs/operations.md (256 MB, 0.25 vCPU in deploy/compose.test.yml).
 */
class TokenLoadIT {

  private static final int REQUESTS = 1000;
  private static final int PARALLEL = 20;
  private static final long P95_LIMIT_MILLIS = 500;

  @Test
  void thousandRequestsFromTwentyClientsStayWithinTheLimit() throws Exception {
    String baseUrl = TestClients.baseUrl();
    List<Future<long[]>> results = new ArrayList<>();
    try (HttpClient client =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL)) {
      // Warm-up outside the measurement: 20 requests one after the other (JIT, first connection)
      for (int i = 0; i < PARALLEL; i++) {
        String id = TestClients.id(i + 1);
        client.send(
            TestClients.tokenRequest(baseUrl, id, TestClients.secret(id), TestClients.service(id)),
            HttpResponse.BodyHandlers.discarding());
      }
      for (int i = 0; i < REQUESTS; i++) {
        String id = TestClients.id(i % TestClients.COUNT + 1);
        HttpRequest request =
            TestClients.tokenRequest(baseUrl, id, TestClients.secret(id), TestClients.service(id));
        results.add(
            pool.submit(() -> {
              long start = System.nanoTime();
              HttpResponse<String> response =
                  client.send(request, HttpResponse.BodyHandlers.ofString());
              long elapsed = System.nanoTime() - start;
              if (response.statusCode() != 200) {
                System.out.printf(
                    Locale.ROOT,
                    "AC-24: %s got %d %s%n",
                    id,
                    response.statusCode(),
                    response.body());
              }
              return new long[] {response.statusCode(), elapsed};
            }));
      }
      List<Long> millis = new ArrayList<>();
      int ok = 0;
      for (Future<long[]> result : results) {
        long[] value = result.get();
        if (value[0] == 200) {
          ok++;
        }
        millis.add(value[1] / 1_000_000);
      }
      millis.sort(null);
      long p95 = millis.get((int) Math.ceil(millis.size() * 0.95) - 1);
      System.out.printf(
          Locale.ROOT,
          "AC-24: %d requests, %d parallel, %d accounts: %d answered 200, p50 %d ms, p95 %d ms,"
              + " max %d ms%n",
          REQUESTS,
          PARALLEL,
          TestClients.COUNT,
          ok,
          millis.get(millis.size() / 2),
          p95,
          millis.get(millis.size() - 1));

      assertThat(ok).as("every request answered 200").isEqualTo(REQUESTS);
      assertThat(p95).as("95th percentile in ms").isLessThanOrEqualTo(P95_LIMIT_MILLIS);
      HttpResponse<String> livez =
          client.send(
              HttpRequest.newBuilder(URI.create(baseUrl + "/livez")).build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(livez.statusCode()).as("the token server still lives").isEqualTo(200);
    }
  }
}
