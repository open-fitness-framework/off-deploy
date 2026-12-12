package org.openfitnessframework.off.deploy.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.openfitnessframework.off.deploy.token.HealthSettings;
import org.openfitnessframework.off.deploy.token.MetricsSettings;
import org.openfitnessframework.off.deploy.token.SettingsException;
import org.openfitnessframework.off.deploy.token.TokenServer;
import org.openfitnessframework.off.deploy.token.TokenServerSettings;
import org.openfitnessframework.off.deploy.token.TokenSettings;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code off-deploy token serve}: runs the token server until the process is stopped. */
@Command(
    name = "serve",
    mixinStandardHelpOptions = true,
    description = {
      "Runs the token server on port 8080 until the process is stopped.",
      "Reads secrets/token-keys, accounts.yaml and secrets/client-secrets from the deployment"
          + " folder, or the files named by OFF_DEPLOY_TOKEN_KEYS_FILE, OFF_DEPLOY_ACCOUNTS_FILE and"
          + " OFF_DEPLOY_CLIENT_SECRETS_FILE.",
      "Tokens carry the issuer OFF_DEPLOY_ISSUER and the audiences OFF_DEPLOY_AUDIENCE_OFE,"
          + " OFF_DEPLOY_AUDIENCE_OFC and OFF_DEPLOY_AUDIENCE_OVA (https URLs ending in /);"
          + " accounts without an org belong to OFF_DEPLOY_STACK_ORG. Each is required.",
      "/health needs the token from the file named by HEALTH_TOKEN_FILE; a HEALTH_TOKEN variable"
          + " stops the start. The component jwks-published fetches OFF_DEPLOY_PUBLIC_JWKS_URL,"
          + " trusting the extra CA certificates in OFF_DEPLOY_CA_FILE.",
      "OFF_DEPLOY_METRICS_ENABLED=true serves /metrics on the management port"
          + " OFF_DEPLOY_METRICS_PORT (default 9464)."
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
    TokenServer started;
    try {
      started =
          TokenServer.start(
              settings,
              TokenSettings.of(context.environment()),
              HealthSettings.of(context.environment()),
              MetricsSettings.of(context.environment(), settings.port()));
    } catch (SettingsException e) {
      context.err().println("ERROR " + e.code() + ": " + e.getMessage() + ".");
      return ExitCode.USAGE;
    }
    try (TokenServer server = started) {
      context.waiter().await(server);
    }
    return ExitCode.OK;
  }
}
