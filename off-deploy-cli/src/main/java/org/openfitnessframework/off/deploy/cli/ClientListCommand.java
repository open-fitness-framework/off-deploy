package org.openfitnessframework.off.deploy.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.openfitnessframework.off.deploy.token.Account;
import org.openfitnessframework.off.deploy.token.Accounts;
import org.openfitnessframework.off.deploy.token.ClientSecrets;
import org.openfitnessframework.off.deploy.token.Role;
import picocli.CommandLine.Command;

/** {@code off-deploy client list}: the clients, never a secret or hash. */
@Command(
    name = "list",
    mixinStandardHelpOptions = true,
    description = {"Lists every client with id, organisation, roles, label and whether removed."})
final class ClientListCommand extends ClientFolderCommand implements Callable<Integer> {

  ClientListCommand(CliContext context) {
    super(context);
  }

  @Override
  public Integer call() {
    return locked(this::list);
  }

  private void list(Accounts accounts, ClientSecrets secrets) {
    String stackOrg = stackOrg();
    if (failed()) {
      return;
    }
    if (json) {
      List<Map<String, Object>> clients = new ArrayList<>();
      for (Account account : accounts.all()) {
        clients.add(describe(account, stackOrg));
      }
      context.out().println(JSON.writeValueAsString(Map.of("clients", clients)));
      context.out().flush();
      return;
    }
    List<String[]> rows = new ArrayList<>();
    rows.add(new String[] {"ID", "ORG", "ROLES", "LABEL", "REMOVED"});
    for (Account account : accounts.all()) {
      String label = account.label();
      rows.add(
          new String[] {
            account.id(),
            account.organisation(stackOrg),
            String.join(",", account.roles().stream().map(Role::id).toList()),
            label == null ? "-" : label,
            account.removed() ? "yes" : "no"
          });
    }
    int[] widths = new int[5];
    for (String[] row : rows) {
      for (int i = 0; i < row.length; i++) {
        widths[i] = Math.max(widths[i], row[i].length());
      }
    }
    for (String[] row : rows) {
      StringBuilder line = new StringBuilder();
      for (int i = 0; i < row.length; i++) {
        line.append(
            i == row.length - 1 ? row[i] : String.format("%-" + (widths[i] + 2) + "s", row[i]));
      }
      context.out().println(line.toString().stripTrailing());
    }
    if (accounts.all().isEmpty()) {
      context.out().println("No clients yet. Add one with off-deploy client add.");
    }
    context.out().flush();
  }
}
