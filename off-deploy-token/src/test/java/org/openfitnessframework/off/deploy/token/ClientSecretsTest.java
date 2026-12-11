package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClientSecretsTest {

  @TempDir Path folder;

  private static ClientSecrets empty() throws TokenFileException {
    return ClientSecrets.parse(ClientSecrets.EMPTY.getBytes(StandardCharsets.UTF_8), "empty");
  }

  // AC-3

  @Test
  void secretsHave256RandomBitsAndOnlyTheirHashIsStored() throws Exception {
    String secret = ClientSecrets.newSecret(TestFiles.seededRandom("a"));
    ClientSecrets secrets = empty().withSecret("ci-acme", secret);

    assertThat(Base64.getUrlDecoder().decode(secret)).hasSize(32);
    assertThat(ClientSecrets.newSecret(TestFiles.seededRandom("b"))).isNotEqualTo(secret);
    String content = new String(secrets.content(), StandardCharsets.UTF_8);
    assertThat(content)
        .doesNotContain(secret)
        .matches(
            "(?s)\\{\"clients\":\\[\n\\{\"id\":\"ci-acme\",\"sha256\":\"[0-9a-f]{64}\"\\}\n\\]\\}\n");
    assertThat(secrets.toString()).isEqualTo("ClientSecrets[ci-acme]").doesNotContain(secret);
    ClientSecrets read = ClientSecrets.parse(secrets.content(), "read");
    assertThat(read.matches("ci-acme", secret)).isTrue();
    assertThat(read.ids()).containsExactly("ci-acme");
  }

  // AC-5, AC-12

  @Test
  void onlyTheCurrentSecretOfAKnownClientMatches() throws Exception {
    String old = ClientSecrets.newSecret(TestFiles.seededRandom("old"));
    String fresh = ClientSecrets.newSecret(TestFiles.seededRandom("new"));
    ClientSecrets secrets = empty().withSecret("c", old).withSecret("c", fresh);

    assertThat(secrets.matches("c", fresh)).isTrue();
    assertThat(secrets.matches("c", old)).isFalse();
    assertThat(secrets.matches("unknown", fresh)).isFalse();
    assertThat(secrets.without("c").matches("c", fresh)).isFalse();
    assertThat(secrets.without("c").contains("c")).isFalse();
    assertThat(secrets.contains("c")).isTrue();
  }

  // AC-21

  @Test
  void differencesNameActiveAccountsWithoutHashAndHashesWithoutActiveAccount() throws Exception {
    Accounts accounts =
        Accounts.of(
            List.of(
                new Account("both", null, List.of(Role.OFE_SUBMIT), null, false),
                new Account("no-hash", null, List.of(Role.OFE_SUBMIT), null, false),
                new Account("gone", null, List.of(Role.OFE_SUBMIT), null, true)));
    ClientSecrets secrets =
        empty().withSecret("both", "s1").withSecret("gone", "s2").withSecret("stranger", "s3");

    assertThat(secrets.differences(accounts)).containsExactly("gone", "no-hash", "stranger");
    assertThat(empty().withSecret("both", "x").withSecret("no-hash", "y").differences(accounts))
        .isEmpty();
  }

  // AC-22

  @Test
  void newFileIsAnEmptyList() throws Exception {
    byte[] content = ClientSecrets.newFile(TestFiles.seededRandom("x"));

    assertThat(new String(content, StandardCharsets.UTF_8)).isEqualTo("{\"clients\":[]}\n");
    assertThat(ClientSecrets.parse(content, "f").ids()).isEmpty();
    assertThat(empty().content()).isEqualTo(content);
  }

  @Test
  void readsAFile() throws Exception {
    Path file = folder.resolve("client-secrets");
    Files.write(file, empty().withSecret("a", "s").content());

    assertThat(ClientSecrets.read(file).matches("a", "s")).isTrue();
    assertThatThrownBy(() -> ClientSecrets.read(folder.resolve("missing")))
        .hasMessageContaining("client-secrets file")
        .hasMessageContaining("is missing");
  }

  @Test
  void invalidFilesAreReportedWithoutTheHash() {
    String hash = "a".repeat(64);
    List<String> contents =
        List.of(
            "not json",
            "{\"clients\":{}}",
            "{\"clients\":[],\"x\":1}",
            "{\"clients\":[1]}",
            "{\"clients\":[{\"id\":\"a\"}]}",
            "{\"clients\":[{\"id\":1,\"sha256\":\"" + hash + "\"}]}",
            "{\"clients\":[{\"id\":\"A\",\"sha256\":\"" + hash + "\"}]}",
            "{\"clients\":[{\"id\":\"a\",\"sha256\":\""
                + hash.toUpperCase(java.util.Locale.ROOT)
                + "\"}]}",
            "{\"clients\":[{\"id\":\"a\",\"sha256\":\"" + hash + "\",\"x\":1}]}",
            "{\"clients\":[{\"id\":\"a\",\"sha256\":\""
                + hash
                + "\"},"
                + "{\"id\":\"a\",\"sha256\":\""
                + hash
                + "\"}]}");
    for (String content : contents) {
      assertThatThrownBy(
              () -> ClientSecrets.parse(content.getBytes(StandardCharsets.UTF_8), "f"), content)
          .isInstanceOf(TokenFileException.class)
          .hasMessageContaining("is not valid")
          .message()
          .doesNotContain(hash)
          .doesNotContain(hash.toUpperCase(java.util.Locale.ROOT));
    }
  }
}
