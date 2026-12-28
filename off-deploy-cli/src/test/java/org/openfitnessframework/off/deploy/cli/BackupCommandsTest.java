package org.openfitnessframework.off.deploy.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.deploy.cli.folder.FakeDocker;
import org.openfitnessframework.off.deploy.cli.folder.FakeOwners;
import org.openfitnessframework.off.deploy.cli.folder.FileOwners;
import org.openfitnessframework.off.deploy.cli.folder.ProcessRunner;
import org.openfitnessframework.off.deploy.cli.folder.Registry;
import org.openfitnessframework.off.deploy.cli.folder.TestTools;
import org.openfitnessframework.off.deploy.cli.stack.ServiceProbe;
import org.openfitnessframework.off.deploy.cli.stack.StackTools;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * backup, backup list, restore and what check, up and status say about backups; Docker is faked.
 */
class BackupCommandsTest {

  private static final ProcessRunner.Result OK = new ProcessRunner.Result(0, "", "");
  private static final String S3 = "s3:https://s3.example.org/bucket/off";

  @TempDir Path temp;

  private final FakeDocker docker = new FakeDocker();
  private final FakeOwners owners = new FakeOwners();
  private final Map<String, String> environment = new HashMap<>(Map.of("APP_VERSION", "1.2.0"));
  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();
  private final StackCommandsTest.FakeCommands commands = new StackCommandsTest.FakeCommands();
  private final StackCommandsTest.MutableClock clock = new StackCommandsTest.MutableClock();
  private final Map<String, String> steps = new HashMap<>();
  private final Map<String, String> fetched = new HashMap<>();
  private byte[] in = new byte[0];
  private String active = "";
  private String states = "";
  private String stateFiles = "";
  private @Nullable String failing;

  private int run(String... args) {
    out.getBuffer().setLength(0);
    err.getBuffer().setLength(0);
    commands.calls.clear();
    commands.environments.clear();
    commands.responder = this::answer;
    StackTools stack =
        new StackTools(
            commands,
            (uri, bearer, timeout) ->
                new ServiceProbe.Response(200, "{\"status\":\"up\",\"checks\":{}}"),
            new ByteArrayInputStream(in),
            false,
            "cli-container",
            millis -> clock.now = clock.now.plusMillis(millis));
    CliContext context =
        new CliContext(
            environment,
            new PrintWriter(out, true),
            new PrintWriter(err, true),
            TestTools.random("backup-commands"),
            0,
            server -> {
              throw new AssertionError("not expected to serve");
            },
            TestTools.of(Registry.load(), docker, owners, () -> OptionalInt.of(1)),
            clock,
            stack);
    return Main.run(context, args);
  }

  private ProcessRunner.Result answer(String line) {
    if (failing != null && line.contains(failing)) {
      return new ProcessRunner.Result(1, "", " Container x  Creating\nError: it broke\n");
    }
    if (line.startsWith("docker ps ") && line.contains("compose.service\"")) {
      return new ProcessRunner.Result(0, active, "");
    }
    if (line.endsWith("ps --all --format json")) {
      return new ProcessRunner.Result(0, states, "");
    }
    if (line.endsWith("exec -T backup cat /backup/state/state.json /backup/state/next.json")) {
      return new ProcessRunner.Result(0, stateFiles, "");
    }
    int step = line.indexOf(" backup backup-service ");
    if (step >= 0) {
      String name = line.substring(step + " backup backup-service ".length()).split(" ", -1)[0];
      if (name.equals("fetch")) {
        fetch();
      }
      String json = steps.getOrDefault(name, "{\"result\":\"ok\",\"free\":9000000000}");
      return new ProcessRunner.Result(
          json.contains("\"ok\"") ? 0 : 1, json + "\n", " Container run  Started\n");
    }
    return OK;
  }

  /** What the container writes to secrets/.restore. */
  private void fetch() {
    try {
      for (Map.Entry<String, String> file : fetched.entrySet()) {
        Path path = folder().resolve("secrets/.restore").resolve(file.getKey());
        Files.createDirectories(path.getParent());
        Files.writeString(path, file.getValue());
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-r-----"));
        owners.setOwner(path, new FileOwners.Owner(1234, 1235));
      }
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private Path folder() {
    return temp.resolve("stack");
  }

  private void setup(String... more) {
    List<String> args =
        new ArrayList<>(
            List.of(
                "setup",
                "--image",
                FakeDocker.REPOSITORY + ":1.0.0",
                "--dir",
                folder().toString()));
    args.addAll(List.of(more));
    assertThat(run(args.toArray(String[]::new))).as(err.toString()).isZero();
    environment.put("OFF_DEPLOY_DIR", folder().toString());
  }

  private void set(String name, String value) throws IOException {
    Path env = folder().resolve(".env");
    String text = Files.readString(env);
    Files.writeString(env, text.replaceAll("(?m)^" + name + "=.*$", name + "=" + value));
  }

  private void secret(String name, String value) {
    in = value.getBytes(StandardCharsets.UTF_8);
    assertThat(run("secret", "set", name)).as(err::toString).isZero();
  }

  /** A folder with a target on the host and the password. */
  private void withTarget() throws IOException {
    setup();
    set("BACKUP_TARGET", "/mnt/backup");
    secret("backup-password", "test-password");
  }

  private static String backup(String id, String time, String release, boolean secrets) {
    return "{\"id\":\"%s\",\"run\":\"run-%s\",\"time\":\"%s\",\"release\":\"%s\",\"secrets\":%s,\"blobStore\":\"file\",\"files\":1200000000,\"dumps\":1000000}"
        .formatted(id, id, time, release, secrets);
  }

  private void backups(String... backups) {
    steps.put("list", "{\"result\":\"ok\",\"backups\":[" + String.join(",", backups) + "]}");
  }

  // AC-1, AC-2

  @Test
  void theSettingsAreAddedToNewAndExistingFolders() throws Exception {
    setup();
    String[] defaults = {
      "BACKUP_TARGET=\n",
      "BACKUP_TIME=03:00\n",
      "BACKUP_KEEP_DAILY=7\n",
      "BACKUP_KEEP_WEEKLY=4\n",
      "BACKUP_KEEP_MONTHLY=12\n",
      "BACKUP_SECRETS=off\n",
      "BACKUP_MEMORY=512M\n",
      "BACKUP_S3_ACCESS_KEY_ID=\n"
    };
    assertThat(folder().resolve(".env")).content().contains(defaults);

    Path env = folder().resolve(".env");
    Files.writeString(env, Files.readString(env).replaceAll("(?m)^BACKUP_.*\n", ""));
    assertThat(run("check")).as("their defaults apply (PROJ-11, AC-19)").isZero();
    assertThat(run("setup")).isZero();
    assertThat(env).content().contains(defaults);
    assertThat(run("check")).isZero();
  }

  @Test
  void withoutATargetOnlyDomainModeWarns() throws Exception {
    setup();
    states = "{\"Service\":\"ofe\",\"State\":\"running\"}";
    assertThat(run("check")).isZero();
    assertThat(out.toString() + err).doesNotContain("BACKUP_");
    assertThat(run("status")).isZero();
    assertThat(out.toString() + err).doesNotContain("backup", "BACKUP_");
    assertThat(run("backup")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR BACKUP_OFF: BACKUP_TARGET is empty");
    assertThat(run("backup", "list")).isEqualTo(2);
    assertThat(run("config")).isZero();
    assertThat(commands.lines().get(0)).doesNotContain("compose.backup");

    set("MODE", "domain");
    set("DOMAIN", "example.org");
    assertThat(run("check")).isZero();
    assertThat(err.toString()).contains("WARNING BACKUP_OFF: nothing is backed up");
    assertThat(run("status", "--json")).isZero();
    assertThat(err.toString()).contains("WARNING BACKUP_OFF", "BACKUP_TARGET");
    assertThat(JsonMapper.builder().build().readTree(out.toString()).has("backup")).isFalse();
  }

  // AC-3

  @Test
  void aTargetIsAFolderOrAnS3AddressOverHttps() throws Exception {
    setup();
    for (String wrong :
        List.of(
            "backups",
            "/",
            "/mnt/../etc",
            "/mnt/a,b",
            "sftp:user@host:/backup",
            "s3:http://s3.example.org/bucket",
            "s3:https://s3.example.org",
            "https://s3.example.org/bucket")) {
      set("BACKUP_TARGET", wrong);
      assertThat(run("check")).as(wrong).isEqualTo(2);
      assertThat(err.toString())
          .as(wrong)
          .contains("SETTING_INVALID: BACKUP_TARGET is " + wrong, "/mnt/backup", "s3:https://");
      assertThat(run("backup")).isEqualTo(2);
    }
    set("BACKUP_TARGET", "/mnt/my backups/off");
    assertThat(run("check")).isEqualTo(2);
    assertThat(err.toString())
        .contains("secrets/backup-password", "off-deploy secret set backup-password")
        .doesNotContain("backup-s3-secret-key", "SETTING_");
    secret("backup-password", "test-password");
    assertThat(run("check")).as(err::toString).isZero();

    set("BACKUP_TARGET", S3);
    assertThat(run("check")).isEqualTo(2);
    assertThat(err.toString())
        .contains(
            "SETTING_MISSING: an S3 address in BACKUP_TARGET needs BACKUP_S3_ACCESS_KEY_ID",
            "off-deploy secret set backup-s3-secret-key");
    assertThat(run("backup", "list")).isEqualTo(2);
    assertThat(err.toString()).contains("BACKUP_S3_ACCESS_KEY_ID", "backup-s3-secret-key");
    set("BACKUP_S3_ACCESS_KEY_ID", "test-id");
    secret("backup-s3-secret-key", "test-key");
    assertThat(run("check")).as(err::toString).isZero();

    for (String[] wrong :
        new String[][] {
          {"BACKUP_TIME", "3:00"},
          {"BACKUP_KEEP_DAILY", "-1"},
          {"BACKUP_SECRETS", "yes"},
          {"BACKUP_MEMORY", "128M"}
        }) {
      String before = Files.readString(folder().resolve(".env"));
      set(wrong[0], wrong[1]);
      assertThat(run("check")).isEqualTo(2);
      assertThat(err.toString()).contains("SETTING_INVALID: " + wrong[0]);
      Files.writeString(folder().resolve(".env"), before);
    }
  }

  // AC-5, AC-10, AC-13, EC-1, EC-5

  @Test
  void backupRunsOneStepInAContainerOfTheServiceAndPrintsTheResult() throws Exception {
    withTarget();
    active = "ofe\npostgres\n";
    steps.put(
        "once",
        "{\"result\":\"ok\",\"backup\":"
            + backup("1a2b3c4d", "2026-12-12T09:59:00Z", "1.2.0", false)
            + "}");

    assertThat(run("backup")).as(err::toString).isZero();

    assertThat(out.toString())
        .isEqualTo(
            "Backup 1a2b3c4d of 2026-12-12T09:59:00Z: 1.2 GB, secrets not included."
                + System.lineSeparator());
    String line = commands.lines().get(commands.index("backup-service"));
    assertThat(line)
        .contains("compose.backup.yml", "compose.backup-folder.yml")
        .doesNotContain("compose.restore.yml")
        .endsWith("run --rm -T --no-deps backup backup-service once");
    assertThat(commands.lines()).noneMatch(l -> l.contains(" stop ") || l.contains(" up "));
    assertThat(commands.calls.toString() + commands.environments).doesNotContain("test-password");

    steps.put(
        "once", "{\"result\":\"failed\",\"step\":\"the database ofc\",\"cause\":\"refused\"}");
    assertThat(run("backup")).isEqualTo(1);
    assertThat(err.toString())
        .contains(
            "ERROR BACKUP_FAILED: the backup to /mnt/backup failed at the step \"the database"
                + " ofc\": refused");
    steps.put("once", "{\"result\":\"busy\"}");
    assertThat(run("backup")).isEqualTo(1);
    assertThat(err.toString()).contains("ERROR BACKUP_RUNNING");
    steps.put(
        "once",
        "{\"result\":\"ok\",\"warning\":\"prune: locked\",\"backup\":"
            + backup("1a2b3c4d", "2026-12-12T09:59:00Z", "1.2.0", true)
            + "}");
    assertThat(run("backup")).isZero();
    assertThat(err.toString()).contains("WARNING BACKUP_RETENTION_FAILED");
    assertThat(out.toString()).contains("secrets included");

    failing = "backup-service once";
    assertThat(run("backup")).isEqualTo(1);
    assertThat(err.toString()).contains("starting the backup's container\": Error: it broke");
    failing = null;
    active = "";
    assertThat(run("backup")).isEqualTo(1);
    assertThat(err.toString()).contains("ERROR STACK_NOT_RUNNING");
  }

  @Test
  void aMissingFolderOnTheHostIsNamedAndUpStartsWithoutTheBackupService() throws Exception {
    withTarget();
    failing = "type=bind,source=/mnt/backup,target=/target,readonly";
    states =
        """
        {"Service":"proxy","State":"running"}
        {"Service":"postgres","State":"running"}
        {"Service":"runner","State":"running"}
        {"Service":"token-refresh","State":"running"}
        """;

    assertThat(run("up")).as(err::toString).isZero();

    assertThat(err.toString()).contains("WARNING BACKUP_TARGET_MISSING: the folder /mnt/backup");
    assertThat(commands.lines().get(commands.index("up --detach --remove-orphans")))
        .doesNotContain("compose.backup");
    failing = null;
    assertThat(run("up")).as(err::toString).isZero();
    assertThat(err.toString()).doesNotContain("BACKUP_TARGET_MISSING");
    assertThat(commands.lines().get(commands.index("up --detach --remove-orphans")))
        .contains("compose.backup.yml", "compose.backup-folder.yml");
  }

  // AC-12

  @Test
  void listPrintsTheBackupsAsATableAndAsJson() throws Exception {
    withTarget();
    backups(
        backup("22222222", "2026-12-12T03:00:00Z", "1.2.0", true),
        backup("11111111", "2026-12-11T03:00:00Z", "1.1.0", false));

    assertThat(run("backup", "list")).as(err::toString).isZero();
    assertThat(out.toString().lines().map(l -> l.replaceAll(" +", " ")))
        .containsExactly(
            "ID TIME RELEASE SIZE SECRETS",
            "22222222 2026-12-12T03:00:00Z 1.2.0 1.2 GB included",
            "11111111 2026-12-11T03:00:00Z 1.1.0 1.2 GB not included");

    assertThat(run("backup", "list", "--json")).isZero();
    JsonNode json = JsonMapper.builder().build().readTree(out.toString());
    assertThat(json.path("backups")).hasSize(2);
    assertThat(json.path("backups").get(0).toString())
        .isEqualTo(
            "{\"id\":\"22222222\",\"time\":\"2026-12-12T03:00:00Z\",\"release\":\"1.2.0\",\"sizeBytes\":1201000000,\"secretsIncluded\":true}");

    backups();
    assertThat(run("backup", "list")).isZero();
    assertThat(out.toString()).contains("There are no backups of this stack at /mnt/backup");
    steps.put(
        "list", "{\"result\":\"failed\",\"step\":\"opening the target\",\"cause\":\"no route\"}");
    assertThat(run("backup", "list")).isEqualTo(4);
    assertThat(err.toString())
        .contains("ERROR BACKUP_TARGET_UNREACHABLE", "opening the target: no route");
  }

  // AC-11

  private void state(String content) {
    states = "{\"Service\":\"backup\",\"State\":\"running\"}";
    stateFiles = content + "\n{\"next\":\"2026-12-13T03:00:00Z\"}\n";
  }

  @Test
  void statusShowsTheLastAndTheNextBackup() throws Exception {
    withTarget();
    assertThat(run("status")).isZero();
    assertThat(out.toString())
        .containsPattern("backup +\\(service\\) +degraded .*the backup service does not run");

    String success =
        "\"success\":{\"target\":\"/mnt/backup\",\"id\":\"11111111\",\"time\":\"%s\",\"finished\":\"%s\"}";
    state("{" + success.formatted("2026-12-12T03:00:00Z", "2026-12-12T03:01:00Z") + "}");
    assertThat(run("status")).isZero();
    assertThat(out.toString())
        .containsPattern(
            "backup +\\(service\\) +up +last backup 2026-12-12T03:00:00Z, next 2026-12-13T03:00:00Z");

    state("{" + success.formatted("2026-12-10T21:00:00Z", "2026-12-10T21:01:00Z") + "}");
    assertThat(run("status", "--json")).isZero();
    JsonNode backup = JsonMapper.builder().build().readTree(out.toString()).path("backup");
    assertThat(backup.path("status").asString("")).isEqualTo("degraded");
    assertThat(backup.path("lastBackup").asString("")).isEqualTo("2026-12-10T21:00:00Z");
    assertThat(backup.path("nextBackup").asString("")).isEqualTo("2026-12-13T03:00:00Z");
    assertThat(backup.path("reason").asString("")).contains("older than 36 h");

    state(
        "{\"attempt\":{\"started\":\"2026-12-12T09:00:00Z\",\"finished\":\"2026-12-12T09:00:30Z\","
            + "\"step\":\"opening the target\",\"cause\":\"no route\"},"
            + success.formatted("2026-12-12T03:00:00Z", "2026-12-12T03:01:00Z")
            + "}");
    assertThat(run("status")).isZero();
    assertThat(out.toString())
        .containsPattern("backup +\\(service\\) +degraded")
        .contains("last backup 2026-12-12T03:00:00Z", "failed at the step \"opening the target\"");
  }

  // AC-14, AC-15, AC-20, AC-21

  @Test
  void aRestoreIsRefusedBeforeItChangesAnything() throws Exception {
    withTarget();
    backups(
        backup("33333333", "2026-12-12T03:00:00Z", "1.3.0", true),
        backup("22222222", "2026-12-10T03:00:00Z", "1.2.0", true));
    byte[] env = Files.readAllBytes(folder().resolve(".env"));

    active = "ofe\npostgres";
    assertThat(run("restore", "latest", "--yes")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR STACK_RUNNING", "ofe, postgres", "off-deploy down");
    active = "";

    assertThat(run("restore", "latest", "--yes")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR BACKUP_NEWER_RELEASE", "1.3.0", "1.2.0");

    assertThat(run("restore", "22222222")).isEqualTo(2);
    assertThat(out.toString())
        .contains("Backup 22222222 of 2026-12-10T03:00:00Z (2 days old)", "off-deploy 1.2.0")
        .contains("newer than this backup will be lost", "legally deleted");
    assertThat(err.toString())
        .contains("ERROR CONFIRMATION_REQUIRED", "off-deploy restore 22222222 --yes");

    assertThat(run("restore", "44444444", "--yes")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR BACKUP_NOT_FOUND: there is no backup 44444444");

    set("OFC_BLOB_STORE", "s3");
    assertThat(run("restore", "22222222", "--yes")).isEqualTo(2);
    assertThat(err.toString())
        .contains("ERROR BLOB_STORE_DIFFERS", "OFC_BLOB_STORE=file", "OFC_BLOB_STORE=s3");
    set("OFC_BLOB_STORE", "file");

    failing = "docker ps ";
    assertThat(run("restore", "22222222", "--yes")).isEqualTo(4);
    failing = null;

    assertThat(commands.lines()).noneMatch(l -> l.contains("backup-service fetch"));
    assertThat(folder().resolve(".env")).hasBinaryContent(env);
    assertThat(folder().resolve("secrets/.restore-incomplete")).doesNotExist();
  }

  // AC-19, EC-12

  @Test
  void aRestoreWithAnotherKeyOrTooLittleDiskChangesNothing() throws Exception {
    withTarget();
    backups(backup("22222222", "2026-12-10T03:00:00Z", "1.2.0", false));
    fetched.put(".env", "STACK_NAME=stack\n");
    fetched.put(
        "ofe-issuer.yaml",
        "issuer: \"https://ofe.localhost/\"\nkid: \"https://ofe.localhost/#key-20260101-abcd\"\n");

    assertThat(run("restore", "latest", "--yes")).isEqualTo(2);
    assertThat(err.toString())
        .contains(
            "ERROR ISSUER_KEY_CHANGED",
            "https://ofe.localhost/#key-20261212-",
            "https://ofe.localhost/#key-20260101-abcd");

    fetched.remove("ofe-issuer.yaml");
    steps.put("fetch", "{\"result\":\"ok\",\"free\":1000000000,\"replaced\":500000000}");
    assertThat(run("restore", "latest", "--yes")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR DISK_FULL", "1.7 GB", "1.5 GB");

    assertThat(commands.lines()).noneMatch(l -> l.contains("backup-service files"));
    assertThat(folder().resolve("secrets/.restore")).doesNotExist();
    assertThat(folder().resolve("secrets/.restore-incomplete")).doesNotExist();
    assertThat(folder().resolve("ofe-issuer.yaml")).doesNotExist();
  }

  // AC-16, AC-18

  @Test
  void aRestoreReplacesTheDataAndWritesOnlyMissingFiles() throws Exception {
    withTarget();
    backups(backup("22222222", "2026-12-10T03:00:00Z", "1.2.0", true));
    set("OPERATOR_NAME", "Kept");
    Path env = folder().resolve(".env");
    Files.writeString(env, Files.readString(env).replaceAll("(?m)^OFC_MEMORY=.*\n", ""));
    Files.createDirectories(folder().resolve("packs"));
    Files.writeString(folder().resolve("packs/applied.yaml"), "packs: []\n");
    byte[] accounts = Files.readAllBytes(folder().resolve("accounts.yaml"));
    byte[] key = Files.readAllBytes(folder().resolve("secrets/ofe-signing-key"));
    Files.delete(folder().resolve("secrets/ova-health-token"));
    fetched.put(
        ".env", "OFF_DEPLOY_IMAGE=other\nOPERATOR_NAME=Backup\nOFC_MEMORY=768M\nNOT_A_SETTING=1\n");
    fetched.put("accounts.yaml", "accounts: [] # older\n");
    fetched.put("compose.override.yml", "services: {}\n");
    fetched.put("secrets/ofe-signing-key", "another");
    fetched.put("secrets/ova-health-token", "test-health-token");
    fetched.put("secrets/backup-password", "never");

    assertThat(run("restore", "latest", "--yes")).as(err::toString).isZero();

    assertThat(commands.index("backup-service files"))
        .isGreaterThan(commands.index("pull --quiet"))
        .isLessThan(commands.index("volume rm"));
    assertThat(commands.index("volume rm")).isLessThan(commands.index("--wait-timeout"));
    assertThat(commands.index("--wait-timeout"))
        .isLessThan(commands.index("backup-service databases"));
    assertThat(commands.lines().get(commands.lines().size() - 1)).endsWith("down --remove-orphans");
    assertThat(commands.lines().get(commands.index("backup-service files")))
        .contains("compose.restore.yml");
    assertThat(commands.lines().get(commands.index("backup-service list")))
        .doesNotContain("compose.restore.yml");

    assertThat(env)
        .content()
        .contains("OPERATOR_NAME=Kept\n", "# Added by off-deploy restore.", "OFC_MEMORY=768M\n")
        .contains(FakeDocker.RELEASE)
        .doesNotContain("NOT_A_SETTING", "OPERATOR_NAME=Backup");
    assertThat(folder().resolve("accounts.yaml")).hasBinaryContent(accounts);
    assertThat(folder().resolve("accounts.yaml.restored")).hasContent("accounts: [] # older\n");
    Path override = folder().resolve("compose.override.yml");
    assertThat(override).hasContent("services: {}\n");
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(override)))
        .isEqualTo("rw-r-----");
    assertThat(owners.owner(override)).isEqualTo(new FileOwners.Owner(1234, 1235));
    assertThat(folder().resolve("secrets/ova-health-token")).hasContent("test-health-token");
    assertThat(folder().resolve("secrets/ofe-signing-key")).hasBinaryContent(key);
    assertThat(folder().resolve("secrets/ofe-signing-key.restored")).doesNotExist();
    assertThat(folder().resolve("secrets/backup-password")).hasContent("test-password");
    assertThat(folder().resolve("secrets/.restore")).doesNotExist();
    assertThat(folder().resolve("secrets/.restore-incomplete")).doesNotExist();
    assertThat(folder().resolve("packs/applied.yaml")).doesNotExist();
    assertThat(out.toString())
        .contains(
            "Restored compose.override.yml.",
            "Restored secrets/ova-health-token.",
            "the backup's is accounts.yaml.restored",
            "Kept secrets/ofe-signing-key, which differs",
            "Added to .env from the backup: OFC_MEMORY.",
            "differ from the backup's: OPERATOR_NAME.",
            "legally deleted",
            "Next: run off-deploy setup")
        .doesNotContain("another", "test-health-token", "OFF_DEPLOY_IMAGE");
  }

  // AC-20, EC-2

  @Test
  void anUnfinishedRestoreBlocksUpAndBackupUntilARestoreFinishes() throws Exception {
    withTarget();
    backups(backup("22222222", "2026-12-10T03:00:00Z", "1.2.0", true));
    steps.put(
        "files",
        "{\"result\":\"failed\",\"step\":\"replacing the OFC's files\",\"cause\":\"no space\"}");

    assertThat(run("restore", "latest", "--yes")).isEqualTo(1);
    assertThat(err.toString())
        .contains("ERROR RESTORE_FAILED", "\"replacing the OFC's files\": no space");

    active = "postgres"; // left by the interrupted restore
    for (String command : List.of("up", "backup")) {
      assertThat(run(command)).isEqualTo(2);
      assertThat(err.toString())
          .contains("ERROR RESTORE_INCOMPLETE", "off-deploy restore 22222222 --yes");
    }
    assertThat(commands.lines()).noneMatch(l -> l.contains("--detach"));

    steps.remove("files");
    assertThat(run("restore", "22222222", "--yes")).as(err::toString).isZero();
    assertThat(commands.index("down --remove-orphans"))
        .isLessThan(commands.index("backup-service fetch"));
    assertThat(run("check")).as(err::toString).isZero();

    for (String part : List.of("--wait-timeout 300 postgres", "down --remove-orphans")) {
      failing = part;
      active = "";
      assertThat(run("restore", "22222222", "--yes")).as(part).isIn(1, 4);
      failing = null;
      assertThat(run("up")).isEqualTo(2);
      assertThat(run("restore", "22222222", "--yes")).as(err::toString).isZero();
    }
    failing = "pull --quiet";
    assertThat(run("restore", "22222222", "--yes")).isEqualTo(4);
    assertThat(folder().resolve("secrets/.restore-incomplete")).doesNotExist();
  }

  // AC-17, EC-8

  @Test
  void aNewHostNeedsOnlyAFewSettingsAndTheBackupsCredentials() throws Exception {
    Files.createDirectory(folder());
    environment.put("OFF_DEPLOY_DIR", folder().toString());
    Files.writeString(
        folder().resolve(".env"),
        "OFF_DEPLOY_IMAGE="
            + FakeDocker.RELEASE
            + "\nSTACK_NAME=stack\nBACKUP_TARGET="
            + S3
            + "\nBACKUP_S3_ACCESS_KEY_ID=test-id\n");
    secret("backup-password", "test-password");
    assertThat(owners.owner(folder().resolve("secrets")).toString()).isEqualTo("10001:10001");
    secret("backup-s3-secret-key", "test-key");
    backups(backup("22222222", "2026-12-10T03:00:00Z", "1.2.0", false));
    fetched.put(".env", "STACK_NAME=stack\nMODE=local\nHTTP_PORT=18080\nHTTPS_PORT=18443\n");
    fetched.put(
        "ofe-issuer.yaml",
        "issuer: \"https://ofe.localhost:18443/\"\nkid: \"https://ofe.localhost:18443/#key-1\"\n");

    assertThat(run("restore", "latest", "--yes")).as(err::toString).isZero();

    assertThat(out.toString()).contains("secrets/ofe-signing-key is missing");
    assertThat(folder().resolve(".env"))
        .content()
        .contains("HTTP_PORT=18080\n", "HTTPS_PORT=18443\n");
    assertThat(folder().resolve("secrets/postgres-password")).isNotEmptyFile();
    assertThat(folder().resolve("secrets/ofc-db-password")).isNotEmptyFile();
    assertThat(run("setup")).isEqualTo(2);
    assertThat(err.toString()).contains("ISSUER_KEY_MISSING");
  }

  @Test
  void theServicesCommandIsHidden() {
    assertThat(run("--help")).isZero();
    assertThat(out.toString()).contains("backup", "restore").doesNotContain("backup-service");
    assertThat(clock.now).isEqualTo(Instant.parse("2026-12-12T10:00:00Z"));
  }
}
