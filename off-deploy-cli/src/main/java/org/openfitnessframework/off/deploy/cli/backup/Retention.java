package org.openfitnessframework.off.deploy.cli.backup;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.IsoFields;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Which backups are kept: the newest of each of the last days, weeks and months with a backup. */
final class Retention {

  /**
   * How many backups are kept.
   *
   * @param daily of the newest days
   * @param weekly of the newest ISO weeks
   * @param monthly of the newest months
   */
  record Keep(int daily, int weekly, int monthly) {}

  private Retention() {}

  /**
   * The backups to keep; the newest one and the protected ones always. The protected ones do not
   * count: the others are the same as without them.
   *
   * @param backups the backups of one stack
   * @param keep how many
   * @param protectedIds the ids of the backups of upgrades (PROJ-11, AC-17)
   * @return the ids of the backups to keep
   */
  static Set<String> kept(List<Backup> backups, Keep keep, Set<String> protectedIds) {
    List<Backup> newest =
        backups.stream().sorted(Comparator.comparing(Backup::time).reversed()).toList();
    Set<String> kept = new LinkedHashSet<>();
    if (!newest.isEmpty()) {
      kept.add(newest.get(0).id());
    }
    newest.stream().map(Backup::id).filter(protectedIds::contains).forEach(kept::add);
    add(kept, newest, keep.daily(), day -> day.toString());
    add(
        kept,
        newest,
        keep.weekly(),
        day ->
            day.get(IsoFields.WEEK_BASED_YEAR) + "-" + day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
    add(kept, newest, keep.monthly(), day -> day.getYear() + "-" + day.getMonthValue());
    return kept;
  }

  private static void add(
      Set<String> kept, List<Backup> newest, int count, Function<LocalDate, String> period) {
    Set<String> periods = new HashSet<>();
    for (Backup backup : newest) {
      if (periods.size() == count) {
        return;
      }
      if (periods.add(period.apply(day(backup.time())))) {
        kept.add(backup.id());
      }
    }
  }

  private static LocalDate day(Instant time) {
    return LocalDate.ofInstant(time, ZoneOffset.UTC);
  }
}
