package org.openfitnessframework.off.deploy.cli.folder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Deployment folders of earlier releases of the same major version (PROJ-11, AC-19 to AC-22). */
class CompatibilityTest {

  @TempDir Path temp;

  private final FakeDocker docker = new FakeDocker();
  private final FakeOwners owners = new FakeOwners();

  private DeploymentFolder folder(Registry registry) {
    return new DeploymentFolder(
        TestTools.of(registry, docker, owners, () -> OptionalInt.of(1)),
        TestTools.random("compatibility"));
  }

  /** A setting of a release after the one of a folder, with an old name and a removed neighbour. */
  private static Registry later() {
    return TestTools.registry(
        new FolderRegistration() {
          @Override
          public List<Setting> settings() {
            return List.of(
                Setting.optional(
                    "TEST_LIMIT",
                    SettingsGroup.RESOURCES,
                    "A limit",
                    "10",
                    "20",
                    value -> value.matches("[0-9]+") ? null : "be a number"));
          }

          @Override
          public Map<String, String> renamed() {
            return Map.of("TEST_MAXIMUM", "TEST_LIMIT");
          }

          @Override
          public Map<String, String> removed() {
            return Map.of("TEST_OLD", "Use TEST_LIMIT instead");
          }
        });
  }

  private Path newFolder() {
    Path dir = temp.resolve("stack");
    Report report =
        folder(TestTools.registry())
            .setup(
                new DeploymentFolder.Options(
                    dir, FakeDocker.REPOSITORY + ":1.0.0", null, false, null));
    assertThat(report.exitCode()).as(report.all().toString()).isZero();
    return dir;
  }

  private static List<String> lines(Report report) {
    return report.all().stream().map(Finding::line).toList();
  }

  // AC-19

  @Test
  void theFolderOfThePreviousReleasePassesCheck() throws Exception {
    Path dir = Files.createDirectory(temp.resolve("previous"));
    Map<String, String> files = ReleaseFolder.FILES;
    copy(files, dir);
    // the secrets are made now: test data never holds any
    Report secrets =
        folder(Registry.load()).setup(new DeploymentFolder.Options(dir, null, null, false, null));
    assertThat(secrets.exitCode()).as(lines(secrets).toString()).isZero();
    copy(files, dir);

    Report report = folder(Registry.load()).check(dir, false);

    assertThat(lines(report)).noneMatch(line -> line.startsWith("ERROR"));
    assertThat(report.exitCode()).isZero();
  }

  // PROJ-19 AC-13

  @Test
  void aReleaseLeavesItsFolderWithoutSecrets() throws Exception {
    Path target = temp.resolve("written");
    ReleaseFolder.write("1.2.3", target);

    try (var files = Files.list(target)) {
      assertThat(files.map(file -> file.getFileName().toString()))
          .containsExactlyInAnyOrder("env", "gitignore", "accounts.yaml", "packs.yaml");
    }
    assertThat(Files.readString(target.resolve("env")))
        .contains("OFF_DEPLOY_IMAGE=" + FakeDocker.REPOSITORY + ":1.2.3@" + FakeDocker.DIGEST);
    // PROJ-13 AC-11
    assertThat(Files.readString(target.resolve("accounts.yaml")))
        .contains(new Guide("1.2.3").address(Guide.Page.CLIENTS));
    // the format is today's: written again, only the release differs
    Path again = temp.resolve("again");
    ReleaseFolder.write("1.2.4", again);
    assertThat(Files.readString(again.resolve("env")).replace(":1.2.4@", ":1.2.3@"))
        .isEqualTo(Files.readString(target.resolve("env")));
  }

  private static void copy(Map<String, String> files, Path dir) throws IOException {
    for (Map.Entry<String, String> file : files.entrySet()) {
      try (InputStream in =
          CompatibilityTest.class.getResourceAsStream("/previous-release/" + file.getKey())) {
        Files.write(dir.resolve(file.getValue()), Objects.requireNonNull(in).readAllBytes());
      }
    }
  }

  @Test
  void aMissingSettingHasItsDefault() {
    Path dir = newFolder();
    assertThat(folder(later()).check(dir, false).exitCode()).isZero();
    assertThat(later().effective(Map.of())).containsEntry("TEST_LIMIT", "10");
    assertThat(later().effective(Map.of("TEST_LIMIT", "7"))).containsEntry("TEST_LIMIT", "7");
  }

  // AC-20, AC-21

  @Test
  void aRenamedSettingAppliesWithAWarningAndBothNamesAreRefused() throws Exception {
    Path dir = newFolder();
    Path env = dir.resolve(".env");
    String text = Files.readString(env);
    Files.writeString(env, text + "TEST_MAXIMUM=many\n");
    assertThat(lines(folder(later()).check(dir, false)))
        .anyMatch(l -> l.startsWith("ERROR SETTING_INVALID: TEST_LIMIT is many"));

    Files.writeString(env, text + "TEST_MAXIMUM=30\n");
    Report renamed = folder(later()).check(dir, false);
    assertThat(renamed.exitCode()).isZero();
    assertThat(lines(renamed))
        .anyMatch(
            l -> l.matches("WARNING SETTING_RENAMED: TEST_MAXIMUM .* now called TEST_LIMIT.*"));
    assertThat(
            new FolderAccess(TestTools.of(later(), docker, owners, () -> OptionalInt.of(1)))
                .settings(dir))
        .containsEntry("TEST_LIMIT", "30")
        .doesNotContainKey("TEST_MAXIMUM");

    for (String both :
        List.of("TEST_MAXIMUM=30\nTEST_LIMIT=20\n", "TEST_LIMIT=20\nTEST_MAXIMUM=30\n")) {
      Files.writeString(env, text + both);
      Report refused = folder(later()).check(dir, false);
      assertThat(refused.exitCode()).isEqualTo(2);
      assertThat(lines(refused))
          .anyMatch(l ->
              l.startsWith("ERROR SETTING_DUPLICATE")
                  && l.contains("TEST_MAXIMUM")
                  && l.contains("Keep only TEST_LIMIT"));
    }
  }

  @Test
  void aRemovedSettingIsIgnoredWithAWarning() throws Exception {
    Path dir = newFolder();
    Path env = dir.resolve(".env");
    Files.writeString(env, Files.readString(env) + "TEST_OLD=1\n");
    Report report = folder(later()).check(dir, false);
    assertThat(report.exitCode()).isZero();
    assertThat(lines(report))
        .anyMatch(l ->
            l.startsWith("WARNING SETTING_REMOVED: TEST_OLD")
                && l.contains("Use TEST_LIMIT instead, then remove the line"));
    assertThat(folder(TestTools.registry()).check(dir, false).exitCode())
        .as("the release before knows no such setting")
        .isEqualTo(2);
  }

  @Test
  void aNameIsEitherCurrentRenamedOrRemoved() {
    for (var wrong :
        List.of(
            Map.entry(Map.of("OLD", "NOT_THERE"), Map.<String, String>of()),
            Map.entry(Map.of("MODE", "STACK_NAME"), Map.<String, String>of()),
            Map.entry(Map.<String, String>of(), Map.of("MODE", "Do nothing")))) {
      FolderRegistration registration =
          new FolderRegistration() {
            @Override
            public List<Setting> settings() {
              return List.of();
            }

            @Override
            public Map<String, String> renamed() {
              return wrong.getKey();
            }

            @Override
            public Map<String, String> removed() {
              return wrong.getValue();
            }
          };
      assertThatThrownBy(() -> TestTools.registry(registration))
          .isInstanceOf(IllegalStateException.class);
    }
  }

  // AC-8

  @Test
  void onlyTheReleaseChangesInTheSettingsFile() throws Exception {
    Path dir = newFolder();
    Path env = dir.resolve(".env");
    ImageReference next =
        new ImageReference(FakeDocker.REPOSITORY, "1.1.0", "sha256:" + "b".repeat(64));
    FolderAccess access = new FolderAccess(TestTools.of(docker, owners));
    for (String form :
        List.of(
            "# mine\r\n  export OFF_DEPLOY_IMAGE = %s   # pinned\r\nSTACK_NAME=stack\r\n",
            "OFF_DEPLOY_IMAGE=\"%s\" # pinned\nSTACK_NAME='stack'",
            "STACK_NAME=stack\nOFF_DEPLOY_IMAGE='%s'",
            "STACK_NAME=stack\n\nOFF_DEPLOY_IMAGE=%s")) {
      Files.writeString(env, form.formatted(FakeDocker.RELEASE));
      List<Finding> findings = new ArrayList<>();
      assertThat(access.writeRelease(dir, next, findings)).as(findings.toString()).isTrue();
      assertThat(Files.readString(env, StandardCharsets.UTF_8)).isEqualTo(form.formatted(next));
      assertThat(access.releaseLine(dir)).isEqualTo(next);
    }
  }

  // the record

  @Test
  void theRecordIsReadAsItWasWrittenAndADamagedOneIsAnError() throws Exception {
    Path dir = newFolder();
    StackRelease from =
        new StackRelease(FakeDocker.RELEASE, "1.0.0", Map.of("ofe", "0.4.0"), "postgres:19");
    ReleaseRecord.UpgradeBackup backup =
        new ReleaseRecord.UpgradeBackup(
            "1a2b3c4d", java.time.Instant.parse("2026-12-12T09:59:00Z"), "/mnt/backup");
    FolderAccess access = new FolderAccess(TestTools.of(docker, owners));
    for (ReleaseRecord.@Nullable UpgradeBackup made : java.util.Arrays.asList(backup, null)) {
      for (ReleaseRecord.State state : ReleaseRecord.State.values()) {
        ReleaseRecord record =
            new ReleaseRecord(
                from, new ReleaseRecord.Upgrade(from, from, made, state), List.of(backup));
        assertThat(record.write(dir, access, new ArrayList<>())).isTrue();
        assertThat(ReleaseRecord.read(dir)).isEqualTo(record);
      }
    }
    Path file = dir.resolve("secrets/.release.json");
    assertThat(
            java.nio.file.attribute.PosixFilePermissions.toString(
                Files.getPosixFilePermissions(file)))
        .isEqualTo("rw-------");
    for (String broken : List.of("{", "{\"current\":{\"image\":\"\"}}", "{\"keptBackups\":[{}]}")) {
      Files.writeString(file, broken);
      assertThatThrownBy(() -> ReleaseRecord.read(dir)).isInstanceOf(IOException.class);
      assertThat(RestoreMarker.finding(dir)).isEqualTo(ReleaseRecord.unreadable());
    }
  }
}
