package org.openfitnessframework.off.deploy.cli.backup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.StackRegistration;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The restic repository of one target. restic gets the password and an S3 store's secret key only
 * as files.
 */
final class Restic {

  /** The tag of everything off-deploy writes. */
  static final String TAG = "off-deploy";

  /** How long opening the target may take; restic itself retries for up to 15 minutes. */
  static final Duration OPEN = Duration.ofSeconds(30);

  private static final Duration SHORT = Duration.ofMinutes(5);
  private static final Duration LONG = Duration.ofDays(1);
  private static final List<String> WAIT_FOR_LOCK = List.of("--retry-lock", "5m");
  private static final int NO_REPOSITORY = 10;
  private static final int WRONG_PASSWORD = 12;
  private static final int INCOMPLETE = 3;
  private static final int CAUSE_LENGTH = 400;
  private static final String NO_BUCKET = "bucket does not exist";
  private static final Pattern RETRY =
      Pattern.compile("returned error, retrying after [^:]*: (.*)");
  private static final Pattern PREFIX =
      Pattern.compile("^(?:(?:Fatal|Stat|subprocess [a-z_]+): )+");
  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** What {@link #open} found. */
  enum Repository {
    /** A repository the password opens. */
    THERE,
    /** The target can be reached, but holds no repository. */
    MISSING
  }

  /**
   * A snapshot in the repository.
   *
   * @param id the full id
   * @param shortId the short id
   * @param time its time
   * @param tags its tags
   */
  record Snapshot(String id, String shortId, Instant time, List<String> tags) {
    /** The value of the tag {@code <name>:<value>}, or an empty text. */
    String tag(String name) {
      return tags.stream()
          .filter(t -> t.startsWith(name + ":"))
          .map(t -> t.substring(name.length() + 1))
          .findFirst()
          .orElse("");
    }
  }

  /**
   * What a snapshot was made of.
   *
   * @param id the full id
   * @param bytes the bytes read
   */
  record Written(String id, long bytes) {}

  private final BackupSettings settings;
  private final Programs programs;
  private final Map<String, String> environment;

  private Restic(BackupSettings settings, Programs programs, Map<String, String> environment) {
    this.settings = settings;
    this.programs = programs;
    this.environment = Map.copyOf(environment);
  }

  /**
   * Prepares restic: writes the S3 store's credentials to memory.
   *
   * @param settings the settings
   * @param programs runs restic
   * @return restic
   * @throws BackupException if a credential is missing
   */
  static Restic of(BackupSettings settings, Programs programs) throws BackupException {
    BackupSettings.Paths paths = settings.paths();
    Path password = paths.deploymentSecrets().resolve(BackupRegistration.PASSWORD);
    if (!Files.isRegularFile(password)) {
      throw new BackupException(
          "opening the target", "secrets/" + BackupRegistration.PASSWORD + " is missing");
    }
    Map<String, String> environment = new HashMap<>();
    try {
      Files.createDirectories(paths.run());
      Files.createDirectories(paths.state().resolve("tmp"));
      if (settings.target().s3()) {
        String key =
            Files.readString(
                    paths.deploymentSecrets().resolve(BackupRegistration.S3_SECRET_KEY),
                    StandardCharsets.UTF_8)
                .strip();
        Path credentials = paths.run().resolve("s3-credentials");
        writePrivate(
            credentials,
            "[default]\naws_access_key_id = `"
                + settings.accessKeyId()
                + "`\naws_secret_access_key = `"
                + key
                + "`\n");
        environment.put("AWS_SHARED_CREDENTIALS_FILE", credentials.toString());
      }
    } catch (IOException e) {
      throw new BackupException(
          "opening the target",
          "the credentials cannot be prepared (" + e.getClass().getSimpleName() + ")");
    }
    environment.put("RESTIC_REPOSITORY", settings.repository());
    environment.put("RESTIC_PASSWORD_FILE", password.toString());
    environment.put("RESTIC_CACHE_DIR", paths.state().resolve("cache").toString());
    environment.put("TMPDIR", paths.state().resolve("tmp").toString());
    environment.put("TZ", "UTC");
    // restic's own share of the container's memory; the rest is for this program and buffers
    environment.put("GOMEMLIMIT", Long.toString(settings.memory() / 5 * 2));
    return new Restic(settings, programs, environment);
  }

  /** Writes a file only this container's user can read. */
  static void writePrivate(Path file, String text) throws IOException {
    Files.deleteIfExists(file);
    Files.createFile(
        file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.WRITE);
  }

  /** What restic says on standard error, reduced to the cause and the files it could not read. */
  private static final class Errors {
    private String last = "";
    private String retry = "";
    private String exit = "";
    private String unread = "";

    boolean add(String line) {
      String text = line.strip();
      if (text.isEmpty()) {
        return false;
      }
      Matcher matcher = RETRY.matcher(text);
      if (matcher.find()) {
        retry = matcher.group(1);
        return retry.contains(NO_BUCKET);
      }
      JsonNode json = json(text);
      if (json == null) {
        last = text;
        return false;
      }
      String type = json.path("message_type").asString("");
      if (type.equals("exit_error")) {
        exit = json.path("message").asString("");
      } else if (type.equals("error")) {
        String message = json.path("error").path("message").asString("");
        if (!message.contains("no such file or directory") && unread.isEmpty()) {
          unread = message.isEmpty() ? "a file cannot be read" : message;
        }
      }
      return false;
    }

    private static @Nullable JsonNode json(String text) {
      if (!text.startsWith("{")) {
        return null;
      }
      try {
        return JSON.readTree(text);
      } catch (JacksonException e) {
        return null;
      }
    }

    String cause(boolean timedOut) {
      String cause;
      if (timedOut && !retry.isEmpty()) {
        cause = retry;
      } else if (!unread.isEmpty()) {
        cause = unread;
      } else if (!exit.isEmpty()) {
        cause = exit;
      } else {
        cause = last.isEmpty() ? retry : last;
      }
      return cause.isEmpty() ? "restic failed without a message" : cause;
    }
  }

  private Programs.Result restic(Duration timeout, Errors errors, List<String> arguments) {
    List<String> command = new ArrayList<>(List.of("restic"));
    command.addAll(arguments);
    return programs.run(command, environment, timeout, errors::add);
  }

  /** One line for people: the target instead of the container's path, no line breaks. */
  private String clean(String cause) {
    String text = cause.replaceAll("\\s+", " ").strip();
    text = PREFIX.matcher(text).replaceFirst("");
    if (!settings.target().s3()) {
      text = text.replace(settings.paths().target().toString(), settings.target().text());
    }
    return text.length() > CAUSE_LENGTH ? text.substring(0, CAUSE_LENGTH) + "…" : text;
  }

  private Programs.Result require(String step, Duration timeout, List<String> arguments)
      throws BackupException {
    Errors errors = new Errors();
    Programs.Result result = restic(timeout, errors, arguments);
    if (result.exitCode() != 0) {
      throw failed(step, result, errors);
    }
    return result;
  }

  private BackupException failed(String step, Programs.Result result, Errors errors) {
    if (result.exitCode() == WRONG_PASSWORD) {
      return new BackupException(
          step,
          "wrong password: secrets/"
              + BackupRegistration.PASSWORD
              + " does not open the backups at "
              + settings.target().text());
    }
    return new BackupException(step, clean(errors.cause(result.exitCode() == Programs.NOT_RUN)));
  }

  /**
   * Opens the repository, within {@link #OPEN}.
   *
   * @return whether there is one
   * @throws BackupException if the target cannot be reached or the password is wrong
   */
  Repository open() throws BackupException {
    if (!settings.target().s3() && !Files.isDirectory(settings.paths().target())) {
      throw new BackupException(
          "opening the target", "the folder " + settings.target().text() + " does not exist");
    }
    Errors errors = new Errors();
    Programs.Result result = restic(OPEN, errors, List.of("cat", "config", "--json", "--no-lock"));
    if (result.exitCode() == 0) {
      return Repository.THERE;
    }
    if (result.exitCode() == NO_REPOSITORY || errors.retry.contains(NO_BUCKET)) {
      return Repository.MISSING;
    }
    throw failed("opening the target", result, errors);
  }

  /** Creates the repository. */
  void create() throws BackupException {
    require("creating the repository", SHORT, List.of("init", "--json"));
  }

  /**
   * Removes the locks interrupted runs left behind: all if every one belongs to a container of this
   * stack that is gone, otherwise only those restic itself finds stale.
   *
   * @param own the host names of this stack's earlier containers; none of them runs now
   */
  void removeDeadLocks(java.util.Set<String> own) throws BackupException {
    String step = "opening the target";
    List<String> ids =
        require(step, SHORT, List.of("list", "locks", "--no-lock", "--quiet"))
            .out()
            .lines()
            .map(String::strip)
            .filter(l -> l.matches("[0-9a-f]{64}"))
            .toList();
    if (ids.isEmpty()) {
      return;
    }
    boolean dead = true;
    for (String id : ids) {
      Programs.Result lock =
          restic(SHORT, new Errors(), List.of("cat", "lock", id, "--no-lock", "--quiet"));
      JsonNode json = lock.exitCode() == 0 ? Errors.json(lock.out().strip()) : null;
      dead &= json != null && own.contains(json.path("hostname").asString(""));
    }
    require(
        step,
        SHORT,
        dead ? List.of("unlock", "--remove-all", "--quiet") : List.of("unlock", "--quiet"));
  }

  private List<String> backup(Instant time, List<String> tags) {
    List<String> arguments = new ArrayList<>(List.of("backup", "--json", "--quiet"));
    arguments.addAll(WAIT_FOR_LOCK);
    arguments.addAll(List.of("--host", settings.stack(), "--time", TIME.format(time)));
    arguments.add("--tag");
    arguments.add(TAG);
    for (String tag : tags) {
      arguments.add("--tag");
      arguments.add(tag);
    }
    return arguments;
  }

  /**
   * Saves files. A file that is deleted meanwhile is no error (EC-3); any other unread file is.
   *
   * @param step the step, for the failure
   * @param time the backup's time
   * @param tags the snapshot's tags
   * @param excludes patterns of files to leave out
   * @param paths the files and folders
   * @return the snapshot
   */
  Written files(
      String step, Instant time, List<String> tags, List<String> excludes, List<Path> paths)
      throws BackupException {
    List<String> arguments = backup(time, tags);
    for (String exclude : excludes) {
      arguments.add("--exclude");
      arguments.add(exclude);
    }
    arguments.add("--");
    paths.forEach(path -> arguments.add(path.toString()));
    Errors errors = new Errors();
    Programs.Result result = restic(LONG, errors, arguments);
    boolean onlyVanished = result.exitCode() == INCOMPLETE && errors.unread.isEmpty();
    if (result.exitCode() != 0 && !onlyVanished) {
      throw failed(step, result, errors);
    }
    return written(step, result);
  }

  /**
   * Saves the output of a program; if the program fails, nothing is saved.
   *
   * @param step the step, for the failure
   * @param time the backup's time
   * @param tags the snapshot's tags
   * @param name the name of the file in the snapshot
   * @param more variables for the program
   * @param command the program
   * @return the snapshot
   */
  Written output(
      String step,
      Instant time,
      List<String> tags,
      String name,
      Map<String, String> more,
      List<String> command)
      throws BackupException {
    List<String> arguments = new ArrayList<>(List.of("restic"));
    arguments.addAll(backup(time, tags));
    arguments.addAll(List.of("--stdin-filename", name, "--stdin-from-command", "--"));
    arguments.addAll(command);
    Map<String, String> variables = new HashMap<>(environment);
    variables.putAll(more);
    Errors errors = new Errors();
    String[] program = {""};
    Programs.Result result =
        programs.run(
            arguments,
            variables,
            LONG,
            line -> {
              // restic passes the program's own error lines through
              if (line.contains(command.get(0) + ": error:")) {
                program[0] = program[0].isEmpty() ? line : program[0];
              }
              return errors.add(line);
            });
    if (result.exitCode() != 0) {
      throw program[0].isEmpty()
          ? failed(step, result, errors)
          : new BackupException(step, clean(program[0]));
    }
    return written(step, result);
  }

  private static Written written(String step, Programs.Result result) throws BackupException {
    for (String line : result.out().split("\n", -1)) {
      JsonNode json = Errors.json(line.strip());
      if (json != null && json.path("message_type").asString("").equals("summary")) {
        String id = json.path("snapshot_id").asString("");
        if (!id.isEmpty()) {
          return new Written(id, json.path("total_bytes_processed").asLong(0));
        }
      }
    }
    throw new BackupException(step, "restic did not name the snapshot it wrote");
  }

  /**
   * The snapshots of this stack.
   *
   * @return the snapshots
   */
  List<Snapshot> snapshots() throws BackupException {
    String step = "listing the backups";
    Programs.Result result =
        require(
            step,
            SHORT,
            List.of("snapshots", "--json", "--no-lock", "--host", settings.stack(), "--tag", TAG));
    List<Snapshot> snapshots = new ArrayList<>();
    try {
      for (JsonNode entry : JSON.readTree(result.out())) {
        List<String> tags = new ArrayList<>();
        entry.path("tags").forEach(tag -> tags.add(tag.asString("")));
        snapshots.add(
            new Snapshot(
                entry.path("id").asString(""),
                entry.path("short_id").asString(""),
                OffsetDateTime.parse(entry.path("time").asString("")).toInstant(),
                List.copyOf(tags)));
      }
    } catch (JacksonException | java.time.format.DateTimeParseException e) {
      throw new BackupException(step, "restic's list cannot be read");
    }
    return snapshots;
  }

  /** Removes snapshots; their data stays until {@link #prune}. */
  void forget(List<String> ids) throws BackupException {
    List<String> arguments = new ArrayList<>(List.of("forget", "--quiet"));
    arguments.addAll(WAIT_FOR_LOCK);
    arguments.addAll(ids);
    require("removing old backups", LONG, arguments);
  }

  /** Frees the space of removed snapshots. */
  void prune() throws BackupException {
    List<String> arguments = new ArrayList<>(List.of("prune", "--quiet"));
    arguments.addAll(WAIT_FOR_LOCK);
    require("freeing the space of old backups", LONG, arguments);
  }

  /**
   * Writes a folder of a snapshot to a folder.
   *
   * @param step the step, for the failure
   * @param snapshot the snapshot's id
   * @param from the folder in the snapshot
   * @param into the folder to write to
   */
  void restore(String step, String snapshot, Path from, Path into) throws BackupException {
    List<String> arguments = new ArrayList<>(List.of("restore", "--json", "--quiet"));
    arguments.addAll(WAIT_FOR_LOCK);
    arguments.addAll(List.of("--target", into.toString(), snapshot + ":" + from));
    require(step, LONG, arguments);
  }

  /**
   * Pipes a file of a snapshot into a program.
   *
   * @param step the step, for the failure
   * @param snapshot the snapshot's id
   * @param name the file's name in the snapshot
   * @param more variables for the program
   * @param command the program
   */
  void dump(
      String step, String snapshot, String name, Map<String, String> more, List<String> command)
      throws BackupException {
    List<String> arguments = new ArrayList<>(List.of("restic", "dump", "--quiet"));
    arguments.addAll(WAIT_FOR_LOCK);
    arguments.addAll(List.of(snapshot, "/" + name));
    Map<String, String> variables = new HashMap<>(environment);
    variables.putAll(more);
    Errors errors = new Errors();
    String[] program = {""};
    Programs.Result result =
        programs.pipe(
            arguments,
            command,
            variables,
            LONG,
            line -> {
              if (line.contains(command.get(0) + ": error:")) {
                program[0] = program[0].isEmpty() ? line : program[0];
              }
              return errors.add(line);
            });
    if (result.exitCode() != 0) {
      throw program[0].isEmpty()
          ? failed(step, result, errors)
          : new BackupException(step, clean(program[0]));
    }
  }

  /**
   * The complete backups among snapshots, newest first: those whose manifest and all parts are
   * there.
   *
   * @param snapshots the snapshots of one stack
   * @return the backups
   */
  static List<Backup> complete(List<Snapshot> snapshots) {
    List<Backup> backups = new ArrayList<>();
    for (Snapshot manifest : snapshots) {
      if (!manifest.tag("part").equals(BackupJob.MANIFEST)) {
        continue;
      }
      String run = manifest.tag("run");
      long parts = snapshots.stream().filter(s -> s.tag("run").equals(run)).count() - 1;
      if (parts != number(manifest.tag("parts"))) {
        continue;
      }
      String blobStore = manifest.tag("blob-store");
      backups.add(
          new Backup(
              manifest.shortId(),
              run,
              manifest.time(),
              manifest.tag("release"),
              manifest.tag("secrets").equals("on"),
              blobStore.isEmpty() ? StackRegistration.FILE : blobStore,
              number(manifest.tag("files")),
              number(manifest.tag("dumps"))));
    }
    backups.sort(java.util.Comparator.comparing(Backup::time).reversed());
    return backups;
  }

  private static long number(String text) {
    return text.matches("[0-9]{1,18}") ? Long.parseLong(text) : -1;
  }
}
