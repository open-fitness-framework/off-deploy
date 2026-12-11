package org.openfitnessframework.off.deploy.token;

import java.io.Serial;

/**
 * A file the token server needs (the signing keys or {@code accounts.yaml}) is missing, cannot be
 * read or is not well formed. The message names the file and the problem, never key material.
 */
public final class TokenFileException extends Exception {

  @Serial private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param message what is wrong, without any secret
   */
  public TokenFileException(String message) {
    super(message);
  }
}
