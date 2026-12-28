package org.openfitnessframework.off.deploy.cli;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.pack.PackName;
import picocli.CommandLine.Option;

/** What {@code pack install} and {@code pack remove} share. */
abstract class PackChangeCommand extends StackCommand {

  @Option(
      names = "--no-restart",
      description =
          "Only record the change: nothing is published or restarted until the next off-deploy up.")
  boolean noRestart;

  @Option(
      names = "--timeout",
      description =
          "How long to wait for ofe, runner and ova, as ISO 8601 (PT5M) or seconds and minutes"
              + " (300s, 5m); default 5m.")
  @Nullable String timeout;

  Duration wait = UpCommand.DEFAULT_WAIT;

  PackChangeCommand(CliContext context) {
    super(context);
  }

  @Override
  boolean locks() {
    return true;
  }

  /** Checks the arguments the command adds. */
  abstract void arguments();

  @Override
  int before() {
    if (timeout != null) {
      Duration parsed = UpCommand.parse(timeout);
      if (parsed == null || parsed.isZero()) {
        error("USAGE", UpCommand.timeoutProblem(timeout));
      } else {
        wait = parsed;
      }
    }
    arguments();
    return failed() ? report() : refuseChangedRelease();
  }

  @Nullable PackName name(String text) {
    PackName name = PackName.parse(text);
    if (name == null) {
      error(
          "PACK_NAME_INVALID",
          "\""
              + text
              + "\" is not a pack's name. Give its GitHub repository as owner/name, or only name"
              + " for a pack of "
              + PackName.DEFAULT_OWNER);
    }
    return name;
  }
}
