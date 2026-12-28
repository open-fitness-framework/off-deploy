package org.openfitnessframework.off.deploy.cli.folder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DockerCliTest {

  private static final String DIGEST = "sha256:" + "d".repeat(64);

  /** Answers by the first arguments; records every command. */
  private static final class Answers implements ProcessRunner {
    final Map<String, Result> answers = new LinkedHashMap<>();
    final List<List<String>> commands = new ArrayList<>();

    Answers answer(String prefix, int exit, String out, String err) {
      answers.put(prefix, new Result(exit, out, err));
      return this;
    }

    @Override
    public Result run(List<String> command, Duration timeout) {
      commands.add(command);
      String joined = String.join(" ", command);
      for (Map.Entry<String, Result> answer : answers.entrySet()) {
        if (joined.startsWith("docker " + answer.getKey())) {
          return answer.getValue();
        }
      }
      return new Result(1, "", "unexpected: " + joined);
    }
  }

  @TempDir Path temp;

  @Test
  void readsTheEngineAndTheHost() throws Exception {
    Answers answers =
        new Answers()
            .answer(
                "version",
                0,
                "{\"Version\":\"29.1.2\",\"ApiVersion\":\"1.52\",\"Os\":\"linux\",\"Arch\":\"amd64\"}\n",
                "")
            .answer(
                "info",
                0,
                "{\"MemTotal\":16000000000,\"NCPU\":8,\"DockerRootDir\":\"/var/lib/docker\","
                    + "\"SecurityOptions\":[\"name=seccomp,profile=builtin\",\"name=rootless\"]}",
                "");

    DockerHost.Engine engine = new DockerCli(answers, null).engine();

    assertThat(engine)
        .isEqualTo(
            new DockerHost.Engine(
                "29.1.2", "1.52", "linux", "amd64", 16_000_000_000L, 8, "/var/lib/docker", true));
    assertThat(answers.commands.get(0))
        .containsExactly("docker", "version", "--format", "{{json .Server}}");
  }

  @Test
  void anUnreachableEngineIsReported() {
    Answers down =
        new Answers().answer("version", 1, "null\n", "Cannot connect to the Docker daemon\nmore");
    assertThatThrownBy(() -> new DockerCli(down, null).engine())
        .isInstanceOfSatisfying(
            DockerHost.DockerException.class,
            e -> {
              assertThat(e.kind()).isEqualTo(DockerHost.DockerException.Kind.ENGINE_UNREACHABLE);
              assertThat(e.getMessage()).isEqualTo("Cannot connect to the Docker daemon");
            });
    Answers noInfo =
        new Answers().answer("version", 0, "{}", "").answer("info", 1, "", "permission denied");
    assertThatThrownBy(() -> new DockerCli(noInfo, null).engine())
        .isInstanceOf(DockerHost.DockerException.class);
    Answers garbage = new Answers().answer("version", 0, "{not json", "");
    assertThatThrownBy(() -> new DockerCli(garbage, null).engine())
        .hasMessage("docker version gave no readable answer");
  }

  @Test
  void findsItsOwnImage() throws Exception {
    Answers answers =
        new Answers()
            .answer("inspect --type container", 0, "\"sha256:image\"\n", "")
            .answer(
                "image inspect",
                0,
                "[\"ghcr.io/open-fitness-framework/off-deploy@" + DIGEST + "\"]\n",
                "");

    DockerHost.SelfImage self = new DockerCli(answers, "abc123").self();

    assertThat(self)
        .isEqualTo(
            new DockerHost.SelfImage(
                "sha256:image", List.of("ghcr.io/open-fitness-framework/off-deploy@" + DIGEST)));
    assertThat(answers.commands.get(0))
        .containsExactly(
            "docker", "inspect", "--type", "container", "--format", "{{json .Image}}", "abc123");
    assertThat(new DockerCli(answers, null).self()).isNull();
    assertThat(new DockerCli(answers, " ").self()).isNull();
    assertThat(new DockerCli(new Answers(), "abc").self()).isNull();
    assertThat(
            new DockerCli(new Answers().answer("inspect --type container", 0, "\"\"", ""), "abc")
                .self())
        .isNull();
    Answers broken =
        new Answers()
            .answer("inspect --type container", 0, "\"sha256:image\"", "")
            .answer("image inspect", 1, "", "No such image");
    assertThatThrownBy(() -> new DockerCli(broken, "abc").self()).hasMessage("No such image");
  }

  @Test
  void measuresFreeDiskWithAShortContainer() {
    Answers answers = new Answers().answer("run", 0, "Avail\n52000000000\n", "");
    DockerCli docker = new DockerCli(answers, null);

    assertThat(docker.freeDiskBytes("/var/lib/docker", "sha256:image"))
        .isEqualTo(OptionalLong.of(52_000_000_000L));
    assertThat(answers.commands.get(0))
        .containsExactly(
            "docker",
            "run",
            "--rm",
            "--network",
            "none",
            "--user",
            "0:0",
            "--mount",
            "type=bind,\"source=/var/lib/docker\",target=/docker-root,readonly",
            "--entrypoint",
            "df",
            "sha256:image",
            "-B1",
            "--output=avail",
            "/docker-root");
    assertThat(docker.freeDiskBytes("", "x")).isEmpty();
    assertThat(docker.freeDiskBytes("/a\"b", "x")).isEmpty();
    assertThat(
            new DockerCli(new Answers().answer("run", 0, "Avail\nlots\n", ""), null)
                .freeDiskBytes("/d", "x"))
        .isEmpty();
    assertThat(new DockerCli(new Answers(), null).freeDiskBytes("/d", "x")).isEmpty();
  }

  @Test
  void listsTheFoldersOfAComposeProject() throws Exception {
    Answers answers = new Answers().answer("ps", 0, "/srv/a\n/srv/a\n\n/srv/b c\n", "");

    assertThat(new DockerCli(answers, null).projectFolders("stack"))
        .containsExactly("/srv/a", "/srv/b c");
    assertThat(answers.commands.get(0))
        .contains(
            "label=com.docker.compose.project=stack",
            "{{.Label \"com.docker.compose.project.working_dir\"}}");
    assertThatThrownBy(() -> new DockerCli(new Answers(), null).projectFolders("x"))
        .isInstanceOf(DockerHost.DockerException.class);
  }

  @Test
  void pullsAndReadsTheRegistryDigest() throws Exception {
    ImageReference reference =
        java.util.Objects.requireNonNull(
            ImageReference.parse("ghcr.io/open-fitness-framework/off-deploy:1.0.0"));
    assertThat(reference).isNotNull();
    Answers answers =
        new Answers()
            .answer("pull", 0, "ghcr.io/open-fitness-framework/off-deploy:1.0.0\n", "")
            .answer(
                "image inspect",
                0,
                "[\"other/repo@sha256:"
                    + "e".repeat(64)
                    + "\",\"ghcr.io/open-fitness-framework/off-deploy@"
                    + DIGEST
                    + "\"]",
                "");
    assertThat(new DockerCli(answers, null).pull(reference)).isEqualTo(DIGEST);

    ImageReference hub =
        java.util.Objects.requireNonNull(ImageReference.parse("docker.io/library/thing:1"));
    assertThat(hub).isNotNull();
    Answers one =
        new Answers()
            .answer("pull", 0, "", "")
            .answer("image inspect", 0, "[\"thing@" + DIGEST + "\"]", "");
    assertThat(new DockerCli(one, null).pull(hub)).isEqualTo(DIGEST);

    Answers none = new Answers().answer("pull", 0, "", "").answer("image inspect", 0, "[]", "");
    assertThatThrownBy(() -> new DockerCli(none, null).pull(hub))
        .isInstanceOfSatisfying(
            DockerHost.DockerException.class,
            e -> assertThat(e.kind()).isEqualTo(DockerHost.DockerException.Kind.FAILED));

    Answers offline = new Answers().answer("pull", 1, "", "Error response from daemon: timeout");
    assertThatThrownBy(() -> new DockerCli(offline, null).pull(reference))
        .isInstanceOfSatisfying(
            DockerHost.DockerException.class,
            e -> {
              assertThat(e.kind()).isEqualTo(DockerHost.DockerException.Kind.REGISTRY_UNREACHABLE);
              assertThat(e.getMessage()).isEqualTo("Error response from daemon: timeout");
            });
  }

  @Test
  void theSystemRunnerCollectsOutputAndExitCode() {
    ProcessRunner runner = ProcessRunner.system();
    ProcessRunner.Result result =
        runner.run(
            List.of("/bin/sh", "-c", "echo out; echo err >&2; exit 3"), Duration.ofSeconds(20));
    assertThat(result).isEqualTo(new ProcessRunner.Result(3, "out\n", "err\n"));
    assertThat(
            runner
                .run(List.of(temp.resolve("missing").toString()), Duration.ofSeconds(5))
                .exitCode())
        .isEqualTo(-1);
    assertThat(runner.run(List.of("/bin/sh", "-c", "sleep 5"), Duration.ofMillis(100)).err())
        .contains("did not finish in time");
  }

  @Test
  void theKernelAndTheOwnersAreReadFromTheSystem() throws Exception {
    Path sys = temp.resolve("sys");
    assertThat(Kernel.proc(sys).ptraceScope()).isEmpty();
    Files.createDirectories(sys.resolve("kernel/yama"));
    Files.writeString(sys.resolve("kernel/yama/ptrace_scope"), "2\n", StandardCharsets.US_ASCII);
    assertThat(Kernel.proc(sys).ptraceScope()).isEqualTo(OptionalInt.of(2));

    Path file = Files.writeString(temp.resolve("file"), "x", StandardCharsets.US_ASCII);
    FileOwners owners = FileOwners.posix();
    FileOwners.Owner mine = owners.owner(file);
    owners.setOwner(file, mine);
    assertThat(owners.owner(file)).isEqualTo(mine);
    assertThat(FolderTools.system(Map.of()).registry().settings()).isNotEmpty();
  }

  // PROJ-11

  @Test
  void aMissingReleaseDiffersFromAnUnreachableRegistry() {
    ImageReference image =
        java.util.Objects.requireNonNull(ImageReference.parse("ghcr.io/x/off-deploy:9.9.9"));
    Map<String, DockerHost.DockerException.Kind> messages =
        Map.of(
            "Error response from daemon: manifest unknown",
            DockerHost.DockerException.Kind.NOT_FOUND,
            "manifest for ghcr.io/x/off-deploy:9.9.9 not found: manifest unknown: manifest unknown",
            DockerHost.DockerException.Kind.NOT_FOUND,
            "Error response from daemon: failed to resolve reference \"x\": x:9.9.9: not found",
            DockerHost.DockerException.Kind.NOT_FOUND,
            "Get \"https://ghcr.io/v2/\": dial tcp: lookup ghcr.io: no such host",
            DockerHost.DockerException.Kind.REGISTRY_UNREACHABLE,
            "write /var/lib/docker/tmp/x: no space left on device",
            DockerHost.DockerException.Kind.REGISTRY_UNREACHABLE);
    messages.forEach((message, kind) ->
        assertThatThrownBy(
                () -> new DockerCli(new Answers().answer("pull", 1, "", message), null).pull(image))
            .isInstanceOfSatisfying(
                DockerHost.DockerException.class,
                e -> assertThat(e.kind()).as(message).isEqualTo(kind)));
  }

  @Test
  void namesTheImagesOfAStacksContainersAndWhetherOneIsThere() {
    Answers answers =
        new Answers()
            .answer("ps --all --no-trunc", 0, "ofe ghcr.io/x/off-engine:1@" + DIGEST + "\n\n", "")
            .answer("image inspect --format {{.Id}} ghcr.io/x/off-deploy:1.0.0", 0, "id", "");
    DockerCli docker = new DockerCli(answers, null);

    assertThat(docker.serviceImages("stack"))
        .containsExactly(Map.entry("ofe", "ghcr.io/x/off-engine:1@" + DIGEST));
    assertThat(answers.commands.get(0)).contains("label=com.docker.compose.project=stack");
    assertThat(docker.has(new ImageReference("ghcr.io/x/off-deploy", "1.0.0", null))).isTrue();
    assertThat(docker.has(new ImageReference("ghcr.io/x/off-deploy", "2.0.0", null))).isFalse();
    assertThat(new DockerCli(new Answers(), null).serviceImages("stack")).isEmpty();
  }
}
