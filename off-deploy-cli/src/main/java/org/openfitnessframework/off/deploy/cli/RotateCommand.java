package org.openfitnessframework.off.deploy.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.openfitnessframework.off.deploy.token.SigningKeys;
import org.openfitnessframework.off.deploy.token.TokenFileException;
import org.openfitnessframework.off.deploy.token.TokenServerSettings;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code off-deploy token rotate}: creates a new current signing key. */
@Command(
    name = "rotate",
    mixinStandardHelpOptions = true,
    description = {
      "Creates a new current signing key in secrets/token-keys. Without a key file it creates the"
          + " first key; otherwise the current key is kept as the previous one and an older key is"
          + " removed. Needs --yes."
    })
final class RotateCommand implements Callable<Integer> {

  private final CliContext context;

  @Option(
      names = "--dir",
      description = "The deployment folder (default: the current directory).",
      defaultValue = ".")
  Path dir = Path.of(".");

  @Option(names = "--yes", description = "Confirms the rotation.")
  boolean yes;

  RotateCommand(CliContext context) {
    this.context = context;
  }

  @Override
  public Integer call() {
    Path file = TokenServerSettings.of(context.environment(), dir).keysFile();
    if (!yes) {
      context
          .err()
          .println(
              "ERROR CONFIRMATION_REQUIRED: token rotate would create a new signing key in "
                  + file
                  + " and keep the current key as the previous one. Run it again with --yes.");
      return ExitCode.USAGE;
    }
    try {
      SigningKeys keys = SigningKeys.rotate(file, context.random());
      context
          .out()
          .println(
              "Signing key "
                  + keys.currentKid()
                  + " is now current ("
                  + keys.size()
                  + (keys.size() == 1 ? " key" : " keys")
                  + " in "
                  + file
                  + ").");
      return ExitCode.OK;
    } catch (TokenFileException e) {
      context
          .err()
          .println(
              "ERROR KEY_FILE_INVALID: "
                  + e.getMessage()
                  + ". Fix or move the file, then run token rotate again.");
      return ExitCode.USAGE;
    }
  }
}
