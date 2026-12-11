package org.openfitnessframework.off.deploy.token;

import java.io.Serial;

/**
 * A setting of the token server stops the start. The message names the setting and the problem,
 * never a secret value.
 */
public final class SettingsException extends Exception {

  @Serial private static final long serialVersionUID = 1L;

  private final String code;

  /**
   * Creates the exception.
   *
   * @param code the error code, {@code UPPER_SNAKE_CASE}
   * @param message what is wrong and what to do, without any secret
   */
  public SettingsException(String code, String message) {
    super(message);
    this.code = code;
  }

  /**
   * The error code of the CLI message.
   *
   * @return the code
   */
  public String code() {
    return code;
  }
}
