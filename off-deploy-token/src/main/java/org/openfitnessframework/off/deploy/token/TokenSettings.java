package org.openfitnessframework.off.deploy.token;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * What tokens say about the stack: the issuer, one audience per service and the stack's
 * organisation for accounts without one.
 *
 * @param issuer the {@code iss} of every token, an https URL ending in {@code /}
 * @param audiences the {@code aud} per service, each an https URL ending in {@code /}
 * @param stackOrg the organisation of accounts that name none
 */
public record TokenSettings(String issuer, Map<Audience, String> audiences, String stackOrg) {

  /** Environment variable with the issuer. */
  public static final String ISSUER_VARIABLE = "OFF_DEPLOY_ISSUER";

  /** Environment variable with the stack's organisation. */
  public static final String STACK_ORG_VARIABLE = "OFF_DEPLOY_STACK_ORG";

  /** Checks the values. */
  public TokenSettings {
    Objects.requireNonNull(issuer, "issuer");
    Objects.requireNonNull(stackOrg, "stackOrg");
    EnumMap<Audience, String> copy = new EnumMap<>(Audience.class);
    copy.putAll(audiences);
    if (copy.size() != Audience.values().length) {
      throw new IllegalArgumentException("every service needs an audience");
    }
    audiences = java.util.Collections.unmodifiableMap(copy);
  }

  /**
   * The environment variable with a service's audience, e.g. {@code OFF_DEPLOY_AUDIENCE_OFE}.
   *
   * @param audience the service
   * @return the variable's name
   */
  public static String audienceVariable(Audience audience) {
    return "OFF_DEPLOY_AUDIENCE_" + audience.name();
  }

  /**
   * Reads the settings from the environment.
   *
   * @param environment the environment variables
   * @return the settings
   * @throws SettingsException naming the first setting that is missing or invalid
   */
  public static TokenSettings of(Map<String, String> environment) throws SettingsException {
    String issuer = url(ISSUER_VARIABLE, environment.get(ISSUER_VARIABLE));
    Map<Audience, String> audiences = new EnumMap<>(Audience.class);
    for (Audience audience : Audience.values()) {
      String name = audienceVariable(audience);
      audiences.put(audience, url(name, environment.get(name)));
    }
    String org = environment.get(STACK_ORG_VARIABLE);
    if (org == null || org.isBlank()) {
      throw missing(STACK_ORG_VARIABLE, "local");
    }
    if (!Account.validId(org.strip())) {
      throw new SettingsException(
          "SETTING_INVALID",
          STACK_ORG_VARIABLE
              + " must be 1 to 64 characters of a-z, 0-9, '.', '_' and '-', for example local."
              + " Fix the setting");
    }
    return new TokenSettings(issuer, audiences, org.strip());
  }

  private static SettingsException missing(String name, String example) {
    return new SettingsException(
        "SETTING_MISSING", name + " is not set. Set it, for example " + name + "=" + example);
  }

  private static String url(String name, @Nullable String value) throws SettingsException {
    String example = "https://auth.example.org/";
    if (value == null || value.isBlank()) {
      throw missing(name, example);
    }
    String text = value.strip();
    if (!validUrl(text)) {
      throw new SettingsException(
          "SETTING_INVALID",
          name
              + " must be an https URL ending in /, without user information, query or fragment,"
              + " for example "
              + example
              + ". Fix the setting");
    }
    return text;
  }

  /**
   * Whether a text is a valid issuer or audience: an https URL with a host, ending in {@code /},
   * without user information, query or fragment.
   *
   * @param text the text
   * @return true if valid
   */
  public static boolean validUrl(String text) {
    URI uri;
    try {
      uri = new URI(text);
    } catch (URISyntaxException e) {
      return false;
    }
    return "https".equals(uri.getScheme())
        && uri.getHost() != null
        && uri.getRawUserInfo() == null
        && uri.getRawQuery() == null
        && uri.getRawFragment() == null
        && text.endsWith("/");
  }

  /**
   * The audience of a service.
   *
   * @param audience the service
   * @return its {@code aud}
   */
  public String audience(Audience audience) {
    return Objects.requireNonNull(audiences.get(audience));
  }
}
