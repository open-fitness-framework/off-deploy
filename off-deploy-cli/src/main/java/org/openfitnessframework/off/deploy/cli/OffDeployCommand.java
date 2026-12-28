package org.openfitnessframework.off.deploy.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;

/** The {@code off-deploy} command. */
@Command(
    name = "off-deploy",
    mixinStandardHelpOptions = true,
    versionProvider = OffDeployCommand.Version.class,
    description = "Runs the OFF reference implementation as one Docker Compose stack.",
    subcommands = {
      SetupCommand.class,
      CheckCommand.class,
      UpCommand.class,
      UpgradeCommand.class,
      RollbackCommand.class,
      DownCommand.class,
      StatusCommand.class,
      LogsCommand.class,
      CaCommand.class,
      ConfigCommand.class,
      SecretCommand.class,
      PackCommand.class,
      BackupCommand.class,
      RestoreCommand.class,
      BackupServiceCommand.class,
      TokenCommand.class,
      ClientCommand.class,
      VersionCommand.class,
      WrapperCommand.class
    })
final class OffDeployCommand implements Runnable {

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  OffDeployCommand() {
    this.spec = CommandLine.Model.CommandSpec.create();
  }

  @Override
  public void run() {
    throw new CommandLine.ParameterException(spec.commandLine(), "Missing command.");
  }

  /** The version of the running JAR. */
  static final class Version implements CommandLine.IVersionProvider {
    @Override
    public String[] getVersion() {
      String version = OffDeployCommand.class.getPackage().getImplementationVersion();
      return new String[] {"off-deploy " + (version == null ? "development" : version)};
    }
  }
}
