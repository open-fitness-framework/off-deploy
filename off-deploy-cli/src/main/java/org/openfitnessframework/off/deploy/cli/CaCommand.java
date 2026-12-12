package org.openfitnessframework.off.deploy.cli;

import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;

/** {@code off-deploy ca}. */
@Command(
    name = "ca",
    mixinStandardHelpOptions = true,
    description = {
      "Prints the root certificate of the proxy's internal CA (local mode) as PEM, to trust it in a browser or a client."
    })
final class CaCommand extends StackCommand {

  CaCommand(CliContext context) {
    super(context);
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    return stack.ca();
  }
}
