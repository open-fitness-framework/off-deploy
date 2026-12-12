package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TokenServerTest {

  @TempDir Path folder;

  private final HttpClient client = HttpClient.newHttpClient();
  private TokenServerSettings settings;
  private TokenServer server;

  @BeforeEach
  void start() throws Exception {
    settings = TokenServerSettings.of(Map.of(), folder).withPort(0);
    server = TokenServer.start(settings, TestFiles.TOKENS, HealthSettings.none());
  }

  @AfterEach
  void stop() {
    server.close();
    client.close();
  }

  private HttpResponse<String> get(String path) throws Exception {
    return client.send(
        HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + path)).build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private void provideKeysAndAccounts() throws Exception {
    TestFiles.rotate(settings.keysFile(), TestFiles.seededRandom("server"));
    TestFiles.emptyAccounts(settings);
  }

  @Test
  void readyWhenKeysAndAccountsLoad() throws Exception {
    provideKeysAndAccounts();

    assertThat(get("/livez").statusCode()).isEqualTo(200);
    HttpResponse<String> readyz = get("/readyz");
    assertThat(readyz.statusCode()).isEqualTo(200);
    assertThat(readyz.body()).isEqualTo("ready");
  }

  @Test
  void missingSigningKeyMakesOnlyReadyzFail() throws Exception {
    TestFiles.emptyAccounts(settings);

    assertThat(get("/livez").statusCode()).isEqualTo(200);
    HttpResponse<String> readyz = get("/readyz");
    assertThat(readyz.statusCode()).isEqualTo(503);
    assertThat(readyz.body()).isEqualTo("not ready").doesNotContain("token-keys");
  }

  @Test
  void missingAccountsMakeOnlyReadyzFail() throws Exception {
    TestFiles.rotate(settings.keysFile(), TestFiles.seededRandom("server"));

    assertThat(get("/livez").statusCode()).isEqualTo(200);
    assertThat(get("/readyz").statusCode()).isEqualTo(503);
  }

  @Test
  void unreadableInputsMakeOnlyReadyzFail() throws Exception {
    assumeFalse(TestFiles.runsAsRoot(), "root reads every file");
    provideKeysAndAccounts();
    Files.setPosixFilePermissions(
        settings.accountsFile(), PosixFilePermissions.fromString("---------"));
    assertThat(get("/readyz").statusCode()).isEqualTo(503);

    Files.setPosixFilePermissions(
        settings.accountsFile(), PosixFilePermissions.fromString("rw-------"));
    Files.setPosixFilePermissions(
        settings.keysFile(), PosixFilePermissions.fromString("---------"));
    assertThat(get("/readyz").statusCode()).isEqualTo(503);
    assertThat(get("/livez").statusCode()).isEqualTo(200);
  }

  @Test
  void accountsThatDoNotParseMakeReadyzFail() throws Exception {
    provideKeysAndAccounts();
    Files.writeString(settings.accountsFile(), "accounts: [");

    assertThat(get("/readyz").statusCode()).isEqualTo(503);
  }

  @Test
  void jwksServesThePublicKeysAndFollowsRotation() throws Exception {
    provideKeysAndAccounts();
    HttpResponse<String> first = get("/.well-known/jwks.json");

    assertThat(first.statusCode()).isEqualTo(200);
    assertThat(first.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/json"));
    assertThat(first.body())
        .isEqualTo(SigningKeys.read(settings.keysFile()).jwksText())
        .doesNotContain("\"d\"");

    SigningKeys rotated = TestFiles.rotate(settings.keysFile(), TestFiles.seededRandom("next"));
    assertThat(get("/.well-known/jwks.json").body()).isEqualTo(rotated.jwksText());
  }

  @Test
  void jwksWithoutKeysIsUnavailable() throws Exception {
    HttpResponse<String> response = get("/.well-known/jwks.json");

    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
    assertThat(response.body()).contains("\"status\":503").doesNotContain(folder.toString());
  }

  @Test
  void warmUpAtStartLeavesNoLogLineTokenOrKey() throws Exception {
    provideKeysAndAccounts();
    String jwksBefore = get("/.well-known/jwks.json").body();
    TokenServerSettings other = TokenServerSettings.of(Map.of(), folder).withPort(0);
    try (LogCapture log = new LogCapture();
        TokenServer warmed = TokenServer.start(other, TestFiles.TOKENS, HealthSettings.none())) {
      HttpResponse<String> jwks =
          client.send(
              HttpRequest.newBuilder(
                      URI.create("http://localhost:" + warmed.port() + "/.well-known/jwks.json"))
                  .build(),
              HttpResponse.BodyHandlers.ofString());

      assertThat(jwks.body()).as("the warm-up key is never published").isEqualTo(jwksBefore);
      assertThat(log.text())
          .doesNotContain("event=")
          .doesNotContain("eyJ")
          .doesNotContain("warm-up of the token endpoint failed");
    }
  }
}
