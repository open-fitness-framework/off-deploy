package org.openfitnessframework.off.deploy.cli;

import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord;
import org.openfitnessframework.off.deploy.cli.folder.RestoreMarker;
import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code off-deploy pack list}. */
@Command(
    name = "list",
    mixinStandardHelpOptions = true,
    description = {
      "Lists the check packs with version, state (installed, waiting for up, or removed with"
          + " definitions kept) and the ids of their definitions.",
      "Like every pack command it first undoes a change that was interrupted."
    })
final class PackListCommand extends StackCommand {

  @Option(names = "--json", description = "Print one JSON document to stdout.")
  boolean json;

  PackListCommand(CliContext context) {
    super(context);
  }

  @Override
  boolean locks() {
    return true;
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    ReleaseRecord record = record();
    boolean undo =
        record != null && changedFrom(record) == null && RestoreMarker.rollback(folder()) == null;
    return packs(stack, environment).list(json, UpCommand.DEFAULT_WAIT, undo);
  }
}
