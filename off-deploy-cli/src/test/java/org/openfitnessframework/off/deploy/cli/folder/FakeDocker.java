package org.openfitnessframework.off.deploy.cli.folder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

/** A Docker Engine for tests: a healthy, large linux/amd64 host by default. */
public final class FakeDocker implements DockerHost {

  /** The repository of the release in tests. */
  public static final String REPOSITORY = "ghcr.io/open-fitness-framework/off-deploy";

  /** The digest the registry reports in tests. */
  public static final String DIGEST = "sha256:" + "a".repeat(64);

  /** The release reference a folder holds in tests. */
  public static final String RELEASE = REPOSITORY + ":1.0.0@" + DIGEST;

  public @Nullable Engine engine =
      new Engine("29.1.2", "1.52", "linux", "amd64", 16_000_000_000L, 8, "/var/lib/docker", false);
  public @Nullable SelfImage self =
      new SelfImage("sha256:image", List.of(REPOSITORY + "@" + DIGEST));
  public OptionalLong freeDisk = OptionalLong.of(100_000_000_000L);
  public final Map<String, List<String>> projects = new HashMap<>();
  public @Nullable DockerException pullFailure;
  public @Nullable DockerException listFailure;
  public final List<String> pulled = new ArrayList<>();
  public final Map<String, Map<String, String>> serviceEnvironments = new HashMap<>();

  /** The digest of each reference the registry has besides the usual one, without its digest. */
  public final Map<String, String> digests = new HashMap<>();

  /** The references that need not be pulled. */
  public final List<String> present = new ArrayList<>();

  public final Map<String, Map<String, String>> images = new HashMap<>();

  /** The default fake. */
  public FakeDocker() {}

  @Override
  public Engine engine() throws DockerException {
    if (engine == null) {
      throw new DockerException(DockerException.Kind.ENGINE_UNREACHABLE, "Cannot connect");
    }
    return engine;
  }

  @Override
  public @Nullable SelfImage self() {
    return self;
  }

  @Override
  public OptionalLong freeDiskBytes(String dataRoot, String image) {
    return freeDisk;
  }

  @Override
  public List<String> projectFolders(String project) throws DockerException {
    if (listFailure != null) {
      throw listFailure;
    }
    return projects.getOrDefault(project, List.of());
  }

  @Override
  public String pull(ImageReference reference) throws DockerException {
    pulled.add(reference.toString());
    if (pullFailure != null) {
      throw pullFailure;
    }
    return digests.getOrDefault(reference.repository() + ":" + reference.tag(), DIGEST);
  }

  @Override
  public boolean has(ImageReference reference) {
    return present.contains(reference.toString());
  }

  @Override
  public Map<String, String> serviceImages(String project) {
    return images.getOrDefault(project, Map.of());
  }

  @Override
  public Map<String, String> serviceEnvironment(String project, String service) {
    return serviceEnvironments.getOrDefault(project + "/" + service, Map.of());
  }
}
