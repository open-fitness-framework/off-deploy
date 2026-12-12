package org.openfitnessframework.off.deploy.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
import org.openfitnessframework.off.deploy.cli.folder.OfeRegistration;
import org.openfitnessframework.off.deploy.cli.folder.ReservedAccount;
import org.openfitnessframework.off.deploy.token.Account;
import org.openfitnessframework.off.deploy.token.Accounts;
import org.openfitnessframework.off.deploy.token.ClientSecrets;
import org.openfitnessframework.off.deploy.token.TokenFileException;
import org.openfitnessframework.off.deploy.token.TokenServerSettings;
import picocli.CommandLine.Option;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the {@code client} commands share: opening the folder, the lock, reading {@code
 * accounts.yaml} and {@code secrets/client-secrets}, and writing them back together.
 */
abstract class ClientFolderCommand extends FolderCommand {

  static final JsonMapper JSON = JsonMapper.builder().build();

  @Option(names = "--json", description = "Print one JSON document to stdout.")
  boolean json;

  FolderAccess.@Nullable Opened opened;
  @Nullable Path accountsFile;
  @Nullable Path secretsFile;

  ClientFolderCommand(CliContext context) {
    super(context);
  }

  /** The work done while the folder is locked. */
  @FunctionalInterface
  interface Work {
    void run(Accounts accounts, ClientSecrets secrets);
  }

  /**
   * Opens the folder, takes the lock, reads both files and runs the work.
   *
   * @param work what to do with the files
   * @return the exit code
   */
  @SuppressWarnings("try") // the lock is held by the try block
  int locked(Work work) {
    Path folder = folder();
    FolderAccess access = access();
    opened = access.open(folder, true, findings);
    if (opened == null) {
      return report();
    }
    TokenServerSettings files = files(folder);
    accountsFile = files.accountsFile();
    secretsFile = files.clientSecretsFile();
    Path lockFolder = Objects.requireNonNull(secretsFile.toAbsolutePath().getParent());
    try (java.io.Closeable lock = FolderAccess.lock(lockFolder)) {
      Accounts accounts = readAccounts(accountsFile);
      ClientSecrets secrets = accounts == null ? null : readSecrets(secretsFile);
      if (accounts != null && secrets != null) {
        work.run(accounts, secrets);
      }
    } catch (IOException e) {
      error(
          "FOLDER_NOT_WRITABLE",
          lockFolder + " cannot be locked for writing. Make it writable and run the command again");
    }
    return report();
  }

  private @Nullable Accounts readAccounts(Path file) {
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      error("ACCOUNTS_MISSING", file + " is missing. Run off-deploy setup to create it");
      return null;
    }
    try {
      return Accounts.read(file);
    } catch (TokenFileException e) {
      List<String> problems = e.problems().isEmpty() ? List.of(e.getMessage()) : e.problems();
      for (String problem : problems) {
        error("ACCOUNTS_INVALID", file + ": " + problem + ". Fix the file");
      }
      return null;
    }
  }

  private @Nullable ClientSecrets readSecrets(Path file) {
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      error(
          "SECRET_MISSING",
          file + " (the client-secret hashes) is missing. Run off-deploy setup to create it");
      return null;
    }
    try {
      return ClientSecrets.read(file);
    } catch (TokenFileException e) {
      error(
          "CLIENT_SECRETS_INVALID",
          e.getMessage()
              + ". Fix the file, or restore it from your backup; every client listed in it needs"
              + " a new secret otherwise");
      return null;
    }
  }

  /**
   * Writes the hashes, then the accounts; if the accounts cannot be written, the old hashes are put
   * back.
   */
  boolean write(ClientSecrets before, ClientSecrets secrets, @Nullable Accounts accounts) {
    FolderAccess access = access();
    Path secretsPath = Objects.requireNonNull(secretsFile);
    if (!access.writeSecret(secretsPath, secrets.content(), findings)) {
      return false;
    }
    if (accounts != null
        && !access.writeOperatorFile(
            Objects.requireNonNull(accountsFile), accounts.content(), findings)) {
      access.writeSecret(secretsPath, before.content(), findings);
      return false;
    }
    return true;
  }

  /**
   * Refuses a client id reserved for the stack itself (PROJ-7, AC-17).
   *
   * @param id the client id
   * @return true if it is reserved; the error is recorded
   */
  boolean refuseReserved(String id) {
    if (!ReservedAccount.reserved(id)) {
      return false;
    }
    error(
        "CLIENT_RESERVED",
        id
            + " is reserved for the OFE's publishing to the OFC: off-deploy setup keeps this account"
            + " and its secret in secrets/"
            + OfeRegistration.CLIENT_SECRET
            + ", and the client commands never change it. Choose another id");
    return true;
  }

  String stackOrg() {
    FolderAccess.Opened folder = Objects.requireNonNull(opened);
    String org = FolderAccess.stackOrg(folder, findings);
    return org == null ? "" : org;
  }

  static Map<String, Object> describe(Account account, String stackOrg) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("id", account.id());
    entry.put("org", account.organisation(stackOrg));
    entry.put("roles", account.roles().stream().map(r -> r.id()).toList());
    entry.put("label", account.label());
    entry.put("removed", account.removed());
    return entry;
  }

  void printSecret(Account account, String org, String secret, String heading) {
    if (json) {
      Map<String, Object> document = describe(account, org);
      document.put("clientSecret", secret);
      document.put("note", "The client secret is shown only this once and cannot be shown again.");
      context.out().println(JSON.writeValueAsString(document));
    } else {
      context.out().println(heading);
      context
          .out()
          .println(
              "Client secret of "
                  + account.id()
                  + " (shown only this once; it cannot be shown again, so store it now):");
      context.out().println(secret);
    }
    context.out().flush();
  }
}
