package org.openfitnessframework.off.deploy.e2e;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Finds the release an operator would upgrade from: the highest published one of the same major
 * version below the version under test (PROJ-19, AC-22). Reads the public registry without an
 * account, as an operator's host does.
 */
final class PublishedRelease {

  static final String NAME = "open-fitness-framework/off-deploy";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Pattern RELEASE = Pattern.compile("(\\d{1,9})\\.(\\d{1,9})\\.(\\d{1,9})");
  private static final Pattern NEXT = Pattern.compile("<([^>]+)>\\s*;\\s*rel=\"?next\"?");
  private static final int ATTEMPTS = 5;

  private final URI registry;
  private final URI gitHub;
  private final Duration pause;

  PublishedRelease() {
    this(URI.create("https://ghcr.io"), URI.create("https://github.com"), Duration.ofSeconds(2));
  }

  /**
   * With other servers.
   *
   * @param registry the registry
   * @param gitHub GitHub's web site
   * @param pause the wait before the second attempt; it grows with every further one
   */
  PublishedRelease(URI registry, URI gitHub, Duration pause) {
    this.registry = registry;
    this.gitHub = gitHub;
    this.pause = pause;
  }

  /** The three numbers of {@code X.Y.Z}; null for any other tag. */
  private static int @Nullable [] numbers(String version) {
    Matcher match = RELEASE.matcher(version);
    return match.matches()
        ? new int[] {
          Integer.parseInt(match.group(1)),
          Integer.parseInt(match.group(2)),
          Integer.parseInt(match.group(3))
        }
        : null;
  }

  /** The version a build is on the way to: without {@code -SNAPSHOT} or {@code -rc.N}. */
  static String base(String version) {
    return version.replaceFirst("-.*$", "");
  }

  /** The highest release among the tags with the major version of {@code version}, below it. */
  static Optional<String> highestBefore(String version, List<String> tags) {
    int[] wanted = numbers(base(version));
    if (wanted == null) {
      throw new IllegalArgumentException("not a version: " + version);
    }
    Comparator<int[]> order =
        Comparator.<int[]>comparingInt(numbers -> numbers[0])
            .thenComparingInt(numbers -> numbers[1])
            .thenComparingInt(numbers -> numbers[2]);
    int[] highest = null;
    for (String tag : tags) {
      int[] release = numbers(tag);
      if (release != null
          && release[0] == wanted[0]
          && order.compare(release, wanted) < 0
          && (highest == null || order.compare(release, highest) > 0)) {
        highest = release;
      }
    }
    return highest == null
        ? Optional.empty()
        : Optional.of(highest[0] + "." + highest[1] + "." + highest[2]);
  }

  /** The release to upgrade from; empty if there is none yet. */
  Optional<String> before(String version) throws Exception {
    try (HttpClient client =
        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()) {
      HttpResponse<String> access =
          get(
              client,
              registry.resolve("/token?service=ghcr.io&scope=repository:" + NAME + ":pull"),
              null,
              List.of(200, 401, 403, 404));
      if (access.statusCode() != 200) {
        // the registry does not tell a missing package from a private one
        requireNoRelease(client);
        return Optional.empty();
      }
      String token = JSON.readTree(access.body()).path("token").asString("");
      List<String> tags = new ArrayList<>();
      URI page = registry.resolve("/v2/" + NAME + "/tags/list?n=100");
      while (page != null) {
        HttpResponse<String> answer = get(client, page, token, List.of(200, 404));
        if (answer.statusCode() == 404) {
          requireNoRelease(client);
          return Optional.empty();
        }
        for (JsonNode tag : JSON.readTree(answer.body()).path("tags")) {
          tags.add(tag.asString());
        }
        Matcher next = NEXT.matcher(answer.headers().firstValue("Link").orElse(""));
        page = next.find() ? registry.resolve(next.group(1)) : null;
      }
      return highestBefore(version, tags);
    }
  }

  /** Without this, a private package would silently turn the test back into one build's two. */
  private void requireNoRelease(HttpClient client) throws Exception {
    URI latest = gitHub.resolve("/" + NAME + "/releases/latest");
    String target =
        get(client, latest, null, List.of(302)).headers().firstValue("Location").orElse("");
    if (target.contains("/releases/tag/")) {
      throw new AssertionError(
          "there is a release ("
              + target
              + "), but its image cannot be read without an account. Make the package "
              + NAME
              + " public (docs/operations.md, section 10)");
    }
    if (!target.endsWith("/releases")) {
      throw new AssertionError(latest + " points to \"" + target + "\"");
    }
  }

  private HttpResponse<String> get(
      HttpClient client, URI uri, @Nullable String token, List<Integer> expected) throws Exception {
    HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30));
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    for (int attempt = 1; ; attempt++) {
      String problem;
      try {
        HttpResponse<String> answer =
            client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (expected.contains(answer.statusCode())) {
          return answer;
        }
        problem = "answers " + answer.statusCode();
      } catch (IOException e) {
        problem = "cannot be reached: " + e;
      }
      if (attempt == ATTEMPTS) {
        throw new AssertionError(uri + " " + problem);
      }
      Thread.sleep(pause.multipliedBy(attempt));
    }
  }
}
