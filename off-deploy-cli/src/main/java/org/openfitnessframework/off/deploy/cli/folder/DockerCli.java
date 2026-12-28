package org.openfitnessframework.off.deploy.cli.folder;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@link DockerHost} through the image's Docker CLI, which talks to the host's socket. */
public final class DockerCli implements DockerHost {

  private static final Duration SHORT = Duration.ofSeconds(30);
  private static final Duration DISK = Duration.ofSeconds(60);
  private static final Duration PULL = Duration.ofMinutes(30);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final int MAX_MESSAGE = 300;
  private static final Pattern NO_SUCH_IMAGE =
      Pattern.compile("manifest unknown|manifest for .* not found|: not found$");

  private final ProcessRunner runner;
  private final @Nullable String hostname;

  /**
   * Creates the client.
   *
   * @param runner runs the {@code docker} program
   * @param hostname the container's host name (its id, as Docker sets it), or null
   */
  public DockerCli(ProcessRunner runner, @Nullable String hostname) {
    this.runner = runner;
    this.hostname = hostname;
  }

  private ProcessRunner.Result docker(Duration timeout, String... arguments) {
    List<String> command = new ArrayList<>();
    command.add("docker");
    command.addAll(List.of(arguments));
    return runner.run(command, timeout);
  }

  private static String firstLine(String text) {
    String stripped = text.strip();
    int end = stripped.indexOf('\n');
    String line = end < 0 ? stripped : stripped.substring(0, end).strip();
    return line.length() > MAX_MESSAGE ? line.substring(0, MAX_MESSAGE) + "…" : line;
  }

  private static JsonNode json(ProcessRunner.Result result, String what) throws DockerException {
    try {
      return JSON.readTree(result.out());
    } catch (JacksonException e) {
      throw new DockerException(DockerException.Kind.FAILED, what + " gave no readable answer");
    }
  }

  @Override
  public Engine engine() throws DockerException {
    ProcessRunner.Result version = docker(SHORT, "version", "--format", "{{json .Server}}");
    if (version.exitCode() != 0
        || version.out().isBlank()
        || version.out().strip().equals("null")) {
      throw new DockerException(DockerException.Kind.ENGINE_UNREACHABLE, firstLine(version.err()));
    }
    JsonNode server = json(version, "docker version");
    ProcessRunner.Result info = docker(SHORT, "info", "--format", "{{json .}}");
    if (info.exitCode() != 0) {
      throw new DockerException(DockerException.Kind.ENGINE_UNREACHABLE, firstLine(info.err()));
    }
    JsonNode host = json(info, "docker info");
    boolean rootless = false;
    for (JsonNode option : host.path("SecurityOptions")) {
      rootless |= option.asString("").contains("name=rootless");
    }
    return new Engine(
        server.path("Version").asString(""),
        server.path("ApiVersion").asString(""),
        server.path("Os").asString(""),
        server.path("Arch").asString(""),
        host.path("MemTotal").asLong(0),
        host.path("NCPU").asInt(0),
        host.path("DockerRootDir").asString(""),
        rootless);
  }

  @Override
  public @Nullable SelfImage self() throws DockerException {
    if (hostname == null || hostname.isBlank()) {
      return null;
    }
    ProcessRunner.Result container =
        docker(SHORT, "inspect", "--type", "container", "--format", "{{json .Image}}", hostname);
    if (container.exitCode() != 0) {
      return null;
    }
    String id = json(container, "docker inspect").asString("");
    if (id.isEmpty()) {
      return null;
    }
    return new SelfImage(id, repoDigests(id));
  }

  private List<String> repoDigests(String image) throws DockerException {
    ProcessRunner.Result result =
        docker(SHORT, "image", "inspect", "--format", "{{json .RepoDigests}}", image);
    if (result.exitCode() != 0) {
      throw new DockerException(DockerException.Kind.FAILED, firstLine(result.err()));
    }
    List<String> digests = new ArrayList<>();
    for (JsonNode digest : json(result, "docker image inspect")) {
      digests.add(digest.asString(""));
    }
    return digests;
  }

  @Override
  public OptionalLong freeDiskBytes(String dataRoot, String image) {
    if (dataRoot.isEmpty() || dataRoot.contains("\"")) {
      return OptionalLong.empty();
    }
    ProcessRunner.Result result =
        docker(
            DISK,
            "run",
            "--rm",
            "--network",
            "none",
            "--user",
            "0:0",
            "--mount",
            "type=bind,\"source=" + dataRoot + "\",target=/docker-root,readonly",
            "--entrypoint",
            "df",
            image,
            "-B1",
            "--output=avail",
            "/docker-root");
    if (result.exitCode() != 0) {
      return OptionalLong.empty();
    }
    String[] lines = result.out().strip().split("\n", -1);
    try {
      return OptionalLong.of(Long.parseLong(lines[lines.length - 1].strip()));
    } catch (NumberFormatException e) {
      return OptionalLong.empty();
    }
  }

  @Override
  public List<String> projectFolders(String project) throws DockerException {
    ProcessRunner.Result result =
        docker(
            SHORT,
            "ps",
            "--all",
            "--filter",
            "label=com.docker.compose.project=" + project,
            "--format",
            "{{.Label \"com.docker.compose.project.working_dir\"}}");
    if (result.exitCode() != 0) {
      throw new DockerException(DockerException.Kind.FAILED, firstLine(result.err()));
    }
    Set<String> folders = new LinkedHashSet<>();
    for (String line : result.out().split("\n", -1)) {
      if (!line.isBlank()) {
        folders.add(line.strip());
      }
    }
    return List.copyOf(folders);
  }

  @Override
  public String pull(ImageReference reference) throws DockerException {
    ProcessRunner.Result pulled = docker(PULL, "pull", "--quiet", reference.toString());
    if (pulled.exitCode() != 0) {
      String message = firstLine(pulled.err());
      throw new DockerException(
          NO_SUCH_IMAGE.matcher(message).find()
              ? DockerException.Kind.NOT_FOUND
              : DockerException.Kind.REGISTRY_UNREACHABLE,
          message);
    }
    List<String> digests = repoDigests(reference.toString());
    String only = digests.size() == 1 ? digests.get(0) : null;
    for (String digest : digests) {
      if (digest.startsWith(reference.repository() + "@")) {
        return digest.substring(digest.indexOf('@') + 1);
      }
    }
    if (only != null && only.contains("@")) {
      return only.substring(only.indexOf('@') + 1);
    }
    throw new DockerException(
        DockerException.Kind.FAILED,
        "Docker reports no registry digest for " + reference.repository());
  }

  @Override
  public boolean has(ImageReference reference) {
    return docker(SHORT, "image", "inspect", "--format", "{{.Id}}", reference.toString()).exitCode()
        == 0;
  }

  @Override
  public java.util.Map<String, String> serviceImages(String project) {
    ProcessRunner.Result listed =
        docker(
            SHORT,
            "ps",
            "--all",
            "--no-trunc",
            "--filter",
            "label=com.docker.compose.project=" + project,
            "--filter",
            "label=com.docker.compose.oneoff=False",
            "--format",
            "{{.Label \"com.docker.compose.service\"}} {{.Image}}");
    java.util.Map<String, String> images = new java.util.LinkedHashMap<>();
    if (listed.exitCode() == 0) {
      for (String line : listed.out().split("\n", -1)) {
        String[] parts = line.strip().split(" ", 2);
        if (parts.length == 2) {
          images.putIfAbsent(parts[0], parts[1]);
        }
      }
    }
    return images;
  }

  @Override
  public java.util.Map<String, String> serviceEnvironment(String project, String service) {
    ProcessRunner.Result ids =
        docker(
            SHORT,
            "ps",
            "--all",
            "--filter",
            "label=com.docker.compose.project=" + project,
            "--filter",
            "label=com.docker.compose.service=" + service,
            "--format",
            "{{.ID}}");
    String id = ids.exitCode() == 0 ? firstLine(ids.out()) : "";
    if (id.isEmpty()) {
      return java.util.Map.of();
    }
    ProcessRunner.Result env =
        docker(SHORT, "inspect", "--type", "container", "--format", "{{json .Config.Env}}", id);
    if (env.exitCode() != 0) {
      return java.util.Map.of();
    }
    java.util.Map<String, String> values = new java.util.LinkedHashMap<>();
    try {
      for (JsonNode entry : JSON.readTree(env.out())) {
        String text = entry.asString("");
        int equals = text.indexOf('=');
        if (equals > 0) {
          values.put(text.substring(0, equals), text.substring(equals + 1));
        }
      }
    } catch (JacksonException e) {
      return java.util.Map.of();
    }
    return values;
  }
}
