package org.openfitnessframework.off.deploy.cli;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import org.openfitnessframework.off.deploy.cli.folder.FolderTools;
import org.openfitnessframework.off.deploy.cli.pack.TestGitHub;
import org.openfitnessframework.off.deploy.cli.stack.StackTools;
import org.openfitnessframework.off.deploy.token.TokenServerSettings;

/**
 * Entry point of the end-to-end test's own image: the release's commands, but packs come from the
 * directory that {@link TestGitHub#write} filled, and their attestations are checked against the
 * trust root in it. The release image has neither this class nor a way to do the same.
 */
public final class PackTestMain {

  private PackTestMain() {}

  /**
   * Runs a command and exits with its exit code.
   *
   * @param args the directory with the releases, then the command line
   * @throws IOException if the releases cannot be read
   */
  public static void main(String[] args) throws IOException {
    String[] command = java.util.Arrays.copyOfRange(args, 1, args.length);
    if (command.length == 0
        || !java.util.List.of("pack", "up", "upgrade", "rollback").contains(command[0])) {
      Main.main(command);
      return;
    }
    CliContext context =
        new CliContext(
            System.getenv(),
            new PrintWriter(System.out, true, StandardCharsets.UTF_8),
            new PrintWriter(System.err, true, StandardCharsets.UTF_8),
            new SecureRandom(),
            TokenServerSettings.DEFAULT_PORT,
            server -> {},
            FolderTools.system(System.getenv()),
            Clock.systemUTC(),
            StackTools.system(System.getenv()),
            TestGitHub.serve(Path.of(args[0])));
    System.exit(Main.run(context, command));
  }
}
