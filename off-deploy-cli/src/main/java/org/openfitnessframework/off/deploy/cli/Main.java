package org.openfitnessframework.off.deploy.cli;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import org.openfitnessframework.off.deploy.cli.folder.FolderTools;
import org.openfitnessframework.off.deploy.token.TokenServerSettings;
import picocli.CommandLine;

/** Entry point of the runnable JAR and the image. */
public final class Main {

  private Main() {}

  /**
   * Runs a command and exits with its exit code.
   *
   * @param args the command line
   */
  public static void main(String[] args) {
    CliContext context =
        new CliContext(
            System.getenv(),
            new PrintWriter(System.out, true, StandardCharsets.UTF_8),
            new PrintWriter(System.err, true, StandardCharsets.UTF_8),
            new SecureRandom(),
            TokenServerSettings.DEFAULT_PORT,
            server -> Thread.currentThread().join(),
            FolderTools.system(System.getenv()));
    System.exit(run(context, args));
  }

  /**
   * Runs a command.
   *
   * @param context the surroundings of the command
   * @param args the command line
   * @return the exit code
   */
  static int run(CliContext context, String... args) {
    CommandLine commandLine =
        new CommandLine(
            new OffDeployCommand(),
            new CommandLine.IFactory() {
              @Override
              public <K> K create(Class<K> type) throws Exception {
                if (type == ServeCommand.class) {
                  return type.cast(new ServeCommand(context));
                }
                if (type == RotateCommand.class) {
                  return type.cast(new RotateCommand(context));
                }
                if (type == SetupCommand.class) {
                  return type.cast(new SetupCommand(context));
                }
                if (type == CheckCommand.class) {
                  return type.cast(new CheckCommand(context));
                }
                if (type == WrapperCommand.class) {
                  return type.cast(new WrapperCommand(context));
                }
                return CommandLine.defaultFactory().create(type);
              }
            });
    commandLine.setOut(context.out());
    commandLine.setErr(context.err());
    commandLine.setExitCodeExceptionMapper(
        e -> e instanceof CommandLine.ParameterException ? ExitCode.USAGE : ExitCode.INTERNAL);
    commandLine.setExecutionExceptionHandler((e, cmd, parsed) -> {
      context
          .err()
          .println(
              "ERROR INTERNAL: "
                  + e.getClass().getSimpleName()
                  + ". Report this with the command you ran.");
      return ExitCode.INTERNAL;
    });
    return commandLine.execute(args);
  }
}
