package org.openfitnessframework.off.deploy.cli.backup;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.jspecify.annotations.Nullable;

/** When the next backup is due (PROJ-10, AC-8). */
final class Schedule {

  /** A service that starts with an older last success runs a backup at once. */
  static final Duration OVERDUE = Duration.ofDays(1);

  /** How long after a failure the next attempt follows. */
  static final Duration RETRY = Duration.ofHours(1);

  private Schedule() {}

  /**
   * The time the next backup is due; not after now if one is due.
   *
   * @param daily the time of the daily backup, UTC
   * @param started when the service started
   * @param success the last success at the target, or null
   * @param failure when the last attempt failed, or null if it did not
   * @return the time
   */
  static Instant next(
      LocalTime daily,
      Instant started,
      BackupState.@Nullable Success success,
      @Nullable Instant failure) {
    boolean overdue = success == null || success.time().isBefore(started.minus(OVERDUE));
    if (overdue && (failure == null || failure.isBefore(started))) {
      return started;
    }
    if (failure != null && (success == null || failure.isAfter(success.finished()))) {
      return failure.plus(RETRY);
    }
    Instant from =
        success != null && success.finished().isAfter(started) ? success.finished() : started;
    return slotAfter(from, daily);
  }

  /** The first daily time after an instant. */
  static Instant slotAfter(Instant instant, LocalTime daily) {
    OffsetDateTime day = instant.atOffset(ZoneOffset.UTC);
    OffsetDateTime slot = day.toLocalDate().atTime(daily).atOffset(ZoneOffset.UTC);
    return (slot.toInstant().isAfter(instant) ? slot : slot.plusDays(1)).toInstant();
  }
}
