package org.openfitnessframework.off.deploy.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.token.Account;
import org.openfitnessframework.off.deploy.token.Accounts;
import org.openfitnessframework.off.deploy.token.ClientSecrets;
import org.openfitnessframework.off.deploy.token.Role;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code off-deploy client add}: a new machine client and its secret, shown once. */
@Command(
    name = "add",
    mixinStandardHelpOptions = true,
    description = {
      "Adds a machine client to accounts.yaml and prints its client secret once. Only the"
          + " secret's SHA-256 hash is kept, in secrets/client-secrets.",
      "Roles: ofe:submit, ofc:publish, ova:evaluate, ova:policy-admin. Without --org the client"
          + " belongs to STACK_ORG. A removed client's id can never be used again."
    })
final class ClientAddCommand extends ClientFolderCommand implements Callable<Integer> {

  @Parameters(index = "0", paramLabel = "ID", description = "The client id, e.g. ci-acme.")
  String id = "";

  @Option(
      names = "--roles",
      required = true,
      split = ",",
      description = "The roles, separated by commas, e.g. ofe:submit,ova:evaluate.")
  List<String> roles = new ArrayList<>();

  @Option(names = "--org", description = "The client's organisation (default: STACK_ORG).")
  @Nullable String org;

  @Option(
      names = "--label",
      description = "The publisher label for the OFC (only with ofc:publish).")
  @Nullable String label;

  ClientAddCommand(CliContext context) {
    super(context);
  }

  @Override
  public Integer call() {
    if (refuseReserved(id)) {
      return report();
    }
    Account account = account();
    if (account == null) {
      return report();
    }
    return locked((accounts, secrets) -> add(account, accounts, secrets));
  }

  private @Nullable Account account() {
    if (!Account.validId(id)) {
      error(
          "ARGUMENT_INVALID",
          "the client id " + id + " must be 1 to 64 characters of a-z, 0-9, '.', '_' and '-'");
    }
    String own = org;
    if (own != null && !Account.validId(own)) {
      error(
          "ARGUMENT_INVALID",
          "--org is " + own + ", but it must be 1 to 64 characters of a-z, 0-9, '.', '_' and '-'");
    }
    List<Role> parsed = new ArrayList<>();
    for (String name : roles) {
      Optional<Role> role = Role.fromId(name.strip());
      if (role.isEmpty()) {
        error(
            "ARGUMENT_INVALID",
            name + " is not a role. Use ofe:submit, ofc:publish, ova:evaluate or ova:policy-admin");
      } else if (!parsed.contains(role.get())) {
        parsed.add(role.get());
      }
    }
    if (parsed.isEmpty() && !failed()) {
      error("ARGUMENT_INVALID", "--roles names no role. Give at least one");
    }
    String text = label;
    String broken = text == null ? null : Account.labelProblem(text, parsed);
    if (broken != null) {
      error("ARGUMENT_INVALID", "--label must " + broken);
    }
    return failed() ? null : new Account(id, own, parsed, text, false);
  }

  private void add(Account account, Accounts accounts, ClientSecrets secrets) {
    String stackOrg = stackOrg();
    if (failed()) {
      return;
    }
    Optional<Account> existing = accounts.find(account.id());
    if (existing.isPresent()) {
      if (existing.get().removed()) {
        error(
            "CLIENT_ID_RETIRED",
            account.id()
                + " belonged to a removed client and can never be used again, because the"
                + " services keep ids for good. Choose another id");
      } else {
        error(
            "CLIENT_ID_EXISTS",
            account.id()
                + " is already a client. Choose another id, or run off-deploy client secret "
                + account.id()
                + " for a new secret");
      }
      return;
    }
    String secret = ClientSecrets.newSecret(context.random());
    if (!write(secrets, secrets.withSecret(account.id(), secret), accounts.with(account))) {
      return;
    }
    printSecret(
        account,
        stackOrg,
        secret,
        "Added client "
            + account.id()
            + " (org "
            + account.organisation(stackOrg)
            + "; roles "
            + String.join(", ", account.roles().stream().map(Role::id).toList())
            + ").");
  }
}
