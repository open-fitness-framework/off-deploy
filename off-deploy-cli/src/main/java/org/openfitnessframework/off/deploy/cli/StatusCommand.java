package org.openfitnessframework.off.deploy.cli;

import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code off-deploy status}: every component of every service's /health. */
@Command(
    name = "status",
    mixinStandardHelpOptions = true,
    description = {
      "Prints one line per component of the /health of the OFE, the OFC, the OVA and the token"
          + " server, read over the stack's private network with the health tokens in secrets/, and"
          + " the last and the next backup. A failing backup is shown as degraded and does not"
          + " change the exit code.",
      "Exit codes: 0 all up or degraded, 1 a critical component is down, 4 a service cannot be"
          + " reached."
    })
final class StatusCommand extends StackCommand {

  @Option(names = "--json", description = "Print one JSON document to stdout.")
  boolean json;

  StatusCommand(CliContext context) {
    super(context);
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    return stack.status(json, backups(stack, environment).status());
  }
}
