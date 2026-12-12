package org.openfitnessframework.off.deploy.cli;

import java.util.concurrent.Callable;
import org.openfitnessframework.off.deploy.token.SettingsException;
import org.openfitnessframework.off.deploy.token.TokenRefresh;
import org.openfitnessframework.off.deploy.token.TokenRefreshSettings;
import picocli.CommandLine.Command;

/** {@code off-deploy token refresh}: keeps a token file fresh until the process is stopped. */
@Command(
    name = "refresh",
    mixinStandardHelpOptions = true,
    description = {
      "Keeps a token file fresh until the process is stopped: gets a token from the token server"
          + " with the client-credentials grant at once and every 5 minutes, writes it through a"
          + " temporary file renamed into place (mode 0600), and after a failure keeps the last"
          + " file and tries again every 30 s. The stack's token-refresh service runs it for the"
          + " OFE's OFC token.",
      "Settings: OFF_DEPLOY_REFRESH_TOKEN_URL (the token endpoint), OFF_DEPLOY_REFRESH_CLIENT_ID,"
          + " OFF_DEPLOY_REFRESH_CLIENT_SECRET_FILE, OFF_DEPLOY_REFRESH_AUDIENCE (ofe, ofc or ova)"
          + " and OFF_DEPLOY_REFRESH_TOKEN_FILE; each is required. The token and the secret are"
          + " never logged."
    })
final class RefreshCommand implements Callable<Integer> {

  private final CliContext context;

  RefreshCommand(CliContext context) {
    this.context = context;
  }

  @Override
  public Integer call() {
    TokenRefreshSettings settings;
    try {
      settings = TokenRefreshSettings.of(context.environment());
    } catch (SettingsException e) {
      context.err().println("ERROR " + e.code() + ": " + e.getMessage() + ".");
      context.err().flush();
      return ExitCode.USAGE;
    }
    new TokenRefresh(
            settings,
            TokenRefresh.http(),
            context.clock(),
            duration -> context.stack().sleeper().sleep(duration.toMillis()))
        .run();
    return ExitCode.OK;
  }
}
