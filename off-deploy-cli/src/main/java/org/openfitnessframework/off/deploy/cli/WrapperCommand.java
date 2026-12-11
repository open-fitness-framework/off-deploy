package org.openfitnessframework.off.deploy.cli;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;

/** {@code off-deploy wrapper}: prints the host wrapper script. */
@Command(
    name = "wrapper",
    mixinStandardHelpOptions = true,
    description = {
      "Prints the off-deploy host wrapper (a POSIX sh script) and nothing else. Install it once"
          + " per host:",
      "  docker run --rm ghcr.io/open-fitness-framework/off-deploy:<version> wrapper > off-deploy",
      "  sudo install -m 0755 off-deploy /usr/local/bin/off-deploy"
    })
final class WrapperCommand implements Callable<Integer> {

  /** Where the build puts {@code scripts/off-deploy} in the JAR. */
  static final String RESOURCE = "/wrapper/off-deploy";

  private final CliContext context;

  WrapperCommand(CliContext context) {
    this.context = context;
  }

  @Override
  public Integer call() throws IOException {
    try (InputStream script = WrapperCommand.class.getResourceAsStream(RESOURCE)) {
      if (script == null) {
        context.err().println("ERROR INTERNAL: the wrapper script is missing from this build.");
        return ExitCode.INTERNAL;
      }
      context.out().print(new String(script.readAllBytes(), StandardCharsets.UTF_8));
      context.out().flush();
    }
    return ExitCode.OK;
  }
}
