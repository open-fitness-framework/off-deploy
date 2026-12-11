package org.openfitnessframework.off.deploy.token;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Map;

/** Helpers shared by the tests. Keys are generated at test time from a readable seed. */
final class TestFiles {

  /** Token settings of a stack at example.org. */
  static final TokenSettings TOKENS =
      new TokenSettings(
          "https://auth.example.org/",
          Map.of(
              Audience.OFE, "https://ofe.example.org/",
              Audience.OFC, "https://ofc.example.org/",
              Audience.OVA, "https://ova.example.org/"),
          "example.org");

  private TestFiles() {}

  static SecureRandom seededRandom(String seed) {
    try {
      SecureRandom random = SecureRandom.getInstance("SHA1PRNG");
      random.setSeed(seed.getBytes(StandardCharsets.UTF_8));
      return random;
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static boolean runsAsRoot() {
    return "root".equals(System.getProperty("user.name"));
  }

  /**
   * Creates a key file with one key that signs now, or adds a next key to an existing one, as
   * {@code token rotate} does.
   */
  static SigningKeys rotate(Path file, SecureRandom random) throws Exception {
    SigningKeys keys =
        Files.exists(file)
            ? SigningKeys.read(file).rotate(Instant.now(), random).keys()
            : SigningKeys.first(Instant.now(), random);
    Files.createDirectories(file.toAbsolutePath().getParent());
    Files.write(file, keys.content());
    return keys;
  }

  /** Writes an accounts file without accounts and an empty client-secrets file. */
  static void emptyAccounts(TokenServerSettings settings) throws IOException {
    Files.writeString(settings.accountsFile(), "accounts: []\n");
    Files.createDirectories(settings.clientSecretsFile().getParent());
    Files.writeString(settings.clientSecretsFile(), ClientSecrets.EMPTY);
  }
}
