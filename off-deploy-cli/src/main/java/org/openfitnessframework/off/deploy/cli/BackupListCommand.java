package org.openfitnessframework.off.deploy.cli;

import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code off-deploy backup list}: the backups of this stack. */
@Command(
    name = "list",
    mixinStandardHelpOptions = true,
    description = {
      "Lists the complete backups of this stack at BACKUP_TARGET, newest first, with the id, the"
          + " time (UTC), the off-deploy release, the size and whether secrets are included. Works"
          + " with a stopped stack too.",
      "Exit codes: 0 done, 2 no target or a missing secret, 4 the target or Docker unreachable."
    })
final class BackupListCommand extends StackCommand {

  @Option(names = "--json", description = "Print one JSON document to stdout.")
  boolean json;

  BackupListCommand(CliContext context) {
    super(context);
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    return backups(stack, environment).list(json);
  }
}
