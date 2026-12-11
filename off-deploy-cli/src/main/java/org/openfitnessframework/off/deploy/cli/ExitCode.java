package org.openfitnessframework.off.deploy.cli;

/** The exit codes of every command (docs/design-system.md). */
final class ExitCode {

  /** Success. */
  static final int OK = 0;

  /** Usage error or invalid settings, accounts or files. */
  static final int USAGE = 2;

  /** Internal error. */
  static final int INTERNAL = 3;

  private ExitCode() {}
}
