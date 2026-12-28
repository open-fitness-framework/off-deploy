package org.openfitnessframework.off.deploy.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord;
import org.openfitnessframework.off.deploy.cli.folder.StackRelease;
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
          + " change the exit code. Names both releases if .env names another one than the stack"
          + " last ran with.",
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
    List<Stack.Extra> extras = new ArrayList<>();
    Stack.Extra backup = backups(stack, environment).status();
    if (backup != null) {
      extras.add(backup);
    }
    ReleaseRecord record = record();
    StackRelease last = record == null ? null : changedFrom(record);
    if (last != null) {
      Map<String, Object> names = new LinkedHashMap<>();
      String line = own(environment).name();
      names.put("status", "changed");
      names.put("env", line);
      names.put("lastRun", last.name());
      extras.add(
          new Stack.Extra(
              "release",
              "changed",
              ".env names "
                  + line
                  + ", but the stack last ran with "
                  + last.name()
                  + "; run off-deploy upgrade",
              names));
    }
    return stack.status(json, extras);
  }
}
