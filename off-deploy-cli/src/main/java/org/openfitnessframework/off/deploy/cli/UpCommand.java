package org.openfitnessframework.off.deploy.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.DeploymentFolder;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.IssuerRecord;
import org.openfitnessframework.off.deploy.cli.folder.OfeKeyReplacement;
import org.openfitnessframework.off.deploy.cli.folder.OfeRegistration;
import org.openfitnessframework.off.deploy.cli.folder.OfeSigningKey;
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
          + " the public URLs. Changes only what changed since the last up; the OFE and its"
          + " runner are always recreated together.",
      "The first up that starts the OFE records its issuer and signing key in ofe-issuer.yaml;"
          + " later runs refuse another issuer or key. Without that record, a signing key of"
          + " another issuer is moved to secrets/ofe-signing-key.replaced-<time> and replaced.",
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
    return packs(stack, usable).up(wait, this::recordIssuer);
  }

  /**
   * Records the OFE's issuer and its key's kid in the folder before the OFE starts for the first
   * time (AC-9); a later up leaves the record unchanged. check has compared both with it. Without a
   * record, a key of another issuer is moved aside and replaced first (EC-6).
   */
  @Nullable Finding recordIssuer(StackEnvironment environment) {
    Path folder = environment.folder();
    if (IssuerRecord.exists(folder)) {
      return null;
    }
    String issuer = OfeRegistration.issuer(environment.values());
    if (issuer != null) {
      List<Finding> findings = new ArrayList<>();
      String replaced =
          OfeKeyReplacement.replace(
              folder,
              issuer,
              context.tools(),
              context.random(),
              context.clock().instant(),
              findings);
      if (!findings.isEmpty()) {
        return findings.get(0);
      }
      if (replaced != null) {
        context.err().println(replaced);
        context.err().flush();
      }
    }
    String kid;
    try {
      kid = OfeSigningKey.kid(folder.resolve("secrets").resolve(OfeRegistration.SIGNING_KEY));
    } catch (IOException e) {
      kid = null;
    }
    if (issuer == null || kid == null) {
      return Finding.error(
          "ISSUER_KEY_INVALID",
          "the OFE's issuer and key cannot be recorded, because secrets/"
              + OfeRegistration.SIGNING_KEY
              + " or the settings cannot be read. Run off-deploy check and fix what it reports");
    }
    try {
      IssuerRecord.write(
          folder,
          issuer,
          kid,
          context.clock().instant(),
          context.tools().owners(),
          FolderOptions.operator(context.environment()));
    } catch (IOException e) {
      return Finding.error(
          "FOLDER_NOT_WRITABLE",
          IssuerRecord.FILE
              + " cannot be written into the deployment folder, so the OFE was not started. Make"
              + " the folder writable and run off-deploy up again");
    }
    context
        .err()
        .println(
            "Recorded the OFE's issuer "
                + issuer
                + " and its key "
                + kid
                + " in "
                + IssuerRecord.FILE
                + "; commit it with the folder's other files.");
    context.err().flush();
    return null;
  }
}
