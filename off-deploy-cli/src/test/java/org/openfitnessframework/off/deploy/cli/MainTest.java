package org.openfitnessframework.off.deploy.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {

  @TempDir Path folder;

  private int runs;
  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();

  /** The token settings the bundle gives the token server. */
  static final Map<String, String> TOKEN_ENVIRONMENT =
      Map.of(
          "OFF_DEPLOY_ISSUER", "https://auth.localhost/",
          "OFF_DEPLOY_AUDIENCE_OFE", "https://ofe.localhost/",
          "OFF_DEPLOY_AUDIENCE_OFC", "https://ofc.localhost/",
          "OFF_DEPLOY_AUDIENCE_OVA", "https://ova.localhost/",
          "OFF_DEPLOY_STACK_ORG", "local");

  private static Map<String, String> withTokens(Map<String, String> environment) {
    Map<String, String> all = new java.util.HashMap<>(TOKEN_ENVIRONMENT);
    all.putAll(environment);
    return all;
  }

  private void accounts() throws java.io.IOException {
    Files.writeString(folder.resolve("accounts.yaml"), "accounts: []\n");
    Files.writeString(folder.resolve("secrets/client-secrets"), "{\"clients\":[]}\n");
  }

  private CliContext context(Map<String, String> environment, CliContext.Waiter waiter) {
    SecureRandom random;
    try {
      random = SecureRandom.getInstance("SHA1PRNG");
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    random.setSeed(("cli-test-" + runs++).getBytes(StandardCharsets.UTF_8));
    return new CliContext(
        environment,
        new PrintWriter(out, true),
        new PrintWriter(err, true),
        random,
        0,
        waiter,
        org.openfitnessframework.off.deploy.cli.folder.FolderTools.system(environment),
        java.time.Clock.systemUTC());
  }

  private int run(String... args) {
    return Main.run(
        context(
            Map.of(),
            server -> {
              throw new AssertionError("not expected to serve");
            }),
        args);
  }

  @Test
  void rotateNeedsConfirmation() {
    int code = run("token", "rotate", "--dir", folder.toString());

    assertThat(code).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR CONFIRMATION_REQUIRED:").contains("--yes");
    assertThat(folder.resolve("secrets")).doesNotExist();
  }

  @Test
  void rotateCreatesAndRotatesKeys() {
    assertThat(run("token", "rotate", "--yes", "--dir", folder.toString())).isZero();
    assertThat(out.toString()).contains("signs from now on").contains("it is the first key in");
    assertThat(folder.resolve("secrets/token-keys")).isRegularFile();

    assertThat(run("token", "rotate", "--yes", "--dir", folder.toString())).isZero();
    assertThat(out.toString()).contains("Added next key").contains("signs from");
    assertThat(run("token", "rotate", "--yes", "--dir", folder.toString())).isZero();
    assertThat(out.toString()).contains("No key added: the next key");
    assertThat(out.toString() + err.toString()).doesNotContain("\"d\"");
  }

  @Test
  void rotateFollowsTheKeysFileVariable() {
    Path file = folder.resolve("elsewhere/keys");
    int code =
        Main.run(
            context(Map.of("OFF_DEPLOY_TOKEN_KEYS_FILE", file.toString()), server -> {}),
            "token",
            "rotate",
            "--yes");

    assertThat(code).isZero();
    assertThat(file).isRegularFile();
  }

  @Test
  void rotateRefusesAnInvalidKeyFile() throws Exception {
    Files.createDirectories(folder.resolve("secrets"));
    Files.writeString(folder.resolve("secrets/token-keys"), "garbage");

    int code = run("token", "rotate", "--yes", "--dir", folder.toString());

    assertThat(code).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR KEY_FILE_INVALID:");
    assertThat(Files.readString(folder.resolve("secrets/token-keys"))).isEqualTo("garbage");
  }

  @Test
  void serveStopsWithoutTheIssuerAndNamesIt() {
    Map<String, String> environment = new java.util.HashMap<>(TOKEN_ENVIRONMENT);
    environment.remove("OFF_DEPLOY_ISSUER");
    int code =
        Main.run(
            context(
                environment,
                server -> {
                  throw new AssertionError("not expected to serve");
                }),
            "token",
            "serve",
            "--dir",
            folder.toString());

    assertThat(code).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR SETTING_MISSING: OFF_DEPLOY_ISSUER is not set");
  }

  @Test
  void serveRunsTheTokenServerOnTheDeploymentFolder() throws Exception {
    assertThat(run("token", "rotate", "--yes", "--dir", folder.toString())).isZero();
    accounts();
    List<Integer> statuses = new ArrayList<>();

    int code =
        Main.run(
            context(
                TOKEN_ENVIRONMENT,
                server -> {
                  try (HttpClient client = HttpClient.newHttpClient()) {
                    for (String path : List.of("/livez", "/readyz", "/.well-known/jwks.json")) {
                      statuses.add(
                          client
                              .send(
                                  HttpRequest.newBuilder(
                                          URI.create("http://localhost:" + server.port() + path))
                                      .build(),
                                  HttpResponse.BodyHandlers.discarding())
                              .statusCode());
                    }
                  } catch (java.io.IOException e) {
                    throw new IllegalStateException(e);
                  }
                }),
            "token",
            "serve",
            "--dir",
            folder.toString());

    assertThat(code).isZero();
    assertThat(statuses).containsExactly(200, 200, 200);
  }

  @Test
  void unexpectedFailureIsAnInternalError() {
    int code =
        Main.run(
            context(
                TOKEN_ENVIRONMENT,
                server -> {
                  throw new IllegalStateException("boom");
                }),
            "token",
            "serve",
            "--dir",
            folder.toString());

    assertThat(code).isEqualTo(3);
    assertThat(err.toString()).startsWith("ERROR INTERNAL: IllegalStateException.");
  }

  @Test
  void missingCommandIsAUsageError() {
    assertThat(run()).as(err::toString).isEqualTo(2);
    assertThat(run("token")).isEqualTo(2);
    assertThat(run("unknown")).isEqualTo(2);
  }

  @Test
  void helpAndVersion() {
    assertThat(run("--help")).isZero();
    assertThat(out.toString()).contains("token");
    assertThat(run("--version")).isZero();
    assertThat(out.toString()).contains("off-deploy ");
  }

  // PROJ-19, AC-2

  @Test
  void versionNamesTheReleaseAndTheCommitOfTheImage() {
    int code =
        Main.run(
            context(Map.of("APP_VERSION", "1.2.3", "GIT_COMMIT", "0123abc"), server -> {}),
            "version");

    assertThat(code).isZero();
    assertThat(out.toString())
        .isEqualTo("off-deploy 1.2.3 (commit 0123abc)" + System.lineSeparator());
    assertThat(err.toString()).isEmpty();
  }

  @Test
  void versionOutsideTheImageSaysThatTheCommitIsUnknown() {
    assertThat(run("version")).isZero();
    assertThat(out.toString()).matches("off-deploy \\S+ \\(commit unknown\\)\\R");
  }

  @Test
  void serveRefusesAHealthTokenVariableAndNamesIt() {
    int code =
        Main.run(
            context(
                withTokens(Map.of("HEALTH_TOKEN", "value-from-the-environment")),
                server -> {
                  throw new AssertionError("not expected to serve");
                }),
            "token",
            "serve",
            "--dir",
            folder.toString());

    assertThat(code).isEqualTo(2);
    assertThat(err.toString())
        .startsWith("ERROR HEALTH_TOKEN_IN_ENVIRONMENT:")
        .contains("HEALTH_TOKEN_FILE")
        .doesNotContain("value-from-the-environment");
    assertThat(out.toString()).doesNotContain("value-from-the-environment");
  }

  @Test
  void serveRefusesAHealthTokenFileThatCannotBeRead() {
    int code =
        Main.run(
            context(
                withTokens(Map.of("HEALTH_TOKEN_FILE", folder.resolve("missing").toString())),
                server -> {
                  throw new AssertionError("not expected to serve");
                }),
            "token",
            "serve",
            "--dir",
            folder.toString());

    assertThat(code).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR HEALTH_TOKEN_FILE_INVALID:");
  }

  @Test
  void serveAnswersHealthWithTheTokenFromTheFileAndNeverLogsIt() throws Exception {
    assertThat(run("token", "rotate", "--yes", "--dir", folder.toString())).isZero();
    accounts();
    Path tokenFile = Files.writeString(folder.resolve("health-token"), "cli-health-token\n");
    List<Integer> statuses = new ArrayList<>();
    List<String> bodies = new ArrayList<>();
    ch.qos.logback.classic.Logger root =
        (ch.qos.logback.classic.Logger)
            org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> log =
        new ch.qos.logback.core.read.ListAppender<>();
    log.start();
    root.addAppender(log);
    try {
      int code =
          Main.run(
              context(
                  withTokens(
                      Map.of(
                          "HEALTH_TOKEN_FILE", tokenFile.toString(),
                          "APP_VERSION", "9.8.7",
                          "GIT_COMMIT", "abc123")),
                  server -> {
                    try (HttpClient client = HttpClient.newHttpClient()) {
                      for (String token : List.of("cli-health-token", "wrong-cli-token")) {
                        HttpResponse<String> response =
                            client.send(
                                HttpRequest.newBuilder(
                                        URI.create("http://localhost:" + server.port() + "/health"))
                                    .header("Authorization", "Bearer " + token)
                                    .build(),
                                HttpResponse.BodyHandlers.ofString());
                        statuses.add(response.statusCode());
                        bodies.add(response.body());
                      }
                    } catch (java.io.IOException e) {
                      throw new IllegalStateException(e);
                    }
                  }),
              "token",
              "serve",
              "--dir",
              folder.toString());

      assertThat(code).isZero();
    } finally {
      root.detachAppender(log);
    }
    assertThat(statuses).containsExactly(200, 401);
    assertThat(bodies.get(0))
        .contains("\"status\":\"degraded\"", "\"version\":\"9.8.7\"", "\"commit\":\"abc123\"");
    StringBuilder logged = new StringBuilder();
    log.list.forEach(event -> logged.append(event.getFormattedMessage()).append('\n'));
    assertThat(logged.toString())
        .contains("token server 9.8.7 (abc123)")
        .doesNotContain("cli-health-token", "wrong-cli-token", "\"d\"");
    assertThat(out.toString() + err.toString()).doesNotContain("cli-health-token");
  }
}
