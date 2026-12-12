package org.openfitnessframework.off.deploy.cli;

import java.util.concurrent.Callable;
import org.openfitnessframework.off.deploy.cli.folder.DeploymentFolder;
import org.openfitnessframework.off.deploy.cli.folder.Report;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;

/** {@code off-deploy check}: checks a deployment folder and the host, changes nothing. */
@Command(
    name = "check",
    mixinStandardHelpOptions = true,
    description = {
      "Checks the deployment folder's settings, secrets and accounts file and the host, and"
          + " prints the release, mode, stack name and host names. Changes nothing."
    })
final class CheckCommand implements Callable<Integer> {

  private final CliContext context;

  @Mixin FolderOptions folder = new FolderOptions();

  CheckCommand(CliContext context) {
    this.context = context;
  }

  @Override
  public Integer call() {
    Report report =
        new DeploymentFolder(context.tools(), context.random(), context.clock())
            .check(folder.folder(context.environment()), folder.strict);
    report.print(context.out(), context.err(), folder.json);
    return report.exitCode();
  }
}
