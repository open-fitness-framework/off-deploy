package org.openfitnessframework.off.deploy.cli.backup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The files of the volume {@code backup-state}: what the last attempt and the last success were,
 * when the next backup is due, and which containers ran backups. Losing them is harmless.
 */
final class BackupState {

  /** The last attempt and the last success; written while the lock is held. */
  static final String STATE = "state.json";

  /** The time of the next scheduled backup; written by the service only. */
  static final String NEXT = "next.json";

  /** The lock that keeps the backups of this stack apart. */
  static final String LOCK = ".lock";

  private static final String HOSTS = "hosts";
  private static final int MAX_HOSTS = 200;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * An attempt.
   *
   * @param started when it started
   * @param finished when it ended, or null while it runs (or if it was interrupted)
   * @param step the step that failed, or empty
   * @param cause the cause of the failure, or empty
   */
  record Attempt(Instant started, @Nullable Instant finished, String step, String cause) {
    boolean failed() {
      return !step.isEmpty();
    }
  }

  /**
   * A successful backup.
   *
   * @param target the target it went to
   * @param id its id
   * @param time its time
   * @param finished when it ended
   */
  record Success(String target, String id, Instant time, Instant finished) {}

  /**
   * The state.
   *
   * @param attempt the last attempt, or null
   * @param success the last success, or null
   * @param targets the targets that have a repository of this stack
   */
  record Content(@Nullable Attempt attempt, @Nullable Success success, List<String> targets) {

    /** Before the first backup. */
    static final Content EMPTY = new Content(null, null, List.of());

    /** The last success at a target. */
    @Nullable Success successAt(String target) {
      Success last = success;
      return last != null && last.target().equals(target) ? last : null;
    }

    Content with(Attempt next) {
      return new Content(next, success, targets);
    }

    Content with(Success next) {
      return new Content(attempt, next, targets);
    }

    Content withTarget(String target) {
      if (targets.contains(target)) {
        return this;
      }
      List<String> all = new ArrayList<>(targets);
      all.add(target);
      return new Content(attempt, success, List.copyOf(all));
    }
  }

  private final Path folder;

  BackupState(Path folder) {
    this.folder = folder;
  }

  /** The state; empty if there is none or it cannot be read. */
  Content read() {
    try {
      return parse(Files.readString(folder.resolve(STATE), StandardCharsets.UTF_8));
    } catch (IOException e) {
      return Content.EMPTY;
    }
  }

  /**
   * Reads the text of {@link #STATE}.
   *
   * @param text the text
   * @return the state; empty if it cannot be read
   */
  static Content parse(String text) {
    try {
      JsonNode json = JSON.readTree(text);
      JsonNode attempt = json.path("attempt");
      JsonNode success = json.path("success");
      List<String> targets = new ArrayList<>();
      json.path("targets").forEach(t -> targets.add(t.asString("")));
      return new Content(
          attempt.isObject()
              ? new Attempt(
                  time(attempt, "started"),
                  attempt.has("finished") ? time(attempt, "finished") : null,
                  attempt.path("step").asString(""),
                  attempt.path("cause").asString(""))
              : null,
          success.isObject()
              ? new Success(
                  success.path("target").asString(""),
                  success.path("id").asString(""),
                  time(success, "time"),
                  time(success, "finished"))
              : null,
          List.copyOf(targets));
    } catch (JacksonException | DateTimeException e) {
      return Content.EMPTY;
    }
  }

  private static Instant time(JsonNode json, String name) {
    return Instant.parse(json.path(name).asString(""));
  }

  void write(Content content) throws IOException {
    Map<String, Object> json = new LinkedHashMap<>();
    Attempt attempt = content.attempt();
    if (attempt != null) {
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("started", attempt.started().toString());
      Instant finished = attempt.finished();
      if (finished != null) {
        entry.put("finished", finished.toString());
      }
      entry.put("step", attempt.step());
      entry.put("cause", attempt.cause());
      json.put("attempt", entry);
    }
    Success success = content.success();
    if (success != null) {
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("target", success.target());
      entry.put("id", success.id());
      entry.put("time", success.time().toString());
      entry.put("finished", success.finished().toString());
      json.put("success", entry);
    }
    json.put("targets", content.targets());
    replace(STATE, JSON.writeValueAsString(json) + "\n");
  }

  void writeNext(Instant next) throws IOException {
    replace(NEXT, JSON.writeValueAsString(Map.of("next", next.toString())) + "\n");
  }

  private void replace(String name, String text) throws IOException {
    Path temp = folder.resolve("." + name + ".tmp");
    Files.writeString(temp, text, StandardCharsets.UTF_8);
    Files.move(
        temp,
        folder.resolve(name),
        StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING);
  }

  /**
   * Notes that a container uses the repository, and names those that did so before. The caller
   * holds the lock, so none of them runs any more.
   *
   * @param hostname this container
   * @return all host names, this one included
   */
  Set<String> join(String hostname) throws IOException {
    Path file = folder.resolve(HOSTS);
    Set<String> hosts = new LinkedHashSet<>();
    if (Files.exists(file)) {
      hosts.addAll(Files.readAllLines(file, StandardCharsets.UTF_8));
    }
    if (hosts.add(hostname)) {
      Files.writeString(
          file,
          hostname + "\n",
          StandardCharsets.UTF_8,
          StandardOpenOption.CREATE,
          StandardOpenOption.APPEND);
    }
    if (hosts.size() > MAX_HOSTS) {
      List<String> newest = new ArrayList<>(hosts).subList(hosts.size() - MAX_HOSTS, hosts.size());
      replace(HOSTS, String.join("\n", newest) + "\n");
    }
    return hosts;
  }
}
