package org.openfitnessframework.off.deploy.cli;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.openfitnessframework.off.deploy.cli.backup.BackupManager;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
import org.openfitnessframework.off.deploy.cli.pack.PackManager;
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

  private int execute() {
    int early = before();
    if (early != 0) {
      return early;
    }
    FolderAccess.Opened opened = access().open(folder(), true, findings);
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

  private static void delete(Path folder) {
    try (Stream<Path> paths = Files.walk(folder)) {
      paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
    } catch (IOException e) {
      // a left temporary folder holds no secret
    }
  }
}
