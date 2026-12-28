package org.openfitnessframework.off.deploy.cli.backup;

/** A step of a backup or a restore failed. The message is the cause, one line without secrets. */
final class BackupException extends Exception {
  private static final long serialVersionUID = 1L;

  private final String step;

  BackupException(String step, String cause) {
    super(cause);
    this.step = step;
  }

  /** What was done when it failed, e.g. {@code opening the target}. */
  String step() {
    return step;
  }

  /** The cause as one line. */
  String cause() {
    String message = getMessage();
    return message == null ? "unknown" : message;
  }
}
