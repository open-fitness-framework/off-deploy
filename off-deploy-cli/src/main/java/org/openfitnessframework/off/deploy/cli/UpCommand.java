package org.openfitnessframework.off.deploy.cli;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.DeploymentFolder;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord;
import org.openfitnessframework.off.deploy.cli.folder.Report;
import org.openfitnessframework.off.deploy.cli.folder.StackRelease;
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
          + " the public URLs. Changes only what changed since the last up; the OFE and its"
          + " runner are always recreated together.",
      "The first up that starts the OFE records its issuer and signing key in ofe-issuer.yaml;"
          + " later runs refuse another issuer or key. Without that record, a signing key of"
          + " another issuer is moved to secrets/ofe-signing-key.replaced-<time> and replaced.",
      "Refuses a release in .env that the stack did not last run with: off-deploy upgrade applies"
          + " it, with a backup first.",
      "Applies the check packs of packs.yaml: downloads and verifies missing ones first and"
          + " publishes new ones to the OFC once the stack is ready.",
      "Exit codes: 0 ready, 1 a migration failed, a service is not ready in time or a check pack"
          + " cannot be used, 2 invalid settings or a port in use, 4 Docker, a registry or GitHub"
          + " unreachable."
    })
final class UpCommand extends StackCommand {

  @Option(
      names = "--timeout",
      description =
          "How long to wait for readiness, as ISO 8601 (PT5M) or seconds and minutes (300s, 5m);"
              + " default 5m.")
  @Nullable String timeout;

  /** How long the commands wait for readiness without {@code --timeout}. */
  static final Duration DEFAULT_WAIT = Duration.ofMinutes(5);

  private Duration wait = DEFAULT_WAIT;

  UpCommand(CliContext context) {
    super(context);
  }

  static String timeoutProblem(String value) {
    return "--timeout is "
        + value
        + ", but it must be a duration such as PT5M, 300s or 5m. Fix --timeout";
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
  boolean locks() {
    return true;
  }

  @Override
  int before() {
    if (timeout != null) {
      Duration parsed = parse(timeout);
      if (parsed == null || parsed.isZero()) {
        error("USAGE", timeoutProblem(timeout));
        return report();
      }
      wait = parsed;
    }
    int changed = refuseChangedRelease();
    if (changed != 0) {
      return changed;
    }
    Report report =
        new DeploymentFolder(context.tools(), context.random(), context.clock())
            .check(folder(), false);
    for (Finding finding : report.all()) {
      context.err().println(finding.line() + ".");
    }
    context.err().flush();
    return report.exitCode();
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    StackEnvironment usable = backups(stack, environment).forUp();
    stack.use(usable);
    stack.beforeSteps(started -> {
      ReleaseRecord record = record();
      StackRelease release = own(started);
      return record == null
          ? ReleaseRecord.unreadable()
          : release.equals(record.current())
              ? null
              : write(new ReleaseRecord(release, record.upgrade(), record.kept()));
    });
    int code = packs(stack, usable).up(wait, this::recordIssuer);
    return code == 0 ? ready() : code;
  }
}
