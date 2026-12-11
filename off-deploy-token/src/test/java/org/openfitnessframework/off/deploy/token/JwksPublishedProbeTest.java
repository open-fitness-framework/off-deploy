package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.deploy.token.internal.HealthComponent.Outcome;
import org.openfitnessframework.off.deploy.token.internal.JwksPublishedProbe;

class JwksPublishedProbeTest {

  @TempDir static Path certificates;
  @TempDir Path folder;

  private static TestTls tls;
  private SigningKeys keys;

  @BeforeAll
  static void startServer() throws Exception {
    tls = TestTls.start(certificates);
  }

  @AfterAll
  static void stopServer() {
    tls.close();
  }

  @BeforeEach
  void keys() throws Exception {
    keys = SigningKeys.rotate(folder.resolve("keys"), TestFiles.seededRandom("published"));
  }

  private Outcome check(String path) {
    return probe(URI.create(tls.url(path)), tls.caFile()).check();
  }

  private JwksPublishedProbe probe(URI url, Path caFile) {
    return new JwksPublishedProbe(url, caFile, keys::thumbprints, Duration.ofMillis(800));
  }

  @Test
  void upWhenThePublishedJwksHoldsTheOwnKeys() {
    tls.answer("/jwks.json", TestTls.Answer.ok(keys.jwksText()));

    assertThat(check("/jwks.json")).isEqualTo(Outcome.UP);
  }

  @Test
  void upWithBothKeysDuringARotation() throws Exception {
    keys = SigningKeys.rotate(folder.resolve("keys"), TestFiles.seededRandom("second"));
    tls.answer("/jwks.json", TestTls.Answer.ok(keys.jwksText()));

    assertThat(keys.size()).isEqualTo(2);
    assertThat(check("/jwks.json").up()).isTrue();
  }

  @Test
  void keysDifferAfterARotationThatWasNotPublished() throws Exception {
    tls.answer("/jwks.json", TestTls.Answer.ok(keys.jwksText()));
    keys = SigningKeys.rotate(folder.resolve("keys"), TestFiles.seededRandom("unpublished"));

    assertThat(check("/jwks.json").error()).isEqualTo("keys differ");
  }

  @Test
  void aKeyOfAnotherKindNeverMatches() {
    String jwks =
        keys.jwksText().replace("]}", ",{\"kty\":\"OKP\",\"crv\":\"Ed25519\",\"x\":\"AA\"}]}");
    tls.answer("/jwks.json", TestTls.Answer.ok(jwks));

    assertThat(check("/jwks.json").error()).isEqualTo("keys differ");
  }

  @Test
  void notConfigured() {
    Outcome outcome = new JwksPublishedProbe(null, null, keys::thumbprints).check();

    assertThat(outcome.up()).isFalse();
    assertThat(outcome.error()).isEqualTo("not configured");
  }

  @Test
  void ownKeysThatDoNotLoad() {
    Outcome outcome =
        new JwksPublishedProbe(URI.create(tls.url("/jwks.json")), tls.caFile(), () -> null).check();

    assertThat(outcome.error()).isEqualTo("own keys not loadable");
  }

  @Test
  void aCaFileThatDoesNotLoad() throws Exception {
    Path garbage = Files.writeString(folder.resolve("garbage.pem"), "not a certificate");
    Path empty = Files.writeString(folder.resolve("empty.pem"), "");
    URI url = URI.create(tls.url("/jwks.json"));

    assertThat(probe(url, garbage).check().error()).isEqualTo("ca file not loadable");
    assertThat(probe(url, empty).check().error()).isEqualTo("ca file not loadable");
    assertThat(probe(url, folder.resolve("missing.pem")).check().error())
        .isEqualTo("ca file not loadable");
  }

  @Test
  void anUntrustedCertificateFailsTls() {
    tls.answer("/jwks.json", TestTls.Answer.ok(keys.jwksText()));

    Outcome outcome =
        new JwksPublishedProbe(
                URI.create(tls.url("/jwks.json")), null, keys::thumbprints, Duration.ofSeconds(2))
            .check();

    assertThat(outcome.error()).isEqualTo("tls failed");
  }

  @Test
  void otherStatusesAndRedirectsAreNotFollowed() {
    tls.answer("/moved", new TestTls.Answer(302, Map.of("Location", tls.url("/jwks.json")), ""));
    tls.answer("/jwks.json", TestTls.Answer.ok(keys.jwksText()));

    assertThat(check("/moved").error()).isEqualTo("status 302");
    assertThat(check("/missing").error()).isEqualTo("status 404");
  }

  @Test
  void aBodyBeyondTheLimitIsRefused() {
    String big = "{\"keys\":[],\"pad\":\"" + "x".repeat(JwksPublishedProbe.MAX_BYTES) + "\"}";
    tls.answer("/big", TestTls.Answer.ok(big));

    assertThat(check("/big").error()).isEqualTo("too large");
  }

  @Test
  void somethingElseThanAJwks() {
    tls.answer("/html", TestTls.Answer.ok("<html></html>"));
    tls.answer("/no-keys", TestTls.Answer.ok("{\"other\":[]}"));
    tls.answer("/not-objects", TestTls.Answer.ok("{\"keys\":[1]}"));

    assertThat(check("/html").error()).isEqualTo("not a JWKS");
    assertThat(check("/no-keys").error()).isEqualTo("not a JWKS");
    assertThat(check("/not-objects").error()).isEqualTo("not a JWKS");
  }

  @Test
  void aServerThatDoesNotAnswerTimesOut() throws Exception {
    try (ServerSocket silent = new ServerSocket(0)) {
      Thread holder =
          Thread.ofVirtual()
              .start(() -> {
                try {
                  Socket connection = silent.accept();
                  try {
                    Thread.sleep(30_000);
                  } finally {
                    connection.close();
                  }
                } catch (Exception e) {
                  // ends with the test
                }
              });
      try {
        Outcome outcome =
            probe(
                    URI.create("https://localhost:" + silent.getLocalPort() + "/jwks.json"),
                    tls.caFile())
                .check();

        assertThat(outcome.error()).isEqualTo("timeout");
      } finally {
        holder.interrupt();
      }
    }
  }

  @Test
  void aClosedPortFailsTheConnection() throws Exception {
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }

    Outcome outcome =
        probe(URI.create("https://localhost:" + port + "/jwks.json"), tls.caFile()).check();

    assertThat(outcome.error()).isEqualTo("connection failed");
  }

  @Test
  void theOutcomeNeverShowsTheUrl() {
    Outcome outcome = check("/missing");

    assertThat(String.valueOf(outcome.error()) + outcome.detail()).doesNotContain("localhost");
    assertThat(Set.of("status 404")).contains(outcome.error());
  }
}
