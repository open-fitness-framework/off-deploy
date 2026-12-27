package org.openfitnessframework.off.deploy.cli;

import java.io.IOException;
import java.util.concurrent.Callable;
import org.openfitnessframework.off.deploy.cli.pack.Descriptor;
import picocli.CommandLine.Command;

/** {@code off-deploy pack schema}. */
@Command(
    name = "schema",
    mixinStandardHelpOptions = true,
    description =
        "Prints the JSON Schema of off-deploy-pack.json, the descriptor a pack release needs, for"
            + " authors of check packs.")
final class PackSchemaCommand implements Callable<Integer> {

  private final CliContext context;

  PackSchemaCommand(CliContext context) {
    this.context = context;
  }

  @Override
  public Integer call() throws IOException {
    context.out().print(Descriptor.schema());
    context.out().flush();
    return ExitCode.OK;
  }
}
