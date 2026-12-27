package org.openfitnessframework.off.deploy.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;

/** {@code off-deploy pack}: the check packs of the stack. */
@Command(
    name = "pack",
    mixinStandardHelpOptions = true,
    description =
        "The check packs of the stack: checks for the OFE, with their definitions, artifacts and"
            + " fitness profiles.",
    subcommands = {
      PackInstallCommand.class,
      PackRemoveCommand.class,
      PackListCommand.class,
      PackSchemaCommand.class
    })
final class PackCommand implements Runnable {

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  PackCommand() {
    this.spec = CommandLine.Model.CommandSpec.create();
  }

  @Override
  public void run() {
    throw new CommandLine.ParameterException(spec.commandLine(), "Missing command.");
  }
}
