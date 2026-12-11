package org.openfitnessframework.off.deploy.cli.folder;

import java.util.regex.Pattern;

/**
 * A problem found in the folder or on the host.
 *
 * @param level error or warning
 * @param code the code, {@code UPPER_SNAKE_CASE}
 * @param message what happened and what to do; never a secret value
 * @param exitCode the exit code of an error: 2, or 4 for an unreachable dependency
 * @param strict whether {@code --strict} makes this warning fail the command
 */
public record Finding(Level level, String code, String message, int exitCode, boolean strict) {

  private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9]*(_[A-Z0-9]+)*");

  /** The level of a finding. */
  public enum Level {
    /** The command fails. */
    ERROR,
    /** The command goes on. */
    WARNING
  }

  /** Checks the code. */
  public Finding {
    if (!CODE.matcher(code).matches()) {
      throw new IllegalArgumentException("a code must be UPPER_SNAKE_CASE: " + code);
    }
  }

  /**
   * An error the operator fixes (exit 2).
   *
   * @param code the code
   * @param message what happened and what to do
   * @return the finding
   */
  public static Finding error(String code, String message) {
    return new Finding(Level.ERROR, code, message, 2, false);
  }

  /**
   * An unreachable dependency (exit 4).
   *
   * @param code the code
   * @param message what happened and what to do
   * @return the finding
   */
  public static Finding unreachable(String code, String message) {
    return new Finding(Level.ERROR, code, message, 4, false);
  }

  /**
   * A warning that never fails the command.
   *
   * @param code the code
   * @param message what was found and what is recommended
   * @return the finding
   */
  public static Finding warning(String code, String message) {
    return new Finding(Level.WARNING, code, message, 0, false);
  }

  /**
   * A warning about the host's size that fails the command with {@code --strict}.
   *
   * @param code the code
   * @param message the value found and the value recommended
   * @return the finding
   */
  public static Finding hostWarning(String code, String message) {
    return new Finding(Level.WARNING, code, message, 0, true);
  }

  /**
   * The line printed for this finding.
   *
   * @return {@code ERROR CODE: message} or {@code WARNING CODE: message}
   */
  public String line() {
    return level + " " + code + ": " + message;
  }
}
