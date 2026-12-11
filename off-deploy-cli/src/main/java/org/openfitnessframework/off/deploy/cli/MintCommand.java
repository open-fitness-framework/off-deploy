package org.openfitnessframework.off.deploy.cli;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
import org.openfitnessframework.off.deploy.token.Account;
import org.openfitnessframework.off.deploy.token.Accounts;
import org.openfitnessframework.off.deploy.token.Audience;
import org.openfitnessframework.off.deploy.token.SigningKeys;
import org.openfitnessframework.off.deploy.token.TokenFileException;
import org.openfitnessframework.off.deploy.token.TokenServerSettings;
import org.openfitnessframework.off.deploy.token.TokenSettings;
import org.openfitnessframework.off.deploy.token.Tokens;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code off-deploy token mint}: one token for an account, by hand. */
@Command(
    name = "mint",
    mixinStandardHelpOptions = true,
    description = {
      "Prints one token for an account and a service, signed with the current key, for trying the"
          + " API by hand. Only the token goes to stdout.",
      "The token carries the same claims as one from POST /token; it is valid for --lifetime (1"
          + " hour by default, at most 24 hours)."
    })
final class MintCommand extends FolderCommand implements Callable<Integer> {

  @Option(names = "--account", required = true, description = "The account's id.")
  String account = "";

  @Option(names = "--audience", required = true, description = "The service: ofe, ofc or ova.")
  String audience = "";

  @Option(
      names = "--lifetime",
      description = "How long the token is valid, ISO 8601, at most PT24H (default: PT1H).")
  String lifetime = "PT1H";

  MintCommand(CliContext context) {
    super(context);
  }

  @Override
  public Integer call() {
    Duration duration = lifetime();
    Optional<Audience> service = Audience.fromId(audience);
    if (service.isEmpty()) {
      error(
          "ARGUMENT_INVALID",
          "--audience is " + audience + ", but it must be ofe, ofc or ova. Fix --audience");
    }
    if (duration == null || service.isEmpty()) {
      return report();
    }
    Path folder = folder();
    FolderAccess access = access();
    FolderAccess.Opened opened = access.open(folder, true, findings);
    TokenSettings settings = opened == null ? null : access.tokenSettings(opened, findings);
    if (settings == null) {
      return report();
    }
    TokenServerSettings files = files(folder);
    Accounts accounts;
    SigningKeys keys;
    try {
      accounts = Accounts.read(files.accountsFile());
    } catch (TokenFileException e) {
      error("ACCOUNTS_INVALID", e.getMessage() + ". Fix the file");
      return report();
    }
    try {
      keys = SigningKeys.read(files.keysFile());
    } catch (TokenFileException e) {
      error("KEY_FILE_INVALID", e.getMessage() + ". Run off-deploy check and fix what it reports");
      return report();
    }
    Optional<Account> found = accounts.find(account);
    if (found.isEmpty()) {
      error(
          "ACCOUNT_UNKNOWN",
          account + " is not an account in accounts.yaml. Add it with off-deploy client add");
      return report();
    }
    if (found.get().removed()) {
      error("ACCOUNT_REMOVED", account + " is removed and gets no token. Use another account");
      return report();
    }
    if (found.get().rolesFor(service.get()).isEmpty()) {
      error(
          "ROLE_MISSING",
          account
              + " has no role for "
              + service.get().id()
              + ". Give it a role of that service in accounts.yaml, or choose another audience");
      return report();
    }
    Instant now = context.clock().instant();
    String token =
        Tokens.mint(found.get(), service.get(), settings, keys.signingKey(now), now, duration);
    context.out().println(token);
    context.out().flush();
    return report();
  }

  private java.time.@org.jspecify.annotations.Nullable Duration lifetime() {
    Duration duration;
    try {
      duration = Duration.parse(lifetime);
    } catch (DateTimeParseException e) {
      duration = null;
    }
    if (duration == null
        || duration.isNegative()
        || duration.toSeconds() < 1
        || duration.toNanosPart() != 0
        || duration.compareTo(Tokens.MINT_MAX_LIFETIME) > 0) {
      error(
          "LIFETIME_INVALID",
          "--lifetime is "
              + lifetime
              + ", but it must be an ISO 8601 duration of whole seconds from PT1S to PT24H, such as"
              + " PT1H. Fix --lifetime");
      return null;
    }
    return duration;
  }
}
