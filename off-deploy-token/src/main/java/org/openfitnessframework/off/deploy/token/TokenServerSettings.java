package org.openfitnessframework.off.deploy.token;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Where the token server listens and which files it reads.
 *
 * @param port the HTTP port; {@code 0} picks a free one
 * @param keysFile the signing-key file
 * @param accountsFile the accounts file
 * @param clientSecretsFile the file with the client-secret hashes
 */
public record TokenServerSettings(
    int port, Path keysFile, Path accountsFile, Path clientSecretsFile) {

  /** The HTTP port of the token server in the container. */
  public static final int DEFAULT_PORT = 8080;

  /** Environment variable naming the signing-key file. */
  public static final String KEYS_FILE_VARIABLE = "OFF_DEPLOY_TOKEN_KEYS_FILE";

  /** Environment variable naming the accounts file. */
  public static final String ACCOUNTS_FILE_VARIABLE = "OFF_DEPLOY_ACCOUNTS_FILE";

  /** Environment variable naming the client-secret hashes file. */
  public static final String CLIENT_SECRETS_FILE_VARIABLE = "OFF_DEPLOY_CLIENT_SECRETS_FILE";

  /** The client-secret hashes file inside the deployment folder. */
  public static final String DEFAULT_CLIENT_SECRETS_FILE = "secrets/client-secrets";

  /** The signing-key file inside the deployment folder. */
  public static final String DEFAULT_KEYS_FILE = "secrets/token-keys";

  /** The accounts file inside the deployment folder. */
  public static final String DEFAULT_ACCOUNTS_FILE = "accounts.yaml";

  /** Checks the values. */
  public TokenServerSettings {
    if (port < 0 || port > 65_535) {
      throw new IllegalArgumentException("the port must be between 0 and 65535");
    }
    Objects.requireNonNull(keysFile, "keysFile");
    Objects.requireNonNull(accountsFile, "accountsFile");
    Objects.requireNonNull(clientSecretsFile, "clientSecretsFile");
  }

  /**
   * The settings for a deployment folder: the files inside it, unless the environment names others.
   *
   * @param environment the environment variables
   * @param folder the deployment folder
   * @return the settings with {@link #DEFAULT_PORT}
   */
  public static TokenServerSettings of(Map<String, String> environment, Path folder) {
    return new TokenServerSettings(
        DEFAULT_PORT,
        file(environment.get(KEYS_FILE_VARIABLE), folder, DEFAULT_KEYS_FILE),
        file(environment.get(ACCOUNTS_FILE_VARIABLE), folder, DEFAULT_ACCOUNTS_FILE),
        file(environment.get(CLIENT_SECRETS_FILE_VARIABLE), folder, DEFAULT_CLIENT_SECRETS_FILE));
  }

  private static Path file(@Nullable String value, Path folder, String fallback) {
    return value == null || value.isBlank() ? folder.resolve(fallback) : Path.of(value);
  }

  /**
   * The same settings with another port.
   *
   * @param newPort the port
   * @return the settings
   */
  public TokenServerSettings withPort(int newPort) {
    return new TokenServerSettings(newPort, keysFile, accountsFile, clientSecretsFile);
  }
}
