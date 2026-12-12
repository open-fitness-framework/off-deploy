package org.openfitnessframework.off.deploy.cli;

import java.util.Optional;
import java.util.concurrent.Callable;
import org.openfitnessframework.off.deploy.token.Account;
import org.openfitnessframework.off.deploy.token.Accounts;
import org.openfitnessframework.off.deploy.token.ClientSecrets;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code off-deploy client remove}: removes a client for good. */
@Command(
    name = "remove",
    mixinStandardHelpOptions = true,
    description = {
      "Removes a client: it stays in accounts.yaml marked removed, so that its id is never used"
          + " again, and its secret's hash is deleted, so it gets no new token. Needs --yes."
    })
final class ClientRemoveCommand extends ClientFolderCommand implements Callable<Integer> {

  @Parameters(index = "0", paramLabel = "ID", description = "The client id.")
  String id = "";

  @Option(names = "--yes", description = "Confirms the removal.")
  boolean yes;

  ClientRemoveCommand(CliContext context) {
    super(context);
  }

  @Override
  public Integer call() {
    if (refuseReserved(id)) {
      return report();
    }
    return locked(this::remove);
  }

  private void remove(Accounts accounts, ClientSecrets secrets) {
    Optional<Account> account = accounts.find(id);
    if (account.isEmpty()) {
      error("CLIENT_UNKNOWN", id + " is not a client. Run off-deploy client list");
      return;
    }
    boolean removed = account.get().removed();
    if (removed && !secrets.contains(id)) {
      context.out().println(id + " is already removed; nothing changed.");
      return;
    }
    if (!yes) {
      error(
          "CONFIRMATION_REQUIRED",
          "client remove would mark "
              + id
              + " as removed in accounts.yaml and delete its secret's hash, so it gets no new"
              + " token (tokens it holds stay valid until they expire: 15 minutes from /token, up to 24 hours from token mint) and its"
              + " id can never be used again. Run it again with --yes");
      return;
    }
    if (write(secrets, secrets.without(id), removed ? null : accounts.withRemoved(id))) {
      context
          .out()
          .println(
              "Removed client "
                  + id
                  + ": it gets no new token, and its id stays reserved in accounts.yaml.");
    }
  }
}
