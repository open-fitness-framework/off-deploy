package org.openfitnessframework.off.deploy.token;

import java.io.Serial;
import java.util.List;

/**
 * A file the token server needs (the signing keys, {@code accounts.yaml} or the client-secret
 * hashes) is missing, cannot be read or is not well formed. The message names the file and the
 * problem, never key material, a secret or a hash.
 */
public final class TokenFileException extends Exception {

  @Serial private static final long serialVersionUID = 1L;

  private final transient List<String> problems;

  /**
   * Creates the exception.
   *
   * @param message what is wrong, without any secret
   */
  public TokenFileException(String message) {
    this(message, List.of());
  }

  /**
   * Creates the exception with every problem found in the file.
   *
   * @param message what is wrong, without any secret
   * @param problems each problem as one sentence, e.g. naming an account and the rule it breaks
   */
  public TokenFileException(String message, List<String> problems) {
    super(message);
    this.problems = List.copyOf(problems);
  }

  /**
   * Every problem found, one sentence each; empty when the file could not be read at all.
   *
   * @return the problems
   */
  public List<String> problems() {
    return problems;
  }
}
