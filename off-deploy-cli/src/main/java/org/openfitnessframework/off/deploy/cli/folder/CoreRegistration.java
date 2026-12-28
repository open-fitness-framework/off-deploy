package org.openfitnessframework.off.deploy.cli.folder;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.deploy.token.SigningKeys;

/**
 * PROJ-5's own settings and secrets: the release reference, the stack name, the mode and host
 * names, the token signing keys and the token server's health token.
 */
public final class CoreRegistration implements FolderRegistration {

  /** The release reference. */
  public static final String IMAGE = "OFF_DEPLOY_IMAGE";

  /** The Compose project name. */
  public static final String STACK_NAME = "STACK_NAME";

  /** The token signing keys' file in {@code secrets/}. */
  public static final String TOKEN_KEYS = "token-keys";

  /** The token server's health token's file in {@code secrets/}. */
  public static final String HEALTH_TOKEN = "token-server-health-token";

  /** The number of random bytes in a health token: 256 bits. */
  static final int HEALTH_TOKEN_BYTES = 32;

  /** Creates the registration (for the ServiceLoader). */
  public CoreRegistration() {}

  @Override
  public List<Setting> settings() {
    List<Setting> settings = new ArrayList<>();
    settings.add(
        new Setting(
            IMAGE,
            SettingsGroup.RELEASE,
            "The off-deploy release this folder runs, with tag and digest; changed only by"
                + " off-deploy upgrade and off-deploy rollback",
            "",
            "written by off-deploy setup --image",
            "ghcr.io/open-fitness-framework/off-deploy:1.0.0@sha256:<64 hex digits>",
            Names::releaseImage,
            true));
    settings.add(
        new Setting(
            STACK_NAME,
            SettingsGroup.IDENTITY,
            "The name of the stack's Compose project on this host; its containers and volumes"
                + " carry it, so it must be unique per host",
            "",
            "the folder's name, in lower case",
            "off-production",
            Names::projectName,
            true));
    settings.add(
        new Setting(
            HostNames.MODE,
            SettingsGroup.HOSTS,
            "local: the stack answers at *.localhost on this host; domain: the stack answers at"
                + " public host names under DOMAIN with certificates from an ACME CA",
            HostNames.LOCAL,
            HostNames.LOCAL,
            HostNames.DOMAIN_MODE,
            value ->
                value.equals(HostNames.LOCAL) || value.equals(HostNames.DOMAIN_MODE)
                    ? null
                    : "be local or domain",
            true));
    settings.add(
        Setting.optional(
            HostNames.DOMAIN,
            SettingsGroup.HOSTS,
            "The domain in domain mode; the host names ofe., ofc., ova. and auth. under it are"
                + " derived from it",
            "",
            "example.org",
            Names::dnsName));
    for (Map.Entry<String, String> service : HostNames.OVERRIDES.entrySet()) {
      settings.add(
          Setting.optional(
              service.getValue(),
              SettingsGroup.HOSTS,
              "Overrides the host name of "
                  + label(service.getKey())
                  + " in domain mode (empty: "
                  + service.getKey()
                  + ".<DOMAIN>)",
              "",
              service.getKey() + ".example.net",
              Names::dnsName));
    }
    return List.copyOf(settings);
  }

  private static String label(String service) {
    return switch (service) {
      case "ofe" -> "the OFE (engine)";
      case "ofc" -> "the OFC (catalogue)";
      case "ova" -> "the OVA (evaluator)";
      default -> "the token server";
    };
  }

  @Override
  public List<Secret> secrets() {
    return List.of(
        Secret.forServices(
            TOKEN_KEYS,
            "the token server's signing keys",
            context -> SigningKeys.newKeyFile(context.random(), context.now())),
        Secret.forServices(
            HEALTH_TOKEN, "the token for the token server's /health", CoreRegistration::token));
  }

  @Override
  public List<SettingsRule> rules() {
    return List.of(values -> {
      List<Finding> findings = new ArrayList<>();
      HostNames.derive(values, findings);
      return List.copyOf(findings);
    });
  }

  static byte[] token(Secret.Context context) {
    return token(context.random());
  }

  static byte[] token(SecureRandom random) {
    byte[] bytes = new byte[HEALTH_TOKEN_BYTES];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(bytes)
        .getBytes(StandardCharsets.US_ASCII);
  }
}
