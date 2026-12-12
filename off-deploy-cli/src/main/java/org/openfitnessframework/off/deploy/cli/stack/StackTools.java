package org.openfitnessframework.off.deploy.cli.stack;

import java.io.InputStream;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What the stack commands use outside the folder, injected so that tests control it.
 *
 * @param commands runs {@code docker} and {@code docker compose}
 * @param probe asks the services over the stack's private network
 * @param in the command's standard input ({@code secret set})
 * @param terminal whether standard input is a terminal
 * @param hostname the CLI's container (its host name, as Docker sets it), or null outside one
 * @param sleeper waits between readiness probes
 */
public record StackTools(
    Commands commands,
    ServiceProbe probe,
    InputStream in,
    boolean terminal,
    @Nullable String hostname,
    Sleeper sleeper) {

  /** Waits. */
  @FunctionalInterface
  public interface Sleeper {
    /**
     * Waits.
     *
     * @param millis how long
     * @throws InterruptedException if interrupted
     */
    void sleep(long millis) throws InterruptedException;
  }

  /**
   * The real tools.
   *
   * @param environment the environment variables
   * @return the tools
   */
  public static StackTools system(Map<String, String> environment) {
    return new StackTools(
        Commands.system(),
        ServiceProbe.http(),
        System.in,
        stdinIsTerminal(),
        environment.get("HOSTNAME"),
        Thread::sleep);
  }

  /** Whether stdin is a terminal: {@code System.console()} and, from Java 22, its isTerminal. */
  @SuppressWarnings("SystemConsoleNull") // handled: isTerminal is asked from Java 22 on
  static boolean stdinIsTerminal() {
    java.io.Console console = System.console();
    if (console == null) {
      return false;
    }
    try {
      Object terminal = java.io.Console.class.getMethod("isTerminal").invoke(console);
      return Boolean.TRUE.equals(terminal);
    } catch (ReflectiveOperationException e) {
      return true; // Java 21 returns a console only for a terminal
    }
  }
}
