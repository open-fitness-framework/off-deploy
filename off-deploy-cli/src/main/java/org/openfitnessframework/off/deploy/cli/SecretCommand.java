package org.openfitnessframework.off.deploy.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;

/** {@code off-deploy secret}: secrets the operator provides. */
@Command(
    name = "secret",
    mixinStandardHelpOptions = true,
    description = "Secrets the operator provides, such as the S3 secret key.",
    subcommands = {SecretSetCommand.class})
final class SecretCommand implements Runnable {

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  SecretCommand() {
    this.spec = CommandLine.Model.CommandSpec.create();
  }

  @Override
  public void run() {
    throw new CommandLine.ParameterException(spec.commandLine(), "Missing command.");
  }
}
