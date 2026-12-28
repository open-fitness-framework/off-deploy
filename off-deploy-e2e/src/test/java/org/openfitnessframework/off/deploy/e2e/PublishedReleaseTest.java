package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Which release the upgrade test starts from (PROJ-19, AC-22). */
class PublishedReleaseTest {

  private static final String TOKEN = "/token";
  private static final String TAGS = "/v2/" + PublishedRelease.NAME + "/tags/list";
  private static final String LATEST = "/" + PublishedRelease.NAME + "/releases/latest";

  /**
   * An answer of the test's server.
   *
   * @param status the HTTP status
   * @param body the body
   * @param link the header Link or Location; empty for none
   */
  record Answer(int status, String body, String link) {
    Answer(int status, String body) {
      this(status, body, "");
    }
  }

  private final Map<String, Deque<Answer>> answers = new HashMap<>();
  private final List<String> asked = new ArrayList<>();
  private HttpServer server;

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          String path = exchange.getRequestURI().getPath();
          asked.add(path + " " + exchange.getRequestHeaders().getFirst("Authorization"));
          Deque<Answer> next = answers.getOrDefault(path, new ArrayDeque<>());
          Answer answer = next.isEmpty() ? new Answer(500, "") : next.removeFirst();
          if (!answer.link().isEmpty()) {
            String name = answer.status() == 302 ? "Location" : "Link";
            exchange.getResponseHeaders().add(name, answer.link());
          }
          byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(answer.status(), body.length == 0 ? -1 : body.length);
          if (body.length > 0) {
            exchange.getResponseBody().write(body);
          }
          exchange.close();
        });
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private void answer(String path, Answer... next) {
    answers.put(path, new ArrayDeque<>(List.of(next)));
  }

  private PublishedRelease published() {
    URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    return new PublishedRelease(uri, uri, Duration.ofMillis(1));
  }

  @Test
  void theHighestReleaseOfTheSameMajorVersionBelowTheVersionIsTaken() {
    List<String> tags = List.of("0.9.0", "0.10.0", "0.10", "1.0.0", "1.2.0", "1.10.1-rc.1", "x");
    assertThat(PublishedRelease.highestBefore("0.11.0-SNAPSHOT", tags)).contains("0.10.0");
    assertThat(PublishedRelease.highestBefore("0.10.0-rc.2", tags)).contains("0.9.0");
    assertThat(PublishedRelease.highestBefore("0.9.1", tags)).contains("0.9.0");
    assertThat(PublishedRelease.highestBefore("1.10.1", tags)).contains("1.2.0");
    assertThat(PublishedRelease.highestBefore("1.0.0", tags)).isEmpty();
    assertThat(PublishedRelease.highestBefore("2.0.0", tags)).isEmpty();
    assertThatThrownBy(() -> PublishedRelease.highestBefore("development", tags))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void allPagesOfTheTagsAreReadWithTheTokenAndAfterAFailure() throws Exception {
    answer(TOKEN, new Answer(200, "{\"token\":\"anonymous\"}"));
    answer(
        TAGS,
        new Answer(503, ""),
        new Answer(200, "{\"tags\":[\"0.1.0\"]}", "<" + TAGS + "?n=100&last=0.1.0>; rel=\"next\""),
        new Answer(200, "{\"tags\":[\"0.1.1\",\"0.1\"]}"));

    assertThat(published().before("0.2.0-SNAPSHOT")).contains("0.1.1");
    assertThat(asked)
        .containsExactly(
            TOKEN + " null",
            TAGS + " Bearer anonymous",
            TAGS + " Bearer anonymous",
            TAGS + " Bearer anonymous");
  }

  @Test
  void withoutAReleaseThereIsNothingToStartFrom() throws Exception {
    answer(TOKEN, new Answer(403, "{}"));
    answer(LATEST, new Answer(302, "", "https://github.com/x/releases"));

    assertThat(published().before("0.1.0-SNAPSHOT")).isEmpty();
  }

  @Test
  void aReleaseWhoseImageIsNotPublicIsAFailure() {
    answer(TOKEN, new Answer(403, "{}"));
    answer(LATEST, new Answer(302, "", "https://github.com/x/releases/tag/v0.1.0"));

    assertThatThrownBy(() -> published().before("0.2.0-SNAPSHOT"))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("v0.1.0")
        .hasMessageContaining("Make the package");
  }

  @Test
  void anUnreachableRegistryIsNeverNoRelease() {
    assertThatThrownBy(() -> published().before("0.2.0-SNAPSHOT"))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("answers 500");
    assertThat(asked).hasSize(5);
  }
}
