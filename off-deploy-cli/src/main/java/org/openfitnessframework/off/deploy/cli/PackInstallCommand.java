package org.openfitnessframework.off.deploy.cli;

import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.pack.PackName;
import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/** {@code off-deploy pack install}. */
@Command(
    name = "install",
    mixinStandardHelpOptions = true,
    description = {
      "Installs a released check pack from GitHub, or replaces its installed version. The release"
          + " must be attested by a workflow of the pack's own repository, and its owner must be"
          + " in PACK_OWNERS.",
      "On a running stack it publishes the pack's definitions and profiles to the OFC and restarts"
          + " ofe, runner and ova, which ends queued and running jobs; if one of them does not"
          + " become ready, the previous packs are restored.",
      "Exit codes: 0 installed, 1 the pack is refused or was undone, 2 invalid settings or"
          + " arguments, 4 GitHub, the OFC or Docker unreachable."
    })
final class PackInstallCommand extends PackChangeCommand {

  @Parameters(
      paramLabel = "<name>@<version>",
      description =
          "The pack's repository and version, e.g. owner/name@1.2.3; without an owner a pack of"
              + " open-fitness-framework.")
  String pack = "";

  private @Nullable PackName name;
  private String version = "";

  PackInstallCommand(CliContext context) {
    super(context);
  }

  @Override
  void arguments() {
    int at = pack.lastIndexOf('@');
    version = at < 0 ? "" : pack.substring(at + 1);
    if (!PackName.validVersion(version)) {
      error(
          "PACK_VERSION_INVALID",
          "\"" + pack + "\" names no version such as 1.2.3. Give the pack as <name>@<version>");
      return;
    }
    name = name(pack.substring(0, at));
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    return packs(stack, environment)
        .install(java.util.Objects.requireNonNull(name), version, noRestart, wait);
  }
}
