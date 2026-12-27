package org.openfitnessframework.off.deploy.cli;

import java.io.PrintWriter;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Map;
import org.openfitnessframework.off.deploy.cli.folder.FolderTools;
import org.openfitnessframework.off.deploy.cli.pack.PackTools;
import org.openfitnessframework.off.deploy.cli.stack.StackTools;
import org.openfitnessframework.off.deploy.token.TokenServer;

/**
 * What the commands take from their surroundings, injected so that tests control it.
 *
 * @param environment the environment variables
 * @param out where results go
 * @param err where problems go
 * @param random the source of randomness for new keys
 * @param port the token server's port; {@code 0} picks a free one
 * @param waiter blocks while the token server runs
 * @param tools what setup and check use outside the folder
 * @param clock the clock for key times and tokens
 * @param stack what the stack commands use: Compose, the probe, standard input
 * @param packs where check packs come from and whom their attestations trust
 */
record CliContext(
    Map<String, String> environment,
    PrintWriter out,
    PrintWriter err,
    SecureRandom random,
    int port,
    Waiter waiter,
    FolderTools tools,
    Clock clock,
    StackTools stack,
    PackTools packs) {

  /**
   * The surroundings with the real stack tools.
   *
   * @param environment the environment variables
   * @param out where results go
   * @param err where problems go
   * @param random the source of randomness for new keys
   * @param port the token server's port
   * @param waiter blocks while the token server runs
   * @param tools what setup and check use outside the folder
   * @param clock the clock
   */
  CliContext(
      Map<String, String> environment,
      PrintWriter out,
      PrintWriter err,
      SecureRandom random,
      int port,
      Waiter waiter,
      FolderTools tools,
      Clock clock) {
    this(environment, out, err, random, port, waiter, tools, clock, StackTools.system(environment));
  }

  /**
   * The surroundings with GitHub and Sigstore's public trust root.
   *
   * @param environment the environment variables
   * @param out where results go
   * @param err where problems go
   * @param random the source of randomness for new keys
   * @param port the token server's port
   * @param waiter blocks while the token server runs
   * @param tools what setup and check use outside the folder
   * @param clock the clock
   * @param stack what the stack commands use
   */
  CliContext(
      Map<String, String> environment,
      PrintWriter out,
      PrintWriter err,
      SecureRandom random,
      int port,
      Waiter waiter,
      FolderTools tools,
      Clock clock,
      StackTools stack) {
    this(environment, out, err, random, port, waiter, tools, clock, stack, PackTools.system());
  }

  /** Keeps a started token server running. */
  @FunctionalInterface
  interface Waiter {
    /**
     * Returns when the server should stop.
     *
     * @param server the running server
     * @throws InterruptedException if the waiting thread is interrupted
     */
    void await(TokenServer server) throws InterruptedException;
  }
}
