package org.openfitnessframework.off.deploy.cli;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.DeploymentFolder;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.Report;
import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code off-deploy up}: checks, pulls, migrates, starts the stack and waits until it is ready. */
@Command(
    name = "up",
    mixinStandardHelpOptions = true,
    description = {
      "Runs off-deploy check, pulls the images that are missing, runs the OFC's and the OVA's"
          + " migrations, starts the stack and waits until every service is ready, then prints"
          + " the public URLs. Changes only what changed since the last up.",
      "Exit codes: 0 ready, 1 a migration failed or a service is not ready in time, 2 invalid"
          + " settings or a port in use, 4 Docker or a registry unreachable."
    })
final class UpCommand extends StackCommand {

  @Option(
      names = "--timeout",
      description =
          "How long to wait for readiness, as ISO 8601 (PT5M) or seconds and minutes (300s, 5m);"
              + " default 5m.")
  @Nullable String timeout;

  private Duration wait = Duration.ofMinutes(5);

  UpCommand(CliContext context) {
    super(context);
  }

  static @Nullable Duration parse(String value) {
    String text = value.strip();
    try {
      if (text.matches("[0-9]+[sm]")) {
        long number = Long.parseLong(text.substring(0, text.length() - 1));
        return text.endsWith("s") ? Duration.ofSeconds(number) : Duration.ofMinutes(number);
      }
      Duration duration = Duration.parse(text.toUpperCase(Locale.ROOT));
      return duration.isNegative() || duration.isZero() ? null : duration;
    } catch (DateTimeParseException | NumberFormatException e) {
      return null;
    }
  }

  @Override
  int before() {
    if (timeout != null) {
      Duration parsed = parse(timeout);
      if (parsed == null || parsed.isZero()) {
        error(
            "USAGE",
            "--timeout is "
                + timeout
                + ", but it must be a duration such as PT5M, 300s or 5m. Fix --timeout");
        return report();
      }
      wait = parsed;
    }
    Report report = new DeploymentFolder(context.tools(), context.random()).check(folder(), false);
    for (Finding finding : report.all()) {
      context.err().println(finding.line() + ".");
    }
    context.err().flush();
    return report.exitCode();
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    return stack.up(wait);
  }
}
