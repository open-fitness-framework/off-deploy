package org.openfitnessframework.off.deploy.cli;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.backup.BackupManager;
import org.openfitnessframework.off.deploy.cli.folder.CoreRegistration;
import org.openfitnessframework.off.deploy.cli.folder.DockerHost;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
import org.openfitnessframework.off.deploy.cli.folder.ImageReference;
import org.openfitnessframework.off.deploy.cli.folder.IssuerRecord;
import org.openfitnessframework.off.deploy.cli.folder.OfeKeyReplacement;
import org.openfitnessframework.off.deploy.cli.folder.OfeRegistration;
import org.openfitnessframework.off.deploy.cli.folder.OfeSigningKey;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord;
import org.openfitnessframework.off.deploy.cli.folder.RestoreMarker;
import org.openfitnessframework.off.deploy.cli.folder.StackRelease;
import org.openfitnessframework.off.deploy.cli.pack.PackManager;
import org.openfitnessframework.off.deploy.cli.stack.BundleRelease;
import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;

/**
 * What the stack commands share: the folder opened with the release check, its environment, the
 * bundle files in a working folder that is removed afterwards.
 */
abstract class StackCommand extends FolderCommand implements Callable<Integer> {

  StackCommand(CliContext context) {
    super(context);
  }

  /** Runs before the folder is opened; a non-zero result ends the command. */
  int before() {
    return 0;
  }

  /** Whether the command holds the folder's lock while it runs (it changes packs or secrets). */
  boolean locks() {
    return false;
  }

  /** The packs of the folder, for the commands that use them. */
  PackManager packs(Stack stack, StackEnvironment environment) {
    List<Finding> ignored = new ArrayList<>();
    FolderAccess.Opened opened =
        new FolderAccess.Opened(environment.folder(), environment.values(), true);
    return new PackManager(
        new PackManager.Context(
            environment,
            stack,
            context.tools(),
            context.stack(),
            context.packs(),
            FolderOptions.operator(context.environment()),
            access().tokenSettings(opened, ignored),
            files(environment.folder()).keysFile(),
            context.clock(),
            context.out(),
            context.err()));
  }

  /** The backups of the stack, for the commands that use them. */
  BackupManager backups(Stack stack, StackEnvironment environment) {
    return new BackupManager(
        new BackupManager.Context(
            environment,
            stack,
            context.tools(),
            context.random(),
            context.environment().getOrDefault("APP_VERSION", ""),
            context.clock(),
            context.out(),
            context.err()));
  }

  // the release the stack last ran with (PROJ-11)

  /** The folder's release record, or null if it cannot be read. */
  @Nullable ReleaseRecord record() {
    try {
      return ReleaseRecord.read(folder());
    } catch (IOException e) {
      return null;
    }
  }

  /** Writes the release record; returns the error or null. */
  @Nullable Finding write(ReleaseRecord record) {
    List<Finding> problems = new ArrayList<>();
    if (record.write(folder(), access(), problems)) {
      problems.forEach(warning -> context.err().println(warning.line() + "."));
      return null;
    }
    return problems.get(0);
  }

  /** Records that the stack became ready; returns the exit code. */
  int ready() {
    ReleaseRecord record = record();
    Finding problem =
        record == null
            ? ReleaseRecord.unreadable()
            : record.ready().equals(record) ? null : write(record.ready());
    if (problem != null) {
      findings.add(problem);
    }
    return report();
  }

  /** The release this command belongs to. */
  StackRelease own(StackEnvironment environment) {
    return BundleRelease.of(
        environment.values().getOrDefault(CoreRegistration.IMAGE, ""),
        context.environment().getOrDefault("APP_VERSION", ""));
  }

  /**
   * The release the stack last ran with: as recorded, else that of its containers.
   *
   * @return the release, or null if the stack never ran or nothing says so
   */
  @Nullable StackRelease lastRun(ReleaseRecord record) {
    if (record.current() != null) {
      return record.current();
    }
    String project = access().settings(folder()).getOrDefault(CoreRegistration.STACK_NAME, "");
    if (project.isEmpty()) {
      return null;
    }
    DockerHost docker = context.tools().docker();
    return BundleRelease.ofContainers(
        docker.serviceImages(project),
        docker.serviceEnvironment(project, "token-server").getOrDefault("APP_VERSION", ""));
  }

  /** The release the stack last ran with if {@code .env} names another one, else null. */
  @Nullable StackRelease changedFrom(ReleaseRecord record) {
    ImageReference line = access().releaseLine(folder());
    if (line == null) {
      return null; // reported when the folder is opened
    }
    StackRelease last = lastRun(record);
    return last == null || last.is(line) ? null : last;
  }

  /**
   * Refuses a release in {@code .env} the stack did not last run with (AC-3, EC-9), and any start
   * while a rollback is unfinished (EC-7).
   *
   * @return the exit code, 0 to go on
   */
  int refuseChangedRelease() {
    ReleaseRecord record = record();
    Finding refused = RestoreMarker.rollback(folder());
    StackRelease last = record == null || refused != null ? null : changedFrom(record);
    if (last != null) {
      refused = releaseChanged(last, Objects.requireNonNull(access().releaseLine(folder())));
    }
    if (refused == null) {
      return 0;
    }
    findings.add(refused);
    return report();
  }

  static Finding releaseChanged(StackRelease last, ImageReference line) {
    return Finding.error(
        "RELEASE_CHANGED",
        ".env names the release "
            + StackRelease.name(line)
            + ", but the stack last ran with "
            + last.name()
            + ". Nothing was changed. Run off-deploy upgrade, which makes a backup first and"
            + " applies the release in .env; to go back to the release before an upgrade, run"
            + " off-deploy rollback");
  }

  /** The command's work. */
  abstract int run(Stack stack, StackEnvironment environment);

  @Override
  @SuppressWarnings("try") // the lock is held by the try block
  public Integer call() {
    Path secrets = folder().resolve("secrets");
    // a folder that is not set up has nothing to lock, and is reported below
    if (!locks() || !Files.isDirectory(secrets) || !Files.exists(folder().resolve(".env"))) {
      return execute();
    }
    try (Closeable lock = FolderAccess.lock(secrets)) {
      return execute();
    } catch (IOException e) {
      error(
          "FOLDER_NOT_WRITABLE",
          "the lock secrets/"
              + FolderAccess.LOCK_FILE
              + " cannot be taken. Make the deployment folder writable");
      return report();
    }
  }

  /** Opens the folder and checks that the command runs from its release. */
  FolderAccess.@Nullable Opened open() {
    return access().open(folder(), true, findings);
  }

  int execute() {
    int early = before();
    if (early != 0) {
      return early;
    }
    FolderAccess.Opened opened = open();
    if (opened == null) {
      return report();
    }
    Path workDir;
    try {
      workDir = Files.createTempDirectory("off-deploy-");
    } catch (IOException e) {
      error("INTERNAL", "no temporary folder can be created. Check the image's /tmp");
      return report();
    }
    try {
      StackEnvironment environment =
          StackEnvironment.of(opened, context.tools().registry(), workDir, findings);
      if (environment == null) {
        return report();
      }
      try {
        Stack.writeBundle(environment, workDir);
      } catch (IOException e) {
        error("INTERNAL", "the bundle cannot be written to " + workDir + ": " + e.getMessage());
        return report();
      }
      int code = report();
      if (code != 0) {
        return code;
      }
      return run(
          new Stack(
              environment,
              context.stack(),
              context.tools(),
              workDir,
              context.out(),
              context.err(),
              context.clock()),
          environment);
    } finally {
      delete(workDir);
    }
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
          FolderOptions.operator(context.environment()),
          context.tools().guide());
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

  private static void delete(Path folder) {
    try (Stream<Path> paths = Files.walk(folder)) {
      paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
    } catch (IOException e) {
      // a left temporary folder holds no secret
    }
  }
}
