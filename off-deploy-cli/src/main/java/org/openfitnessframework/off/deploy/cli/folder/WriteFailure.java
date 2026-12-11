package org.openfitnessframework.off.deploy.cli.folder;

import java.nio.file.Path;

/** A file of the folder cannot be written; carries the finding to report. */
final class WriteFailure extends Exception {

  private static final long serialVersionUID = 1L;

  private final transient Finding finding;

  private WriteFailure(Finding finding) {
    super(finding.message());
    this.finding = finding;
  }

  Finding finding() {
    return finding;
  }

  static WriteFailure notWritable(Path path) {
    return new WriteFailure(
        Finding.error(
            "FOLDER_NOT_WRITABLE",
            Quote.path(path)
                + " cannot be written. Make the folder writable (it must not be on a read-only"
                + " mount), then run off-deploy setup again; it completes what is missing"));
  }

  static WriteFailure owner(Path path, FileOwners.Owner owner) {
    return new WriteFailure(
        Finding.error(
            "OWNER_NOT_SETTABLE",
            "the owner of "
                + Quote.path(path)
                + " cannot be set to "
                + owner
                + ". Run off-deploy through its wrapper on a Docker Engine that runs as root, on a"
                + " file system that keeps owners, then run off-deploy setup again"));
  }
}
