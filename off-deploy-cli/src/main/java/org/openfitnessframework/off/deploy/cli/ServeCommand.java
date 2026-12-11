package org.openfitnessframework.off.deploy.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.openfitnessframework.off.deploy.token.TokenServer;
import org.openfitnessframework.off.deploy.token.TokenServerSettings;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code off-deploy token serve}: runs the token server until the process is stopped. */
@Command(
    name = "serve",
    mixinStandardHelpOptions = true,
    description = {
      "Runs the token server on port 8080 until the process is stopped.",
      "Reads secrets/token-keys and accounts.yaml from the deployment folder, or the files named by"
          + " OFF_DEPLOY_TOKEN_KEYS_FILE and OFF_DEPLOY_ACCOUNTS_FILE."
    })
final class ServeCommand implements Callable<Integer> {

  private final CliContext context;

  @Option(
      names = "--dir",
      description = "The deployment folder (default: the current directory).",
      defaultValue = ".")
  Path dir = Path.of(".");

  ServeCommand(CliContext context) {
    this.context = context;
  }

  @Override
  public Integer call() throws InterruptedException {
    TokenServerSettings settings =
        TokenServerSettings.of(context.environment(), dir).withPort(context.port());
    try (TokenServer server = TokenServer.start(settings)) {
      context.waiter().await(server);
    }
    return ExitCode.OK;
  }
}
