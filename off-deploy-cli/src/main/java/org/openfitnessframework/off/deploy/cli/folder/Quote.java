package org.openfitnessframework.off.deploy.cli.folder;

import java.nio.file.Path;

/** Quotes paths for commands an operator copies into a shell. */
final class Quote {

  private Quote() {}

  static String path(Path path) {
    return "'" + path.toString().replace("'", "'\\''") + "'";
  }
}
