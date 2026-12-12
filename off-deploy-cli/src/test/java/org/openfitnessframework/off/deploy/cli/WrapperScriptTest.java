package org.openfitnessframework.off.deploy.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs scripts/off-deploy with a stub docker that records its calls. */
class WrapperScriptTest {

  private static final Path SCRIPT = Path.of("..", "scripts", "off-deploy").toAbsolutePath();
  private static final String IMAGE =
      "ghcr.io/open-fitness-framework/off-deploy:1.0.0@sha256:" + "c".repeat(64);
  private static final String STUB =
      """
      #!/bin/sh
      printf 'CALL\\n' >> "$STUB_LOG"
      for argument in "$@"; do printf '%s\\n' "$argument" >> "$STUB_LOG"; done
      case $1 in
        version) exit "${STUB_VERSION_EXIT:-0}" ;;
        image) exit "${STUB_INSPECT_EXIT:-0}" ;;
        pull) exit "${STUB_PULL_EXIT:-0}" ;;
        run) exit "${STUB_RUN_EXIT:-0}" ;;
      esac
      exit 0
      """;

  @TempDir Path temp;

  private Path bin;
  private Path log;
  private final Map<String, String> environment = new HashMap<>();

  record Run(int exitCode, String out, String err, List<List<String>> calls) {
    List<String> call(String first) {
      return calls.stream().filter(c -> c.get(0).equals(first)).findFirst().orElseThrow();
    }

    boolean called(String first) {
      return calls.stream().anyMatch(c -> c.get(0).equals(first));
    }
  }

  @BeforeEach
  void stub() throws IOException {
    bin = Files.createDirectory(temp.resolve("bin"));
    Path docker = bin.resolve("docker");
    Files.writeString(docker, STUB, StandardCharsets.UTF_8);
    Files.setPosixFilePermissions(docker, PosixFilePermissions.fromString("rwxr-xr-x"));
    log = temp.resolve("calls.log");
    environment.put("PATH", bin + ":/usr/bin:/bin");
  }

  private Run run(Path workingDirectory, String... arguments) throws Exception {
    List<String> command = new ArrayList<>(List.of("/bin/sh", SCRIPT.toString()));
    command.addAll(List.of(arguments));
    ProcessBuilder builder = new ProcessBuilder(command).directory(workingDirectory.toFile());
    builder.environment().clear();
    builder.environment().putAll(environment);
    builder.environment().put("STUB_LOG", log.toString());
    Process process = builder.start();
    assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
    String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    String err = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
    List<List<String>> calls = new ArrayList<>();
    if (Files.exists(log)) {
      for (String line : Files.readAllLines(log, StandardCharsets.UTF_8)) {
        if (line.equals("CALL")) {
          calls.add(new ArrayList<>());
        } else {
          calls.get(calls.size() - 1).add(line);
        }
      }
    }
    return new Run(process.exitValue(), out, err, calls);
  }

  private static String id(String option) throws Exception {
    Process process = new ProcessBuilder("id", option).start();
    process.waitFor(10, TimeUnit.SECONDS);
    return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
  }

  private Path deploymentFolder(String name, String env) throws IOException {
    Path folder = Files.createDirectory(temp.resolve(name));
    Files.writeString(folder.resolve(".env"), env, StandardCharsets.UTF_8);
    return folder.toRealPath();
  }

  // AC-2, EC-1, EC-2

  @Test
  void startsTheFoldersImageWithSocketFolderAndOperator() throws Exception {
    Path folder =
        deploymentFolder(
            "My Stack ü", "# comment\r\nexport OFF_DEPLOY_IMAGE=\"" + IMAGE + "\"  # release\r\n");
    environment.put("STUB_RUN_EXIT", "3");

    Run run = run(folder, "check", "--json");

    assertThat(run.exitCode()).as(run.err()).isEqualTo(3);
    assertThat(run.called("pull")).isFalse();
    assertThat(run.call("run"))
        .containsExactly(
            "run",
            "--rm",
            "--interactive",
            "--user",
            "0:0",
            "--mount",
            "type=bind,\"source=/var/run/docker.sock\",target=/var/run/docker.sock",
            "--mount",
            "type=bind,\"source=" + folder + "\",\"target=" + folder + "\"",
            "--workdir",
            folder.toString(),
            "--env",
            "OFF_DEPLOY_DIR=" + folder,
            "--env",
            "OFF_DEPLOY_HOST_UID=" + id("-u"),
            "--env",
            "OFF_DEPLOY_HOST_GID=" + id("-g"),
            IMAGE,
            "check",
            "--json");
  }

  @Test
  void takesTheFolderFromDirAndTheSocketFromDockerHost() throws Exception {
    Path folder = deploymentFolder("stack", "OFF_DEPLOY_IMAGE='" + IMAGE + "'\n");
    environment.put("DOCKER_HOST", "unix:///run/user/1000/docker.sock");
    environment.put("STUB_INSPECT_EXIT", "1");

    Run run = run(temp, "check", "--dir", "stack", "--strict");

    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(run.call("pull")).containsExactly("pull", IMAGE);
    List<String> call = run.call("run");
    assertThat(call)
        .contains(
            "type=bind,\"source=/run/user/1000/docker.sock\",target=/var/run/docker.sock",
            "OFF_DEPLOY_DIR=" + folder)
        .endsWith(IMAGE, "check", "--strict")
        .doesNotContain("--dir");

    assertThat(run(temp, "check", "--dir=stack").call("run")).contains("OFF_DEPLOY_DIR=" + folder);
  }

  // AC-3

  @Test
  void setupWithoutReleaseNamesTheCommandToUse() throws Exception {
    Run run = run(temp, "setup");

    assertThat(run.exitCode()).isEqualTo(2);
    assertThat(run.err())
        .startsWith("ERROR RELEASE_UNKNOWN:")
        .contains(
            "Run off-deploy setup --image ghcr.io/open-fitness-framework/off-deploy:<version>");
    assertThat(run.calls()).isEmpty();

    Files.writeString(temp.resolve(".env"), "STACK_NAME=x\n", StandardCharsets.UTF_8);
    Run noImage = run(temp, "check");
    assertThat(noImage.exitCode()).isEqualTo(2);
    assertThat(noImage.err())
        .startsWith("ERROR RELEASE_UNKNOWN:")
        .contains("does not name a release");
  }

  // AC-23: errors of the wrapper itself are one JSON document too
  @Test
  void wrapperErrorsFollowJson() throws Exception {
    Run run = run(temp, "check", "--json");

    assertThat(run.exitCode()).isEqualTo(2);
    assertThat(run.err()).isEmpty();
    tools.jackson.databind.JsonNode document =
        tools.jackson.databind.json.JsonMapper.builder().build().readTree(run.out());
    assertThat(document.path("command").asString()).isEqualTo("check");
    assertThat(document.path("exitCode").asInt()).isEqualTo(2);
    assertThat(document.path("errors").get(0).path("code").asString()).isEqualTo("RELEASE_UNKNOWN");
    assertThat(document.path("errors").get(0).path("message").asString())
        .startsWith("the folder '")
        .endsWith("'.");
    assertThat(run.out().strip().lines()).hasSize(1);
  }

  // EC-7, EC-4

  @Test
  void setupInANewFolderMountsItsParentAndPullsTheImage() throws Exception {
    Path parent = temp.toRealPath();
    environment.put("STUB_INSPECT_EXIT", "1");

    Run run =
        run(
            temp,
            "setup",
            "--image",
            "ghcr.io/open-fitness-framework/off-deploy:1.0.0",
            "--dir",
            "new stack");

    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(run.call("pull"))
        .containsExactly("pull", "ghcr.io/open-fitness-framework/off-deploy:1.0.0");
    assertThat(run.call("run"))
        .contains(
            "type=bind,\"source=" + parent + "\",\"target=" + parent + "\"",
            "OFF_DEPLOY_DIR=" + parent.resolve("new stack"))
        .endsWith(
            "ghcr.io/open-fitness-framework/off-deploy:1.0.0",
            "setup",
            "--image",
            "ghcr.io/open-fitness-framework/off-deploy:1.0.0");

    environment.put("STUB_PULL_EXIT", "1");
    Run unreachable = run(temp, "setup", "--image=ghcr.io/x/y:1", "--dir", "other");
    assertThat(unreachable.exitCode()).isEqualTo(4);
    assertThat(unreachable.err())
        .contains("ERROR REGISTRY_UNREACHABLE: the image ghcr.io/x/y:1 cannot be pulled");

    Run check = run(temp, "check", "--dir", "missing");
    assertThat(check.exitCode()).isEqualTo(2);
    assertThat(check.err())
        .startsWith("ERROR FOLDER_NOT_FOUND: the folder 'missing' does not exist");

    Run noParent = run(temp, "setup", "--image", "x:1", "--dir", "a/b");
    assertThat(noParent.exitCode()).isEqualTo(2);
    assertThat(noParent.err()).contains("setup creates one folder level only");
  }

  // EC-9, AC-20

  @Test
  void withoutDockerOrAnEngineItExitsFour() throws Exception {
    Path folder = deploymentFolder("stack", "OFF_DEPLOY_IMAGE=" + IMAGE + "\n");
    environment.put("STUB_VERSION_EXIT", "1");
    Run unreachable = run(folder, "check");
    assertThat(unreachable.exitCode()).isEqualTo(4);
    assertThat(unreachable.err()).startsWith("ERROR DOCKER_UNREACHABLE:");
    assertThat(unreachable.called("run")).isFalse();

    environment.put("PATH", Files.createDirectory(temp.resolve("empty")).toString());
    Run missing = run(folder, "check");
    assertThat(missing.exitCode()).isEqualTo(4);
    assertThat(missing.err())
        .isEqualTo(
            "ERROR DOCKER_MISSING: Docker is not installed on this host. off-deploy needs Docker"
                + " Engine (https://docs.docker.com/engine/install/); install it and run the"
                + " command again.\n");

    environment.put("PATH", bin + ":/usr/bin:/bin");
    environment.put("DOCKER_HOST", "tcp://10.0.0.1:2375");
    environment.remove("STUB_VERSION_EXIT");
    Run tcp = run(folder, "check");
    assertThat(tcp.exitCode()).isEqualTo(2);
    assertThat(tcp.err()).startsWith("ERROR HOST_UNSUPPORTED: DOCKER_HOST is tcp://10.0.0.1:2375");

    environment.remove("DOCKER_HOST");
    Files.writeString(
        folder.resolve(".env"), "OFF_DEPLOY_IMAGE=--privileged\n", StandardCharsets.UTF_8);
    Run option = run(folder, "check");
    assertThat(option.exitCode()).isEqualTo(2);
    assertThat(option.err()).startsWith("ERROR SETTING_INVALID: the release --privileged");
    assertThat(option.called("run")).isFalse();

    Run noValue = run(folder, "check", "--dir");
    assertThat(noValue.exitCode()).isEqualTo(2);
    assertThat(noValue.err()).startsWith("ERROR USAGE: --dir needs a folder.");
  }
}
