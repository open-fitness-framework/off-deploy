package org.openfitnessframework.off.deploy.cli.folder;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

/** The host checks of {@code setup} and {@code check}. */
final class HostChecks {

  private HostChecks() {}

  /**
   * Checks that the Engine answers, its platform and version, and the host's size.
   *
   * @param tools the tools
   * @param folder the deployment folder (for messages)
   * @param findings receives the findings
   * @return the Engine, or null if it cannot be reached
   */
  static DockerHost.@Nullable Engine engine(
      FolderTools tools, Path folder, List<Finding> findings) {
    DockerHost.Engine engine;
    try {
      engine = tools.docker().engine();
    } catch (DockerHost.DockerException e) {
      findings.add(
          Finding.unreachable(
              "DOCKER_UNREACHABLE",
              "the Docker Engine does not answer through /var/run/docker.sock"
                  + (e.getMessage() == null || e.getMessage().isEmpty()
                      ? ""
                      : " (" + e.getMessage() + ")")
                  + ". Start Docker and run the command through the off-deploy wrapper, which"
                  + " mounts the socket"));
      return null;
    }
    if (!engine.os().equals("linux") || !engine.arch().equals("amd64")) {
      findings.add(
          Finding.error(
              "HOST_UNSUPPORTED",
              "the Docker Engine runs on "
                  + engine.os()
                  + "/"
                  + engine.arch()
                  + ", but off-deploy needs linux/amd64. Use a linux/amd64 host"));
    }
    if (compareVersions(engine.apiVersion(), HostRequirements.MINIMUM_API_VERSION) < 0) {
      findings.add(
          Finding.error(
              "HOST_UNSUPPORTED",
              "the Docker Engine is version "
                  + engine.version()
                  + " (API "
                  + engine.apiVersion()
                  + "), but this release needs Docker Engine "
                  + HostRequirements.MINIMUM_ENGINE
                  + " (API "
                  + HostRequirements.MINIMUM_API_VERSION
                  + ") or later. Upgrade Docker Engine"));
    }
    if (engine.rootless()) {
      findings.add(
          Finding.error(
              "OWNER_NOT_SETTABLE",
              "the Docker Engine runs rootless, so "
                  + Quote.path(folder.resolve("secrets"))
                  + " cannot be owned by "
                  + Secret.SERVICE_USER
                  + ":"
                  + Secret.SERVICE_USER
                  + " as the services need. Run off-deploy with a Docker Engine that runs as"
                  + " root"));
    }
    if (engine.memoryBytes() < HostRequirements.MEMORY_BYTES) {
      findings.add(
          Finding.hostWarning(
              "HOST_MEMORY_LOW",
              "the host has "
                  + gigabytes(engine.memoryBytes())
                  + " of memory; at least "
                  + gigabytes(HostRequirements.MEMORY_BYTES)
                  + " are recommended for the whole stack"));
    }
    if (engine.cpus() < HostRequirements.CPUS) {
      findings.add(
          Finding.hostWarning(
              "HOST_CPUS_LOW",
              "the host has "
                  + engine.cpus()
                  + (engine.cpus() == 1 ? " CPU" : " CPUs")
                  + "; at least "
                  + HostRequirements.CPUS
                  + " are recommended"));
    }
    return engine;
  }

  /**
   * Checks the free disk where Docker stores its data, measured with the image the command runs
   * from.
   */
  static void disk(
      FolderTools tools,
      DockerHost.Engine engine,
      DockerHost.@Nullable SelfImage self,
      List<Finding> findings) {
    OptionalLong free =
        self == null
            ? OptionalLong.empty()
            : tools.docker().freeDiskBytes(engine.dataRoot(), self.id());
    if (free.isEmpty()) {
      findings.add(
          Finding.hostWarning(
              "HOST_DISK_UNKNOWN",
              "the free disk in "
                  + (engine.dataRoot().isEmpty() ? "Docker's data directory" : engine.dataRoot())
                  + " cannot be measured; at least "
                  + gigabytes(HostRequirements.DISK_BYTES)
                  + " free are recommended"));
    } else if (free.getAsLong() < HostRequirements.DISK_BYTES) {
      findings.add(
          Finding.hostWarning(
              "HOST_DISK_LOW",
              engine.dataRoot()
                  + " has "
                  + gigabytes(free.getAsLong())
                  + " free; at least "
                  + gigabytes(HostRequirements.DISK_BYTES)
                  + " are recommended"));
    }
  }

  /** Checks {@code kernel.yama.ptrace_scope}. */
  static void ptrace(FolderTools tools, List<Finding> findings) {
    OptionalInt scope = tools.kernel().ptraceScope();
    if (scope.isEmpty() || scope.getAsInt() < HostRequirements.PTRACE_SCOPE) {
      findings.add(
          Finding.hostWarning(
              "PTRACE_SCOPE_LOW",
              "kernel.yama.ptrace_scope is "
                  + (scope.isEmpty() ? "not available (Yama is not enabled)" : scope.getAsInt())
                  + "; "
                  + HostRequirements.PTRACE_SCOPE
                  + " or higher is recommended, so that one process cannot inspect another"
                  + " (sudo sysctl -w kernel.yama.ptrace_scope=1)"));
    }
  }

  /** Checks that no other folder runs a Compose project of the same name. */
  static void stackName(FolderTools tools, String stackName, Path folder, List<Finding> findings) {
    List<String> folders;
    try {
      folders = tools.docker().projectFolders(stackName);
    } catch (DockerHost.DockerException e) {
      findings.add(
          Finding.error(
              "DOCKER_FAILED",
              "the Docker Engine cannot list the containers of "
                  + stackName
                  + " ("
                  + e.getMessage()
                  + "). Check the Docker Engine and run the command again"));
      return;
    }
    for (String other : folders) {
      if (!Path.of(other).normalize().equals(folder.normalize())) {
        findings.add(
            Finding.error(
                "STACK_NAME_IN_USE",
                "the Compose project "
                    + stackName
                    + " on this host was started from "
                    + Quote.path(Path.of(other))
                    + ". Set another STACK_NAME in .env"));
        return;
      }
    }
  }

  /** Compares versions such as {@code 1.44} part by part; a part that is not a number is 0. */
  static int compareVersions(String a, String b) {
    String[] left = a.split("\\.", -1);
    String[] right = b.split("\\.", -1);
    for (int i = 0; i < Math.max(left.length, right.length); i++) {
      int difference =
          Integer.compare(
              i < left.length ? number(left[i]) : 0, i < right.length ? number(right[i]) : 0);
      if (difference != 0) {
        return difference;
      }
    }
    return 0;
  }

  private static int number(String part) {
    try {
      return Integer.parseInt(part);
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  static String gigabytes(long bytes) {
    return String.format(Locale.ROOT, "%.1f GB", bytes / 1e9);
  }
}
