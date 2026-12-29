package org.openfitnessframework.off.deploy.cli.folder;

import java.nio.file.Path;
import java.util.Map;

/**
 * What {@code setup} and {@code check} use outside the folder, injected so that tests control it.
 *
 * @param registry the registered settings, secrets and rules
 * @param docker the Docker Engine
 * @param owners reads and sets file owners
 * @param kernel the kernel settings
 * @param guide the operator guide of the installed release
 */
public record FolderTools(
    Registry registry, DockerHost docker, FileOwners owners, Kernel kernel, Guide guide) {

  /**
   * The real tools.
   *
   * @param environment the environment variables
   * @return the tools
   */
  public static FolderTools system(Map<String, String> environment) {
    return new FolderTools(
        Registry.load(),
        new DockerCli(ProcessRunner.system(), environment.get("HOSTNAME")),
        FileOwners.posix(),
        Kernel.proc(Path.of("/proc/sys")),
        Guide.of(environment));
  }
}
