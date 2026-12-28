package org.openfitnessframework.off.deploy.cli;

import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code off-deploy restore}: replaces the stopped stack's data by a backup. */
@Command(
    name = "restore",
    mixinStandardHelpOptions = true,
    description = {
      "Replaces the data of the stopped stack by a backup; everything newer is lost. Without --yes"
          + " it only says which backup it would restore.",
      "Writes the folder's missing files and settings from the backup and overwrites none; the"
          + " backup's version of a file that differs is put next to it as <name>.restored. On a new"
          + " host the folder needs only .env with OFF_DEPLOY_IMAGE, STACK_NAME and the BACKUP_"
          + " settings, and the backup's credentials (off-deploy secret set). Afterwards run"
          + " off-deploy setup and off-deploy up.",
      "Exit codes: 0 done, 1 the restore failed (run it again; the stack does not start before), 2"
          + " the stack runs, --yes is missing or the backup does not fit this folder, 4 the target,"
          + " a registry or Docker unreachable."
    })
final class RestoreCommand extends StackCommand {

  @Parameters(index = "0", description = "The backup's id from off-deploy backup list, or latest.")
  String backup = "";

  @Option(names = "--yes", description = "Confirm that newer data is lost.")
  boolean yes;

  RestoreCommand(CliContext context) {
    super(context);
  }

  @Override
  boolean locks() {
    return true;
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    return backups(stack, environment).restore(backup, yes);
  }
}
