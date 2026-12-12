package org.openfitnessframework.off.deploy.token;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What {@code off-deploy token refresh} needs: where to ask for a token, as which client, for which
 * service, and where to write it.
 *
 * @param tokenUrl the token server's {@code POST /token}, http or https
 * @param clientId the client id
 * @param clientSecretFile the file holding the client secret; read before every attempt
 * @param audience the service the token is for: {@code ofe}, {@code ofc} or {@code ova}
 * @param tokenFile where the token is written
 */
public record TokenRefreshSettings(
    URI tokenUrl, String clientId, Path clientSecretFile, Audience audience, Path tokenFile) {

  /** The token endpoint. */
  public static final String TOKEN_URL_VARIABLE = "OFF_DEPLOY_REFRESH_TOKEN_URL";

  /** The client id. */
  public static final String CLIENT_ID_VARIABLE = "OFF_DEPLOY_REFRESH_CLIENT_ID";

  /** The file with the client secret. */
  public static final String CLIENT_SECRET_FILE_VARIABLE = "OFF_DEPLOY_REFRESH_CLIENT_SECRET_FILE";

  /** The audience. */
  public static final String AUDIENCE_VARIABLE = "OFF_DEPLOY_REFRESH_AUDIENCE";

  /** The token file. */
  public static final String TOKEN_FILE_VARIABLE = "OFF_DEPLOY_REFRESH_TOKEN_FILE";

  /**
   * Reads the settings.
   *
   * @param environment the environment variables
   * @return the settings
   * @throws SettingsException if one is missing or invalid
   */
  public static TokenRefreshSettings of(Map<String, String> environment) throws SettingsException {
    String url = required(environment, TOKEN_URL_VARIABLE);
    URI uri;
    try {
      uri = new URI(url);
    } catch (URISyntaxException e) {
      uri = null;
    }
    if (uri == null
        || uri.getHost() == null
        || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) {
      throw new SettingsException(
          "SETTING_INVALID",
          TOKEN_URL_VARIABLE + " is " + url + ", but it must be an http or https URL. Fix it");
    }
    String client = required(environment, CLIENT_ID_VARIABLE);
    if (!Account.validId(client)) {
      throw new SettingsException(
          "SETTING_INVALID",
          CLIENT_ID_VARIABLE + " is " + client + ", but it must be a client id. Fix it");
    }
    String audience = required(environment, AUDIENCE_VARIABLE);
    Audience parsed =
        Audience.fromId(audience)
            .orElseThrow(() ->
                new SettingsException(
                    "SETTING_INVALID",
                    AUDIENCE_VARIABLE
                        + " is "
                        + audience
                        + ", but it must be ofe, ofc or ova. Fix it"));
    return new TokenRefreshSettings(
        uri,
        client,
        Path.of(required(environment, CLIENT_SECRET_FILE_VARIABLE)),
        parsed,
        Path.of(required(environment, TOKEN_FILE_VARIABLE)));
  }

  private static String required(Map<String, String> environment, String name)
      throws SettingsException {
    @Nullable String value = environment.get(name);
    if (value == null || value.isBlank()) {
      throw new SettingsException("SETTING_MISSING", name + " is not set. Set it");
    }
    return value.strip();
  }
}
