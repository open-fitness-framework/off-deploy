package org.openfitnessframework.off.deploy.cli.folder;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.openfitnessframework.off.deploy.token.Account;
import org.openfitnessframework.off.deploy.token.ClientSecrets;

/** PROJ-4's settings and secrets: the stack's organisation and the client-secret hashes. */
public final class TokenRegistration implements FolderRegistration {

  /** The organisation of accounts that name none. */
  public static final String STACK_ORG = "STACK_ORG";

  /** The client-secret hashes' file in {@code secrets/}. */
  public static final String CLIENT_SECRETS = "client-secrets";

  /** Creates the registration (for the ServiceLoader). */
  public TokenRegistration() {}

  @Override
  public List<Setting> settings() {
    return List.of(
        new Setting(
            STACK_ORG,
            SettingsGroup.IDENTITY,
            "The organisation of every account in accounts.yaml that names no org; it owns their"
                + " OFE jobs and OFC entries, so never change it once clients use the stack",
            HostNames.LOCAL,
            "DOMAIN in domain mode, local in local mode",
            "example.org",
            value ->
                Account.validId(value)
                    ? null
                    : "be 1 to 64 characters of a-z, 0-9, '.', '_' and '-'",
            true,
            TokenRegistration::defaultOrg));
  }

  static String defaultOrg(Map<String, String> values) {
    String domain = values.getOrDefault(HostNames.DOMAIN, "");
    if (HostNames.DOMAIN_MODE.equals(values.get(HostNames.MODE)) && !domain.isEmpty()) {
      return domain.toLowerCase(Locale.ROOT);
    }
    return HostNames.LOCAL;
  }

  @Override
  public List<Secret> secrets() {
    return List.of(
        Secret.forServices(
            CLIENT_SECRETS,
            "the SHA-256 hashes of the client secrets",
            context -> ClientSecrets.newFile(context.random())));
  }
}
