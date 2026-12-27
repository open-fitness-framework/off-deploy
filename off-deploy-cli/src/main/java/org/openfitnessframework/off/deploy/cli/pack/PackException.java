package org.openfitnessframework.off.deploy.cli.pack;

import org.openfitnessframework.off.deploy.cli.folder.Finding;

/** A pack cannot be used; carries the finding to report. */
public final class PackException extends Exception {

  private static final long serialVersionUID = 1L;

  private final transient Finding finding;

  /**
   * Creates the exception.
   *
   * @param finding the finding to report
   */
  public PackException(Finding finding) {
    super(finding.message());
    this.finding = finding;
  }

  /**
   * The finding to report.
   *
   * @return the finding
   */
  public Finding finding() {
    return finding;
  }

  /** A pack or stack that failed (exit 1). */
  static PackException failed(String code, String message) {
    return new PackException(failure(code, message));
  }

  /** An invalid folder or argument (exit 2). */
  static PackException usage(String code, String message) {
    return new PackException(Finding.error(code, message));
  }

  /** Something outside the folder that does not answer (exit 4). */
  static PackException unreachable(String code, String message) {
    return new PackException(Finding.unreachable(code, message));
  }

  static Finding failure(String code, String message) {
    return new Finding(Finding.Level.ERROR, code, message, 1, false);
  }
}
