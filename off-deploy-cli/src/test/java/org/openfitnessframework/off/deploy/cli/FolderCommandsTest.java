package org.openfitnessframework.off.deploy.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.deploy.cli.folder.FakeDocker;
import org.openfitnessframework.off.deploy.cli.folder.FakeOwners;
import org.openfitnessframework.off.deploy.cli.folder.FileOwners;
import org.openfitnessframework.off.deploy.cli.folder.Registry;
import org.openfitnessframework.off.deploy.cli.folder.TestTools;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** setup, check and wrapper through the command line. */
class FolderCommandsTest {

  @TempDir Path temp;

  private final FakeDocker docker = new FakeDocker();
  private final FakeOwners owners = new FakeOwners();
  private final Map<String, String> environment = new HashMap<>();
  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();

  private int run(String... args) {
    out.getBuffer().setLength(0);
    err.getBuffer().setLength(0);
    CliContext context =
        new CliContext(
            environment,
            new PrintWriter(out, true),
            new PrintWriter(err, true),
            TestTools.random("commands"),
            0,
            server -> {
              throw new AssertionError("not expected to serve");
            },
            TestTools.of(Registry.load(), docker, owners, () -> OptionalInt.of(0)),
            java.time.Clock.systemUTC());
    return Main.run(context, args);
  }

  // AC-1

  @Test
  void wrapperPrintsExactlyTheScript() throws Exception {
    assertThat(run("wrapper")).isZero();
    assertThat(out.toString())
        .isEqualTo(Files.readString(Path.of("..", "scripts", "off-deploy"), StandardCharsets.UTF_8))
        .startsWith("#!/bin/sh\n");
    assertThat(err.toString()).isEmpty();
  }

  // AC-23, AC-7 (owner from the wrapper's variables)

  @Test
  void setupAndCheckPrintOneJsonDocument() throws Exception {
    Path folder = temp.resolve("stack");
    environment.put("OFF_DEPLOY_DIR", folder.toString());
    environment.put("OFF_DEPLOY_HOST_UID", "1000");
    environment.put("OFF_DEPLOY_HOST_GID", "1000");

    int code = run("setup", "--image", FakeDocker.REPOSITORY + ":1.0.0", "--json");

    assertThat(code).as(err.toString()).isZero();
    assertThat(err.toString()).isEmpty();
    JsonNode setup = JsonMapper.builder().build().readTree(out.toString());
    assertThat(setup.path("command").asString()).isEqualTo("setup");
    assertThat(setup.path("exitCode").asInt()).isZero();
    assertThat(setup.path("created").size()).isEqualTo(13);
    assertThat(setup.path("errors").size()).isZero();
    assertThat(owners.owner(folder.resolve(".env"))).isEqualTo(new FileOwners.Owner(1000, 1000));
    String token =
        Files.readString(
            folder.resolve("secrets/token-server-health-token"), StandardCharsets.UTF_8);
    assertThat(out.toString()).doesNotContain(token);

    Files.writeString(
        folder.resolve(".env"),
        Files.readString(folder.resolve(".env"), StandardCharsets.UTF_8) + "OFE_HOTS=x\n",
        StandardCharsets.UTF_8);
    assertThat(run("check", "--json", "--strict")).isEqualTo(2);
    assertThat(out.toString().strip().lines()).hasSize(1);
    JsonNode check = JsonMapper.builder().build().readTree(out.toString());
    assertThat(check.path("release").asString()).isEqualTo(FakeDocker.RELEASE);
    assertThat(check.path("mode").asString()).isEqualTo("local");
    assertThat(check.path("stackName").asString()).isEqualTo("stack");
    assertThat(check.path("hosts").path("auth").asString()).isEqualTo("auth.localhost");
    assertThat(check.path("errors").get(0).path("code").asString()).isEqualTo("SETTING_UNKNOWN");
    assertThat(check.path("errors").get(0).path("message").asString())
        .contains("did you mean OFE_HOST?");
    assertThat(check.path("warnings").get(0).path("code").asString()).isEqualTo("PTRACE_SCOPE_LOW");
    assertThat(check.path("warnings").get(0).path("failsWithStrict").asBoolean()).isTrue();
    assertThat(token).isNotEmpty();
  }

  @Test
  void textOutputAndTheDirOption() throws Exception {
    Path folder = temp.resolve("stack");
    environment.put("OFF_DEPLOY_HOST_UID", "not a number");
    assertThat(
            run("setup", "--image", FakeDocker.REPOSITORY + ":1.0.0", "--dir", folder.toString()))
        .as(err.toString())
        .isZero();
    assertThat(out.toString()).contains("created .env", "Next: run off-deploy check.");
    assertThat(err.toString()).startsWith("WARNING PTRACE_SCOPE_LOW:");

    assertThat(run("check", "--dir", folder.toString())).isZero();
    assertThat(out.toString()).contains("Stack name  stack", "The folder is valid.");

    assertThat(run("check", "--dir", temp.resolve("missing").toString())).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR FOLDER_NOT_FOUND:");
    assertThat(
            FolderOptions.operator(Map.of("OFF_DEPLOY_HOST_UID", "-1", "OFF_DEPLOY_HOST_GID", "2")))
        .isNull();
    assertThat(FolderOptions.operator(Map.of("OFF_DEPLOY_HOST_UID", "1"))).isNull();
  }
}
