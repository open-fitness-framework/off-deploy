package org.openfitnessframework.off.deploy.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.deploy.cli.folder.DockerHost;
import org.openfitnessframework.off.deploy.cli.folder.FakeDocker;
import org.openfitnessframework.off.deploy.cli.folder.FakeOwners;
import org.openfitnessframework.off.deploy.cli.folder.ProcessRunner;
import org.openfitnessframework.off.deploy.cli.folder.Registry;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord;
import org.openfitnessframework.off.deploy.cli.folder.TestTools;
import org.openfitnessframework.off.deploy.cli.pack.TestGitHub;
import org.openfitnessframework.off.deploy.cli.pack.TestSigstore;
import org.openfitnessframework.off.deploy.cli.stack.ServiceProbe;
import org.openfitnessframework.off.deploy.cli.stack.StackTools;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * upgrade and rollback (PROJ-11) between releases that differ in digest and version; Docker is
 * faked, and a release that is handed the work runs as another command of the test.
 */
class UpgradeCommandsTest {

  private static final ProcessRunner.Result OK = new ProcessRunner.Result(0, "", "");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String ALL = "ofc\nofe\npostgres\n";
  private static final String READY =
      """
      {"Service":"proxy","State":"running"}
      {"Service":"postgres","State":"running"}
      {"Service":"runner","State":"running"}
      {"Service":"token-refresh","State":"running"}
      """;

  @TempDir Path temp;

  private final FakeDocker docker = new FakeDocker();
  private final FakeOwners owners = new FakeOwners();
  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();
  private final StackCommandsTest.FakeCommands commands = new StackCommandsTest.FakeCommands();
  private final StackCommandsTest.MutableClock clock = new StackCommandsTest.MutableClock();

  /** Fake answers by a part of the command line. */
  private final Map<String, ProcessRunner.Result> failing = new HashMap<>();

  private final List<String> backups = new ArrayList<>();

  /** Whether .env had changed when each command line ran. */
  private final Map<String, String> releaseDuring = new TreeMap<>();

  private String active = "";
  private int handovers;
  private boolean dockerRunFails;

  // the releases

  private static String digest(String version) {
    return "sha256:" + String.valueOf((char) ('a' + version.charAt(2) - '0')).repeat(64);
  }

  private static String release(String version) {
    return FakeDocker.REPOSITORY + ":" + version + "@" + digest(version);
  }

  @AfterEach
  void stop() {
    github.close();
  }

  @BeforeEach
  void aStackThatRuns() throws IOException {
    github = new TestGitHub();
    for (String version : List.of("1.0.0", "1.1.0", "1.2.0", "0.9.0", "2.0.0")) {
      docker.digests.put(FakeDocker.REPOSITORY + ":" + version, digest(version));
    }
    docker.digests.put(FakeDocker.REPOSITORY + ":2.0.0", "sha256:" + "e".repeat(64));
    docker.digests.put(FakeDocker.REPOSITORY + ":0.9.0", "sha256:" + "f".repeat(64));
    assertThat(as("1.0.0", "setup", "--image", FakeDocker.REPOSITORY + ":1.0.0")).isZero();
    set("BACKUP_TARGET", "/mnt/backup");
    in = "test-password";
    assertThat(as("1.0.0", "secret", "set", "backup-password")).isZero();
    assertThat(as("1.0.0", "up")).as(err::toString).isZero();
  }

  private String in = "";
  private static final TestSigstore SIGSTORE = new TestSigstore();
  private TestGitHub github;

  private Path folder() {
    return temp.resolve("stack");
  }

  private Path env() {
    return folder().resolve(".env");
  }

  private void set(String name, String value) throws IOException {
    Files.writeString(
        env(),
        Files.readString(env())
            .replaceAll("(?m)^" + name + "=.*$", Matcher.quoteReplacement(name + "=" + value)));
  }

  private String line() throws IOException {
    Matcher matcher =
        Pattern.compile("(?m)^OFF_DEPLOY_IMAGE=.*off-deploy:([^@]+)@.*$")
            .matcher(Files.readString(env()));
    assertThat(matcher.find()).isTrue();
    return matcher.group(1);
  }

  /** Runs a command as the host wrapper does: from the release .env names. */
  private int run(String... args) throws IOException {
    out.getBuffer().setLength(0);
    err.getBuffer().setLength(0);
    commands.calls.clear();
    releaseDuring.clear();
    handovers = 0;
    return as(line(), args);
  }

  /** Runs a command from a release. */
  private int as(String version, String... args) {
    DockerHost.SelfImage outer = docker.self;
    docker.self =
        new DockerHost.SelfImage(
            "sha256:image",
            List.of(
                FakeDocker.REPOSITORY
                    + "@"
                    + docker.digests.get(FakeDocker.REPOSITORY + ":" + version)));
    commands.responder = this::answer;
    commands.attached = this::handOver;
    StackTools stack =
        new StackTools(
            commands,
            (uri, bearer, timeout) ->
                new ServiceProbe.Response(200, "{\"status\":\"up\",\"checks\":{}}"),
            new ByteArrayInputStream(in.getBytes(StandardCharsets.UTF_8)),
            false,
            "cli-container",
            millis -> clock.now = clock.now.plusMillis(millis));
    this.version = version;
    CliContext context =
        new CliContext(
            Map.of(
                "APP_VERSION",
                version,
                "OFF_DEPLOY_DIR",
                folder().toString(),
                "OFF_DEPLOY_HOST_UID",
                "1000",
                "OFF_DEPLOY_HOST_GID",
                "1000"),
            new PrintWriter(out, true),
            new PrintWriter(err, true),
            TestTools.random("upgrade-commands"),
            0,
            server -> {
              throw new AssertionError("not expected to serve");
            },
            TestTools.of(Registry.load(), docker, owners, () -> OptionalInt.of(1)),
            clock,
            stack,
            github.tools(SIGSTORE));
    try {
      return Main.run(context, args);
    } finally {
      docker.self = outer;
    }
  }

  private String version = "";

  /** docker run of another release. */
  private int handOver(List<String> command) {
    if (!String.join(" ", command).startsWith("docker run ")) {
      return 0; // docker compose down
    }
    if (dockerRunFails) {
      return 125;
    }
    assertThat(++handovers).as("one release hands over at most once").isEqualTo(1);
    assertThat(String.join(" ", command))
        .startsWith("docker run --rm --user 0:0 --volumes-from cli-container --env OFF_DEPLOY_DIR=")
        .contains("OFF_DEPLOY_HOST_UID=1000", "--workdir " + folder());
    int image = -1;
    for (int i = 0; i < command.size(); i++) {
      if (command.get(i).startsWith(FakeDocker.REPOSITORY)) {
        image = i;
        break;
      }
    }
    Matcher tag = Pattern.compile("off-deploy:([^@]+)@sha256").matcher(command.get(image));
    assertThat(tag.find()).isTrue();
    return as(tag.group(1), command.subList(image + 1, command.size()).toArray(String[]::new));
  }

  private ProcessRunner.Result answer(String line) {
    try {
      releaseDuring.put(line, Files.exists(env()) ? line() : "");
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
    for (Map.Entry<String, ProcessRunner.Result> failure : failing.entrySet()) {
      if (line.contains(failure.getKey())) {
        return failure.getValue();
      }
    }
    if (line.startsWith("docker ps ") && line.contains("compose.service\"")) {
      return new ProcessRunner.Result(0, active, "");
    }
    if (line.endsWith("ps --all --format json")) {
      return new ProcessRunner.Result(0, READY, "");
    }
    if (line.endsWith("up --detach --remove-orphans")) {
      active = ALL;
    }
    if (line.endsWith("down --remove-orphans")) {
      active = "";
    }
    if (line.endsWith("backup-service once")) {
      Matcher other = Pattern.compile("OFF_DEPLOY_BACKUP_RELEASE=(\\S+)").matcher(line);
      String id = "%08x".formatted(backups.size() + 1);
      String backup =
          "{\"id\":\"%s\",\"run\":\"run-%s\",\"time\":\"%s\",\"release\":\"%s\",\"secrets\":false,\"blobStore\":\"file\",\"files\":1200,\"dumps\":100}"
              .formatted(id, id, clock.now, other.find() ? other.group(1) : version);
      backups.add(0, backup);
      return new ProcessRunner.Result(0, "{\"result\":\"ok\",\"backup\":" + backup + "}\n", "");
    }
    if (line.endsWith("backup-service list")) {
      return new ProcessRunner.Result(
          0, "{\"result\":\"ok\",\"backups\":[" + String.join(",", backups) + "]}\n", "");
    }
    if (line.contains(" backup backup-service ")) {
      return new ProcessRunner.Result(0, "{\"result\":\"ok\",\"free\":9000000000}\n", "");
    }
    return OK;
  }

  private static ProcessRunner.Result failure(String message) {
    return new ProcessRunner.Result(1, "", message);
  }

  private ReleaseRecord.@Nullable Upgrade upgrade() throws IOException {
    return ReleaseRecord.read(folder()).upgrade();
  }

  private ReleaseRecord.State state() throws IOException {
    return Objects.requireNonNull(upgrade()).state();
  }

  private boolean ran(String part) {
    return commands.index(part) >= 0;
  }

  /** The folder's files with their content, but the lock. */
  private Map<String, String> files() throws IOException {
    Map<String, String> files = new TreeMap<>();
    try (Stream<Path> paths = Files.walk(folder())) {
      for (Path path : paths.filter(Files::isRegularFile).toList()) {
        String name = folder().relativize(path).toString();
        if (!name.endsWith(".lock") && !name.startsWith("packs/")) {
          files.put(name, Files.readString(path, StandardCharsets.ISO_8859_1));
        }
      }
    }
    return files;
  }

  /** Runs a command that must fail and change nothing. */
  private void refused(int code, String finding, String... args) throws IOException {
    Map<String, String> before = files();
    int backupsBefore = backups.size();
    assertThat(run(args)).as(out + "\n" + err).isEqualTo(code);
    assertThat(err.toString()).contains("ERROR " + finding + ":");
    assertThat(files()).isEqualTo(before);
    assertThat(backups).hasSize(backupsBefore);
    assertThat(commands.lines())
        .noneMatch(l ->
            l.contains(" down ")
                || l.contains("-migrate")
                || l.endsWith("up --detach --remove-orphans")
                || l.contains("backup-service files"));
  }

  // AC-1, AC-6, AC-7, AC-8, AC-22

  @Test
  void anUpgradeChecksPullsBacksUpAndSwitches() throws Exception {
    Files.writeString(folder().resolve("compose.override.yml"), "services: {}\n");
    Files.delete(folder().resolve("secrets/ova-health-token")); // as if only 1.1.0 needed it
    Map<String, String> before = files();

    assertThat(run("upgrade", "1.1.0", "--timeout", "4m")).as(err::toString).isZero();

    assertThat(handovers).isEqualTo(1);
    assertThat(out.toString())
        .containsPattern("Current release +1\\.0\\.0 \\(OFE [0-9.]+, OFC [0-9.]+, OVA [0-9.]+\\)")
        .containsPattern("New release +1\\.1\\.0 \\(OFE [0-9.]+, OFC [0-9.]+, OVA [0-9.]+\\)")
        .contains("https://github.com/open-fitness-framework/off-deploy/releases/tag/v1.1.0")
        .contains("Created secrets/ova-health-token.", "The stack is ready.", "Engine")
        .contains("Upgraded from 1.0.0 to 1.1.0.")
        .doesNotContain("commit it");
    List<Integer> order =
        Stream.of(
                "pull --quiet --policy missing",
                "backup-service once",
                "ofc-blobs-init",
                "ofc-migrate",
                "ova-migrate",
                "up --detach --remove-orphans")
            .map(commands::index)
            .toList();
    assertThat(order).isSorted().doesNotContain(-1);
    // until the backup is there nothing stops, restarts or changes .env
    assertThat(commands.lines().subList(0, order.get(1) + 1))
        .noneMatch(l -> l.contains(" stop") || l.contains(" down") || l.contains(" up "));
    releaseDuring.forEach((line, release) -> {
      if (line.contains("backup-service once")) {
        assertThat(release).isEqualTo("1.0.0");
      }
      if (line.contains("-migrate")) {
        assertThat(release).isEqualTo("1.1.0");
      }
    });
    assertThat(commands.lines().get(order.get(1)))
        .contains("--env OFF_DEPLOY_BACKUP_RELEASE=1.0.0");

    Map<String, String> after = files();
    assertThat(after.remove("secrets/ova-health-token")).isNotBlank();
    assertThat(after.remove("secrets/.release.json"))
        .isNotEqualTo(before.remove("secrets/.release.json"));
    before.put(
        ".env",
        Objects.requireNonNull(before.get(".env")).replace(release("1.0.0"), release("1.1.0")));
    assertThat(after).isEqualTo(before);
    assertThat(state()).isEqualTo(ReleaseRecord.State.DONE);
    assertThat(run("up")).as(err::toString).isZero();
  }

  // AC-2, AC-3, AC-4, EC-2, EC-10

  @Test
  void aReleaseChangedInTheSettingsNeedsAnUpgrade() throws Exception {
    assertThat(run("upgrade")).isZero();
    assertThat(out.toString()).contains("on the release 1.0.0; nothing was changed");
    assertThat(run("upgrade", "1.0.0")).isZero();
    assertThat(commands.calls).isEmpty();

    Files.createDirectory(folder().resolve(".git"));
    set("OFF_DEPLOY_IMAGE", release("1.1.0"));
    for (List<String> command :
        List.of(
            List.of("up"),
            List.of("pack", "install", "example@1.0.0"),
            List.of("pack", "remove", "example", "--yes"))) {
      refused(2, "RELEASE_CHANGED", command.toArray(String[]::new));
      assertThat(err.toString()).contains("1.1.0", "1.0.0", "off-deploy upgrade");
    }
    assertThat(run("pack", "list")).as(err::toString).isZero();
    assertThat(run("status")).isZero();
    assertThat(out.toString())
        .containsPattern("release +\\(service\\) +changed .*names 1\\.1\\.0, .* with 1\\.0\\.0");
    assertThat(run("status", "--json")).isZero();
    JsonNode release = JSON.readTree(out.toString()).path("release");
    assertThat(release.path("env").asString("")).isEqualTo("1.1.0");
    assertThat(release.path("lastRun").asString("")).isEqualTo("1.0.0");
    refused(2, "RELEASE_CHANGED", "upgrade", "1.0.0");
    byte[] env = Files.readAllBytes(env());

    assertThat(run("upgrade")).as(err::toString).isZero();

    assertThat(handovers).isZero();
    assertThat(backups.get(0)).contains("\"release\":\"1.0.0\"");
    assertThat(env()).hasBinaryContent(env);
    assertThat(run("status")).isZero();
    assertThat(out.toString()).doesNotContain("changed");

    assertThat(run("upgrade", "1.2.0")).as(err::toString).isZero();
    assertThat(out.toString()).contains(".env has changed: commit it.");
    assertThat(commands.lines()).noneMatch(l -> l.contains("git "));
    assertThat(run("rollback", "--yes")).as(err::toString).isZero();
    assertThat(out.toString()).contains(".env has changed: commit it.");
  }

  // AC-3, AC-9: the stack test switches between two such builds

  @Test
  void aDevelopmentBuildHasNoOrderSoUpgradeAppliesItInBothDirections() throws Exception {
    Map<String, String> builds =
        Map.of("e2e", "sha256:" + "1".repeat(64), "e2e-packs", "sha256:" + "2".repeat(64));
    builds.forEach((tag, digest) -> docker.digests.put(FakeDocker.REPOSITORY + ":" + tag, digest));
    for (String tag : List.of("e2e", "e2e-packs", "e2e")) {
      set("OFF_DEPLOY_IMAGE", FakeDocker.REPOSITORY + ":" + tag + "@" + builds.get(tag));
      refused(2, "RELEASE_CHANGED", "up");

      assertThat(run("upgrade", "--no-backup")).as(err::toString).isZero();

      assertThat(line()).isEqualTo(tag);
      assertThat(run("up")).as(err::toString).isZero();
    }
    assertThat(backups).isEmpty();
  }

  // AC-5

  @Test
  void aVersionThatDoesNotFitIsRefused() throws Exception {
    assertThat(run("upgrade", "1.2.0")).as(err::toString).isZero();
    refused(2, "RELEASE_OLDER", "upgrade", "1.1.0");
    assertThat(err.toString()).contains("off-deploy rollback");
    refused(2, "MAJOR_VERSION_DIFFERS", "upgrade", "2.0.0");
    for (String inexact :
        List.of("1", "1.3", "latest", "v1.3.0", "1.3.0-rc.1", "^1.3.0", "01.3.0")) {
      refused(2, "VERSION_INVALID", "upgrade", inexact);
    }
    docker.pullFailure =
        new DockerHost.DockerException(
            DockerHost.DockerException.Kind.NOT_FOUND, "manifest unknown");
    refused(2, "RELEASE_NOT_FOUND", "upgrade", "1.3.0");
    docker.pullFailure =
        new DockerHost.DockerException(
            DockerHost.DockerException.Kind.REGISTRY_UNREACHABLE, "no space left on device");
    refused(4, "REGISTRY_UNREACHABLE", "upgrade", "1.3.0");
    assertThat(err.toString()).contains("no space left on device");
    docker.pullFailure =
        new DockerHost.DockerException(DockerHost.DockerException.Kind.FAILED, "no digest");
    refused(4, "DOCKER_FAILED", "upgrade", "1.3.0");
    docker.pullFailure = null;
    set("OFF_DEPLOY_IMAGE", release("1.1.0"));
    refused(2, "RELEASE_OLDER", "upgrade");
    refused(2, "USAGE", "upgrade", "--timeout", "soon");
    refused(2, "USAGE", "upgrade", "--handed-over", "nothing");
    refused(2, "RELEASE_MISMATCH", "upgrade", "--handed-over", release("1.2.0"));
  }

  // AC-9

  @Test
  void withoutATargetAnUpgradeNeedsNoBackup() throws Exception {
    for (String mode : List.of("local", "domain")) {
      set("MODE", mode);
      set("DOMAIN", mode.equals("local") ? "" : "example.org");
      set("BACKUP_TARGET", "");
      refused(2, "BACKUP_OFF", "upgrade", "1.1.0");
      assertThat(err.toString()).contains("BACKUP_TARGET", "--no-backup");
    }
    set("MODE", "local");
    assertThat(run("upgrade", "1.1.0", "--no-backup")).as(err::toString).isZero();
    assertThat(err.toString()).contains("WARNING NO_BACKUP", "will not be possible");
    assertThat(line()).isEqualTo("1.1.0");
    assertThat(backups).isEmpty();
    // AC-16
    refused(2, "ROLLBACK_NOT_POSSIBLE", "rollback", "--yes");
    assertThat(err.toString()).contains("ran with --no-backup");
  }

  // AC-10, EC-4

  @Test
  void aFailedBackupStopsTheUpgrade() throws Exception {
    failing.put(
        "backup-service once",
        new ProcessRunner.Result(
            1, "{\"result\":\"failed\",\"step\":\"the database ofc\",\"cause\":\"refused\"}", ""));
    refused(1, "BACKUP_FAILED", "upgrade", "1.1.0");
    assertThat(err.toString()).contains("the database ofc", "stays on the release 1.0.0");
    failing.put("backup-service once", new ProcessRunner.Result(1, "{\"result\":\"busy\"}", ""));
    refused(1, "BACKUP_RUNNING", "upgrade", "1.1.0");
    failing.clear();
    failing.put("docker ps --filter", failure("no answer"));
    refused(4, "DOCKER_FAILED", "upgrade", "1.1.0");
    failing.clear();
    assertThat(run("up")).as(err::toString).isZero();
  }

  // AC-11, EC-6, EC-12

  @Test
  void whatTheNewReleaseRefusesIsReportedBeforeTheBackup() throws Exception {
    String env = Files.readString(env());
    Files.writeString(env(), env + "NOT_A_SETTING=1\n");
    set("HTTP_PORT", "none");
    refused(2, "SETTING_UNKNOWN", "upgrade", "1.1.0");
    assertThat(err.toString())
        .contains("ERROR SETTING_INVALID: HTTP_PORT", "Nothing was changed; the stack stays");
    Files.writeString(env(), env);
    String packs = Files.readString(folder().resolve("packs.yaml"));
    Files.writeString(folder().resolve("packs.yaml"), "packs: 7\n");
    refused(2, "PACKS_INVALID", "upgrade", "1.1.0");
    Files.writeString(folder().resolve("packs.yaml"), packs);
    failing.put("pull --quiet", failure("Error: denied"));
    refused(4, "REGISTRY_UNREACHABLE", "upgrade", "1.1.0");
    assertThat(err.toString()).contains("run off-deploy upgrade again");
    // a pack without its files whose release is gone, and an image: both are named
    Files.writeString(
        folder().resolve("packs.yaml"),
        packs.replace(
            "packs: []",
            "packs:\n- name: open-fitness-framework/example\n  version: 1.0.0\n  sha256sums: "
                + "0".repeat(64)));
    refused(4, "REGISTRY_UNREACHABLE", "upgrade", "1.1.0");
    assertThat(err.toString()).contains("ERROR PACK_", "example");
    Files.writeString(folder().resolve("packs.yaml"), packs);
    failing.put("pull --quiet", failure("Error:\nwrite x: no space left on device"));
    refused(4, "DISK_FULL", "upgrade", "1.1.0");
    failing.clear();
    Path marker = folder().resolve("secrets/.restore-incomplete");
    Files.writeString(marker, "1a2b3c4d\n");
    refused(2, "RESTORE_INCOMPLETE", "upgrade", "1.1.0");
    refused(2, "RESTORE_INCOMPLETE", "upgrade");
  }

  // AC-12, AC-13, AC-15, EC-9

  @Test
  void aFailedUpgradeContinuesWithoutASecondBackupOrGoesBack() throws Exception {
    failing.put("ofc-migrate", failure("ERROR MIGRATION: no"));
    assertThat(run("upgrade", "1.1.0")).isEqualTo(1);
    assertThat(err.toString())
        .contains(
            "ERROR UPGRADE_FAILED: ofc-migrate",
            "docker logs stack-ofc-migrate",
            "off-deploy upgrade tries again",
            "off-deploy rollback --yes")
        .doesNotContain("off-deploy up again");
    assertThat(commands.lines())
        .anyMatch(l -> l.endsWith("run -T --name stack-ofc-migrate ofc-migrate"));
    assertThat(line()).isEqualTo("1.1.0");
    assertThat(state()).isEqualTo(ReleaseRecord.State.STARTED);

    set("OFF_DEPLOY_IMAGE", release("1.0.0"));
    refused(2, "RELEASE_CHANGED", "up");
    assertThat(err.toString()).contains("off-deploy rollback");

    clock.now = clock.now.plus(Duration.ofHours(5));
    failing.clear();
    failing.put(
        "ps --all --format json",
        new ProcessRunner.Result(
            0, READY.replace("runner\",\"State\":\"running", "runner\",\"State\":\"exited"), ""));
    assertThat(run("upgrade")).isEqualTo(1);
    assertThat(line()).isEqualTo("1.1.0");
    assertThat(err.toString())
        .contains(
            "ERROR UPGRADE_FAILED: runner is not ready after 5 min", "off-deploy logs runner");
    failing.put("up --detach --remove-orphans", failure("dependency failed to start"));
    assertThat(run("upgrade", "1.1.0", "--timeout=60s")).isEqualTo(1);
    assertThat(err.toString())
        .contains("ERROR UPGRADE_FAILED", "runner is not healthy", "off-deploy logs runner");
    failing.clear();
    assertThat(backups).hasSize(1);

    // a later release may finish what a broken one began
    assertThat(run("upgrade", "1.2.0")).as(err::toString).isZero();
    assertThat(backups).hasSize(1);
    assertThat(out.toString()).contains("Upgraded from 1.0.0 to 1.2.0.");

    assertThat(run("rollback", "--yes")).as(err::toString).isZero();
    assertThat(line()).isEqualTo("1.0.0");
  }

  @Test
  void upFinishesAnUpgradeToo() throws Exception {
    failing.put("ova-migrate", failure("no"));
    assertThat(run("upgrade", "1.1.0")).isEqualTo(1);
    failing.clear();
    assertThat(run("up")).as(err::toString).isZero();
    assertThat(state()).isEqualTo(ReleaseRecord.State.DONE);
  }

  // AC-14, AC-15, AC-16, EC-8

  @Test
  void aRollbackRestoresTheUpgradesBackup() throws Exception {
    refused(2, "ROLLBACK_NOT_POSSIBLE", "rollback");
    assertThat(err.toString()).contains("has not been upgraded");
    assertThat(run("upgrade", "1.1.0")).as(err::toString).isZero();
    clock.now = clock.now.plus(Duration.ofHours(5));

    refused(2, "CONFIRMATION_REQUIRED", "rollback");
    assertThat(out.toString())
        .contains("Previous release 1.0.0", "backup 00000001 of 2026-12-12T10:00:00Z (5 h old)")
        .contains("will be lost");
    String target = Files.readString(env());
    set("BACKUP_TARGET", "/mnt/other");
    String made = backups.remove(0);
    refused(2, "ROLLBACK_NOT_POSSIBLE", "rollback", "--yes");
    assertThat(err.toString()).contains("is at /mnt/backup", "/mnt/other");
    Files.writeString(env(), target);
    refused(2, "ROLLBACK_NOT_POSSIBLE", "rollback", "--yes");
    assertThat(err.toString()).contains("no longer exists at /mnt/backup");
    backups.add(made);
    docker.pullFailure =
        new DockerHost.DockerException(
            DockerHost.DockerException.Kind.REGISTRY_UNREACHABLE, "no route");
    refused(4, "REGISTRY_UNREACHABLE", "rollback", "--yes");
    docker.pullFailure =
        new DockerHost.DockerException(
            DockerHost.DockerException.Kind.NOT_FOUND, "manifest unknown");
    refused(4, "IMAGE_NOT_FOUND", "rollback", "--yes");
    assertThat(err.toString())
        .contains(release("1.0.0"), "off-deploy rollback --yes")
        .doesNotContain("Check the version");
    docker.present.add(release("1.0.0")); // still on the host: no registry needed

    assertThat(run("rollback", "--yes", "--timeout", "3m")).as(err::toString).isZero();

    assertThat(handovers).isEqualTo(1);
    List<Integer> order =
        Stream.of(
                "backup-service fetch",
                "down --remove-orphans",
                "backup-service files",
                "volume rm",
                "backup-service databases",
                "ofc-migrate",
                "up --detach --remove-orphans")
            .map(commands::index)
            .toList();
    assertThat(order).isSorted().doesNotContain(-1);
    assertThat(line()).isEqualTo("1.0.0");
    assertThat(env()).content().contains(release("1.0.0"));
    assertThat(out.toString())
        .contains("Restored the backup 00000001", "The stack is ready.", "Rolled back from 1.1.0")
        .doesNotContain("Next: run");
    assertThat(folder().resolve("secrets/.restore")).doesNotExist();
    refused(2, "ROLLBACK_NOT_POSSIBLE", "rollback", "--yes");
    assertThat(err.toString()).contains("already rolled back to 1.0.0");
    assertThat(run("up")).as(err::toString).isZero();
  }

  // AC-18

  @Test
  void aFolderThePreviousReleaseCannotReadIsReportedBeforeAnythingStops() throws Exception {
    assertThat(run("upgrade", "1.1.0")).as(err::toString).isZero();
    Files.writeString(env(), Files.readString(env()) + "NEW_SETTING=1\n");
    refused(2, "SETTING_UNKNOWN", "rollback", "--yes");
    assertThat(err.toString()).contains("NEW_SETTING", "remove the line", "1.0.0 refuses");
    assertThat(state()).isEqualTo(ReleaseRecord.State.DONE);
  }

  // EC-7

  @Test
  void anInterruptedRollbackIsFinishedByRunningItAgain() throws Exception {
    assertThat(run("upgrade", "1.1.0")).as(err::toString).isZero();
    failing.put(
        "backup-service databases",
        new ProcessRunner.Result(
            1, "{\"result\":\"failed\",\"step\":\"loading ofc\",\"cause\":\"no\"}", ""));
    assertThat(run("rollback", "--yes")).isEqualTo(1);
    assertThat(err.toString())
        .contains("ERROR RESTORE_FAILED", "run off-deploy rollback --yes again");
    failing.clear();
    for (String release : List.of("1.1.0", "1.0.0")) {
      set("OFF_DEPLOY_IMAGE", release(release));
      for (List<String> command :
          List.of(
              List.of("up"),
              List.of("upgrade"),
              List.of("backup"),
              List.of("restore", "latest", "--yes"))) {
        refused(2, "ROLLBACK_INCOMPLETE", command.toArray(String[]::new));
        assertThat(err.toString()).contains("off-deploy rollback --yes");
      }
    }
    assertThat(run("rollback", "--yes")).as(err::toString).isZero();
    assertThat(line()).isEqualTo("1.0.0");
    assertThat(state()).isEqualTo(ReleaseRecord.State.ROLLED_BACK);
    assertThat(folder().resolve("secrets/.restore-incomplete")).doesNotExist();
  }

  // AC-17

  @Test
  void theLastBackupStaysProtectedUntilTheNextUpgradeHasSucceeded() throws Exception {
    assertThat(run("upgrade", "1.1.0")).as(err::toString).isZero();
    clock.now = clock.now.plus(Duration.ofDays(1));
    failing.put("ofc-migrate", failure("no"));
    assertThat(run("upgrade", "1.2.0")).isEqualTo(1);
    assertThat(ReleaseRecord.read(folder()).protectedBackups(clock.now))
        .containsExactlyInAnyOrder("00000001", "00000002");
    failing.clear();
    assertThat(run("upgrade")).as(err::toString).isZero();
    assertThat(ReleaseRecord.read(folder()).protectedBackups(clock.now))
        .containsExactly("00000002");
    assertThat(ReleaseRecord.read(folder()).protectedBackups(clock.now.plus(Duration.ofDays(30))))
        .isEmpty();
  }

  // EC-1

  @Test
  void aStoppedStackStartsOnlyItsDatabaseForTheBackup() throws Exception {
    assertThat(run("down")).isZero();
    active = "";
    assertThat(run("upgrade", "1.1.0")).as(err::toString).isZero();
    int database = commands.index("--wait-timeout 300 postgres");
    assertThat(commands.lines().get(database)).contains("compose.database.yml");
    assertThat(database).isLessThan(commands.index("backup-service once"));
    assertThat(commands.lines().get(commands.index("backup-service once")))
        .doesNotContain("compose.database.yml");
    assertThat(commands.index("backup-service once"))
        .isLessThan(commands.index("rm --stop --force postgres"));
    assertThat(active).isEqualTo(ALL);

    active = "";
    failing.put("--wait-timeout 300 postgres", failure("no"));
    refused(1, "BACKUP_FAILED", "upgrade", "1.2.0");
    assertThat(ran("rm --stop --force postgres")).isTrue();
  }

  // EC-11 and stacks without a record

  @Test
  void aNewStackIsNoUpgradeAndContainersNameAReleaseWithoutARecord() throws Exception {
    Files.delete(folder().resolve("secrets/.release.json"));
    set("OFF_DEPLOY_IMAGE", release("1.1.0"));
    refused(2, "STACK_NEVER_RAN", "upgrade");
    docker.images.put(
        "stack",
        Map.of(
            "token-server",
            release("1.0.0"),
            "ofe",
            "ghcr.io/open-fitness-framework/off-engine:0.3.0@" + digest("1.0.0"),
            "postgres",
            "postgres:18"));
    docker.serviceEnvironments.put("stack/token-server", Map.of("APP_VERSION", "1.0.0"));
    refused(2, "RELEASE_CHANGED", "up");
    assertThat(run("upgrade")).as(err::toString).isZero();
    assertThat(out.toString()).contains("1.0.0 (OFE 0.3.0, OFC unknown");

    Files.delete(folder().resolve("secrets/.release.json"));
    docker.images.clear();
    set("OFF_DEPLOY_IMAGE", release("1.2.0"));
    assertThat(run("up")).as(err::toString).isZero();
    assertThat(ran("backup-service once")).isFalse();
    assertThat(run("upgrade")).isZero();
    assertThat(out.toString()).contains("on the release 1.2.0");

    Files.writeString(folder().resolve("secrets/.release.json"), "{");
    for (String command : List.of("up", "upgrade", "rollback", "backup")) {
      refused(2, "RELEASE_RECORD_INVALID", command);
    }
  }

  @Test
  void aReleaseThatCannotBeStartedIsReported() throws Exception {
    dockerRunFails = true;
    refused(4, "DOCKER_FAILED", "upgrade", "1.1.0");
    assertThat(err.toString()).contains("Run off-deploy upgrade again");
  }
}
