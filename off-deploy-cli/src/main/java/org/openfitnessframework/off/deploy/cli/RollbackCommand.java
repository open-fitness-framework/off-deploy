package org.openfitnessframework.off.deploy.cli;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.backup.Backup;
import org.openfitnessframework.off.deploy.cli.backup.BackupManager;
import org.openfitnessframework.off.deploy.cli.backup.BackupRegistration;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.ImageReference;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord.State;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord.Upgrade;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord.UpgradeBackup;
import org.openfitnessframework.off.deploy.cli.folder.RestoreMarker;
import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code off-deploy rollback}: the release and the data before the last upgrade. */
@Command(
    name = "rollback",
    mixinStandardHelpOptions = true,
    description = {
      "Goes back to the release before the last upgrade, whether it succeeded or failed, and to the"
          + " data of the backup it made; everything stored since then is lost. Without --yes it"
          + " only says to which release and backup it would go back.",
      "The previous release first checks the folder, the check packs and the backup while the stack"
          + " still runs. Then it stops the stack, sets OFF_DEPLOY_IMAGE in .env, restores the"
          + " backup and starts the stack. Objects of an S3 store of the OFC stay.",
      "Exit codes: 0 ready, 1 the restore or the start failed, 2 --yes is missing, there is no"
          + " backup to go back to or the previous release refuses the folder, 4 Docker, a registry"
          + " or the backup's target unreachable, or the previous release's image is gone."
    })
final class RollbackCommand extends ReleaseCommand {

  @Option(names = "--yes", description = "Confirm that everything newer than the backup is lost.")
  boolean yes;

  RollbackCommand(CliContext context) {
    super(context);
  }

  @Override
  String command() {
    return "off-deploy rollback --yes";
  }

  @Override
  List<String> arguments() {
    return List.of("rollback", "--yes");
  }

  /** Nobody typed this release: its image is gone, so a dependency is missing (EC-8). */
  @Override
  Finding notFound(ImageReference release) {
    return Finding.unreachable(
        "IMAGE_NOT_FOUND",
        "the image of the previous release, "
            + release
            + ", is neither on this host nor in its registry. Nothing was changed. Make exactly"
            + " this image available in the registry again, then run "
            + command()
            + " again");
  }

  @Override
  int decide() {
    if (open() == null) {
      return report();
    }
    ReleaseRecord record = record();
    if (record == null) {
      findings.add(ReleaseRecord.unreadable());
      return report();
    }
    Upgrade upgrade = record.upgrade();
    String reason =
        upgrade == null
            ? "this stack has not been upgraded on this host"
            : upgrade.state() == State.ROLLED_BACK
                ? "the last upgrade, to "
                    + upgrade.to().name()
                    + ", was already rolled back to "
                    + upgrade.from().name()
                : upgrade.backup() == null
                    ? "the upgrade from "
                        + upgrade.from().name()
                        + " to "
                        + upgrade.to().name()
                        + " ran with --no-backup"
                    : null;
    if (reason != null) {
      return fail(notPossible(reason));
    }
    if (record.upgradeIn(State.ROLLING_BACK) == null) {
      Finding incomplete = RestoreMarker.finding(folder());
      if (incomplete != null) {
        return fail(incomplete);
      }
    }
    ImageReference previous = Objects.requireNonNull(upgrade).from().reference();
    if (target == null) {
      // first with the release .env names: is the backup there, and may the data be lost?
      int code = execute();
      if (code != 0 || !yes) {
        return code;
      }
    }
    return handOver(previous);
  }

  private static Finding notPossible(String reason) {
    return Finding.error(
        "ROLLBACK_NOT_POSSIBLE",
        reason + ", so there is nothing to go back to. Nothing was changed");
  }

  @Override
  int run(Stack stack, StackEnvironment environment) {
    ReleaseRecord record = Objects.requireNonNull(record());
    Upgrade upgrade = Objects.requireNonNull(record.upgrade());
    UpgradeBackup wanted = Objects.requireNonNull(upgrade.backup());
    BackupManager backups = backups(stack, environment);
    BackupManager.Made found = backups.lookup(wanted.id());
    if (found.finding() != null) {
      return fail(
          List.of("BACKUP_NOT_FOUND", "BACKUP_OFF").contains(found.finding().code())
              ? missing(wanted, environment)
              : found.finding());
    }
    Backup backup = Objects.requireNonNull(found.backup());
    return target == null
        ? confirm(upgrade, backup)
        : goBack(stack, environment, backups, backup, record, upgrade);
  }

  private static Finding missing(UpgradeBackup wanted, StackEnvironment environment) {
    String target = environment.values().getOrDefault(BackupRegistration.TARGET, "");
    return target.equals(wanted.target())
        ? notPossible(
            "the upgrade's backup "
                + wanted.id()
                + " of "
                + wanted.time()
                + " no longer exists at "
                + target)
        : Finding.error(
            "ROLLBACK_NOT_POSSIBLE",
            "the upgrade's backup "
                + wanted.id()
                + " is at "
                + wanted.target()
                + ", but "
                + BackupRegistration.TARGET
                + " in .env is "
                + (target.isEmpty() ? "empty" : target)
                + ". Nothing was changed. Set it to "
                + wanted.target()
                + " and run off-deploy rollback again");
  }

  private int confirm(Upgrade upgrade, Backup backup) {
    print(
        "Previous release "
            + upgrade.from().name()
            + "; backup "
            + backup.id()
            + " of "
            + backup.time()
            + " ("
            + BackupManager.age(Duration.between(backup.time(), context.clock().instant()))
            + " old), made before the upgrade to "
            + upgrade.to().name()
            + ".");
    print(
        "Everything stored since then will be lost: reports, evidence, artifacts, definitions and"
            + " policies.");
    if (yes) {
      return 0;
    }
    return fail(
        Finding.error(
            "CONFIRMATION_REQUIRED",
            "nothing was changed. Run off-deploy rollback --yes to go back"));
  }

  /** The rollback, by the previous release. */
  private int goBack(
      Stack stack,
      StackEnvironment environment,
      BackupManager backups,
      Backup backup,
      ReleaseRecord record,
      Upgrade upgrade) {
    int refused =
        check(List.of(RestoreMarker.ROLLBACK_INCOMPLETE, RestoreMarker.RESTORE_INCOMPLETE));
    if (refused != 0) {
      say("The release " + upgrade.from().name() + " refuses the folder; nothing was changed.");
      return refused;
    }
    int unprepared = prepare(stack, environment);
    if (unprepared != 0) {
      return unprepared;
    }
    Finding problem;
    try {
      problem = backups.prepareRestore(backup);
      if (problem == null) {
        problem =
            write(
                new ReleaseRecord(record.current(), upgrade.in(State.ROLLING_BACK), record.kept()));
      }
      if (problem == null) {
        problem = replace(backups, backup, upgrade);
      }
    } finally {
      backups.forgetFetched();
    }
    if (problem == null) {
      problem =
          write(new ReleaseRecord(upgrade.from(), upgrade.in(State.ROLLED_BACK), record.kept()));
    }
    if (problem == null) {
      problem = createSecrets(environment);
    }
    if (problem != null) {
      return fail(problem);
    }
    StackEnvironment usable = backups.forUp();
    stack.use(usable);
    int code = packs(stack, usable).up(wait, this::recordIssuer);
    if (code == 0) {
      print("Rolled back from " + upgrade.to().name() + " to " + upgrade.from().name() + ".");
    }
    return code;
  }

  private @Nullable Finding replace(BackupManager backups, Backup backup, Upgrade upgrade) {
    say("Stopping the stack…");
    Finding problem = backups.stopStack();
    if (problem == null) {
      problem = writeLine(upgrade.from().reference());
    }
    return problem == null ? backups.replaceData(backup) : problem;
  }
}
