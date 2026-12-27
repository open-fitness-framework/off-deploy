package org.openfitnessframework.off.deploy.cli;

import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.DeploymentFolder;
import org.openfitnessframework.off.deploy.cli.folder.Report;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

/** {@code off-deploy setup}: creates a deployment folder or adds what is missing. */
@Command(
    name = "setup",
    mixinStandardHelpOptions = true,
    description = {
      "Creates a deployment folder (.env, accounts.yaml, packs.yaml, .gitignore, secrets/) for the release"
          + " named by --image, in local mode unless --domain is given.",
      "In an existing folder it adds only the settings and secrets that are missing and never"
          + " changes anything."
    })
final class SetupCommand implements Callable<Integer> {

  private final CliContext context;

  @Mixin FolderOptions folder = new FolderOptions();

  @Option(
      names = "--image",
      description =
          "The release for a new folder, e.g. ghcr.io/open-fitness-framework/off-deploy:1.0.0.")
  @Nullable String image;

  @Option(
      names = "--domain",
      description = "Domain mode with host names under this domain, e.g. example.org.")
  @Nullable String domain;

  SetupCommand(CliContext context) {
    this.context = context;
  }

  @Override
  public Integer call() {
    Report report =
        new DeploymentFolder(context.tools(), context.random(), context.clock())
            .setup(
                new DeploymentFolder.Options(
                    folder.folder(context.environment()),
                    image,
                    domain,
                    folder.strict,
                    FolderOptions.operator(context.environment())));
    report.print(context.out(), context.err(), folder.json);
    return report.exitCode();
  }
}
