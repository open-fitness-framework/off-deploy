package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.deploy.token.internal.Jwk;

class SigningKeysTest {

  private static final Instant T0 = Instant.parse("2026-12-11T10:00:00Z");

  @TempDir Path folder;

  private Path keyFile() {
    return folder.resolve("token-keys");
  }

  private static SigningKeys parse(SigningKeys keys) throws TokenFileException {
    return SigningKeys.parse(keys.content(), "test");
  }

  @Test
  void firstKeySignsAtOnceAndSurvivesTheFile() throws Exception {
    SigningKeys keys = SigningKeys.first(T0, TestFiles.seededRandom("first"));

    assertThat(keys.size()).isEqualTo(1);
    assertThat(keys.legacy()).isFalse();
    SigningKeys read = parse(keys);
    assertThat(read.signingKey(T0).kid()).isEqualTo(keys.signingKey(T0).kid());
    assertThat(read.signingKey(T0).signsFrom()).isEqualTo(T0);
    assertThat(new String(keys.content(), StandardCharsets.UTF_8))
        .contains("\"signsFrom\":\"2026-12-11T10:00:00Z\"")
        .contains("\"d\":")
        .endsWith("\n");
  }

  @Test
  void newKeyFileHoldsOneKeyThatSignsNow() throws Exception {
    SigningKeys keys =
        SigningKeys.parse(SigningKeys.newKeyFile(TestFiles.seededRandom("setup"), T0), "new");

    assertThat(keys.keys()).hasSize(1);
    assertThat(keys.thumbprints()).containsExactly(keys.signingKey(T0).kid());
  }

  // AC-16, AC-17

  @Test
  void rotateAddsANextKeyThatSignsTenMinutesLater() throws Exception {
    SigningKeys first = SigningKeys.first(T0, TestFiles.seededRandom("a"));
    Instant rotateAt = T0.plus(Duration.ofHours(1));

    SigningKeys.Rotation rotation = first.rotate(rotateAt, TestFiles.seededRandom("b"));

    assertThat(rotation.changed()).isTrue();
    SigningKeys.Key next = java.util.Objects.requireNonNull(rotation.added());
    assertThat(next).isNotNull();
    assertThat(next.signsFrom()).isEqualTo(rotateAt.plus(Duration.ofMinutes(10)));
    SigningKeys keys = parse(rotation.keys());
    assertThat(keys.size()).isEqualTo(2);
    assertThat(kids(keys)).containsExactly(next.kid(), first.signingKey(T0).kid());
    String current = first.signingKey(T0).kid();
    assertThat(keys.signingKey(rotateAt).kid()).isEqualTo(current);
    assertThat(keys.signingKey(next.signsFrom().minusSeconds(1)).kid()).isEqualTo(current);
    assertThat(keys.signingKey(next.signsFrom()).kid()).isEqualTo(next.kid());
  }

  @Test
  void rotateWhileANextKeyWaitsAddsNoKey() throws Exception {
    SigningKeys keys =
        SigningKeys.first(T0, TestFiles.seededRandom("a"))
            .rotate(T0, TestFiles.seededRandom("b"))
            .keys();

    SigningKeys.Rotation again = keys.rotate(T0.plusSeconds(60), TestFiles.seededRandom("c"));

    assertThat(again.added()).isNull();
    assertThat(again.waiting()).isNotNull();
    assertThat(again.changed()).isFalse();
    assertThat(again.keys().size()).isEqualTo(2);
  }

  // AC-18

  @Test
  void previousKeyIsKeptForADayAndSixtySecondsThenRemoved() throws Exception {
    SigningKeys keys =
        SigningKeys.first(T0, TestFiles.seededRandom("a"))
            .rotate(T0, TestFiles.seededRandom("b"))
            .keys();
    String previous = keys.signingKey(T0).kid();
    Instant stopped = T0.plus(SigningKeys.NEXT_KEY_DELAY);

    SigningKeys.Rotation within =
        keys.rotate(stopped.plus(SigningKeys.RETENTION), TestFiles.seededRandom("c"));
    assertThat(within.removed()).isEmpty();
    assertThat(within.kept()).containsEntry(previous, stopped.plus(SigningKeys.RETENTION));
    assertThat(within.keys().key(previous)).isPresent();

    SigningKeys.Rotation after =
        keys.rotate(
            stopped.plus(SigningKeys.RETENTION).plusSeconds(1), TestFiles.seededRandom("d"));
    assertThat(after.removed()).containsExactly(previous);
    assertThat(after.keys().key(previous)).isEmpty();
    assertThat(after.added()).isNotNull();
    assertThat(after.keys().size()).isEqualTo(2);
  }

  // AC-20

  @Test
  void emergencyLeavesOneKeyThatSignsAtOnce() throws Exception {
    SigningKeys keys = SigningKeys.emergency(T0, TestFiles.seededRandom("e"));

    assertThat(keys.size()).isEqualTo(1);
    assertThat(keys.signingKey(T0).signsFrom()).isEqualTo(T0);
  }

  // EC-1

  @Test
  void aClockBehindEveryKeyUsesTheEarliestKey() throws Exception {
    SigningKeys keys = SigningKeys.first(T0, TestFiles.seededRandom("a"));

    assertThat(keys.signingKey(T0.minusSeconds(3600)).kid()).isEqualTo(keys.keys().get(0).kid());
  }

  // EC-8

  @Test
  void proj2FormatIsReadAndTurnedIntoTheNewFormatOnRotate() throws Exception {
    String current = legacyKey("current");
    String previous = legacyKey("previous");
    byte[] legacy =
        ("{\"keys\":[" + current + "," + previous + "]}").getBytes(StandardCharsets.UTF_8);

    SigningKeys keys = SigningKeys.parse(legacy, "legacy");
    assertThat(keys.legacy()).isTrue();
    String currentKid = kid(current);
    assertThat(keys.signingKey(T0).kid()).isEqualTo(currentKid);
    assertThat(keys.thumbprints()).hasSize(2);

    SigningKeys.Rotation rotation = keys.rotate(T0, TestFiles.seededRandom("next"));
    assertThat(rotation.changed()).isTrue();
    assertThat(rotation.kept()).containsEntry(kid(previous), T0.plus(SigningKeys.RETENTION));
    SigningKeys written = parse(rotation.keys());
    assertThat(written.legacy()).isFalse();
    assertThat(written.size()).isEqualTo(3);
    assertThat(written.signingKey(T0).kid()).isEqualTo(currentKid);

    byte[] single = ("{\"keys\":[" + current + "]}").getBytes(StandardCharsets.UTF_8);
    assertThat(SigningKeys.parse(single, "one").signingKey(T0).kid()).isEqualTo(currentKid);
  }

  @Test
  void jwksHoldsOnlyPublicMembersLatestFirst() throws Exception {
    SigningKeys keys =
        SigningKeys.first(T0, TestFiles.seededRandom("jwks"))
            .rotate(T0, TestFiles.seededRandom("next"))
            .keys();

    JsonObject jwks = (JsonObject) OffJson.parse(keys.jwks()).value();
    JsonArray list = (JsonArray) jwks.get("keys").orElseThrow();
    assertThat(list.elements()).hasSize(2);
    JsonObject key = (JsonObject) list.elements().get(0);
    assertThat(key.members().keySet())
        .containsExactlyInAnyOrder("kty", "crv", "x", "y", "kid", "alg", "use");
    assertThat(keys.jwksText()).contains("\"crv\":\"P-256\"").doesNotContain("\"d\"");
    assertThat(text(key, "kid")).isEqualTo(Jwk.thumbprint(text(key, "x"), text(key, "y")));
  }

  @Test
  void toStringNamesOnlyKeyIds() throws Exception {
    SigningKeys keys = SigningKeys.first(T0, TestFiles.seededRandom("str"));

    assertThat(keys.toString()).contains(keys.signingKey(T0).kid()).doesNotContain("\"d\"");
    assertThat(keys.signingKey(T0).toString()).contains("signs from");
  }

  @Test
  void missingUnreadableAndFolderFilesAreReported() throws Exception {
    assertThatThrownBy(() -> SigningKeys.read(keyFile()))
        .isInstanceOf(TokenFileException.class)
        .hasMessageContaining("is missing");
    Files.createDirectories(folder.resolve("dir"));
    assertThatThrownBy(() -> SigningKeys.read(folder.resolve("dir")))
        .hasMessageContaining("cannot be read");
    assumeFalse(TestFiles.runsAsRoot(), "root reads every file");
    Files.write(keyFile(), SigningKeys.newKeyFile(TestFiles.seededRandom("u"), T0));
    Files.setPosixFilePermissions(keyFile(), PosixFilePermissions.fromString("---------"));
    assertThatThrownBy(() -> SigningKeys.read(keyFile()))
        .hasMessageContaining("cannot be read: no access");
  }

  @Test
  void malformedFilesAreReported() throws Exception {
    String valid = legacyKey("valid");
    String wrapped = "{\"jwk\":" + valid + ",\"signsFrom\":\"2026-12-11T10:00:00Z\"}";
    List<String> contents =
        List.of(
            "not json",
            "[]",
            "{\"keys\":{}}",
            "{\"keys\":[],\"extra\":1}",
            "{\"keys\":[]}",
            "{\"keys\":[" + valid + "," + legacyKey("other") + "," + legacyKey("third") + "]}",
            "{\"keys\":[1]}",
            "{\"keys\":[{\"kty\":\"EC\"}]}",
            "{\"keys\":[" + valid.replaceFirst("\"kid\":\"[^\"]*\"", "\"kid\":\"\"") + "]}",
            "{\"keys\":[" + valid.replaceFirst("\"kid\":\"[^\"]*\"", "\"kid\":1") + "]}",
            "{\"keys\":[" + valid + "," + valid + "]}",
            "{\"keys\":[" + valid.replaceFirst("\"d\":\"[^\"]*\"", "\"d\":\"AA\"") + "]}",
            "{\"keys\":[{\"jwk\":" + valid + "}]}",
            "{\"keys\":[{\"jwk\":" + valid + ",\"signsFrom\":\"yesterday\"}]}",
            "{\"keys\":[{\"jwk\":" + valid + ",\"signsFrom\":1}]}",
            "{\"keys\":[" + wrapped + "," + wrapped.replace(valid, legacyKey("x")) + "]}",
            "{\"keys\":[" + wrapped + ",{\"jwk\":1,\"signsFrom\":\"2026-12-11T11:00:00Z\"}]}");
    for (String content : contents) {
      assertThatThrownBy(
              () -> SigningKeys.parse(content.getBytes(StandardCharsets.UTF_8), "f"), content)
          .isInstanceOf(TokenFileException.class)
          .hasMessageContaining("is not valid");
    }
  }

  @Test
  void invalidKeyMessagesHideKeyMaterial() throws Exception {
    String valid = legacyKey("secret");
    String d = valid.replaceFirst(".*\"d\":\"([^\"]*)\".*", "$1");
    byte[] content =
        ("{\"keys\":[" + valid.replaceFirst("\"use\":\"sig\"", "\"use\":\"enc\"") + "]}")
            .getBytes(StandardCharsets.UTF_8);

    assertThatThrownBy(() -> SigningKeys.parse(content, "f"))
        .isInstanceOf(TokenFileException.class)
        .message()
        .doesNotContain(d);
  }

  @Test
  void coordinatesAreAlwaysThirtyTwoBytes() {
    assertThat(Jwk.coordinate(BigInteger.ONE)).hasSize(43).endsWith("AAE");
    assertThat(Jwk.coordinate(BigInteger.TWO.pow(255))).hasSize(43).startsWith("g");
  }

  /** A private JWK in the PROJ-2 format, generated at test time. */
  private static String legacyKey(String seed) {
    SigningKeys keys = SigningKeys.first(T0, TestFiles.seededRandom(seed));
    JsonObject root = (JsonObject) OffJson.parse(keys.content()).value();
    JsonObject wrapper =
        (JsonObject) ((JsonArray) root.get("keys").orElseThrow()).elements().get(0);
    JsonValue jwk = wrapper.get("jwk").orElseThrow();
    return new String(Jwk.write(jwk), StandardCharsets.UTF_8);
  }

  private static String kid(String jwk) {
    return jwk.replaceFirst(".*\"kid\":\"([^\"]*)\".*", "$1");
  }

  private static List<String> kids(SigningKeys keys) {
    JsonObject jwks = (JsonObject) OffJson.parse(keys.jwks()).value();
    return ((JsonArray) jwks.get("keys").orElseThrow())
        .elements().stream().map(k -> text((JsonObject) k, "kid")).toList();
  }

  private static String text(JsonObject object, String name) {
    return ((JsonString) object.get(name).orElseThrow()).value();
  }
}
