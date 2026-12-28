package org.openfitnessframework.off.deploy.cli.backup;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.stack.StackTools;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * What runs in the containers of the service {@code backup}: the schedule for as long as the stack
 * runs, and the single steps {@code off-deploy backup}, {@code backup list} and {@code restore}
 * start in containers of their own. A step prints one JSON line to standard output, never a secret.
 */
public final class BackupService {

  /** The hidden command of the image that runs this. */
  public static final String COMMAND = "backup-service";

  /** Runs the schedule. */
  static final String SERVE = "serve";

  /** Runs one backup. */
  static final String ONCE = "once";

  /** Lists the backups. */
  static final String LIST = "list";

  /** Writes a backup's folder files to {@code secrets/.restore}. */
  static final String FETCH = "fetch";

  /** Replaces the files in the volumes by a backup's. */
  static final String FILES = "files";

  /** Loads a backup's databases. */
  static final String DATABASES = "databases";

  private static final Logger LOG = LoggerFactory.getLogger(BackupService.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Duration LOOK_AGAIN = Duration.ofMinutes(1);

  private final BackupSettings settings;
  private final Programs programs;
  private final Clock clock;
  private final StackTools.Sleeper sleeper;
  private final PrintWriter out;
  private final BackupState state;

  /**
   * Creates the service from its container's variables.
   *
   * @param environment the environment variables
   * @param clock the clock
   * @param sleeper waits
   * @param out gets the result of a step
   */
  public BackupService(
      Map<String, String> environment, Clock clock, StackTools.Sleeper sleeper, PrintWriter out) {
    this(BackupSettings.of(environment), Programs.system(), clock, sleeper, out);
  }

  BackupService(
      BackupSettings settings,
      Programs programs,
      Clock clock,
      StackTools.Sleeper sleeper,
      PrintWriter out) {
    this.settings = settings;
    this.programs = programs;
    this.clock = clock;
    this.sleeper = sleeper;
    this.out = out;
    this.state = new BackupState(settings.paths().state());
  }

  /**
   * Runs the schedule or one step.
   *
   * @param step the step
   * @param run the backup's run, for the steps of a restore
   * @return the exit code
   */
  public int run(String step, @Nullable String run) {
    if (step.equals(SERVE)) {
      serve();
      return 0;
    }
    try {
      Map<String, Object> result =
          switch (step) {
            case ONCE -> once();
            case LIST -> list();
            case FETCH -> restore().fetch(required(run));
            case FILES -> restore().files(required(run));
            case DATABASES -> restore().databases(required(run));
            default -> throw new IllegalArgumentException("no such step: " + step);
          };
      return print(result);
    } catch (BackupException e) {
      return print(failed(e.step(), e.cause()));
    }
  }

  private static String required(@Nullable String run) {
    if (run == null) {
      throw new IllegalArgumentException("the step needs a backup");
    }
    return run;
  }

  private RestoreSteps restore() {
    return new RestoreSteps(settings, programs);
  }

  private int print(Map<String, Object> result) {
    out.println(JSON.writeValueAsString(result));
    out.flush();
    return "ok".equals(result.get("result")) ? 0 : 1;
  }

  private static Map<String, Object> failed(String step, String cause) {
    Map<String, Object> json = new LinkedHashMap<>();
    json.put("result", "failed");
    json.put("step", step);
    json.put("cause", cause);
    return json;
  }

  private Map<String, Object> once() {
    BackupJob.Outcome outcome = new BackupJob(settings, programs, clock, sleeper).run();
    return switch (outcome) {
      case BackupJob.Busy busy -> Map.of("result", "busy");
      case BackupJob.Failed failure -> failed(failure.step(), failure.cause());
      case BackupJob.Done done -> {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("result", "ok");
        json.put("backup", done.backup().json());
        if (done.warning() != null) {
          json.put("warning", done.warning());
        }
        yield json;
      }
    };
  }

  private Map<String, Object> list() throws BackupException {
    return Map.of("result", "ok", "backups", backups().stream().map(Backup::json).toList());
  }

  private List<Backup> backups() throws BackupException {
    Restic restic = Restic.of(settings, programs);
    return restic.open() == Restic.Repository.MISSING
        ? List.of()
        : Restic.complete(restic.snapshots());
  }

  // the schedule

  /** Runs backups when they are due, until the container is stopped. */
  void serve() {
    Instant started = clock.instant();
    LOG.info(
        "event=backup_service_started target={} time={}Z",
        settings.target().text(),
        settings.time());
    adoptLastBackup();
    @Nullable Instant announced = null;
    while (true) {
      Instant next = next(started);
      if (!next.equals(announced)) {
        announced = next;
        announce(next);
      }
      Instant now = clock.instant();
      try {
        if (now.isBefore(next)) {
          Duration rest = Duration.between(now, next);
          sleeper.sleep((rest.compareTo(LOOK_AGAIN) < 0 ? rest : LOOK_AGAIN).toMillis());
        } else if (!scheduled()) {
          sleeper.sleep(LOOK_AGAIN.toMillis());
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
      if (Thread.currentThread().isInterrupted()) {
        return;
      }
    }
  }

  /** After the loss of the state (e.g. on a new host) the target knows the last backup. */
  private void adoptLastBackup() {
    String target = settings.target().text();
    BackupState.Content content = state.read();
    if (content.attempt() != null || content.successAt(target) != null) {
      return;
    }
    try {
      List<Backup> backups = backups();
      if (!backups.isEmpty()) {
        Backup last = backups.get(0);
        Files.createDirectories(settings.paths().state());
        state.write(
            content.with(new BackupState.Success(target, last.id(), last.time(), last.time())));
      }
    } catch (BackupException | IOException e) {
      LOG.info("event=last_backup_unknown");
    }
  }

  private Instant next(Instant started) {
    BackupState.Content content = state.read();
    BackupState.Attempt attempt = content.attempt();
    Instant failure = null;
    if (attempt != null) {
      Instant finished = attempt.finished();
      // an attempt without an end was interrupted (EC-2), unless it still runs: then it is busy
      failure = finished == null ? attempt.started() : attempt.failed() ? finished : null;
    }
    return Schedule.next(
        settings.time(), started, content.successAt(settings.target().text()), failure);
  }

  private void announce(Instant next) {
    try {
      Files.createDirectories(settings.paths().state());
      state.writeNext(next);
    } catch (IOException e) {
      LOG.warn("event=backup_state_not_written");
    }
    LOG.info("event=backup_scheduled next={}", next);
  }

  /** Runs a due backup; false if another one runs or the state cannot be written. */
  private boolean scheduled() {
    BackupJob.Outcome outcome = new BackupJob(settings, programs, clock, sleeper).run();
    return switch (outcome) {
      case BackupJob.Busy busy -> false;
      case BackupJob.Failed failure -> {
        LOG.error(
            "event=backup_failed code=BACKUP_FAILED step=\"{}\" target={} cause=\"{}\"",
            failure.step(),
            settings.target().text(),
            failure.cause());
        BackupState.Attempt attempt = state.read().attempt();
        yield attempt != null && attempt.failed();
      }
      case BackupJob.Done done -> {
        Backup backup = done.backup();
        LOG.info(
            "event=backup_done id={} time={} bytes={} secrets={}",
            backup.id(),
            backup.time(),
            backup.size(),
            backup.secrets() ? "included" : "excluded");
        if (done.warning() != null) {
          LOG.warn("event=backup_retention_failed cause=\"{}\"", done.warning());
        }
        yield true;
      }
    };
  }
}
