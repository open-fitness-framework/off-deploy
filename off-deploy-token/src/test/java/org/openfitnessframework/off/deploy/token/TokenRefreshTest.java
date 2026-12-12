package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The OFE's OFC token kept fresh (PROJ-7, AC-13, AC-14, AC-16), with a test clock. */
class TokenRefreshTest {

  private static final Instant T0 = Instant.parse("2026-12-12T10:00:00Z");
  private static final String SECRET = "test-only-client-secret-of-the-refresh-test";

  @TempDir Path folder;

  private final TestClock clock = new TestClock(T0);

  private TokenRefreshSettings settings() throws IOException {
    Path secret = folder.resolve("ofe-client-secret");
    if (!Files.exists(secret)) {
      Files.writeString(secret, SECRET + "\n");
    }
    return new TokenRefreshSettings(
        URI.create("http://token-server:8080/token"),
        "ofe",
        secret,
        Audience.OFC,
        folder.resolve("token"));
  }

  /** A token server that answers with a numbered token, or fails while {@code down} is true. */
  private static final class FakeServer implements TokenRefresh.Transport {
    final List<Instant> requests = new ArrayList<>();
    final List<String> forms = new ArrayList<>();
    final TestClock clock;
    boolean down;
    int issued;

    FakeServer(TestClock clock) {
      this.clock = clock;
    }

    @Override
    public TokenRefresh.Response post(TokenRefreshSettings settings, String form)
        throws IOException {
      requests.add(clock.instant());
      forms.add(form);
      if (down) {
        throw new IOException("connection refused");
      }
      issued++;
      return new TokenRefresh.Response(
          200, "{\"access_token\":\"token-" + issued + "\",\"token_type\":\"Bearer\"}");
    }
  }

  /** Advances the test clock instead of waiting; stops after the given number of waits. */
  private TokenRefresh.Sleeper sleeper(List<Duration> waits, int stopAfter, Runnable each) {
    return duration -> {
      waits.add(duration);
      clock.advance(duration);
      each.run();
      if (waits.size() >= stopAfter) {
        throw new InterruptedException("test ends");
      }
    };
  }

  @Test
  void writesATokenAtOnceAndANewOneEveryFiveMinutes() throws Exception {
    FakeServer server = new FakeServer(clock);
    List<Duration> waits = new ArrayList<>();
    List<String> seen = new ArrayList<>();
    TokenRefreshSettings settings = settings();
    try (LogCapture log = new LogCapture()) {
      new TokenRefresh(
              settings,
              server,
              clock,
              sleeper(waits, 3, () -> seen.add(read(settings.tokenFile()))))
          .run();
      assertThat(log.text()).doesNotContain(SECRET).doesNotContain("token-1\n");
      assertThat(log.text()).contains("event=token_refreshed client=ofe audience=ofc");
    }
    assertThat(Thread.interrupted()).isTrue();
    assertThat(server.requests)
        .containsExactly(T0, T0.plus(Duration.ofMinutes(5)), T0.plus(Duration.ofMinutes(10)));
    assertThat(waits).containsOnly(TokenRefresh.INTERVAL);
    assertThat(seen).containsExactly("token-1", "token-2", "token-3");
    assertThat(server.forms.get(0))
        .isEqualTo(
            "grant_type=client_credentials&audience=ofc&client_id=ofe&client_secret=" + SECRET);
    assertThat(Files.getPosixFilePermissions(settings.tokenFile()))
        .isEqualTo(PosixFilePermissions.fromString("rw-------"));
    try (var files = Files.list(folder)) {
      assertThat(files.map(p -> p.getFileName().toString()))
          .containsExactlyInAnyOrder("ofe-client-secret", "token");
    }
  }

  @Test
  void keepsTheLastTokenAndRetriesEveryThirtySecondsWhileTheServerIsDown() throws Exception {
    FakeServer server = new FakeServer(clock);
    List<Duration> waits = new ArrayList<>();
    TokenRefreshSettings settings = settings();
    TokenRefresh refresh =
        new TokenRefresh(
            settings,
            server,
            clock,
            sleeper(
                waits,
                5,
                () -> {
                  // down from the first wait until the fourth one
                  server.down = waits.size() < 4;
                }));
    try (LogCapture log = new LogCapture()) {
      refresh.run();
      Thread.interrupted();
      String text = log.text();
      assertThat(text.lines().filter(l -> l.contains("event=token_refresh_failed")))
          .hasSize(3)
          .allMatch(l -> l.startsWith("WARN") && l.contains("reason=connection failed"));
      assertThat(text).doesNotContain(SECRET);
    }
    assertThat(waits)
        .containsExactly(
            TokenRefresh.INTERVAL,
            TokenRefresh.RETRY,
            TokenRefresh.RETRY,
            TokenRefresh.RETRY,
            TokenRefresh.INTERVAL);
    Instant down = T0.plus(Duration.ofMinutes(5));
    assertThat(server.requests)
        .containsExactly(
            T0, down, down.plusSeconds(30), down.plusSeconds(60), down.plusSeconds(90));
    assertThat(read(settings.tokenFile())).isEqualTo("token-2");
  }

  @Test
  void aFailedAttemptLeavesTheFileUnchanged() throws Exception {
    TokenRefreshSettings settings = settings();
    Files.writeString(settings.tokenFile(), "previous");
    Map<String, TokenRefresh.Response> answers = new HashMap<>();
    answers.put("401", new TokenRefresh.Response(401, "{\"error\":\"invalid_client\"}"));
    answers.put("html", new TokenRefresh.Response(200, "<html>"));
    answers.put("empty", new TokenRefresh.Response(200, "{\"access_token\":\"\"}"));
    answers.put("space", new TokenRefresh.Response(200, "{\"access_token\":\"a b\"}"));
    try (LogCapture log = new LogCapture()) {
      for (TokenRefresh.Response answer : answers.values()) {
        assertThat(new TokenRefresh(settings, (s, f) -> answer, clock, d -> {}).attempt())
            .isFalse();
      }
      TokenRefresh.Transport slow =
          (s, f) -> {
            throw new HttpTimeoutException("slow");
          };
      assertThat(new TokenRefresh(settings, slow, clock, d -> {}).attempt()).isFalse();
      assertThat(log.text())
          .contains("reason=status 401", "reason=not a token response", "reason=timeout");
    }
    assertThat(read(settings.tokenFile())).isEqualTo("previous");
  }

  @Test
  void aMissingOrEmptySecretIsAFailedAttempt() throws Exception {
    TokenRefreshSettings settings = settings();
    FakeServer server = new FakeServer(clock);
    Files.writeString(settings.clientSecretFile(), "  \n");
    try (LogCapture log = new LogCapture()) {
      assertThat(new TokenRefresh(settings, server, clock, d -> {}).attempt()).isFalse();
      Files.delete(settings.clientSecretFile());
      assertThat(new TokenRefresh(settings, server, clock, d -> {}).attempt()).isFalse();
      assertThat(log.text()).contains("reason=client secret empty", "client secret not readable");
    }
    assertThat(server.requests).isEmpty();
    assertThat(settings.tokenFile()).doesNotExist();
  }

  @Test
  void anUnwritableTokenFolderIsAFailedAttempt() throws Exception {
    TokenRefreshSettings settings = settings();
    TokenRefreshSettings elsewhere =
        new TokenRefreshSettings(
            settings.tokenUrl(),
            settings.clientId(),
            settings.clientSecretFile(),
            settings.audience(),
            folder.resolve("missing").resolve("token"));
    assertThat(new TokenRefresh(elsewhere, new FakeServer(clock), clock, d -> {}).attempt())
        .isFalse();
  }

  @Test
  void getsARealTokenFromTheTokenServer() throws Exception {
    TokenServerSettings server = TokenServerSettings.of(Map.of(), folder).withPort(0);
    Files.createDirectories(server.keysFile().getParent());
    Files.write(server.keysFile(), SigningKeys.newKeyFile(TestFiles.seededRandom("keys"), T0));
    Files.writeString(server.accountsFile(), "accounts:\n  - id: ofe\n    roles: [ofc:publish]\n");
    Files.write(
        server.clientSecretsFile(),
        ClientSecrets.parse(ClientSecrets.EMPTY.getBytes(StandardCharsets.UTF_8), "x")
            .withSecret("ofe", SECRET)
            .content());
    try (TokenServer running =
        TokenServer.start(server, TestFiles.TOKENS, HealthSettings.of(Map.of()), null, clock)) {
      TokenRefreshSettings settings =
          new TokenRefreshSettings(
              URI.create("http://localhost:" + running.port() + "/token"),
              "ofe",
              writeSecret(),
              Audience.OFC,
              folder.resolve("ofc-token"));
      assertThat(new TokenRefresh(settings, TokenRefresh.http(), clock, d -> {}).attempt())
          .isTrue();
      SignedJWT jwt = SignedJWT.parse(read(settings.tokenFile()));
      assertThat(jwt.getJWTClaimsSet().getAudience()).containsExactly("https://ofc.example.org/");
      assertThat(jwt.getJWTClaimsSet().getSubject()).isEqualTo("example.org");
      assertThat(jwt.getJWTClaimsSet().getStringListClaim("roles")).containsExactly("ofc:publish");
    }
  }

  @Test
  void aServerThatIsNotThereIsAFailedAttempt() throws Exception {
    TokenRefreshSettings settings =
        new TokenRefreshSettings(
            URI.create("http://127.0.0.1:1/token"),
            "ofe",
            writeSecret(),
            Audience.OFC,
            folder.resolve("ofc-token"));
    assertThat(new TokenRefresh(settings, TokenRefresh.http(), clock, d -> {}).attempt()).isFalse();
  }

  @Test
  void settingsComeFromTheEnvironment() throws Exception {
    Map<String, String> environment = new HashMap<>();
    environment.put(TokenRefreshSettings.TOKEN_URL_VARIABLE, "http://token-server:8080/token");
    environment.put(TokenRefreshSettings.CLIENT_ID_VARIABLE, "ofe");
    environment.put(TokenRefreshSettings.CLIENT_SECRET_FILE_VARIABLE, "/run/secrets/x");
    environment.put(TokenRefreshSettings.AUDIENCE_VARIABLE, "ofc");
    environment.put(TokenRefreshSettings.TOKEN_FILE_VARIABLE, "/run/token/token");
    TokenRefreshSettings settings = TokenRefreshSettings.of(environment);
    assertThat(settings.audience()).isEqualTo(Audience.OFC);
    assertThat(settings.tokenFile()).isEqualTo(Path.of("/run/token/token"));

    for (String[] broken :
        new String[][] {
          {TokenRefreshSettings.TOKEN_URL_VARIABLE, "ftp://x/"},
          {TokenRefreshSettings.TOKEN_URL_VARIABLE, "not a url"},
          {TokenRefreshSettings.CLIENT_ID_VARIABLE, "Bad Id"},
          {TokenRefreshSettings.AUDIENCE_VARIABLE, "other"},
          {TokenRefreshSettings.TOKEN_FILE_VARIABLE, " "}
        }) {
      Map<String, String> changed = new HashMap<>(environment);
      changed.put(broken[0], broken[1]);
      assertThatThrownBy(() -> TokenRefreshSettings.of(changed))
          .isInstanceOf(SettingsException.class)
          .hasMessageContaining(broken[0]);
    }
  }

  private Path writeSecret() throws IOException {
    return Files.writeString(folder.resolve("secret-file"), SECRET);
  }

  private static String read(Path file) {
    try {
      return Files.readString(file, StandardCharsets.US_ASCII);
    } catch (IOException e) {
      return "missing";
    }
  }
}
