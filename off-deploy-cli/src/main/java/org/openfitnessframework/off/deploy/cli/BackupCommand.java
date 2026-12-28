package org.openfitnessframework.off.deploy.cli;

import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;

/** {@code off-deploy backup}: one backup of the running stack now. */
@Command(
    name = "backup",
    mixinStandardHelpOptions = true,
    subcommands = {BackupListCommand.class},
    description = {
      "Backs up the running stack to BACKUP_TARGET now, encrypted with backup-password, without"
          + " stopping a service: the OFE's reports, evidence and key history, the databases, the"
          + " OFC's files and the folder's files (secrets/ only with BACKUP_SECRETS=on). The stack"
          + " does the same every day at BACKUP_TIME.",
      "Prints the backup's id, time and size, then removes the backups of this stack that"
          + " BACKUP_KEEP_DAILY, _WEEKLY and _MONTHLY do not keep.",
      "Exit codes: 0 done, 1 the backup failed or another one runs, 2 no target, a missing secret or"
          + " an unfinished restore, 4 Docker unreachable."
    })
final class BackupCommand extends StackCommand {

  BackupCommand(CliContext context) {
    super(context);
  }

  @Override
  boolean locks() {
    return true;
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    return backups(stack, environment).backup();
  }
}
