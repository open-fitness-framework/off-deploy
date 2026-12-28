package org.openfitnessframework.off.deploy.cli.backup;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.Closeable;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.deploy.cli.folder.FakeOwners;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What runs in the backup service's containers, with restic and PostgreSQL faked. */
class BackupServiceTest {

  private static final String REPORT = "a".repeat(64);
  private static final String UNREPORTED = "b".repeat(64);
  private static final String S3 = "s3:https://s3.example.org/bucket/off";

  @TempDir Path root;

  private final FakePrograms programs = new FakePrograms();
  private final TestClock clock = new TestClock();
  private final Map<String, String> environment = new HashMap<>();
  private final List<Long> sleeps = new ArrayList<>();
  private Instant stopAt = Instant.MAX;

  /** A clock that sleeping moves forward. */
  private static final class TestClock extends Clock {
    Instant now = Instant.parse("2026-12-28T10:00:00Z");

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  @BeforeEach
  void volumes() throws IOException {
    write("ofe-data/reports/" + REPORT + ".jws", "report");
    write("ofe-data/publications/" + REPORT + ".json", "{}");
    write("ofe-keys/history.json", "{\"keys\":[]}");
    write("ofc-blobs/sha256/blob", "blob");
    write("deployment/.env", "STACK_NAME=demo\n");
    write("deployment/accounts.yaml", "accounts: []\n");
    write("deployment/secrets/backup-password", "test-password");
    write("deployment/secrets/ofc-db-password", "test:ofc\\password\n");
    write("deployment/secrets/ova-db-password", "test-ova-password");
    write("deployment/secrets/ofe-signing-key", "test-key");
    write("deployment/secrets/.lock", "");
    Files.createDirectories(root.resolve("target"));
    environment.putAll(
        Map.of(
            "OFF_DEPLOY_BACKUP_ROOT", root.toString(),
            "STACK_NAME", "demo",
            "APP_VERSION", "1.2.3",
            "HOSTNAME", "container-1",
            "BACKUP_TARGET", "/mnt/backup"));
  }

  private void write(String name, String text) throws IOException {
    Path file = root.resolve(name);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  private BackupService service(StringWriter out) {
    return new BackupService(
        BackupSettings.of(environment),
        programs,
        clock,
        millis -> {
          sleeps.add(millis);
          clock.now = clock.now.plusMillis(millis);
          if (!clock.now.isBefore(stopAt)) {
            throw new InterruptedException("the container stops");
          }
        },
        new PrintWriter(out, true));
  }

  private JsonNode step(String... arguments) {
    StringWriter out = new StringWriter();
    int code = service(out).run(arguments[0], arguments.length > 1 ? arguments[1] : null);
    JsonNode json = JsonMapper.builder().build().readTree(out.toString());
    assertThat(code).isEqualTo(json.path("result").asString("").equals("ok") ? 0 : 1);
    assertThat(out.toString().strip()).doesNotContain("\n");
    return json;
  }

  private void serveUntil(String end) {
    stopAt = Instant.parse(end);
    assertThat(service(new StringWriter()).run("serve", null)).isZero();
    assertThat(Thread.interrupted()).isTrue();
  }

  private static String line(FakePrograms.Stored snapshot) {
    return String.join(" ", snapshot.paths).replaceAll("\\S*/(?=[^/ ]+)", "");
  }

  // AC-5, AC-6, AC-7

  @Test
  void aBackupReadsTheOfeFirstTheDatabasesNextAndTheOfcsFilesLast() {
    JsonNode result = step("once");

    assertThat(programs.lines()).anyMatch(l -> l.startsWith("restic init"));
    assertThat(programs.parts())
        .containsExactly(
            "part:ofe-reports",
            "part:ofe-data",
            "part:database-ofc",
            "part:database-ova",
            "part:folder",
            "part:ofc-blobs",
            "part:manifest");
    // the OFE's publication records are read a moment after its reports
    assertThat(sleeps).containsExactly(BackupJob.RECORDS_AFTER_REPORTS_MILLIS);
    String data =
        programs.lines().stream()
            .filter(l -> l.contains("part:ofe-data"))
            .findFirst()
            .orElseThrow();
    assertThat(data)
        .contains("--exclude .*.tmp", "--exclude " + root.resolve("ofe-data/reports"))
        .contains(root.resolve("ofe-keys").toString());
    assertThat(line(programs.stored.get(4))).isEqualTo(".env accounts.yaml");
    assertThat(programs.stored.get(6).tags)
        .contains(
            "off-deploy",
            "parts:6",
            "release:1.2.3",
            "secrets:off",
            "blob-store:file",
            "files:400",
            "dumps:200");
    assertThat(programs.lines()).noneMatch(l -> l.contains(" forget "));
    assertThat(result.path("backup").path("id").asString("")).isEqualTo("00000007");
    assertThat(result.path("backup").path("files").asLong()).isEqualTo(400);

    JsonNode listed = step("list");
    assertThat(listed.path("backups")).hasSize(1);
    assertThat(listed.path("backups").get(0)).isEqualTo(result.path("backup"));
  }

  @Test
  void secretsAreIncludedOnlyWhenTurnedOnAndNeverTheBackupsOwn() throws Exception {
    write("deployment/secrets/backup-s3-secret-key", "test-secret-key");
    environment.put("BACKUP_SECRETS", "on");
    environment.put("OFC_BLOB_STORE", "s3");

    JsonNode result = step("once");

    assertThat(result.path("backup").path("secrets").asBoolean(false)).isTrue();
    assertThat(programs.parts()).doesNotContain("part:ofc-blobs");
    assertThat(line(programs.stored.get(4)))
        .isEqualTo(".env accounts.yaml ofc-db-password ofe-signing-key ova-db-password");
  }

  // AC-13

  @Test
  void credentialsReachTheProgramsOnlyAsFiles() throws Exception {
    write("deployment/secrets/backup-s3-secret-key", "test-secret-key\n");
    environment.put("BACKUP_TARGET", S3);
    environment.put("BACKUP_S3_ACCESS_KEY_ID", "test-id");

    assertThat(step("once").path("result").asString("")).isEqualTo("ok");

    String all = programs.lines() + programs.environments.toString();
    assertThat(all)
        .doesNotContain("test-password", "test-secret-key", "password\n", "test-ova-password");
    assertThat(programs.environments.get(0))
        .containsEntry("RESTIC_REPOSITORY", S3)
        .containsEntry(
            "RESTIC_PASSWORD_FILE", root.resolve("deployment/secrets/backup-password").toString());
    Path credentials = root.resolve("run/s3-credentials");
    assertThat(credentials)
        .hasContent(
            """
            [default]
            aws_access_key_id = `test-id`
            aws_secret_access_key = `test-secret-key`
            """);
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(credentials)))
        .isEqualTo("rw-------");
    assertThat(root.resolve("run/pgpass-ofc")).hasContent("*:*:*:*:test\\:ofc\\\\password\n");
  }

  // AC-10, EC-3, EC-5, EC-6, EC-7

  @Test
  void aFailedStepLeavesNoBackupAndNamesTheCause() {
    step("once");
    programs.override =
        line ->
            line.contains("part:database-ova")
                ? new FakePrograms.Answer(
                    1,
                    "subprocess pg_dump: pg_dump: error: connection refused",
                    "{\"message_type\":\"exit_error\",\"message\":\"Fatal: command failed\"}")
                : null;
    clock.now = clock.now.plusSeconds(60);

    JsonNode failed = step("once");

    assertThat(failed.path("result").asString("")).isEqualTo("failed");
    assertThat(failed.path("step").asString("")).isEqualTo("the database ova");
    assertThat(failed.path("cause").asString("")).isEqualTo("pg_dump: error: connection refused");
    assertThat(step("list").path("backups")).hasSize(1);
    BackupState.Content state = new BackupState(root.resolve("state")).read();
    assertThat(java.util.Objects.requireNonNull(state.attempt()).failed()).isTrue();
    assertThat(java.util.Objects.requireNonNull(state.success()).id()).isEqualTo("00000007");
  }

  @Test
  void aVanishedFileIsNoErrorButAnyOtherUnreadFileIs() {
    String vanished =
        "{\"message_type\":\"error\",\"error\":{\"message\":\"lstat x: no such file or"
            + " directory\"},\"item\":\"x\"}";
    programs.override =
        line -> line.contains("part:ofe-data") ? new FakePrograms.Answer(3, vanished) : null;
    assertThat(step("once").path("result").asString("")).isEqualTo("ok");

    programs.override =
        line ->
            line.contains("part:ofe-data")
                ? new FakePrograms.Answer(
                    3,
                    vanished,
                    "{\"message_type\":\"error\",\"error\":{\"message\":\"read y: input/output"
                        + " error\"},\"item\":\"y\"}")
                : null;
    assertThat(step("once").path("cause").asString("")).isEqualTo("read y: input/output error");
  }

  @Test
  void aRepositoryIsCreatedOnlyWhereThereWasNone() throws Exception {
    programs.override =
        line -> line.contains("cat config") ? new FakePrograms.Answer(12, "wrong") : null;
    assertThat(step("once").path("cause").asString(""))
        .startsWith("wrong password: secrets/backup-password");
    programs.override = line -> null;
    assertThat(programs.lines()).noneMatch(l -> l.startsWith("restic init"));

    assertThat(step("once").path("result").asString("")).isEqualTo("ok");
    programs.repository = false; // the disk is not mounted, or was emptied
    assertThat(step("once").path("cause").asString(""))
        .contains("/mnt/backup no longer holds the backups", "Is the disk mounted?");
    assertThat(programs.lines().stream().filter(l -> l.startsWith("restic init"))).hasSize(1);

    environment.put("BACKUP_TARGET", "/mnt/other"); // another target gets a repository of its own
    assertThat(step("once").path("result").asString("")).isEqualTo("ok");

    Files.delete(root.resolve("target"));
    assertThat(step("once").path("cause").asString(""))
        .isEqualTo("the folder /mnt/other does not exist");
    Files.delete(root.resolve("deployment/secrets/backup-password"));
    assertThat(step("list").path("cause").asString(""))
        .isEqualTo("secrets/backup-password is missing");
  }

  @Test
  void anS3StoreIsGivenUpAfterTheTimeLimitWithItsLastAnswer() throws Exception {
    write("deployment/secrets/backup-s3-secret-key", "test-secret-key");
    environment.put("BACKUP_TARGET", S3);
    programs.override =
        line ->
            line.contains("cat config")
                ? new FakePrograms.Answer(
                    Programs.NOT_RUN,
                    "Stat(<config/>) returned error, retrying after 1.2s: Stat: dial tcp: no route")
                : null;
    assertThat(step("once").path("cause").asString("")).isEqualTo("dial tcp: no route");

    programs.override =
        line ->
            line.contains("cat config")
                ? new FakePrograms.Answer(
                    0,
                    "Stat(<config/>) returned error, retrying after 1s: The specified bucket does"
                        + " not exist")
                : null;
    assertThat(step("once").path("result").asString("")).isEqualTo("ok");
    assertThat(programs.lines()).anyMatch(l -> l.startsWith("restic init"));
  }

  // EC-1, EC-2

  @Test
  @SuppressWarnings("try") // the lock is held by the try block
  void twoBackupsNeverRunAtTheSameTime() throws Exception {
    BackupSettings settings = BackupSettings.of(environment);
    try (Closeable lock = BackupJob.lock(settings)) {
      assertThat(lock).isNotNull();
      assertThat(step("once").path("result").asString("")).isEqualTo("busy");
      assertThat(step("files", "run").path("cause").asString(""))
          .isEqualTo("a backup of this stack is running");
    }
    assertThat(programs.calls).isEmpty();
    assertThat(step("once").path("result").asString("")).isEqualTo("ok");
  }

  @Test
  void locksOfThisStacksDeadContainersAreRemoved() {
    step("once");
    programs.locks.put("1".repeat(64), "container-1");
    environment.put("HOSTNAME", "container-2");
    step("once");
    assertThat(programs.locks).isEmpty();

    programs.locks.put("1".repeat(64), "container-1");
    programs.locks.put("2".repeat(64), "another-stacks-container");
    step("once");
    assertThat(programs.locks).hasSize(2);
    assertThat(programs.lines()).contains("restic unlock --quiet");
  }

  // AC-9

  @Test
  void oldBackupsAreRemovedButNeverThoseOfAnotherStackOrARunThatMayGoOn() {
    environment.put("BACKUP_KEEP_DAILY", "1");
    environment.put("BACKUP_KEEP_WEEKLY", "0");
    environment.put("BACKUP_KEEP_MONTHLY", "0");
    step("once");
    programs.add("c".repeat(64), "2026-12-20T03:00:00Z", "other", List.of("off-deploy"), List.of());
    programs.add(
        "d".repeat(64),
        "2026-12-20T03:00:00Z",
        "demo",
        List.of("off-deploy", "run:abandoned", "part:ofe-data"),
        List.of());
    programs.add(
        "e".repeat(64),
        "2026-12-29T09:59:00Z",
        "demo",
        List.of("off-deploy", "run:recent", "part:ofe-data"),
        List.of());
    clock.now = clock.now.plus(Duration.ofDays(1));

    step("once");

    assertThat(programs.stored.stream().map(s -> s.id.substring(0, 1)))
        .contains("c", "e")
        .doesNotContain("d");
    assertThat(programs.stored).hasSize(7 + 2);
    assertThat(step("list").path("backups")).hasSize(1);
    List<String> forgets =
        programs.lines().stream().filter(l -> l.startsWith("restic forget")).toList();
    assertThat(forgets).hasSize(2); // the manifest first, then its parts
    assertThat(forgets.get(0)).endsWith("5m " + "00000007".repeat(8));
    assertThat(programs.lines()).anyMatch(l -> l.startsWith("restic prune"));
  }

  // PROJ-11, AC-17 and EC-2

  @Test
  void theBackupOfAnUpgradeIsKeptFor30DaysAndNamesThePreviousRelease() throws Exception {
    environment.putAll(
        Map.of("BACKUP_KEEP_DAILY", "1", "BACKUP_KEEP_WEEKLY", "0", "BACKUP_KEEP_MONTHLY", "0"));
    environment.put("OFF_DEPLOY_BACKUP_RELEASE", "1.2.2");
    JsonNode made = step("once").path("backup");
    assertThat(made.path("release").asString("")).isEqualTo("1.2.2");
    environment.remove("OFF_DEPLOY_BACKUP_RELEASE");
    String upgrade = made.path("id").asString("");
    write(
        "deployment/secrets/.release.json",
        "{\"keptBackups\":[{\"id\":\"%s\",\"time\":\"%s\",\"target\":\"/mnt/backup\"}]}"
            .formatted(upgrade, made.path("time").asString("")));

    clock.now = clock.now.plus(Duration.ofDays(29));
    step("once");
    clock.now = clock.now.plus(Duration.ofHours(23));
    step("once");
    assertThat(manifests()).hasSize(2).contains(made.path("time").asString(""));

    write("deployment/secrets/.release.json", "{broken");
    assertThat(step("once").path("warning").asString("")).contains("belong to upgrades");
    write(
        "deployment/secrets/.release.json",
        "{\"keptBackups\":[{\"id\":\"%s\",\"time\":\"%s\",\"target\":\"/mnt/backup\"}]}"
            .formatted(upgrade, made.path("time").asString("")));
    clock.now = clock.now.plus(Duration.ofHours(2));
    step("once");
    assertThat(manifests()).hasSize(1).doesNotContain(made.path("time").asString(""));
  }

  @Test
  void aFailedRetentionIsAWarningOfASuccessfulBackup() {
    step("once");
    clock.now = clock.now.plus(Duration.ofDays(1));
    environment.put("BACKUP_KEEP_DAILY", "1");
    environment.put("BACKUP_KEEP_WEEKLY", "0");
    environment.put("BACKUP_KEEP_MONTHLY", "0");
    programs.override =
        line -> line.contains(" prune ") ? new FakePrograms.Answer(11, "Fatal: locked") : null;
    JsonNode result = step("once");
    assertThat(result.path("result").asString("")).isEqualTo("ok");
    assertThat(result.path("warning").asString(""))
        .isEqualTo("freeing the space of old backups: locked");
  }

  // AC-8

  private List<String> manifests() {
    return programs.stored.stream()
        .filter(s -> s.part().equals("part:manifest"))
        .map(s -> s.time)
        .toList();
  }

  @Test
  void theServiceRunsAtOnceAndThenEveryDayAtTheTime() {
    serveUntil("2026-12-30T12:00:00Z");
    assertThat(manifests())
        .containsExactly("2026-12-28T10:00:00Z", "2026-12-29T03:00:00Z", "2026-12-30T03:00:00Z");
    assertThat(root.resolve("state/next.json")).hasContent("{\"next\":\"2026-12-31T03:00:00Z\"}\n");

    // a restart within a day of the last backup waits for the daily time
    serveUntil("2026-12-31T04:00:00Z");
    assertThat(manifests()).hasSize(4).last().isEqualTo("2026-12-31T03:00:00Z");

    // after more than a day without the service it runs at once
    clock.now = Instant.parse("2027-01-02T05:00:00Z");
    serveUntil("2027-01-02T06:00:00Z");
    assertThat(manifests()).hasSize(5).last().isEqualTo("2027-01-02T05:00:00Z");
  }

  @Test
  void afterAFailureTheServiceTriesEveryHourUntilOneSucceeds() {
    List<Instant> attempts = new ArrayList<>();
    programs.repository = true;
    programs.override =
        line -> {
          if (!line.contains("part:folder")) {
            return null;
          }
          attempts.add(clock.now.truncatedTo(java.time.temporal.ChronoUnit.MINUTES));
          return attempts.size() < 4 ? new FakePrograms.Answer(1, "Fatal: disk full") : null;
        };
    serveUntil("2026-12-28T20:00:00Z");
    assertThat(attempts)
        .containsExactly(
            Instant.parse("2026-12-28T10:00:00Z"),
            Instant.parse("2026-12-28T11:00:00Z"),
            Instant.parse("2026-12-28T12:00:00Z"),
            Instant.parse("2026-12-28T13:00:00Z"));
    assertThat(manifests()).hasSize(1);
  }

  @Test
  void aNewServiceAsksTheTargetForTheLastBackup() throws Exception {
    step("once");
    RestoreSteps.delete(root.resolve("state"));
    clock.now = clock.now.plus(Duration.ofHours(2));
    serveUntil("2026-12-28T15:00:00Z");
    assertThat(manifests()).hasSize(1);
  }

  @Test
  @SuppressWarnings("try") // the lock is held by the try block
  void aDueBackupWaitsForAManualOne() throws Exception {
    try (Closeable lock = BackupJob.lock(BackupSettings.of(environment))) {
      assertThat(lock).isNotNull();
      serveUntil("2026-12-28T10:05:00Z");
    }
    assertThat(manifests()).isEmpty();
    assertThat(sleeps).containsOnly(60_000L);
  }

  // AC-16, AC-17 in the container

  @Test
  void theStepsOfARestoreReplaceTheDataAndLoadTheDatabases() throws Exception {
    String run = step("once").path("backup").path("run").asString("");
    write("ofe-data/reports/newer.jws", "newer");
    write("ofe-data/evidence/deep/newer", "newer");
    write("ofc-blobs/sha256/newer", "newer");
    programs.override =
        line -> {
          if (line.contains(" restore ") && line.contains(":" + root.resolve("ofe-data"))) {
            try {
              write("ofe-data/reports/" + REPORT + ".jws", "report");
              write("ofe-data/publications/" + REPORT + ".json", "{}");
              write("ofe-data/publications/" + UNREPORTED + ".json", "{}");
            } catch (IOException e) {
              throw new java.io.UncheckedIOException(e);
            }
          }
          return null;
        };

    JsonNode fetched = step("fetch", run);
    assertThat(fetched.path("free").asLong()).isPositive();
    assertThat(fetched.path("replaced").asLong()).isGreaterThan(20);
    assertThat(root.resolve("deployment/secrets/.restore")).isDirectory();

    FakeOwners owners = new FakeOwners();
    new RestoreSteps(BackupSettings.of(environment), programs, owners).files(run);
    assertThat(root.resolve("ofe-data/reports/newer.jws")).doesNotExist();
    assertThat(root.resolve("ofe-data/evidence")).doesNotExist();
    assertThat(root.resolve("ofc-blobs/sha256")).doesNotExist();
    assertThat(root.resolve("ofe-data/publications/" + REPORT + ".json")).exists();
    // the OFE could never publish a record whose report is not in the backup
    assertThat(root.resolve("ofe-data/publications/" + UNREPORTED + ".json")).doesNotExist();
    assertThat(owners.owner(root.resolve("ofe-data")).toString()).isEqualTo("10001:10001");
    assertThat(
            PosixFilePermissions.toString(Files.getPosixFilePermissions(root.resolve("ofe-data"))))
        .isEqualTo("rwxr-x---");

    assertThat(step("databases", run).path("result").asString("")).isEqualTo("ok");
    assertThat(programs.lines())
        .anyMatch(l -> l.matches("restic dump .* /ofc.dump \\| pg_restore .*--dbname ofc"))
        .anyMatch(l -> l.matches("restic dump .* /ova.dump \\| pg_restore .*--dbname ova"));

    programs.override =
        line ->
            line.contains("pg_restore")
                ? new FakePrograms.Answer(1, "pg_restore: error: no room", "broken pipe")
                : null;
    JsonNode failed = step("databases", run);
    assertThat(failed.path("step").asString("")).isEqualTo("loading the database ofc");
    assertThat(failed.path("cause").asString("")).isEqualTo("pg_restore: error: no room");
    assertThat(step("databases", "gone").path("cause").asString(""))
        .isEqualTo("the backup is no longer there");
    programs.repository = false;
    assertThat(step("fetch", run).path("cause").asString("")).contains("holds no backups");
  }

  @Test
  void sizesAreReadable() {
    assertThat(Backup.readable(999)).isEqualTo("999 B");
    assertThat(Backup.readable(1_234_567)).isEqualTo("1.2 MB");
    assertThat(Backup.readable(999_960_000)).isEqualTo("1.0 GB");
  }

  @Test
  void anUnreadableStateIsAnEmptyOne() throws Exception {
    write("state/state.json", "{broken");
    assertThat(new BackupState(root.resolve("state")).read()).isEqualTo(BackupState.Content.EMPTY);
    assertThat(BackupState.parse("{\"attempt\":{\"started\":\"x\"}}"))
        .isEqualTo(BackupState.Content.EMPTY);
    BackupState state = new BackupState(root.resolve("state"));
    for (int i = 0; i < 205; i++) {
      state.join("host-" + i);
    }
    assertThat(Files.readAllLines(root.resolve("state/hosts"))).hasSize(200).contains("host-204");
  }
}
