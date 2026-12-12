package org.openfitnessframework.off.deploy.cli.stack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.openfitnessframework.off.deploy.cli.folder.ProcessRunner;

/** Runs {@code docker} and {@code docker compose} with extra environment variables. */
public interface Commands {

  /** Variables of the CLI's own environment that would change what Compose does. */
  List<String> DROPPED = List.of("COMPOSE_FILE", "COMPOSE_PROJECT_NAME", "COMPOSE_PROFILES");

  /**
   * Runs a program and collects its output.
   *
   * @param command the program and its arguments
   * @param environment variables added to the CLI's own
   * @param timeout how long it may run
   * @return the outcome; exit code -1 if it could not run or timed out
   */
  ProcessRunner.Result run(List<String> command, Map<String, String> environment, Duration timeout);

  /**
   * Runs a program with the CLI's own stdin, stdout and stderr, until it ends.
   *
   * @param command the program and its arguments
   * @param environment variables added to the CLI's own
   * @return its exit code; -1 if it could not run
   */
  int attach(List<String> command, Map<String, String> environment);

  /**
   * Runs programs as processes of this JVM.
   *
   * @return the commands
   */
  static Commands system() {
    return new Commands() {
      @Override
      public ProcessRunner.Result run(
          List<String> command, Map<String, String> environment, Duration timeout) {
        Process process;
        try {
          ProcessBuilder builder = new ProcessBuilder(command);
          prepare(builder, environment);
          process = builder.start();
          process.getOutputStream().close();
        } catch (IOException e) {
          return new ProcessRunner.Result(-1, "", command.get(0) + " cannot be run");
        }
        CompletableFuture<String> out = read(process.getInputStream());
        CompletableFuture<String> err = read(process.getErrorStream());
        try {
          if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            process.destroyForcibly();
            return new ProcessRunner.Result(-1, "", command.get(0) + " did not finish in time");
          }
          return new ProcessRunner.Result(process.exitValue(), out.get(), err.get());
        } catch (InterruptedException e) {
          process.destroyForcibly();
          Thread.currentThread().interrupt();
          return new ProcessRunner.Result(-1, "", "interrupted");
        } catch (ExecutionException e) {
          return new ProcessRunner.Result(-1, "", command.get(0) + " output cannot be read");
        }
      }

      @Override
      public int attach(List<String> command, Map<String, String> environment) {
        ProcessBuilder builder = new ProcessBuilder(command).inheritIO();
        prepare(builder, environment);
        try {
          return builder.start().waitFor();
        } catch (IOException e) {
          return -1;
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return -1;
        }
      }
    };
  }

  private static void prepare(ProcessBuilder builder, Map<String, String> environment) {
    Map<String, String> variables = builder.environment();
    DROPPED.forEach(variables::remove);
    variables.putAll(environment);
  }

  private static CompletableFuture<String> read(InputStream stream) {
    return CompletableFuture.supplyAsync(() -> {
      try (InputStream in = stream) {
        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
      } catch (IOException e) {
        return "";
      }
    });
  }
}
