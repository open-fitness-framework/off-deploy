package org.openfitnessframework.off.deploy.cli.backup;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
import org.openfitnessframework.off.deploy.cli.folder.FolderTools;
import org.openfitnessframework.off.deploy.cli.folder.OfeRegistration;
import org.openfitnessframework.off.deploy.cli.folder.ProcessRunner;
import org.openfitnessframework.off.deploy.cli.folder.ReleaseRecord;
import org.openfitnessframework.off.deploy.cli.folder.RestoreMarker;
import org.openfitnessframework.off.deploy.cli.folder.SettingsGroup;
import org.openfitnessframework.off.deploy.cli.folder.StackRegistration;
import org.openfitnessframework.off.deploy.cli.folder.StackRelease;
import org.openfitnessframework.off.deploy.cli.pack.PackManager;
import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The commands {@code backup}, {@code backup list} and {@code restore}, and what {@code up} and
 * {@code status} do about backups. Everything that touches the target or the volumes runs in
 * containers of the service {@code backup}; this class starts them and reads their one JSON line.
 */
public final class BackupManager {

  /**
   * What the commands work with.
   *
   * @param environment the folder's environment
   * @param stack the stack
   * @param tools the registry, owners and Docker
   * @param random the source of randomness for new secrets
   * @param release the off-deploy release that runs
   * @param clock the clock
   * @param out results
   * @param err progress and problems
   */
  public record Context(
      StackEnvironment environment,
      Stack stack,
      FolderTools tools,
      SecureRandom random,
      String release,
      Clock clock,
      PrintWriter out,
      PrintWriter err) {}

  /** A last success older than this is shown as degraded. */
  static final Duration STALE = Duration.ofHours(36);

  private static final Duration SHORT = Duration.ofMinutes(15);
  private static final Duration LONG = Duration.ofDays(2);
  private static final long RESERVE = 512L * 1024 * 1024;
  private static final String NO_FOLDER = "bind source path does not exist";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final Context context;
  private final StackEnvironment environment;
  private final Stack stack;
  private final Path folder;
  private final String target;

  /**
   * Creates the commands' logic.
   *
   * @param context what they work with
   */
  public BackupManager(Context context) {
    this.context = context;
    this.environment = context.environment();
    this.stack = context.stack();
    this.folder = environment.folder();
    this.target = environment.values().getOrDefault(BackupRegistration.TARGET, "");
  }

  /** A step in a container failed, or the command is refused. */
  private static final class Stopped extends Exception {
    private static final long serialVersionUID = 1L;
    private final transient Finding finding;

    Stopped(Finding finding) {
      super(finding.code());
      this.finding = finding;
    }
  }

  private int fail(Finding finding) {
    context.err().println(finding.line() + ".");
    context.err().flush();
    return finding.exitCode();
  }

  private void say(String line) {
    context.err().println(line);
    context.err().flush();
  }

  private static Finding failure(String code, String message) {
    return new Finding(Finding.Level.ERROR, code, message, 1, false);
  }

  /** Refuses without a usable target. */
  private void requireTarget() throws Stopped {
    if (target.isEmpty()) {
      throw new Stopped(
          Finding.error(
              "BACKUP_OFF",
              BackupRegistration.TARGET
                  + " is empty, so there are no backups. Set it in .env to a folder on another disk"
                  + " or an S3 address and run off-deploy secret set "
                  + BackupRegistration.PASSWORD));
    }
    List<Finding> findings = new ArrayList<>(BackupRegistration.accessKey(environment.values()));
    new FolderAccess(context.tools())
        .checkGroup(
            folder,
            environment.values(),
            SettingsGroup.BACKUP,
            BackupRegistration.CREDENTIALS,
            findings);
    if (!findings.isEmpty()) {
      findings.subList(0, findings.size() - 1).forEach(this::fail);
      throw new Stopped(findings.get(findings.size() - 1));
    }
  }

  // steps in containers

  /** What a step answered: its JSON, or the step and the cause of its failure. */
  private record Answer(@Nullable JsonNode json, String step, String cause) {
    boolean is(String result) {
      return json != null && json.path("result").asString("").equals(result);
    }
  }

  private Answer step(Duration timeout, String... arguments) {
    return step(timeout, Map.of(), arguments);
  }

  private Answer step(Duration timeout, Map<String, String> variables, String... arguments) {
    List<String> command = new ArrayList<>(List.of("run", "--rm", "-T", "--no-deps"));
    variables.forEach((name, value) -> command.addAll(List.of("--env", name + "=" + value)));
    command.addAll(List.of("backup", BackupService.COMMAND));
    command.addAll(List.of(arguments));
    ProcessRunner.Result result = stack.compose(timeout, command.toArray(String[]::new));
    for (String line : result.out().split("\n", -1)) {
      if (line.startsWith("{")) {
        try {
          JsonNode json = JSON.readTree(line);
          if (json.has("result")) {
            return new Answer(
                json, json.path("step").asString(""), json.path("cause").asString(""));
          }
        } catch (JacksonException e) {
          // not the step's result
        }
      }
    }
    return new Answer(null, "starting the backup's container", startFailure(result));
  }

  private String startFailure(ProcessRunner.Result result) {
    if (result.err().contains(NO_FOLDER)) {
      return "the folder "
          + target
          + " does not exist on this host. Is the disk mounted? It is never created, because the"
          + " backup would go to the wrong disk";
    }
    if (result.exitCode() == 137) {
      return "the container was stopped, probably at its memory limit "
          + BackupRegistration.MEMORY
          + "="
          + environment.values().getOrDefault(BackupRegistration.MEMORY, "");
    }
    String last = "";
    for (String line : result.err().split("\n", -1)) {
      String text = line.strip();
      if (!text.isEmpty() && (last.isEmpty() || !text.startsWith("Container "))) {
        last = text;
      }
    }
    return last.isEmpty() ? "it ended with exit code " + result.exitCode() : last;
  }

  // backup

  /**
   * Makes one backup of the running stack.
   *
   * @return the exit code
   */
  public int backup() {
    try {
      Finding incomplete = RestoreMarker.finding(folder);
      if (incomplete != null) {
        throw new Stopped(incomplete);
      }
      requireTarget();
      if (activeServices().isEmpty()) {
        throw new Stopped(
            failure(
                "STACK_NOT_RUNNING",
                "the databases of a stopped stack cannot be backed up. Run off-deploy up first"));
      }
    } catch (Stopped e) {
      return fail(e.finding);
    }
    StackRelease current;
    try {
      current = ReleaseRecord.read(folder).current();
    } catch (IOException e) {
      return fail(ReleaseRecord.unreadable());
    }
    Made made =
        make(
            current == null ? "" : current.version(),
            "Fix the cause and run off-deploy backup again");
    return made.finding() == null ? 0 : fail(made.finding());
  }

  /**
   * What a backup or a search for one gave: either a backup or an error.
   *
   * @param backup the backup, or null
   * @param finding the error, or null
   */
  public record Made(@Nullable Backup backup, @Nullable Finding finding) {}

  /**
   * Makes a backup and prints it. The databases run.
   *
   * @param release the release whose data it is, which is the previous one during an upgrade
   *     (PROJ-11, EC-2); empty for this one
   * @param advice what to do after a failure
   * @return the backup or the error
   */
  public Made make(String release, String advice) {
    say("Backing up to " + target + "…");
    Map<String, String> variables =
        release.isEmpty() || release.equals(context.release())
            ? Map.of()
            : Map.of(BackupSettings.RELEASE, release);
    Answer answer = step(LONG, variables, BackupService.ONCE);
    if (answer.is("busy")) {
      return new Made(
          null,
          failure(
              "BACKUP_RUNNING",
              "another backup of this stack is running, so none was started. off-deploy status"
                  + " shows when it is done"));
    }
    JsonNode json = answer.json();
    if (json == null || !answer.is("ok")) {
      return new Made(
          null,
          failure(
              "BACKUP_FAILED",
              "the backup to "
                  + target
                  + " failed at the step \""
                  + answer.step()
                  + "\": "
                  + answer.cause()
                  + ". Earlier backups are unchanged. "
                  + advice));
    }
    Backup backup = Backup.of(json.path("backup"));
    String warning = json.path("warning").asString("");
    if (!warning.isEmpty()) {
      fail(
          Finding.warning(
              "BACKUP_RETENTION_FAILED",
              "the backup is complete, but old backups were not removed ("
                  + warning
                  + "). The next backup tries again"));
    }
    context
        .out()
        .println(
            "Backup "
                + backup.id()
                + " of "
                + backup.time()
                + ": "
                + Backup.readable(backup.size())
                + ", secrets "
                + (backup.secrets() ? "included" : "not included")
                + ".");
    context.out().flush();
    return new Made(backup, null);
  }

  // list

  private List<Backup> backups() throws Stopped {
    Answer answer = step(SHORT, BackupService.LIST);
    JsonNode json = answer.json();
    if (json == null || !answer.is("ok")) {
      throw new Stopped(
          Finding.unreachable(
              "BACKUP_TARGET_UNREACHABLE",
              "the backups at "
                  + target
                  + " cannot be read ("
                  + answer.step()
                  + ": "
                  + answer.cause()
                  + "). Fix the cause and run the command again"));
    }
    List<Backup> backups = new ArrayList<>();
    json.path("backups").forEach(entry -> backups.add(Backup.of(entry)));
    return backups;
  }

  /**
   * Prints the backups of this stack, newest first.
   *
   * @param json whether to print one JSON document
   * @return the exit code
   */
  public int list(boolean json) {
    List<Backup> backups;
    try {
      requireTarget();
      backups = backups();
    } catch (Stopped e) {
      return fail(e.finding);
    }
    PrintWriter out = context.out();
    if (json) {
      List<Map<String, Object>> entries = new ArrayList<>();
      for (Backup backup : backups) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", backup.id());
        entry.put("time", backup.time().toString());
        entry.put("release", backup.release());
        entry.put("sizeBytes", backup.size());
        entry.put("secretsIncluded", backup.secrets());
        entries.add(entry);
      }
      out.println(JSON.writeValueAsString(Map.of("backups", entries)));
    } else if (backups.isEmpty()) {
      out.println("There are no backups of this stack at " + target + ".");
    } else {
      String format = "%-10s %-22s %-14s %-10s %s";
      out.println(String.format(format, "ID", "TIME", "RELEASE", "SIZE", "SECRETS"));
      for (Backup backup : backups) {
        out.println(
            String.format(
                format,
                backup.id(),
                backup.time(),
                backup.release(),
                Backup.readable(backup.size()),
                backup.secrets() ? "included" : "not included"));
      }
    }
    out.flush();
    return 0;
  }

  // up and status

  /**
   * The environment {@code up} uses: without the backup service if the target's folder does not
   * exist, because Docker could not start it.
   *
   * @return the environment
   */
  public StackEnvironment forUp() {
    if (target.isEmpty() || BackupTarget.isS3(target) || !missing(target)) {
      return environment;
    }
    fail(
        Finding.warning(
            "BACKUP_TARGET_MISSING",
            "the folder "
                + target
                + " ("
                + BackupRegistration.TARGET
                + ") does not exist on this host, so the backup service is not started and nothing"
                + " is backed up. Mount the disk or create the folder, then run off-deploy up"
                + " again"));
    return environment.withoutBackup();
  }

  private boolean missing(String path) {
    return Boolean.FALSE.equals(stack.hostFolderExists(path));
  }

  /**
   * What {@code status} shows about backups. Prints the warning {@code BACKUP_OFF} if it applies.
   *
   * @return the entry, or null if backups are off
   */
  public Stack.@Nullable Extra status() {
    if (target.isEmpty()) {
      Finding off = BackupRegistration.off(environment.values());
      if (off != null) {
        fail(off);
      }
      return null;
    }
    if (!stack.serviceRuns("backup")) {
      return entry(true, null, null, "the backup service does not run; run off-deploy up");
    }
    ProcessRunner.Result files =
        stack.compose(
            Duration.ofMinutes(1),
            "exec",
            "-T",
            "backup",
            "cat",
            "/backup/state/" + BackupState.STATE,
            "/backup/state/" + BackupState.NEXT);
    BackupState.Content content = BackupState.Content.EMPTY;
    String next = null;
    for (String line : files.out().split("\n", -1)) {
      if (line.startsWith("{\"next\"")) {
        next = JSON.readTree(line).path("next").asString("");
      } else if (line.startsWith("{")) {
        content = BackupState.parse(line);
      }
    }
    BackupState.Success success = content.successAt(target);
    BackupState.Attempt attempt = content.attempt();
    String last = success == null ? null : success.time().toString();
    if (attempt != null && attempt.failed()) {
      return entry(
          true,
          last,
          next,
          "the last attempt at "
              + attempt.started()
              + " failed at the step \""
              + attempt.step()
              + "\": "
              + attempt.cause());
    }
    Instant now = context.clock().instant();
    if (success != null && success.time().isBefore(now.minus(STALE))) {
      return entry(
          true, last, next, "the last successful backup is older than " + STALE.toHours() + " h");
    }
    return entry(false, last, next, "");
  }

  private static Stack.Extra entry(
      boolean degraded, @Nullable String last, @Nullable String next, String reason) {
    String status = degraded ? "degraded" : "up";
    Map<String, Object> json = new LinkedHashMap<>();
    json.put("status", status);
    json.put("lastBackup", last);
    json.put("nextBackup", next);
    if (!reason.isEmpty()) {
      json.put("reason", reason);
    }
    String detail =
        "last backup "
            + (last == null ? "none yet" : last)
            + ", next "
            + (next == null ? "unknown" : next)
            + (reason.isEmpty() ? "" : "; " + reason);
    return new Stack.Extra("backup", status, detail, json);
  }

  // restore

  private List<String> activeServices() throws Stopped {
    List<String> services = stack.activeServices();
    if (services == null) {
      throw new Stopped(
          Finding.unreachable(
              "DOCKER_FAILED",
              "docker does not say whether the stack runs, so nothing was changed. Check the"
                  + " Docker Engine and run the command again"));
    }
    return services;
  }

  /**
   * Restores a backup: the volumes' files, the databases and the folder's missing files.
   *
   * @param id the backup's id, or {@code latest}
   * @param yes whether the operator confirmed that newer data is lost
   * @return the exit code
   */
  public int restore(String id, boolean yes) {
    try {
      Finding rollback = RestoreMarker.rollback(folder);
      if (rollback != null) {
        throw new Stopped(rollback);
      }
      boolean again = RestoreMarker.exists(folder);
      List<String> running = activeServices();
      if (!running.isEmpty() && !again) {
        throw new Stopped(
            Finding.error(
                "STACK_RUNNING",
                "the stack is running ("
                    + String.join(", ", running)
                    + "), and a restore replaces its data. Nothing was changed. Run off-deploy down"
                    + " first"));
      }
      requireTarget();
      Backup backup = find(id);
      refuseOther(backup, given());
      if (!yes) {
        return unconfirmed(backup);
      }
      if (again) {
        stopAll(); // an interrupted restore may have left its containers
      }
      restore(backup);
      return 0;
    } catch (Stopped e) {
      return fail(e.finding);
    }
  }

  /**
   * Finds a backup of this stack.
   *
   * @param id its id
   * @return the backup or the error
   */
  public Made lookup(String id) {
    try {
      requireTarget();
      return new Made(find(id), null);
    } catch (Stopped e) {
      return new Made(null, e.finding);
    }
  }

  /** Work that may stop with an error. */
  @FunctionalInterface
  private interface Part {
    void run() throws Stopped;
  }

  private static @Nullable Finding error(Part part) {
    try {
      part.run();
      return null;
    } catch (Stopped e) {
      return e.finding;
    }
  }

  /**
   * The part of a restore that changes nothing, for a rollback while the stack still runs: reads
   * the backup's files, compares them with the folder and measures the disk.
   *
   * @param backup the backup
   * @return the error, or null
   */
  public @Nullable Finding prepareRestore(Backup backup) {
    stack.use(environment.with(List.of(StackEnvironment.RESTORE), Map.of()));
    return error(() -> {
      refuseOther(backup, given());
      prepare(backup);
    });
  }

  /**
   * Stops the stack.
   *
   * @return the error, or null
   */
  public @Nullable Finding stopStack() {
    return error(this::stopAll);
  }

  /**
   * The part of a restore that replaces the data, after {@link #prepareRestore} and {@link
   * #stopStack}.
   *
   * @param backup the backup
   * @return the error, or null
   */
  public @Nullable Finding replaceData(Backup backup) {
    return error(() -> replace(backup));
  }

  /** The settings {@code .env} has, without defaults for the others. */
  private Map<String, String> given() {
    return new FolderAccess(context.tools()).settings(folder);
  }

  private Backup find(String id) throws Stopped {
    List<Backup> backups = backups();
    for (Backup backup : backups) {
      if (id.equals("latest") || backup.id().equals(id)) {
        return backup;
      }
    }
    throw new Stopped(
        Finding.error(
            "BACKUP_NOT_FOUND",
            (backups.isEmpty()
                    ? "there are no backups of this stack ("
                        + environment.project()
                        + ") at "
                        + target
                    : "there is no backup " + id + " of this stack at " + target)
                + ". Run off-deploy backup list to see its backups"));
  }

  private void refuseOther(Backup backup, Map<String, String> settings) throws Stopped {
    if (Release.newer(backup.release(), context.release())) {
      throw new Stopped(
          Finding.error(
              "BACKUP_NEWER_RELEASE",
              "the backup "
                  + backup.id()
                  + " was made by off-deploy "
                  + backup.release()
                  + ", but the folder's release is "
                  + context.release()
                  + ", which may not understand its data. Nothing was changed. Let the folder name"
                  + " the release "
                  + backup.release()
                  + " or a later one"));
    }
    String store = settings.getOrDefault(StackRegistration.OFC_BLOB_STORE, backup.blobStore());
    if (!store.equals(backup.blobStore())) {
      throw new Stopped(
          Finding.error(
              "BLOB_STORE_DIFFERS",
              "the backup "
                  + backup.id()
                  + " was made with "
                  + StackRegistration.OFC_BLOB_STORE
                  + "="
                  + backup.blobStore()
                  + ", but .env has "
                  + StackRegistration.OFC_BLOB_STORE
                  + "="
                  + store
                  + ", so the catalogue would not find its files. Nothing was changed. Set "
                  + StackRegistration.OFC_BLOB_STORE
                  + "="
                  + backup.blobStore()
                  + " in .env for the restore"));
    }
  }

  /**
   * An age for people.
   *
   * @param age the age
   * @return e.g. {@code 5 h}
   */
  public static String age(Duration age) {
    long hours = Math.max(0, age.toHours());
    return hours < 1
        ? Math.max(0, age.toMinutes()) + " min"
        : hours < 48 ? hours + " h" : hours / 24 + " days";
  }

  private int unconfirmed(Backup backup) {
    PrintWriter out = context.out();
    out.println(
        "Backup "
            + backup.id()
            + " of "
            + backup.time()
            + " ("
            + age(Duration.between(backup.time(), context.clock().instant()))
            + " old), made by off-deploy "
            + backup.release()
            + ", "
            + Backup.readable(backup.size())
            + ", secrets "
            + (backup.secrets() ? "included" : "not included")
            + ".");
    out.println(
        "A restore replaces the stack's data: every report, evidence, artifact, definition and"
            + " policy newer than this backup will be lost.");
    out.println(LEGAL);
    out.flush();
    return fail(
        Finding.error(
            "CONFIRMATION_REQUIRED",
            "nothing was changed. Run off-deploy restore " + backup.id() + " --yes to restore it"));
  }

  private static final String LEGAL =
      "Artifacts that were legally deleted after the backup come back; delete them again.";

  private void stopAll() throws Stopped {
    ProcessRunner.Result down = stack.compose(SHORT, "down", "--remove-orphans");
    if (down.exitCode() != 0) {
      throw new Stopped(
          Finding.unreachable(
              "DOCKER_FAILED",
              "docker compose down failed. Check the Docker Engine and run the restore again"));
    }
  }

  private void restore(Backup backup) throws Stopped {
    stack.use(environment.with(List.of(StackEnvironment.RESTORE), Map.of()));
    try {
      prepare(backup);
      FolderRestore files = replace(backup);
      PrintWriter out = context.out();
      if (files.hasSigningKey()) {
        out.println("Next: run off-deploy setup, then off-deploy up.");
      } else {
        out.println(
            "The backup holds no secrets, and secrets/"
                + OfeRegistration.SIGNING_KEY
                + " is missing. Put the OFE's old signing key back before off-deploy setup and"
                + " off-deploy up: without it the restored reports cannot be verified, so no new"
                + " key is generated.");
      }
      out.flush();
    } finally {
      forgetFetched();
    }
  }

  /** Removes the backup's files from {@code secrets/}. */
  public void forgetFetched() {
    try {
      RestoreSteps.delete(folder.resolve("secrets").resolve(FolderRestore.FETCHED));
    } catch (IOException e) {
      say(
          "WARNING RESTORE_LEFTOVER: secrets/"
              + FolderRestore.FETCHED
              + " cannot be removed. Delete it.");
    }
  }

  private void prepare(Backup backup) throws Stopped {
    say("Reading the backup " + backup.id() + "…");
    JsonNode disk = require(step(LONG, BackupService.FETCH, backup.run()));
    FolderRestore files;
    try {
      files = new FolderRestore(folder, context.tools());
    } catch (IOException e) {
      throw new Stopped(unreadable());
    }
    Map<String, String> completed = files.settings();
    if (completed != null) {
      refuseOther(backup, completed);
    }
    Finding key = files.issuerKey();
    if (key != null) {
      throw new Stopped(key);
    }
    requireDisk(backup, disk);
    say("Pulling the database's image if it is missing…");
    ProcessRunner.Result pulled =
        stack.compose(SHORT, "pull", "--quiet", "--policy", "missing", "postgres");
    if (pulled.exitCode() != 0) {
      throw new Stopped(
          Finding.unreachable(
              "REGISTRY_UNREACHABLE",
              "the PostgreSQL image cannot be pulled, so nothing was changed. Check the network"
                  + " and the registry, then run the restore again"));
    }
  }

  private static Finding unreadable() {
    return Finding.error(
        "FOLDER_NOT_READABLE",
        "the deployment folder's files cannot be compared with the backup's, so nothing was"
            + " changed. Check their permissions and run the restore again");
  }

  private static JsonNode require(Answer answer) throws Stopped {
    JsonNode json = answer.json();
    if (json == null || !answer.is("ok")) {
      throw new Stopped(
          failure(
              "RESTORE_FAILED",
              "the restore failed at the step \""
                  + answer.step()
                  + "\": "
                  + answer.cause()
                  + ". Fix the cause and run the restore again"));
    }
    return json;
  }

  private static void requireDisk(Backup backup, JsonNode disk) throws Stopped {
    // a loaded database is larger than its dump, because the dump holds no indexes
    long needed = backup.files() + 2 * backup.dumps() + RESERVE;
    long free = disk.path("free").asLong(0) + disk.path("replaced").asLong(0);
    if (free < needed) {
      throw new Stopped(
          Finding.error(
              "DISK_FULL",
              "the restore needs about "
                  + Backup.readable(needed)
                  + " on Docker's disk, but only "
                  + Backup.readable(free)
                  + " are free, the replaced data included. Nothing was changed. Free some space"
                  + " and run the restore again"));
    }
  }

  /** Replaces the data of the stopped stack by a backup {@link #prepare} has read. */
  private FolderRestore replace(Backup backup) throws Stopped {
    FolderRestore files;
    try {
      files = new FolderRestore(folder, context.tools());
    } catch (IOException e) {
      throw new Stopped(unreadable());
    }
    FolderAccess access = new FolderAccess(context.tools());
    List<Finding> findings = new ArrayList<>();
    List<String> done;
    try {
      RestoreMarker.write(folder, backup.id());
      done = files.write(access, findings);
    } catch (IOException e) {
      throw new Stopped(
          failure(
              "RESTORE_FAILED",
              "the deployment folder cannot be written. Make it writable and run the restore"
                  + " again"));
    }
    for (String secret :
        List.of(
            StackRegistration.POSTGRES_PASSWORD,
            StackRegistration.OFC_DB_PASSWORD,
            StackRegistration.OVA_DB_PASSWORD)) {
      access.generateMissing(folder, secret, context.random(), context.clock().instant(), findings);
    }
    if (done == null || !findings.isEmpty()) {
      throw new Stopped(findings.get(0));
    }
    say("Replacing the OFE's and the OFC's files…");
    require(step(LONG, BackupService.FILES, backup.run()));
    say("Loading the databases…");
    // the volumes are gone before the databases start, so nothing newer than the backup survives
    stopAll();
    stack.removeVolumes(List.of("postgres-data", "ofe-jobs"));
    ProcessRunner.Result started =
        stack.compose(
            SHORT, "up", "--detach", "--no-deps", "--wait", "--wait-timeout", "300", "postgres");
    if (started.exitCode() != 0) {
      throw new Stopped(
          failure(
              "RESTORE_FAILED",
              "PostgreSQL did not start with an empty volume. See off-deploy logs postgres, fix the"
                  + " cause and run the restore again"));
    }
    require(step(LONG, BackupService.DATABASES, backup.run()));
    stopAll();
    try {
      PackManager.forgetApplied(folder);
      RestoreMarker.delete(folder);
    } catch (IOException e) {
      throw new Stopped(
          failure(
              "RESTORE_FAILED",
              "the data is restored, but the deployment folder cannot be written. Make it writable"
                  + " and run the restore again"));
    }
    PrintWriter out = context.out();
    done.forEach(out::println);
    out.println("Restored the backup " + backup.id() + " of " + backup.time() + ".");
    out.println(LEGAL);
    out.flush();
    return files;
  }
}
