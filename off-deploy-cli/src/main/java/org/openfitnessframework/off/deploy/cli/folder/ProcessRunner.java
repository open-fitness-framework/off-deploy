package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/** Runs a program and collects its output. */
@FunctionalInterface
public interface ProcessRunner {

  /**
   * The outcome of a run.
   *
   * @param exitCode the exit code; -1 if the program could not run or timed out
   * @param out what it wrote to stdout
   * @param err what it wrote to stderr
   */
  record Result(int exitCode, String out, String err) {}

  /**
   * Runs a program.
   *
   * @param command the program and its arguments
   * @param timeout how long it may run
   * @return the outcome
   */
  Result run(List<String> command, Duration timeout);

  /**
   * Runs programs as processes of this JVM.
   *
   * @return the runner
   */
  static ProcessRunner system() {
    return (command, timeout) -> {
      Process process;
      try {
        process = new ProcessBuilder(command).start();
        process.getOutputStream().close();
      } catch (IOException e) {
        return new Result(-1, "", command.get(0) + " cannot be run");
      }
      CompletableFuture<String> out = read(process.getInputStream());
      CompletableFuture<String> err = read(process.getErrorStream());
      try {
        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
          process.destroyForcibly();
          return new Result(-1, "", command.get(0) + " did not finish in time");
        }
        return new Result(process.exitValue(), out.get(), err.get());
      } catch (InterruptedException e) {
        process.destroyForcibly();
        Thread.currentThread().interrupt();
        return new Result(-1, "", "interrupted");
      } catch (ExecutionException e) {
        return new Result(-1, "", command.get(0) + " output cannot be read");
      }
    };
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
