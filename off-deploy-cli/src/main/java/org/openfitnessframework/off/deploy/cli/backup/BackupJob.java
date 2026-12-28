package org.openfitnessframework.off.deploy.cli.backup;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord;
import org.openfitnessframework.off.deploy.cli.folder.StackRegistration;
import org.openfitnessframework.off.deploy.cli.stack.StackTools;

/**
 * One backup in the backup service's container: the OFE's data, the databases, the folder's files
 * and the OFC's files, each as a snapshot of its own, then the manifest that completes the backup
 * (PROJ-10, AC-7), then the retention.
 */
final class BackupJob {

  /** The part with the OFE's reports. */
  static final String OFE_REPORTS = "ofe-reports";

  /** The part with the OFE's other data and its key history. */
  static final String OFE_DATA = "ofe-data";

  /** The parts with the databases, by database name. */
  static final Map<String, String> DATABASES =
      java.util.Collections.unmodifiableMap(
          new java.util.TreeMap<>(Map.of("ofc", "database-ofc", "ova", "database-ova")));

  /** The part with the deployment folder's files. */
  static final String FOLDER = "folder";

  /** The part with the OFC's files. */
  static final String OFC_BLOBS = "ofc-blobs";

  /** The last snapshot of a backup, which completes it. */
  static final String MANIFEST = "manifest";

  /** The files of the deployment folder a backup holds, as far as they exist. */
  static final List<String> FOLDER_FILES =
      List.of(".env", "compose.override.yml", "accounts.yaml", "packs.yaml", "ofe-issuer.yaml");

  /**
   * How long after the reports the OFE's publication records are read. The OFE writes a report
   * first and then the record that it is to be published, so every report read has its record by
   * then.
   */
  static final long RECORDS_AFTER_REPORTS_MILLIS = 2000;

  /** Parts without a manifest are removed when they are older: until then their run may go on. */
  static final Duration ABANDONED = Duration.ofDays(1);

  /** How a run ended. */
  sealed interface Outcome {}

  /**
   * A complete backup.
   *
   * @param backup the backup
   * @param warning what went wrong afterwards with old backups, or null
   */
  record Done(Backup backup, @Nullable String warning) implements Outcome {}

  /** Another backup of this stack runs. */
  record Busy() implements Outcome {}

  /**
   * A failure.
   *
   * @param step the step that failed
   * @param cause the cause
   */
  record Failed(String step, String cause) implements Outcome {}

  private final BackupSettings settings;
  private final Programs programs;
  private final Clock clock;
  private final StackTools.Sleeper sleeper;
  private final BackupState state;

  BackupJob(BackupSettings settings, Programs programs, Clock clock, StackTools.Sleeper sleeper) {
    this.settings = settings;
    this.programs = programs;
    this.clock = clock;
    this.sleeper = sleeper;
    this.state = new BackupState(settings.paths().state());
  }

  /** Takes the lock of this stack's backups, or null if another one runs. */
  static @Nullable Closeable lock(BackupSettings settings) throws IOException {
    Files.createDirectories(settings.paths().state());
    return FolderAccess.tryLock(settings.paths().state().resolve(BackupState.LOCK));
  }

  /**
   * Runs a backup unless another one runs.
   *
   * @return how it ended
   */
  @SuppressWarnings("try") // the lock is held by the try block
  Outcome run() {
    try (Closeable lock = lock(settings)) {
      if (lock == null) {
        return new Busy();
      }
      Instant started = clock.instant().truncatedTo(ChronoUnit.SECONDS);
      BackupState.Content content =
          state.read().with(new BackupState.Attempt(started, null, "", ""));
      state.write(content);
      try {
        Outcome done = run(started);
        return done;
      } catch (BackupException e) {
        state.write(
            state
                .read()
                .with(new BackupState.Attempt(started, clock.instant(), e.step(), e.cause())));
        return new Failed(e.step(), e.cause());
      }
    } catch (IOException e) {
      return new Failed(
          "writing the backup's state",
          "the volume backup-state cannot be written (" + e.getClass().getSimpleName() + ")");
    }
  }

  private Outcome run(Instant started) throws BackupException, IOException {
    Set<String> hosts = state.join(settings.hostname());
    Restic restic = Restic.of(settings, programs);
    String target = settings.target().text();
    if (restic.open() == Restic.Repository.MISSING) {
      if (state.read().targets().contains(target)) {
        throw new BackupException(
            "opening the target",
            target
                + " no longer holds the backups this stack wrote there, so nothing is created in"
                + " their place. Is the disk mounted? Mount it, then run off-deploy down and"
                + " off-deploy up");
      }
      restic.create();
    }
    state.write(state.read().withTarget(target));
    restic.removeDeadLocks(hosts);

    Snapshots parts = new Snapshots(started);
    BackupSettings.Paths paths = settings.paths();
    Path reports = paths.ofeData().resolve("reports");
    List<String> temporary = List.of(".*.tmp");
    long files = 0;
    if (Files.isDirectory(reports)) {
      files +=
          parts.add(
              restic.files(
                  "the OFE's reports",
                  started,
                  parts.tags(OFE_REPORTS),
                  temporary,
                  List.of(reports)));
      pause();
    }
    files +=
        parts.add(
            restic.files(
                "the OFE's data",
                started,
                parts.tags(OFE_DATA),
                List.of(temporary.get(0), reports.toString()),
                List.of(paths.ofeData(), paths.ofeKeys())));
    long dumps = 0;
    Databases databases = new Databases(settings);
    for (Map.Entry<String, String> database : DATABASES.entrySet()) {
      String name = database.getKey();
      dumps +=
          parts.add(
              restic.output(
                  "the database " + name,
                  started,
                  parts.tags(database.getValue()),
                  name + ".dump",
                  databases.environment(name),
                  databases.dump(name)));
    }
    files +=
        parts.add(
            restic.files(
                "the folder's files", started, parts.tags(FOLDER), List.of(), folderFiles()));
    if (settings.blobStore().equals(StackRegistration.FILE)) {
      files +=
          parts.add(
              restic.files(
                  "the OFC's files",
                  started,
                  parts.tags(OFC_BLOBS),
                  List.of(paths.ofcBlobs().resolve("tmp").toString()),
                  List.of(paths.ofcBlobs())));
    }
    Backup backup = manifest(restic, parts, files, dumps);
    Instant finished = clock.instant();
    state.write(
        state
            .read()
            .with(new BackupState.Attempt(started, finished, "", ""))
            .with(new BackupState.Success(target, backup.id(), started, finished)));
    String warning = null;
    try {
      removeOld(restic, started);
    } catch (BackupException e) {
      warning = e.step() + ": " + e.cause();
    }
    return new Done(backup, warning);
  }

  /** The snapshots of the running backup. */
  private static final class Snapshots {
    private final String run;
    private int count;

    Snapshots(Instant started) {
      byte[] suffix = new byte[4];
      new java.security.SecureRandom().nextBytes(suffix);
      this.run = started.getEpochSecond() + "-" + java.util.HexFormat.of().formatHex(suffix);
    }

    List<String> tags(String part) {
      return List.of("run:" + run, "part:" + part);
    }

    long add(Restic.Written written) {
      count++;
      return written.bytes();
    }
  }

  private Backup manifest(Restic restic, Snapshots parts, long files, long dumps)
      throws BackupException, IOException {
    String step = "completing the backup";
    Path file = settings.paths().run().resolve("manifest");
    Files.writeString(file, parts.run + "\n");
    List<String> tags = new ArrayList<>(parts.tags(MANIFEST));
    tags.add("parts:" + parts.count);
    tags.add("release:" + settings.release());
    tags.add("secrets:" + (settings.secrets() ? "on" : "off"));
    tags.add("blob-store:" + settings.blobStore());
    tags.add("files:" + files);
    tags.add("dumps:" + dumps);
    Instant started = Instant.ofEpochSecond(Long.parseLong(parts.run.split("-", -1)[0]));
    Restic.Written written = restic.files(step, started, tags, List.of(), List.of(file));
    return new Backup(
        written.id().substring(0, Math.min(8, written.id().length())),
        parts.run,
        started,
        settings.release(),
        settings.secrets(),
        settings.blobStore(),
        files,
        dumps);
  }

  private void pause() throws BackupException {
    try {
      sleeper.sleep(RECORDS_AFTER_REPORTS_MILLIS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new BackupException("the OFE's data", "interrupted");
    }
  }

  private List<Path> folderFiles() throws IOException {
    Path folder = settings.paths().deployment();
    List<Path> files = new ArrayList<>();
    for (String name : FOLDER_FILES) {
      Path file = folder.resolve(name);
      if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
        files.add(file);
      }
    }
    if (settings.secrets()) {
      try (Stream<Path> secrets = Files.list(settings.paths().deploymentSecrets())) {
        secrets
            .filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            .filter(file -> FolderRestore.secretName(file.getFileName().toString()))
            .sorted()
            .forEach(files::add);
      }
    }
    return files;
  }

  /** Removes the backups the retention does not keep and what abandoned runs left. */
  private void removeOld(Restic restic, Instant now) throws BackupException {
    List<Restic.Snapshot> snapshots = restic.snapshots();
    List<Backup> complete = Restic.complete(snapshots);
    Set<String> ofUpgrades;
    try {
      ofUpgrades = ReleaseRecord.read(settings.paths().deployment()).protectedBackups(now);
    } catch (IOException e) {
      throw new BackupException(
          "reading which backups belong to upgrades", String.valueOf(e.getMessage()));
    }
    Set<String> kept = Retention.kept(complete, settings.keep(), ofUpgrades);
    List<String> runs =
        complete.stream().filter(b -> kept.contains(b.id())).map(Backup::run).toList();
    List<String> completeRuns = complete.stream().map(Backup::run).toList();
    List<String> manifests = new ArrayList<>();
    List<String> others = new ArrayList<>();
    for (Restic.Snapshot snapshot : snapshots) {
      String run = snapshot.tag("run");
      boolean old =
          completeRuns.contains(run)
              ? !runs.contains(run)
              : snapshot.time().isBefore(now.minus(ABANDONED));
      if (old) {
        (snapshot.tag("part").equals(MANIFEST) ? manifests : others).add(snapshot.id());
      }
    }
    if (manifests.isEmpty() && others.isEmpty()) {
      return;
    }
    // the manifests first: an interruption leaves no backup that lacks a part
    if (!manifests.isEmpty()) {
      restic.forget(manifests);
    }
    if (!others.isEmpty()) {
      restic.forget(others);
    }
    restic.prune();
  }
}
