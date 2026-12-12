package org.openfitnessframework.off.deploy.cli;

import java.util.Optional;
import java.util.concurrent.Callable;
import org.openfitnessframework.off.deploy.token.Account;
import org.openfitnessframework.off.deploy.token.Accounts;
import org.openfitnessframework.off.deploy.token.ClientSecrets;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/** {@code off-deploy client secret}: a new secret for a client; the old one stops working. */
@Command(
    name = "secret",
    mixinStandardHelpOptions = true,
    description = {
      "Gives a client a new secret and prints it once. The old secret stops working at once."
    })
final class ClientSecretCommand extends ClientFolderCommand implements Callable<Integer> {

  @Parameters(index = "0", paramLabel = "ID", description = "The client id.")
  String id = "";

  ClientSecretCommand(CliContext context) {
    super(context);
  }

  @Override
  public Integer call() {
    if (refuseReserved(id)) {
      return report();
    }
    return locked(this::replace);
  }

  private void replace(Accounts accounts, ClientSecrets secrets) {
    Optional<Account> account = accounts.find(id);
    if (account.isEmpty()) {
      error("CLIENT_UNKNOWN", id + " is not a client. Run off-deploy client list");
      return;
    }
    if (account.get().removed()) {
      error("CLIENT_REMOVED", id + " is removed and gets no secret. Add a client with another id");
      return;
    }
    String stackOrg = stackOrg();
    if (failed()) {
      return;
    }
    String secret = ClientSecrets.newSecret(context.random());
    if (write(secrets, secrets.withSecret(id, secret), null)) {
      printSecret(
          account.get(),
          stackOrg,
          secret,
          "Replaced the secret of " + id + "; the old secret no longer works.");
    }
  }
}
