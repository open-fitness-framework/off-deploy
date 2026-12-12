package org.openfitnessframework.off.deploy.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;

/** {@code off-deploy token}: the token server and its keys. */
@Command(
    name = "token",
    mixinStandardHelpOptions = true,
    description = "The token server, its signing keys and tokens minted by hand.",
    subcommands = {
      ServeCommand.class,
      RotateCommand.class,
      MintCommand.class,
      RefreshCommand.class
    })
final class TokenCommand implements Runnable {

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  TokenCommand() {
    this.spec = CommandLine.Model.CommandSpec.create();
  }

  @Override
  public void run() {
    throw new CommandLine.ParameterException(spec.commandLine(), "Missing command.");
  }
}
