package org.openfitnessframework.off.deploy.cli;

import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;

/** {@code off-deploy config}. */
@Command(
    name = "config",
    mixinStandardHelpOptions = true,
    description = {
      "Prints the Compose configuration this folder generates, with the proxy's configuration; it holds no secret."
    })
final class ConfigCommand extends StackCommand {

  ConfigCommand(CliContext context) {
    super(context);
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    stack.use(packs(stack, environment).view());
    return stack.config();
  }
}
