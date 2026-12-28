package org.openfitnessframework.off.deploy.cli;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.DeploymentFolder;
import org.openfitnessframework.off.deploy.cli.folder.DockerHost;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
import org.openfitnessframework.off.deploy.cli.folder.ImageReference;
import org.openfitnessframework.off.deploy.cli.folder.Report;
import org.openfitnessframework.off.deploy.cli.folder.StackRelease;
import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Option;

/**
 * What {@code upgrade} and {@code rollback} share: the release that is to run the folder does the
 * work (PROJ-11). The release the wrapper started decides which one that is and starts its image
 * with the same command and {@value #HANDED_OVER}, unless it is that release itself.
 */
abstract class ReleaseCommand extends StackCommand {

  /**
   * The option that says which release the command was handed over to. Every release of a major
   * version accepts it: the release before and the one after use it to call each other.
   */
  static final String HANDED_OVER = "--handed-over";

  @Option(
      names = "--timeout",
      description =
          "How long to wait for readiness, as ISO 8601 (PT5M) or seconds and minutes (300s, 5m);"
              + " default 5m.")
  @Nullable String timeout;

  @Option(names = HANDED_OVER, hidden = true)
  @Nullable String handedOver;

  Duration wait = UpCommand.DEFAULT_WAIT;

  /** The release that runs this command and is to run the folder; null while that is open. */
  @Nullable ImageReference target;

  /** The release to hand over to, set by {@link #decide}. */
  private @Nullable ImageReference next;

  ReleaseCommand(CliContext context) {
    super(context);
  }

  /** The command to run again, for messages. */
  abstract String command();

  /**
   * Chooses the release that does the work, under the folder's lock.
   *
   * @return the exit code; ignored after {@link #handOver}
   */
  abstract int decide();

  /** The arguments for the other release besides {@value #HANDED_OVER} and the timeout. */
  abstract List<String> arguments();

  @Override
  @SuppressWarnings("try") // the lock is held by the try block
  public Integer call() {
    if (timeout != null) {
      Duration parsed = UpCommand.parse(timeout);
      if (parsed == null || parsed.isZero()) {
        error("USAGE", UpCommand.timeoutProblem(timeout));
        return report();
      }
      wait = parsed;
    }
    if (handedOver != null) {
      target = ImageReference.parse(handedOver);
      if (target == null || target.digest() == null) {
        error("USAGE", HANDED_OVER + " is only for off-deploy itself. Run it without this option");
        return report();
      }
    }
    Path secrets = folder().resolve("secrets");
    if (!Files.isDirectory(secrets) || !Files.exists(folder().resolve(".env"))) {
      if (open() != null) {
        error("SECRET_MISSING", secrets + " is missing. Run off-deploy setup and off-deploy up");
      }
      return report();
    }
    int code;
    try (Closeable lock = FolderAccess.lock(secrets)) {
      code = decide();
    } catch (IOException e) {
      error(
          "FOLDER_NOT_WRITABLE",
          "the lock secrets/"
              + FolderAccess.LOCK_FILE
              + " cannot be taken. Make the deployment folder writable");
      return report();
    }
    // the other release takes the lock itself, so it is free again by now
    ImageReference other = next;
    return other == null ? code : start(other);
  }

  @Override
  FolderAccess.@Nullable Opened open() {
    ImageReference release = target;
    return release == null ? super.open() : access().openFor(folder(), release, findings);
  }

  /** Whether this command runs from a release. */
  private boolean runsFrom(ImageReference release) {
    try {
      DockerHost.SelfImage self = context.tools().docker().self();
      String digest = release.repoDigest();
      return self != null && digest != null && self.repoDigests().contains(digest);
    } catch (DockerHost.DockerException e) {
      return false;
    }
  }

  /**
   * Lets a release do the work: this one, or another one once the lock is free. Its image is pulled
   * before anything changes.
   */
  int handOver(ImageReference release) {
    target = release;
    if (runsFrom(release)) {
      return execute();
    }
    if (!context.tools().docker().has(release) && pull(release) == null) {
      return report();
    }
    next = release;
    return 0;
  }

  /** Pulls a release; returns its digest, or null after an error. */
  @Nullable String pull(ImageReference release) {
    say("Pulling off-deploy " + StackRelease.name(release) + "…");
    try {
      return context.tools().docker().pull(release);
    } catch (DockerHost.DockerException e) {
      findings.add(
          switch (e.kind()) {
            case NOT_FOUND ->
                Finding.error(
                    "RELEASE_NOT_FOUND",
                    "there is no release "
                        + StackRelease.name(release)
                        + " at "
                        + release.repository()
                        + ". Nothing was changed. Check the version, e.g. at "
                        + UpgradeCommand.RELEASES);
            case FAILED ->
                Finding.unreachable(
                    "DOCKER_FAILED",
                    release + " cannot be read (" + e.getMessage() + "). Nothing was changed");
            default ->
                Finding.unreachable(
                    "REGISTRY_UNREACHABLE",
                    release
                        + " cannot be pulled ("
                        + e.getMessage()
                        + "). Nothing was changed. Check the network, the registry and the free"
                        + " disk space, then run "
                        + command()
                        + " again");
          });
      return null;
    }
  }

  private int start(ImageReference release) {
    String self = context.stack().hostname();
    if (self == null || self.isBlank()) {
      error(
          "RELEASE_MISMATCH",
          "this command does not run in a container, so it cannot start the release "
              + StackRelease.name(release)
              + ". Run it through the off-deploy wrapper");
      return report();
    }
    List<String> command =
        new ArrayList<>(
            List.of("docker", "run", "--rm", "--user", "0:0", "--volumes-from", self, "--env"));
    command.add(FolderOptions.DIR_VARIABLE + "=" + folder());
    for (String name : List.of(FolderOptions.UID_VARIABLE, FolderOptions.GID_VARIABLE)) {
      String value = context.environment().get(name);
      if (value != null) {
        command.addAll(List.of("--env", name + "=" + value));
      }
    }
    command.addAll(List.of("--workdir", folder().toString(), release.toString()));
    command.addAll(arguments());
    command.add(HANDED_OVER + "=" + release);
    if (timeout != null) {
      command.add("--timeout=" + timeout);
    }
    context.out().flush();
    context.err().flush();
    int code = context.stack().commands().attach(command, Map.of());
    if (code == -1 || code >= 125) {
      return fail(
          Finding.unreachable(
              "DOCKER_FAILED",
              "the release "
                  + StackRelease.name(release)
                  + " could not do its work or was stopped (Docker's message is above). Run "
                  + command()
                  + " again"));
    }
    return code;
  }

  // what the working release does in both commands

  /** Checks the folder with this release; returns the exit code. */
  int check(List<String> ignored) {
    Report report =
        new DeploymentFolder(context.tools(), context.random(), context.clock())
            .checkFor(folder(), Objects.requireNonNull(target));
    int code = 0;
    for (Finding finding : report.all()) {
      if (!ignored.contains(finding.code())) {
        context.err().println(finding.line() + ".");
        if (finding.level() == Finding.Level.ERROR) {
          code = Math.max(code, finding.exitCode());
        }
      }
    }
    context.err().flush();
    return code;
  }

  /**
   * Fetches what this release needs, the files of check packs and all images, and reports every
   * problem; returns the exit code. The running stack does not change.
   */
  int prepare(Stack stack, StackEnvironment environment) {
    packs(stack, environment).prepare().forEach(this::add);
    Finding images = stack.prepare();
    if (images != null) {
      add(images);
    }
    return report();
  }

  /** Prints an error with this command instead of {@code up}; returns the exit code. */
  int fail(Finding finding) {
    add(finding);
    return report();
  }

  private void add(Finding finding) {
    findings.add(
        new Finding(
            finding.level(),
            finding.code(),
            advice(finding.message()),
            finding.exitCode(),
            finding.strict()));
  }

  /** Replaces the command a shared message tells the operator to run again. */
  String advice(String message) {
    return message
        .replaceAll("off-deploy up( again)?\\b", command() + "$1")
        .replaceAll("run the restore again", "run " + command() + " again");
  }

  void say(String line) {
    context.err().println(line);
    context.err().flush();
  }

  void print(String line) {
    context.out().println(line);
    context.out().flush();
  }

  /** Sets the release line and says so; returns the error or null. */
  @Nullable Finding writeLine(ImageReference release) {
    if (release.equals(access().releaseLine(folder()))) {
      return null;
    }
    List<Finding> problems = new ArrayList<>();
    if (!access().writeRelease(folder(), release, problems)) {
      return problems.get(0);
    }
    print(
        "OFF_DEPLOY_IMAGE in .env is now "
            + release
            + "."
            + (Files.exists(folder().resolve(".git")) ? " .env has changed: commit it." : ""));
    return null;
  }

  /** Creates the secrets this release needs and the folder lacks; returns the error or null. */
  @Nullable Finding createSecrets(StackEnvironment environment) {
    List<Finding> problems = new ArrayList<>();
    access()
        .createMissingSecrets(
            folder(), environment.values(), context.random(), context.clock().instant(), problems)
        .forEach(file -> print("Created " + file + "."));
    return problems.isEmpty() ? null : problems.get(0);
  }
}
