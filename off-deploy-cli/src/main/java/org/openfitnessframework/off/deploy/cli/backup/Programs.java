package org.openfitnessframework.off.deploy.cli.backup;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** Runs restic and the PostgreSQL client in the backup service's container. */
interface Programs {

  /**
   * How a program ended.
   *
   * @param exitCode its exit code; {@value #NOT_RUN} if it could not run or was stopped
   * @param out its standard output, also when it failed; empty if it could not run or was stopped
   */
  record Result(int exitCode, String out) {}

  /** The exit code of a program that could not run or was stopped. */
  int NOT_RUN = -1;

  /**
   * Runs a program until it ends, the time is over or a line of its standard error says that
   * waiting longer is useless.
   *
   * @param command the program and its arguments; never a secret
   * @param environment variables added to the service's own; never a secret
   * @param timeout how long it may run
   * @param errors gets each line of standard error; returns true to stop the program
   * @return how it ended
   */
  Result run(
      List<String> command,
      Map<String, String> environment,
      Duration timeout,
      Predicate<String> errors);

  /**
   * Runs two programs, the output of the first being the input of the second.
   *
   * @param from the first program
   * @param into the second program
   * @param environment variables added to the service's own; never a secret
   * @param timeout how long they may run
   * @param errors gets each line of standard error of both
   * @return the first failure, or the end of the second program
   */
  Result pipe(
      List<String> from,
      List<String> into,
      Map<String, String> environment,
      Duration timeout,
      Predicate<String> errors);

  /**
   * Runs programs as processes of this container.
   *
   * @return the programs
   */
  static Programs system() {
    return new Programs() {
      @Override
      public Result run(
          List<String> command,
          Map<String, String> environment,
          Duration timeout,
          Predicate<String> errors) {
        return await(List.of(builder(command, environment)), timeout, errors);
      }

      @Override
      public Result pipe(
          List<String> from,
          List<String> into,
          Map<String, String> environment,
          Duration timeout,
          Predicate<String> errors) {
        return await(
            List.of(builder(from, environment), builder(into, environment)), timeout, errors);
      }
    };
  }

  private static ProcessBuilder builder(List<String> command, Map<String, String> environment) {
    ProcessBuilder builder = new ProcessBuilder(command);
    builder.environment().putAll(environment);
    return builder;
  }

  private static Result await(
      List<ProcessBuilder> builders, Duration timeout, Predicate<String> errors) {
    List<Process> processes;
    try {
      processes = ProcessBuilder.startPipeline(builders);
      processes.get(0).getOutputStream().close();
    } catch (IOException e) {
      boolean stopped = errors.test(builders.get(0).command().get(0) + " cannot be run");
      return new Result(stopped ? NOT_RUN : 127, "");
    }
    Runnable kill = () -> processes.forEach(Process::destroyForcibly);
    List<CompletableFuture<Void>> errorReaders = new ArrayList<>();
    for (Process process : processes) {
      errorReaders.add(
          CompletableFuture.runAsync(() -> lines(process.getErrorStream(), errors, kill)));
    }
    Process last = processes.get(processes.size() - 1);
    CompletableFuture<String> out = CompletableFuture.supplyAsync(() -> text(last));
    long deadline = System.nanoTime() + timeout.toNanos();
    try {
      for (Process process : processes) {
        if (!process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
          kill.run();
          return new Result(NOT_RUN, "");
        }
      }
      errorReaders.forEach(CompletableFuture::join);
      for (Process process : processes) {
        if (process.exitValue() != 0) {
          return new Result(process.exitValue(), out.join());
        }
      }
      return new Result(0, out.join());
    } catch (InterruptedException e) {
      kill.run();
      Thread.currentThread().interrupt();
      return new Result(NOT_RUN, "");
    }
  }

  private static void lines(InputStream stream, Predicate<String> errors, Runnable kill) {
    try (BufferedReader reader =
        new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
      String line = reader.readLine();
      while (line != null) {
        boolean stop;
        synchronized (errors) {
          stop = errors.test(line);
        }
        if (stop) {
          kill.run();
        }
        line = reader.readLine();
      }
    } catch (IOException e) {
      // the program is gone; its exit code says how it ended
    }
  }

  private static String text(Process process) {
    try (InputStream in = process.getInputStream()) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      return "";
    }
  }
}
