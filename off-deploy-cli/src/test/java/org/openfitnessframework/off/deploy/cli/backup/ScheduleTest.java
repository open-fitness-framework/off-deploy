package org.openfitnessframework.off.deploy.cli.backup;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** When backups are due (AC-8), which are kept (AC-9), and the order of releases (AC-21). */
class ScheduleTest {

  private static final LocalTime THREE = LocalTime.of(3, 0);
  private static final Instant STARTED = Instant.parse("2026-12-28T10:00:00Z");

  private static Instant next(@Nullable String success, @Nullable String failure) {
    return Schedule.next(
        THREE,
        STARTED,
        success == null
            ? null
            : new BackupState.Success(
                "/t", "id", Instant.parse(success), Instant.parse(success).plusSeconds(60)),
        failure == null ? null : Instant.parse(failure));
  }

  @Test
  void aServiceThatStartsOverdueRunsAtOnceOtherwiseAtTheDailyTime() {
    assertThat(next(null, null)).isEqualTo(STARTED);
    assertThat(next("2026-12-27T09:59:59Z", null)).isEqualTo(STARTED);
    assertThat(next("2026-12-27T10:00:01Z", null)).isEqualTo("2026-12-29T03:00:00Z");
    // a failure before the start does not delay an overdue backup
    assertThat(next("2026-12-26T03:00:00Z", "2026-12-28T09:50:00Z")).isEqualTo(STARTED);
  }

  @Test
  void afterASuccessTheNextIsTheNextDailyTime() {
    assertThat(next("2026-12-28T10:00:00Z", null)).isEqualTo("2026-12-29T03:00:00Z");
    assertThat(next("2026-12-29T02:59:30Z", null)).isEqualTo("2026-12-30T03:00:00Z");
  }

  @Test
  void aFailureIsRetriedAfterAnHourUntilASuccess() {
    assertThat(next(null, "2026-12-28T10:00:05Z")).isEqualTo("2026-12-28T11:00:05Z");
    assertThat(next("2026-12-28T03:00:00Z", "2026-12-29T03:00:09Z"))
        .isEqualTo("2026-12-29T04:00:09Z");
    assertThat(next("2026-12-29T04:00:09Z", "2026-12-29T03:00:09Z"))
        .isEqualTo("2026-12-30T03:00:00Z");
  }

  private static Backup backup(String time) {
    return new Backup(time, "run-" + time, Instant.parse(time), "1.0.0", false, "file", 1, 1);
  }

  @Test
  void theNewestOfEachDayWeekAndMonthIsKept() {
    List<Backup> backups = new ArrayList<>();
    IntStream.range(0, 500)
        .forEach(day ->
            backups.add(
                backup(
                    Instant.parse("2025-08-15T03:00:00Z").plusSeconds(86400L * day).toString())));
    backups.add(backup("2026-12-27T01:00:00Z")); // the older one of the newest day
    var kept = Retention.kept(backups, new Retention.Keep(7, 4, 12), Set.of());

    assertThat(kept)
        .contains(
            "2026-12-27T03:00:00Z",
            "2026-12-21T03:00:00Z", // the seventh day
            "2026-12-20T03:00:00Z", // the Sundays of the weeks before
            "2026-12-13T03:00:00Z",
            "2026-12-06T03:00:00Z",
            "2026-11-30T03:00:00Z", // the last days of the months before
            "2026-01-31T03:00:00Z")
        .doesNotContain("2026-12-27T01:00:00Z", "2025-12-31T03:00:00Z")
        .hasSize(7 + 3 + 11);
  }

  @Test
  void theNewestBackupIsAlwaysKept() {
    assertThat(
            Retention.kept(
                List.of(backup("2026-12-01T03:00:00Z"), backup("2026-12-02T03:00:00Z")),
                new Retention.Keep(0, 0, 0),
                Set.of()))
        .containsExactly("2026-12-02T03:00:00Z");
    assertThat(Retention.kept(List.of(), new Retention.Keep(7, 4, 12), Set.of())).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "1.1.0, 1.0.9, true",
    "1.0.9, 1.1.0, false",
    "1.0.0, 1.0.0, false",
    "2.0.0, 1.9.9, true",
    "1.0.10, 1.0.9, true",
    "1.0.0, 1.0.0-rc.1, true",
    "1.0.0-rc.1, 1.0.0, false",
    "1.0.0-rc.10, 1.0.0-rc.9, true",
    "1.0.0-rc.1, 1.0.0-rc.1.1, false",
    "1.0.0-beta, 1.0.0-1, true",
    "development, 1.0.0, false"
  })
  void releasesHaveTheOrderOfSemanticVersioning(String version, String than, boolean newer) {
    assertThat(Release.newer(version, than)).isEqualTo(newer);
  }
}
