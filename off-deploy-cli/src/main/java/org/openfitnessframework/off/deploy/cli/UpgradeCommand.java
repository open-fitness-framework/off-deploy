package org.openfitnessframework.off.deploy.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.backup.BackupManager;
import org.openfitnessframework.off.deploy.cli.backup.BackupRegistration;
import org.openfitnessframework.off.deploy.cli.backup.Release;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.ImageReference;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord.State;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord.Upgrade;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord.UpgradeBackup;
import org.openfitnessframework.off.deploy.cli.folder.RestoreMarker;
import org.openfitnessframework.off.deploy.cli.folder.StackRelease;
import org.openfitnessframework.off.deploy.cli.pack.PackManager;
import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code off-deploy upgrade}: a newer release for the stack, with a backup first. */
@Command(
    name = "upgrade",
    mixinStandardHelpOptions = true,
    description = {
      "Upgrades the stack to a newer release of the same major version (all 0.x count as one). With"
          + " a version it changes OFF_DEPLOY_IMAGE in .env; without one it applies a release that"
          + " was changed there, or continues an upgrade that did not finish.",
      "The new release checks the folder and the check packs and pulls all images, then makes a"
          + " backup while the stack still answers, sets the release in .env, runs the migrations,"
          + " restarts the services and waits until all are ready. Without BACKUP_TARGET it needs"
          + " --no-backup.",
      "off-deploy rollback --yes goes back to the release and the data before the upgrade.",
      "Exit codes: 0 ready or already on this release, 1 the backup, a migration or a service"
          + " failed, 2 the version or the folder is refused or there is no backup target, 4 Docker"
          + " or a registry unreachable."
    })
final class UpgradeCommand extends ReleaseCommand {

  /** Where the releases and their notes are. */
  static final String RELEASES = "https://github.com/open-fitness-framework/off-deploy/releases";

  private static final Pattern EXACT =
      Pattern.compile("(0|[1-9][0-9]{0,8})(\\.(0|[1-9][0-9]{0,8})){2}");
  private static final Pattern VERSION = Pattern.compile("[0-9]{1,9}\\.[0-9]+\\.[0-9]+([-+].*)?");

  @Parameters(
      index = "0",
      arity = "0..1",
      description = "The release, as X.Y.Z; without it the one in .env.")
  @Nullable String version;

  @Option(
      names = "--no-backup",
      description = "Upgrade without a backup; off-deploy rollback is then not possible.")
  boolean noBackup;

  UpgradeCommand(CliContext context) {
    super(context);
  }

  @Override
  String command() {
    return "off-deploy upgrade";
  }

  @Override
  List<String> arguments() {
    return noBackup ? List.of("upgrade", "--no-backup") : List.of("upgrade");
  }

  // which release

  @Override
  Finding notFound(ImageReference release) {
    return Finding.error(
        "RELEASE_NOT_FOUND",
        "there is no release "
            + StackRelease.name(release)
            + " at "
            + release.repository()
            + ". Nothing was changed. Check the version, e.g. at "
            + RELEASES);
  }

  @Override
  int decide() {
    if (version != null && !EXACT.matcher(version).matches()) {
      error(
          "VERSION_INVALID",
          "\""
              + version
              + "\" is not an exact version X.Y.Z, and an upgrade never picks a release itself."
              + " Nothing was changed. See "
              + RELEASES);
      return report();
    }
    if (open() == null) {
      return report();
    }
    Finding incomplete = RestoreMarker.finding(folder());
    ReleaseRecord record = record();
    if (incomplete != null || record == null) {
      findings.add(incomplete == null ? ReleaseRecord.unreadable() : incomplete);
      return report();
    }
    StackRelease current = lastRun(record);
    if (current == null) {
      error(
          "STACK_NEVER_RAN",
          "this stack has not run on this host yet, so there is nothing to upgrade. Run off-deploy"
              + " up, which starts the release in .env");
      return report();
    }
    ImageReference release =
        target != null && !(record.upgradeIn(State.STARTED) == null && current.is(target))
            ? target
            : choose(
                current,
                record.upgradeIn(State.STARTED),
                Objects.requireNonNull(access().releaseLine(folder())));
    return release == null ? report() : handOver(release);
  }

  /** The release to upgrade to; null with an error, or without one if there is nothing to do. */
  private @Nullable ImageReference choose(
      StackRelease current, @Nullable Upgrade begun, ImageReference line) {
    String wanted = version;
    if (begun != null
        && (wanted == null
            ? begun.from().is(line) || begun.to().is(line)
            : wanted.equals(begun.to().reference().tag()))) {
      return begun.to().reference();
    }
    if (wanted == null ? current.is(line) : wanted.equals(current.reference().tag())) {
      if (current.is(line)) {
        print("The stack is on the release " + current.name() + "; nothing was changed.");
      } else {
        findings.add(releaseChanged(current, line));
      }
      return null;
    }
    String name = wanted == null ? StackRelease.name(line) : wanted;
    if (Release.newer(current.name(), name)) {
      error(
          "RELEASE_OLDER",
          "the release "
              + name
              + " is older than "
              + current.name()
              + ", which the stack last ran with, and migrated data is never converted back."
              + " Nothing was changed. off-deploy rollback goes back to the release before the last"
              + " upgrade, with its data");
      return null;
    }
    if (VERSION.matcher(name).matches()
        && VERSION.matcher(current.name()).matches()
        && !major(name).equals(major(current.name()))) {
      error(
          "MAJOR_VERSION_DIFFERS",
          "the release "
              + name
              + " has another major version than "
              + current.name()
              + ", and upgrade works only within a major version. Nothing was changed. See "
              + notes(name));
      return null;
    }
    if (wanted == null || wanted.equals(line.tag())) {
      return line;
    }
    ImageReference tagged = new ImageReference(line.repository(), wanted, null);
    String digest = pull(tagged);
    return digest == null ? null : tagged.withDigest(digest);
  }

  private static String major(String name) {
    return name.substring(0, name.indexOf('.'));
  }

  private static String notes(String name) {
    return VERSION.matcher(name).matches() ? RELEASES + "/tag/v" + name : RELEASES;
  }

  // the upgrade, by the new release

  @Override
  int run(Stack stack, StackEnvironment environment) {
    ReleaseRecord record = Objects.requireNonNull(record());
    StackRelease current = Objects.requireNonNull(lastRun(record));
    StackRelease release = own(environment);
    Upgrade begun = record.upgradeIn(State.STARTED);
    describe(current, release);
    boolean backup = begun == null && !noBackup;
    BackupManager backups = backups(stack, environment);
    if (backup && environment.values().getOrDefault(BackupRegistration.TARGET, "").isEmpty()) {
      return fail(
          Finding.error(
              "BACKUP_OFF",
              BackupRegistration.TARGET
                  + " is empty, so there would be no way back after the upgrade. Nothing was"
                  + " changed. Set it in .env to a folder on another disk or an S3 address and run"
                  + " off-deploy secret set "
                  + BackupRegistration.PASSWORD
                  + ", or run off-deploy upgrade with --no-backup"));
    }

    int refused = check(List.of());
    if (refused != 0) {
      say("Nothing was changed; the stack stays on the release " + current.name() + ".");
      return refused;
    }
    int unprepared = prepare(stack, environment);
    if (unprepared != 0) {
      say("Nothing was changed; the stack stays on the release " + current.name() + ".");
      return unprepared;
    }

    UpgradeBackup made = begun == null ? null : begun.backup();
    if (backup) {
      BackupManager.Made result = backUp(stack, backups, current);
      if (result.finding() != null) {
        return fail(result.finding());
      }
      made =
          new UpgradeBackup(
              Objects.requireNonNull(result.backup()).id(),
              result.backup().time(),
              environment.values().getOrDefault(BackupRegistration.TARGET, ""));
    } else if (made != null) {
      say("Continuing the upgrade with the backup " + made.id() + " of " + made.time() + ".");
    }
    if (made == null) {
      say(
          "WARNING NO_BACKUP: this upgrade has no backup, so off-deploy rollback will not be"
              + " possible.");
    }

    Finding unwritten =
        write(
            new ReleaseRecord(
                release,
                new Upgrade(begun == null ? current : begun.from(), release, made, State.STARTED),
                begun == null ? withLastBackup(record) : record.kept()));
    if (unwritten != null) {
      return fail(unwritten);
    }
    boolean back = made != null;
    stack.upgrading(finding -> failed(finding, back));
    Finding problem = writeLine(release.reference());
    if (problem == null) {
      problem = createSecrets(environment);
    }
    if (problem != null) {
      findings.add(failed(problem, back));
      return report();
    }
    StackEnvironment usable = backups.forUp();
    stack.use(usable);
    PackManager packs = packs(stack, usable);
    int code = packs.up(wait, this::recordIssuer);
    if (code != 0) {
      return code;
    }
    print(
        "Upgraded from "
            + (begun == null ? current : begun.from()).name()
            + " to "
            + release.name()
            + ".");
    return ready();
  }

  private void describe(StackRelease current, StackRelease release) {
    print(line("Current release", current));
    print(line("New release", release));
    print("Release notes    " + notes(release.name()));
  }

  private static String line(String title, StackRelease release) {
    Map<String, String> services = release.services();
    return String.format(
        "%-16s %s (OFE %s, OFC %s, OVA %s)",
        title,
        release.name(),
        services.getOrDefault("ofe", "unknown"),
        services.getOrDefault("ofc", "unknown"),
        services.getOrDefault("ova", "unknown"));
  }

  /** The protected backups with that of the last upgrade, until this one has succeeded (AC-17). */
  private static List<UpgradeBackup> withLastBackup(ReleaseRecord record) {
    List<UpgradeBackup> kept = new ArrayList<>(record.kept());
    Upgrade last = record.upgrade();
    if (last != null && last.backup() != null) {
      kept.add(last.backup());
    }
    return kept;
  }

  /** Backs up the previous release's data; a stopped stack's database runs meanwhile (EC-1). */
  private BackupManager.Made backUp(Stack stack, BackupManager backups, StackRelease current) {
    List<String> active = stack.activeServices();
    if (active == null) {
      return new BackupManager.Made(
          null,
          Finding.unreachable(
              "DOCKER_FAILED",
              "docker does not say whether the stack runs, so nothing was changed. Check the"
                  + " Docker Engine and run off-deploy upgrade again"));
    }
    boolean stopped = !active.contains("postgres");
    if (stopped) {
      say("The stack is stopped; starting only its database for the backup…");
      Finding failed = stack.startDatabase(current.database());
      if (failed != null) {
        stack.stopDatabase();
        return new BackupManager.Made(null, failed);
      }
    }
    try {
      return backups.make(
          current.version().isEmpty() ? current.name() : current.version(),
          "The stack stays on the release "
              + current.name()
              + " and .env is unchanged. Fix the cause and run off-deploy upgrade again; with"
              + " --no-backup it upgrades without a way back");
    } finally {
      if (stopped) {
        stack.stopDatabase();
      }
    }
  }

  /** The error of an upgrade that failed after its backup, with both ways on (AC-12). */
  private Finding failed(Finding cause, boolean back) {
    String message = advice(cause.message());
    return new Finding(
        Finding.Level.ERROR,
        "UPGRADE_FAILED",
        message
            + " ("
            + cause.code()
            + "). off-deploy upgrade tries again"
            + (back
                ? "; off-deploy rollback --yes goes back to the previous release and its data"
                : "; there is no way back, because the upgrade ran with --no-backup"),
        1,
        false);
  }
}
