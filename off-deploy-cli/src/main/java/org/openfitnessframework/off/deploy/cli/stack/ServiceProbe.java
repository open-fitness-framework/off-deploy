package org.openfitnessframework.off.deploy.cli.stack;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.jspecify.annotations.Nullable;

/** Asks a service of the stack over its private network. */
@FunctionalInterface
public interface ServiceProbe {

  /**
   * An answer.
   *
   * @param status the HTTP status
   * @param body the body as text
   */
  record Response(int status, String body) {}

  /**
   * Sends {@code GET}.
   *
   * @param uri the URL, e.g. {@code http://ofc:8080/readyz}
   * @param bearer a token for {@code Authorization}, or null; never logged or printed
   * @param timeout the time limit
   * @return the answer
   * @throws IOException if the service cannot be reached
   */
  Response get(URI uri, @Nullable String bearer, Duration timeout) throws IOException;

  /**
   * Requests with the JDK's HTTP client, without redirects.
   *
   * @return the probe
   */
  static ServiceProbe http() {
    return (uri, bearer, timeout) -> {
      HttpClient client =
          HttpClient.newBuilder()
              .followRedirects(HttpClient.Redirect.NEVER)
              .connectTimeout(timeout)
              .build();
      HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(timeout).GET();
      if (bearer != null) {
        request.header("Authorization", "Bearer " + bearer);
      }
      try {
        HttpResponse<String> response =
            client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(), response.body());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted", e);
      } finally {
        client.close();
      }
    };
  }
}
