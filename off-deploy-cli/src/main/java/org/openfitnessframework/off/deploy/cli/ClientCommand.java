package org.openfitnessframework.off.deploy.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;

/** {@code off-deploy client}: the machine clients of the token endpoint. */
@Command(
    name = "client",
    mixinStandardHelpOptions = true,
    description = "The machine clients of the token endpoint: accounts.yaml and their secrets.",
    subcommands = {
      ClientAddCommand.class,
      ClientSecretCommand.class,
      ClientRemoveCommand.class,
      ClientListCommand.class
    })
final class ClientCommand implements Runnable {

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  ClientCommand() {
    this.spec = CommandLine.Model.CommandSpec.create();
  }

  @Override
  public void run() {
    throw new CommandLine.ParameterException(spec.commandLine(), "Missing command.");
  }
}
