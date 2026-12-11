package org.openfitnessframework.off.deploy.token;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * What the health endpoints need from the environment.
 *
 * @param tokenFile the file holding the token for {@code /health}; without it {@code /health}
 *     always answers 401
 * @param publicJwksUrl the HTTPS URL of the JWKS as served through the proxy; without it the
 *     component {@code jwks-published} is down with {@code not configured}
 * @param caFile a PEM file with extra CA certificates for fetching {@code publicJwksUrl}
 * @param version the release version reported by {@code /health}
 * @param commit the git commit reported by {@code /health}
 */
public record HealthSettings(
    @Nullable Path tokenFile,
    @Nullable URI publicJwksUrl,
    @Nullable Path caFile,
    String version,
    String commit) {

  /** The variable that must not be set: the token is read only from a file. */
  public static final String TOKEN_VARIABLE = "HEALTH_TOKEN";

  /** Environment variable naming the health token file. */
  public static final String TOKEN_FILE_VARIABLE = "HEALTH_TOKEN_FILE";

  /** Environment variable with the public JWKS URL. */
  public static final String PUBLIC_JWKS_URL_VARIABLE = "OFF_DEPLOY_PUBLIC_JWKS_URL";

  /** Environment variable naming a PEM file with extra CA certificates. */
  public static final String CA_FILE_VARIABLE = "OFF_DEPLOY_CA_FILE";

  /** Environment variable with the release version, set by the image. */
  public static final String VERSION_VARIABLE = "APP_VERSION";

  /** Environment variable with the git commit, set by the image. */
  public static final String COMMIT_VARIABLE = "GIT_COMMIT";

  /** The version outside the image when the JAR has none. */
  public static final String DEVELOPMENT_VERSION = "development";

  /** The commit outside the image. */
  public static final String UNKNOWN_COMMIT = "unknown";

  /** Checks the values. */
  public HealthSettings {
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(commit, "commit");
  }

  /**
   * Reads the settings from the environment.
   *
   * @param environment the environment variables
   * @return the settings
   * @throws SettingsException if {@code HEALTH_TOKEN} is set or the public JWKS URL is not an HTTPS
   *     URL
   */
  public static HealthSettings of(Map<String, String> environment) throws SettingsException {
    if (environment.containsKey(TOKEN_VARIABLE)) {
      throw new SettingsException(
          "HEALTH_TOKEN_IN_ENVIRONMENT",
          "the environment variable "
              + TOKEN_VARIABLE
              + " is set, but the token server reads the health token only from the file named by "
              + TOKEN_FILE_VARIABLE
              + ". Remove "
              + TOKEN_VARIABLE
              + " and put the token into that file");
    }
    String implementationVersion = HealthSettings.class.getPackage().getImplementationVersion();
    return new HealthSettings(
        path(environment.get(TOKEN_FILE_VARIABLE)),
        jwksUrl(environment.get(PUBLIC_JWKS_URL_VARIABLE)),
        path(environment.get(CA_FILE_VARIABLE)),
        text(
            environment.get(VERSION_VARIABLE),
            implementationVersion == null ? DEVELOPMENT_VERSION : implementationVersion),
        text(environment.get(COMMIT_VARIABLE), UNKNOWN_COMMIT));
  }

  /**
   * Settings without a token, without a public JWKS URL, for tests and development.
   *
   * @return the settings
   */
  public static HealthSettings none() {
    return new HealthSettings(null, null, null, DEVELOPMENT_VERSION, UNKNOWN_COMMIT);
  }

  private static @Nullable Path path(@Nullable String value) {
    return value == null || value.isBlank() ? null : Path.of(value.strip());
  }

  private static String text(@Nullable String value, String fallback) {
    return value == null || value.isBlank() ? fallback : value.strip();
  }

  private static @Nullable URI jwksUrl(@Nullable String value) throws SettingsException {
    if (value == null || value.isBlank()) {
      return null;
    }
    SettingsException invalid =
        new SettingsException(
            "SETTING_INVALID",
            PUBLIC_JWKS_URL_VARIABLE
                + " must be an https URL without user information, for example"
                + " https://auth.example.org/.well-known/jwks.json. Fix the setting");
    URI uri;
    try {
      uri = new URI(value.strip());
    } catch (URISyntaxException e) {
      throw invalid;
    }
    String scheme = uri.getScheme();
    if (scheme == null
        || !scheme.toLowerCase(Locale.ROOT).equals("https")
        || uri.getHost() == null
        || uri.getRawUserInfo() != null) {
      throw invalid;
    }
    return uri;
  }
}
