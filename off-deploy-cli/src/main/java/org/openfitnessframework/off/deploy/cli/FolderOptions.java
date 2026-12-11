package org.openfitnessframework.off.deploy.cli;

import java.nio.file.Path;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.FileOwners;
import picocli.CommandLine.Option;

/** The options {@code setup} and {@code check} share. */
final class FolderOptions {

  /** The folder the wrapper mounted, as the host sees it. */
  static final String DIR_VARIABLE = "OFF_DEPLOY_DIR";

  /** The operator's uid, passed by the wrapper. */
  static final String UID_VARIABLE = "OFF_DEPLOY_HOST_UID";

  /** The operator's gid, passed by the wrapper. */
  static final String GID_VARIABLE = "OFF_DEPLOY_HOST_GID";

  @Option(
      names = "--dir",
      description =
          "The deployment folder (default: the current directory; the wrapper passes it as"
              + " OFF_DEPLOY_DIR).")
  @Nullable Path dir;

  @Option(
      names = "--strict",
      description =
          "Treat warnings about the host's size (RAM, CPUs, disk, ptrace_scope) as errors.")
  boolean strict;

  @Option(names = "--json", description = "Print one JSON document to stdout.")
  boolean json;

  Path folder(Map<String, String> environment) {
    Path chosen = dir;
    if (chosen == null) {
      String fromWrapper = environment.get(DIR_VARIABLE);
      chosen = Path.of(fromWrapper == null || fromWrapper.isBlank() ? "." : fromWrapper);
    }
    return chosen.toAbsolutePath().normalize();
  }

  static FileOwners.@Nullable Owner operator(Map<String, String> environment) {
    try {
      String uid = environment.get(UID_VARIABLE);
      String gid = environment.get(GID_VARIABLE);
      if (uid == null || gid == null) {
        return null;
      }
      int u = Integer.parseInt(uid.strip());
      int g = Integer.parseInt(gid.strip());
      return u < 0 || g < 0 ? null : new FileOwners.Owner(u, g);
    } catch (NumberFormatException e) {
      return null;
    }
  }
}
