package org.openfitnessframework.off.deploy.cli;

import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;

/** {@code off-deploy down}. */
@Command(
    name = "down",
    mixinStandardHelpOptions = true,
    description = {
      "Stops and removes the stack's containers. Volumes, data and this folder stay; off-deploy up starts the stack again."
    })
final class DownCommand extends StackCommand {

  DownCommand(CliContext context) {
    super(context);
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    return stack.down();
  }
}
