package org.openfitnessframework.off.deploy.cli;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
import org.openfitnessframework.off.deploy.token.TokenServerSettings;
import picocli.CommandLine.Option;

/** What the commands on an existing deployment folder share: {@code --dir} and messages. */
abstract class FolderCommand {

  final CliContext context;
  final List<Finding> findings = new ArrayList<>();

  @Option(
      names = "--dir",
      description =
          "The deployment folder (default: the current directory; the wrapper passes it as"
              + " OFF_DEPLOY_DIR).")
  @Nullable Path dir;

  FolderCommand(CliContext context) {
    this.context = context;
  }

  Path folder() {
    Path chosen = dir;
    if (chosen == null) {
      String fromWrapper = context.environment().get(FolderOptions.DIR_VARIABLE);
      chosen = Path.of(fromWrapper == null || fromWrapper.isBlank() ? "." : fromWrapper);
    }
    return chosen.toAbsolutePath().normalize();
  }

  FolderAccess access() {
    return new FolderAccess(context.tools());
  }

  TokenServerSettings files(Path folder) {
    return TokenServerSettings.of(context.environment(), folder);
  }

  void error(String code, String message) {
    findings.add(Finding.error(code, message));
  }

  /**
   * Prints the findings to stderr.
   *
   * @return the exit code: the highest of the errors, 0 with warnings only
   */
  int report() {
    int code = ExitCode.OK;
    for (Finding finding : findings) {
      context.err().println(finding.line() + ".");
      if (finding.level() == Finding.Level.ERROR) {
        code = Math.max(code, finding.exitCode());
      }
    }
    context.err().flush();
    return code;
  }

  boolean failed() {
    return findings.stream().anyMatch(f -> f.level() == Finding.Level.ERROR);
  }
}
