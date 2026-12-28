package org.openfitnessframework.off.deploy.cli;

import java.util.concurrent.Callable;
import org.openfitnessframework.off.deploy.token.HealthSettings;
import picocli.CommandLine.Command;

/** {@code off-deploy version}: prints the release and the commit it was built from. */
@Command(
    name = "version",
    mixinStandardHelpOptions = true,
    description = "Prints the version of this release and the commit it was built from.")
final class VersionCommand implements Callable<Integer> {

  private final CliContext context;

  VersionCommand(CliContext context) {
    this.context = context;
  }

  @Override
  public Integer call() {
    String version = context.environment().get(HealthSettings.VERSION_VARIABLE);
    String release =
        version == null || version.isBlank()
            ? new OffDeployCommand.Version().getVersion()[0]
            : "off-deploy " + version;
    String commit =
        context
            .environment()
            .getOrDefault(HealthSettings.COMMIT_VARIABLE, HealthSettings.UNKNOWN_COMMIT);
    context.out().println(release + " (commit " + commit + ")");
    return ExitCode.OK;
  }
}
