package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.token.Account;
import org.openfitnessframework.off.deploy.token.Accounts;
import org.openfitnessframework.off.deploy.token.ClientSecrets;
import org.openfitnessframework.off.deploy.token.Role;
import org.openfitnessframework.off.deploy.token.TokenFileException;

/**
 * The reserved account {@code ofe}: the client {@code token-refresh} gets the OFE's OFC publishing
 * tokens with. {@code setup} adds it to {@code accounts.yaml} and keeps the hash of {@code
 * secrets/ofe-client-secret} in {@code secrets/client-secrets}; {@code setup} and {@code check}
 * refuse an account {@code ofe} with other roles, another org or {@code removed: true}; the {@code
 * client} commands refuse the id.
 */
public final class ReservedAccount {

  /** The reserved client id. */
  public static final String ID = "ofe";

  private ReservedAccount() {}

  /**
   * Whether a client id is reserved for the stack.
   *
   * @param id the client id
   * @return true for {@code ofe}
   */
  public static boolean reserved(String id) {
    return ID.equals(id);
  }

  private static @Nullable Accounts accounts(Path folder) {
    Path file = folder.resolve(DeploymentFolder.ACCOUNTS);
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    try {
      return Accounts.read(file);
    } catch (TokenFileException e) {
      return null; // reported by check as ACCOUNTS_INVALID
    }
  }

  /** What is wrong with the account, or an empty list. */
  static List<String> problems(Account account, String stackOrg) {
    List<String> problems = new ArrayList<>();
    if (account.removed()) {
      problems.add("removed: true");
    }
    if (!account.roles().equals(List.of(Role.OFC_PUBLISH))) {
      problems.add(
          "the roles "
              + String.join(", ", account.roles().stream().map(Role::id).toList())
              + " instead of ofc:publish");
    }
    String org = account.org();
    if (org != null && !org.equals(stackOrg)) {
      problems.add("the org " + org + " instead of STACK_ORG (" + stackOrg + ")");
    }
    return problems;
  }

  /** Checks the account (AC-17, EC-1); in {@code check} also that it exists. */
  static void check(FolderState state, List<Finding> findings) {
    Accounts accounts = accounts(state.folder());
    if (accounts == null) {
      return;
    }
    Optional<Account> account = accounts.find(ID);
    if (account.isEmpty()) {
      if (!state.setup()) {
        findings.add(
            Finding.error(
                "RESERVED_ACCOUNT_MISSING",
                "accounts.yaml has no account "
                    + ID
                    + ", with which the OFE publishes to the OFC. Run off-deploy setup to add it"));
      }
      return;
    }
    List<String> problems =
        problems(account.get(), state.values().getOrDefault(TokenRegistration.STACK_ORG, ""));
    if (!problems.isEmpty()) {
      findings.add(
          Finding.error(
              "ACCOUNT_RESERVED",
              "accounts.yaml has the account "
                  + ID
                  + " with "
                  + String.join(" and ", problems)
                  + ", but the id "
                  + ID
                  + " is reserved for the OFE's publishing to the OFC (role ofc:publish, the org"
                  + " STACK_ORG, not removed). If it is an account of yours, rename it in"
                  + " accounts.yaml (removing it would retire the id), run off-deploy client"
                  + " secret <new id> for its secret and then off-deploy setup; otherwise restore"
                  + " the entry"));
    }
  }

  /** Adds the account and the hash of its secret (AC-12, EC-2). */
  @SuppressWarnings("try") // the lock is held by the try block
  static void setup(FolderState state, Report report) throws WriteFailure {
    Path folder = state.folder();
    Path secrets = folder.resolve(SecretFiles.FOLDER);
    Path accountsFile = folder.resolve(DeploymentFolder.ACCOUNTS);
    Path hashesFile = secrets.resolve(TokenRegistration.CLIENT_SECRETS);
    Path secretFile = secrets.resolve(OfeRegistration.CLIENT_SECRET);
    FolderAccess access = new FolderAccess(state.tools());
    try (java.io.Closeable lock = FolderAccess.lock(secrets)) {
      Accounts accounts;
      ClientSecrets hashes;
      String secret;
      try {
        accounts = Accounts.read(accountsFile);
        hashes = ClientSecrets.read(hashesFile);
        secret = Files.readString(secretFile, StandardCharsets.UTF_8).strip();
      } catch (TokenFileException | IOException e) {
        report
            .findings()
            .add(
                Finding.error(
                    "ACCOUNTS_INVALID",
                    "the account "
                        + ID
                        + " cannot be added, because accounts.yaml, secrets/client-secrets or"
                        + " secrets/"
                        + OfeRegistration.CLIENT_SECRET
                        + " cannot be read. Run off-deploy check and fix what it reports"));
        return;
      }
      if (secret.isEmpty()) {
        report
            .findings()
            .add(
                Finding.error(
                    "SECRET_EMPTY",
                    "secrets/"
                        + OfeRegistration.CLIENT_SECRET
                        + " is empty. Remove it and run off-deploy setup to create a new one"));
        return;
      }
      boolean addAccount = accounts.find(ID).isEmpty();
      boolean newHash = !hashes.matches(ID, secret);
      if (!addAccount && !newHash) {
        return;
      }
      List<Finding> findings = report.findings();
      if (newHash
          && !access.writeSecret(hashesFile, hashes.withSecret(ID, secret).content(), findings)) {
        return;
      }
      if (addAccount) {
        Account account = new Account(ID, null, List.of(Role.OFC_PUBLISH), null, false);
        if (!access.writeOperatorFile(accountsFile, accounts.with(account).content(), findings)) {
          if (newHash) {
            access.writeSecret(hashesFile, hashes.content(), findings);
          }
          return;
        }
        report.added("the reserved account " + ID + " (ofc:publish) to accounts.yaml");
      }
      if (newHash) {
        report.added(
            "the hash of secrets/"
                + OfeRegistration.CLIENT_SECRET
                + " to secrets/"
                + TokenRegistration.CLIENT_SECRETS);
      }
    } catch (IOException e) {
      throw WriteFailure.notWritable(secrets);
    }
  }
}
