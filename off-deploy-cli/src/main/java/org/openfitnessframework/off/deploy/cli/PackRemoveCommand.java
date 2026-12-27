package org.openfitnessframework.off.deploy.cli;

import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.pack.PackName;
import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code off-deploy pack remove}. */
@Command(
    name = "remove",
    mixinStandardHelpOptions = true,
    description = {
      "Takes a check pack's plug-in JAR and artifacts away from the OFE and its runner. Its"
          + " definitions and profiles stay in the OFC and the OVA keeps supporting its"
          + " definitions, so that earlier reports can still be evaluated.",
      "On a running stack it restarts ofe, runner and ova, which ends queued and running jobs; if"
          + " one of them does not become ready, the previous packs are restored.",
      "Exit codes: 0 removed, 1 the change was undone, 2 not installed or not confirmed, 4 Docker"
          + " or GitHub unreachable."
    })
final class PackRemoveCommand extends PackChangeCommand {

  @Parameters(paramLabel = "<name>", description = "The pack, as in pack install, without version.")
  String pack = "";

  @Option(names = "--yes", description = "Confirms the removal.")
  boolean yes;

  private @Nullable PackName name;

  PackRemoveCommand(CliContext context) {
    super(context);
  }

  @Override
  void arguments() {
    name = name(pack);
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    return packs(stack, environment)
        .remove(java.util.Objects.requireNonNull(name), yes, noRestart, wait);
  }
}
