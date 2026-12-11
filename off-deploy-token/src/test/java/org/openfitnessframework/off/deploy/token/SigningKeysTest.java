package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.deploy.token.internal.Jwk;

class SigningKeysTest {

  @TempDir Path folder;

  private Path keyFile() {
    return folder.resolve("secrets").resolve("token-keys");
  }

  @Test
  void rotateCreatesTheFirstKeyWithPrivateModes() throws Exception {
    SigningKeys keys = SigningKeys.rotate(keyFile(), TestFiles.seededRandom("first"));

    assertThat(keys.size()).isEqualTo(1);
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(keyFile())))
        .isEqualTo("rw-------");
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(keyFile().getParent())))
        .isEqualTo("rwx------");
    assertThat(SigningKeys.read(keyFile()).currentKid()).isEqualTo(keys.currentKid());
    try (var listing = Files.list(keyFile().getParent())) {
      assertThat(listing.toList()).containsExactly(keyFile());
    }
  }

  @Test
  void newKeyFileHoldsOneValidKeyAndCanBeRotated() throws Exception {
    Files.createDirectories(keyFile().getParent());
    Files.write(keyFile(), SigningKeys.newKeyFile(TestFiles.seededRandom("setup")));

    SigningKeys keys = SigningKeys.read(keyFile());
    assertThat(keys.size()).isEqualTo(1);
    assertThat(keys.thumbprints()).containsExactly(keys.currentKid());
    assertThat(SigningKeys.rotate(keyFile(), TestFiles.seededRandom("next")).size()).isEqualTo(2);
  }

  @Test
  void rotateKeepsThePreviousKeyAndDropsOlderOnes() throws Exception {
    SigningKeys first = SigningKeys.rotate(keyFile(), TestFiles.seededRandom("a"));
    SigningKeys second = SigningKeys.rotate(keyFile(), TestFiles.seededRandom("b"));
    SigningKeys third = SigningKeys.rotate(keyFile(), TestFiles.seededRandom("c"));

    assertThat(second.size()).isEqualTo(2);
    assertThat(kids(second)).containsExactly(second.currentKid(), first.currentKid());
    assertThat(kids(third)).containsExactly(third.currentKid(), second.currentKid());
    assertThat(kids(SigningKeys.read(keyFile()))).isEqualTo(kids(third));
  }

  @Test
  void jwksHoldsOnlyPublicMembers() throws Exception {
    SigningKeys keys = SigningKeys.rotate(keyFile(), TestFiles.seededRandom("jwks"));

    JsonObject jwks = (JsonObject) OffJson.parse(keys.jwks()).value();
    JsonArray list = (JsonArray) jwks.get("keys").orElseThrow();
    assertThat(list.elements()).hasSize(1);
    JsonObject key = (JsonObject) list.elements().get(0);
    assertThat(key.members().keySet())
        .containsExactlyInAnyOrder("kty", "crv", "x", "y", "kid", "alg", "use");
    assertThat(keys.jwksText()).contains("\"crv\":\"P-256\"").doesNotContain("\"d\"");
  }

  @Test
  void kidIsTheThumbprintOfThePublicKey() throws Exception {
    SigningKeys keys = SigningKeys.rotate(keyFile(), TestFiles.seededRandom("kid"));
    JsonObject key =
        (JsonObject)
            ((JsonArray)
                    ((JsonObject) OffJson.parse(keys.jwks()).value()).get("keys").orElseThrow())
                .elements()
                .get(0);
    String x = text(key, "x");
    String y = text(key, "y");

    assertThat(keys.currentKid()).isEqualTo(Jwk.thumbprint(x, y)).hasSize(43);
  }

  @Test
  void toStringNamesOnlyKeyIds() throws Exception {
    SigningKeys keys = SigningKeys.rotate(keyFile(), TestFiles.seededRandom("str"));
    String file = Files.readString(keyFile());

    assertThat(keys.toString()).contains(keys.currentKid()).doesNotContain("\"d\"");
    assertThat(file).contains("\"d\":");
  }

  @Test
  void missingFileIsReported() {
    assertThatThrownBy(() -> SigningKeys.read(keyFile()))
        .isInstanceOf(TokenFileException.class)
        .hasMessageContaining("is missing");
  }

  @Test
  void unreadableFileIsReported() throws Exception {
    assumeFalse(TestFiles.runsAsRoot(), "root reads every file");
    SigningKeys.rotate(keyFile(), TestFiles.seededRandom("unreadable"));
    Files.setPosixFilePermissions(keyFile(), PosixFilePermissions.fromString("---------"));

    assertThatThrownBy(() -> SigningKeys.read(keyFile()))
        .isInstanceOf(TokenFileException.class)
        .hasMessageContaining("cannot be read");
  }

  @Test
  void folderInsteadOfFileIsReported() throws Exception {
    Files.createDirectories(keyFile());

    assertThatThrownBy(() -> SigningKeys.read(keyFile()))
        .isInstanceOf(TokenFileException.class)
        .hasMessageContaining("cannot be read");
  }

  @Test
  void malformedFilesAreReported() throws Exception {
    String valid = validKey("valid");
    String other = validKey("other");
    List<String> contents =
        List.of(
            "not json",
            "[]",
            "{\"keys\":{}}",
            "{\"keys\":[],\"extra\":1}",
            "{\"keys\":[]}",
            "{\"keys\":[" + valid + "," + other + "," + validKey("third") + "]}",
            "{\"keys\":[1]}",
            "{\"keys\":[{\"kty\":\"EC\"}]}",
            "{\"keys\":[" + valid.replaceFirst("\"kid\":\"[^\"]*\"", "\"kid\":\"\"") + "]}",
            "{\"keys\":[" + valid.replaceFirst("\"kid\":\"[^\"]*\"", "\"kid\":1") + "]}",
            "{\"keys\":[" + valid + "," + valid + "]}",
            "{\"keys\":[" + valid.replaceFirst("\"d\":\"[^\"]*\"", "\"d\":\"AA\"") + "]}");
    Files.createDirectories(keyFile().getParent());
    for (String content : contents) {
      Files.writeString(keyFile(), content);
      assertThatThrownBy(() -> SigningKeys.read(keyFile()), content)
          .isInstanceOf(TokenFileException.class)
          .hasMessageContaining("is not valid");
    }
  }

  @Test
  void invalidKeyMessagesHideKeyMaterial() throws Exception {
    String valid = validKey("secret");
    String d = valid.replaceFirst(".*\"d\":\"([^\"]*)\".*", "$1");
    Path file = keyFile();
    Files.createDirectories(file.getParent());
    Files.writeString(
        file, "{\"keys\":[" + valid.replaceFirst("\"use\":\"sig\"", "\"use\":\"enc\"") + "]}");

    assertThatThrownBy(() -> SigningKeys.read(file))
        .isInstanceOf(TokenFileException.class)
        .message()
        .doesNotContain(d);
  }

  @Test
  void rotateRefusesToReplaceAnInvalidFile() throws Exception {
    Files.createDirectories(keyFile().getParent());
    Files.writeString(keyFile(), "garbage");

    assertThatThrownBy(() -> SigningKeys.rotate(keyFile(), TestFiles.seededRandom("x")))
        .isInstanceOf(TokenFileException.class);
    assertThat(Files.readString(keyFile())).isEqualTo("garbage");
  }

  @Test
  void writeFailureIsReported() throws IOException {
    Path blocker = folder.resolve("blocker");
    Files.writeString(blocker, "a file, not a folder");

    assertThatThrownBy(
            () -> SigningKeys.rotate(blocker.resolve("token-keys"), TestFiles.seededRandom("w")))
        .isInstanceOf(TokenFileException.class)
        .hasMessageContaining("cannot be written");
  }

  @Test
  void coordinatesAreAlwaysThirtyTwoBytes() {
    assertThat(Jwk.coordinate(BigInteger.ONE)).hasSize(43).endsWith("AAE");
    assertThat(Jwk.coordinate(BigInteger.TWO.pow(255))).hasSize(43).startsWith("g");
  }

  private String validKey(String seed) throws Exception {
    Path file = folder.resolve("gen-" + seed).resolve("token-keys");
    SigningKeys.rotate(file, TestFiles.seededRandom(seed));
    JsonObject root = (JsonObject) OffJson.parse(Files.readAllBytes(file)).value();
    JsonValue key = ((JsonArray) root.get("keys").orElseThrow()).elements().get(0);
    return new String(Jwk.write(key), StandardCharsets.UTF_8);
  }

  private static List<String> kids(SigningKeys keys) {
    JsonObject jwks = (JsonObject) OffJson.parse(keys.jwks()).value();
    return ((JsonArray) jwks.get("keys").orElseThrow())
        .elements().stream().map(k -> text((JsonObject) k, "kid")).toList();
  }

  private static String text(JsonObject object, String name) {
    return ((org.openfitnessframework.off.core.json.JsonString) object.get(name).orElseThrow())
        .value();
  }
}
