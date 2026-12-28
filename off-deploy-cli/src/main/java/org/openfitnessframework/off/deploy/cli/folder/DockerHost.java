package org.openfitnessframework.off.deploy.cli.folder;

import java.util.List;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

/** What the commands ask the Docker Engine, through the host's socket. */
public interface DockerHost {

  /**
   * What the Engine reports about itself and the host.
   *
   * @param version the Engine version, e.g. {@code 29.1.2}
   * @param apiVersion the Engine API version, e.g. {@code 1.52}
   * @param os the Engine's operating system, e.g. {@code linux}
   * @param arch the Engine's architecture, e.g. {@code amd64}
   * @param memoryBytes the host's memory
   * @param cpus the host's CPUs
   * @param dataRoot where Docker stores its data on the host
   * @param rootless whether the Engine runs rootless
   */
  record Engine(
      String version,
      String apiVersion,
      String os,
      String arch,
      long memoryBytes,
      int cpus,
      String dataRoot,
      boolean rootless) {}

  /**
   * The image the command runs from.
   *
   * @param id the image id
   * @param repoDigests its registry digests, {@code repository@sha256:…}
   */
  record SelfImage(String id, List<String> repoDigests) {
    /** Copies the list. */
    public SelfImage {
      repoDigests = List.copyOf(repoDigests);
    }
  }

  /** A failed call. */
  final class DockerException extends Exception {
    private static final long serialVersionUID = 1L;

    /** What failed. */
    public enum Kind {
      /** The Engine does not answer. */
      ENGINE_UNREACHABLE,
      /** The registry does not answer or refuses, or the image cannot be stored. */
      REGISTRY_UNREACHABLE,
      /** The registry answers and has no such image. */
      NOT_FOUND,
      /** The Engine answered with an error. */
      FAILED
    }

    private final Kind kind;

    /**
     * Creates the exception.
     *
     * @param kind what failed
     * @param message what happened, without secrets
     */
    public DockerException(Kind kind, String message) {
      super(message);
      this.kind = kind;
    }

    /**
     * What failed.
     *
     * @return the kind
     */
    public Kind kind() {
      return kind;
    }
  }

  /**
   * Asks the Engine about itself and the host.
   *
   * @return the answer
   * @throws DockerException if the Engine cannot be reached
   */
  Engine engine() throws DockerException;

  /**
   * The image of the container this command runs in.
   *
   * @return the image, or null if the command does not run in a container Docker knows
   * @throws DockerException if the Engine fails
   */
  @Nullable SelfImage self() throws DockerException;

  /**
   * The free space where Docker stores its data, measured with a short container of the given
   * image.
   *
   * @param dataRoot Docker's data directory on the host
   * @param image the image to measure with
   * @return the free bytes, or empty if they cannot be measured
   */
  OptionalLong freeDiskBytes(String dataRoot, String image);

  /**
   * The folders Compose projects of this name were started from.
   *
   * @param project the Compose project name
   * @return the working directories of its containers, without repeats
   * @throws DockerException if the Engine fails
   */
  List<String> projectFolders(String project) throws DockerException;

  /**
   * Pulls an image and returns the digest the registry reports for it.
   *
   * @param reference the image
   * @return the digest, {@code sha256:…}
   * @throws DockerException if the registry cannot be reached or has no such image
   */
  String pull(ImageReference reference) throws DockerException;

  /**
   * Whether the Engine has an image.
   *
   * @param reference the image
   * @return true if it need not be pulled
   */
  default boolean has(ImageReference reference) {
    return false;
  }

  /**
   * The images of the existing containers (running or not) of a Compose project, without those of
   * single steps.
   *
   * @param project the Compose project name
   * @return the image reference each was created with, by service; empty if they cannot be read
   */
  default java.util.Map<String, String> serviceImages(String project) {
    return java.util.Map.of();
  }

  /**
   * The environment of an existing container (running or not) of one service of a Compose project.
   *
   * @param project the Compose project name
   * @param service the service
   * @return its environment variables, empty if there is no such container or it cannot be read
   */
  default java.util.Map<String, String> serviceEnvironment(String project, String service) {
    return java.util.Map.of();
  }
}
