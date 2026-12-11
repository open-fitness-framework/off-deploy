package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/**
 * AC-19: a full rotation (AC-16 to AC-18) with a test clock, while a client asks for a token every
 * minute and five verifiers refresh the JWKS every five minutes, each at another minute. No token
 * may be refused.
 */
class RotationWithoutRefusalTest {

  private static final Instant T0 = Instant.parse("2026-12-11T00:00:00Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @TempDir Path folder;

  @Test
  void aFullRotationRefusesNoToken() throws Exception {
    TokenServerSettings settings = TokenServerSettings.of(Map.of(), folder).withPort(0);
    Files.createDirectories(settings.keysFile().getParent());
    Files.write(settings.keysFile(), SigningKeys.newKeyFile(TestFiles.seededRandom("k0"), T0));
    String secret = ClientSecrets.newSecret(TestFiles.seededRandom("client"));
    Files.writeString(settings.accountsFile(), "accounts:\n  - id: ci\n    roles: [ofe:submit]\n");
    Files.write(
        settings.clientSecretsFile(),
        ClientSecrets.parse(ClientSecrets.EMPTY.getBytes(StandardCharsets.UTF_8), "x")
            .withSecret("ci", secret)
            .content());
    TestClock clock = new TestClock(T0);
    Instant firstRotation = T0.plus(Duration.ofMinutes(30)).plusSeconds(17);
    Instant secondRotation =
        firstRotation
            .plus(SigningKeys.NEXT_KEY_DELAY)
            .plus(SigningKeys.RETENTION)
            .plus(Duration.ofMinutes(2));
    Instant end = secondRotation.plus(Duration.ofMinutes(30));
    String[] jwks = new String[5];
    List<String> refused = new ArrayList<>();
    Set<String> kids = new TreeSet<>();
    List<String> removedKeys = new ArrayList<>();
    boolean firstDone = false;
    boolean secondDone = false;
    String previousToken = null;
    try (TokenServer server =
            TokenServer.start(settings, TestFiles.TOKENS, HealthSettings.none(), null, clock);
        HttpClient client = HttpClient.newHttpClient()) {
      URI base = URI.create("http://localhost:" + server.port());
      int minute = 0;
      while (!clock.instant().isAfter(end)) {
        Instant now = clock.instant();
        if (!firstDone && !now.isBefore(firstRotation)) {
          rotate(settings, now, "k1", removedKeys);
          firstDone = true;
        }
        if (!secondDone && !now.isBefore(secondRotation)) {
          rotate(settings, now, "k2", removedKeys);
          secondDone = true;
        }
        for (int v = 0; v < jwks.length; v++) {
          if (jwks[v] == null || minute % 5 == v) {
            jwks[v] =
                client
                    .send(
                        HttpRequest.newBuilder(base.resolve(TokenServer.JWKS_PATH)).build(),
                        HttpResponse.BodyHandlers.ofString())
                    .body();
          }
        }
        HttpResponse<String> response =
            client.send(
                HttpRequest.newBuilder(base.resolve(TokenServer.TOKEN_PATH))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(
                        HttpRequest.BodyPublishers.ofString(
                            "grant_type=client_credentials&audience=ofe&client_id=ci&client_secret="
                                + secret))
                    .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        String token = JSON.readTree(response.body()).get("access_token").asString();
        kids.add(com.nimbusds.jwt.SignedJWT.parse(token).getHeader().getKeyID());
        for (String presented :
            previousToken == null ? List.of(token) : List.of(token, previousToken)) {
          for (int v = 0; v < jwks.length; v++) {
            try {
              TokensTest.verify(presented, jwks[v], "https://ofe.example.org/", now);
            } catch (Exception e) {
              refused.add(now + " verifier " + v + ": " + e.getMessage());
            }
          }
        }
        previousToken = token;
        Instant quietFrom = firstRotation.plus(Duration.ofHours(1));
        Instant quietUntil = secondRotation.minus(Duration.ofHours(1));
        if (now.isAfter(quietFrom) && now.isBefore(quietUntil)) {
          // nothing changes in the middle of the day: skip ahead, keeping the verifiers' phases
          clock.advance(Duration.ofHours(1));
          minute += 60;
          previousToken = null;
        } else {
          clock.advance(Duration.ofMinutes(1));
          minute++;
        }
      }
    }
    assertThat(refused).isEmpty();
    assertThat(kids).as("three keys signed in turn").hasSize(3);
    assertThat(removedKeys).as("the first key is removed by the second rotation").hasSize(1);
    assertThat(SigningKeys.read(settings.keysFile()).size()).isEqualTo(2);
  }

  private static void rotate(
      TokenServerSettings settings, Instant now, String seed, List<String> removed)
      throws Exception {
    SigningKeys.Rotation rotation =
        SigningKeys.read(settings.keysFile()).rotate(now, TestFiles.seededRandom(seed));
    removed.addAll(rotation.removed());
    Files.write(settings.keysFile(), rotation.keys().content());
  }
}
