package org.openfitnessframework.off.deploy.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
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

  /** The command's work. */
  abstract int run(Stack stack, StackEnvironment environment);

  @Override
  public Integer call() {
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
