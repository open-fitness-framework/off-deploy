package org.openfitnessframework.off.deploy.cli;

import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.backup.BackupService;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/** What the containers of the stack's service {@code backup} run; not for operators. */
@Command(
    name = BackupService.COMMAND,
    hidden = true,
    description = "Runs the backup schedule or one step of a backup or restore in the stack.")
final class BackupServiceCommand implements Callable<Integer> {

  private final CliContext context;

  @Parameters(index = "0", description = "serve, once, list, fetch, files or databases.")
  String step = "";

  @Parameters(index = "1", arity = "0..1", description = "The backup's run.")
  @Nullable String run;

  BackupServiceCommand(CliContext context) {
    this.context = context;
  }

  @Override
  public Integer call() {
    return new BackupService(
            context.environment(), context.clock(), context.stack().sleeper(), context.out())
        .run(step, run);
  }
}
