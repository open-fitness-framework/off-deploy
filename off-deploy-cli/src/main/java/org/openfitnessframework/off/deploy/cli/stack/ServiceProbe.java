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
   * Sends a JSON document with {@code POST}.
   *
   * @param uri the URL, e.g. {@code http://ofc:8080/v1/definitions}
   * @param bearer a token for {@code Authorization}; never logged or printed
   * @param body the document's bytes, sent unchanged
   * @param timeout the time limit
   * @return the answer
   * @throws IOException if the service cannot be reached
   */
  default Response post(URI uri, String bearer, byte[] body, Duration timeout) throws IOException {
    throw new IOException("this probe only reads");
  }

  /**
   * Requests with the JDK's HTTP client, without redirects.
   *
   * @return the probe
   */
  static ServiceProbe http() {
    return new ServiceProbe() {
      @Override
      public Response get(URI uri, @Nullable String bearer, Duration timeout) throws IOException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).GET();
        if (bearer != null) {
          request.header("Authorization", "Bearer " + bearer);
        }
        return send(request, timeout);
      }

      @Override
      public Response post(URI uri, String bearer, byte[] body, Duration timeout)
          throws IOException {
        return send(
            HttpRequest.newBuilder(uri)
                .header("Authorization", "Bearer " + bearer)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)),
            timeout);
      }
    };
  }

  private static Response send(HttpRequest.Builder request, Duration timeout) throws IOException {
    HttpClient client =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(timeout)
            .build();
    try {
      HttpResponse<String> response =
          client.send(request.timeout(timeout).build(), HttpResponse.BodyHandlers.ofString());
      return new Response(response.statusCode(), response.body());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted", e);
    } finally {
      client.close();
    }
  }
}
