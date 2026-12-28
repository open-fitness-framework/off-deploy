package org.openfitnessframework.off.deploy.cli;

import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code off-deploy logs}: the log lines Docker keeps. */
@Command(
    name = "logs",
    mixinStandardHelpOptions = true,
    description = {
      "Shows the JSON log lines of one service (proxy, postgres, ofc, ova, ofe, runner,"
          + " token-server, token-refresh, backup) or of"
          + " all, as Docker keeps them. --follow keeps showing new lines until Ctrl-C."
    })
final class LogsCommand extends StackCommand {

  @Parameters(index = "0", arity = "0..1", description = "The service; all without it.")
  @Nullable String service;

  @Option(names = "--follow", description = "Keep showing new lines.")
  boolean follow;

  @Option(names = "--tail", description = "Show only the last N lines of each service.")
  @Nullable Integer tail;

  LogsCommand(CliContext context) {
    super(context);
  }

  @Override
  int before() {
    String name = service;
    if (name != null && !Stack.LOG_SERVICES.contains(name)) {
      error(
          "USAGE",
          name
              + " is not a service of the stack. Name one of "
              + String.join(", ", Stack.LOG_SERVICES));
      return report();
    }
    Integer lines = tail;
    if (lines != null && lines < 0) {
      error("USAGE", "--tail must be 0 or more");
      return report();
    }
    return 0;
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    return stack.logs(service, follow, tail);
  }
}
