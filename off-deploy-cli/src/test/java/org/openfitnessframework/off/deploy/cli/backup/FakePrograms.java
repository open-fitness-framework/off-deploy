package org.openfitnessframework.off.deploy.cli.backup;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/** restic and the PostgreSQL client for tests: a repository in memory with restic's answers. */
final class FakePrograms implements Programs {

  /**
   * What a program answers instead of the usual.
   *
   * @param exitCode the exit code
   * @param errors the lines on standard error
   */
  record Answer(int exitCode, List<String> errors) {
    Answer(int exitCode, String... errors) {
      this(exitCode, List.of(errors));
    }
  }

  static final class Stored {
    final String id;
    final String time;
    final String host;
    final List<String> tags;
    final List<String> paths;

    Stored(String id, String time, String host, List<String> tags, List<String> paths) {
      this.id = id;
      this.time = time;
      this.host = host;
      this.tags = tags;
      this.paths = paths;
    }

    String part() {
      return tags.stream().filter(t -> t.startsWith("part:")).findFirst().orElse("");
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();

  boolean repository;
  final List<Stored> stored = new ArrayList<>();
  final Map<String, String> locks = new LinkedHashMap<>();
  final List<List<String>> calls = new ArrayList<>();
  final List<Map<String, String>> environments = new ArrayList<>();
  Function<String, @Nullable Answer> override = line -> null;
  private int count;

  List<String> lines() {
    return calls.stream().map(call -> String.join(" ", call)).toList();
  }

  /** The parts written so far, in order. */
  List<String> parts() {
    return stored.stream().map(Stored::part).toList();
  }

  private static List<String> options(List<String> command, String name) {
    List<String> values = new ArrayList<>();
    for (int i = 0; i < command.size() - 1; i++) {
      if (command.get(i).equals(name)) {
        values.add(command.get(i + 1));
      }
    }
    return values;
  }

  @Override
  public Result run(
      List<String> command,
      Map<String, String> environment,
      Duration timeout,
      Predicate<String> errors) {
    calls.add(command);
    environments.add(new HashMap<>(environment));
    Answer answer = override.apply(String.join(" ", command));
    if (answer != null && answer.exitCode() == 3) {
      // a snapshot without some files: a real process, so that the real Programs hands on its
      // output
      return Programs.system()
          .run(
              List.of("sh", "-c", "printf '%s\\n' \"$ERRORS\" >&2; printf %s \"$OUT\"; exit 3"),
              Map.of("ERRORS", String.join("\n", answer.errors()), "OUT", backup(command)),
              timeout,
              errors);
    }
    if (answer != null) {
      for (String line : answer.errors()) {
        if (errors.test(line)) {
          return new Result(NOT_RUN, "");
        }
      }
      if (answer.exitCode() != 0) {
        return new Result(answer.exitCode(), "");
      }
    }
    return switch (command.get(1)) {
      case "cat" ->
          command.get(2).equals("lock")
              ? new Result(0, "{\"hostname\":\"" + locks.get(command.get(3)) + "\"}")
              : new Result(repository ? 0 : 10, "");
      case "init" -> {
        repository = true;
        yield new Result(0, "");
      }
      case "list" -> new Result(0, String.join("\n", locks.keySet()));
      case "unlock" -> {
        if (command.contains("--remove-all")) {
          locks.clear();
        }
        yield new Result(0, "");
      }
      case "backup" -> new Result(0, backup(command));
      case "snapshots" -> new Result(0, snapshots(options(command, "--host").get(0)));
      case "forget" -> {
        stored.removeIf(s -> command.contains(s.id));
        yield new Result(0, "");
      }
      default -> new Result(0, "");
    };
  }

  private String backup(List<String> command) {
    String id = String.format("%08x", ++count).repeat(8);
    int paths = command.indexOf("--");
    add(
        id,
        LocalDateTime.parse(
                options(command, "--time").get(0),
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
            .toInstant(ZoneOffset.UTC)
            .toString(),
        options(command, "--host").get(0),
        options(command, "--tag"),
        command.subList(paths + 1, command.size()));
    return "{\"message_type\":\"summary\",\"snapshot_id\":\""
        + id
        + "\",\"total_bytes_processed\":100}\n";
  }

  void add(String id, String time, String host, List<String> tags, List<String> paths) {
    stored.add(new Stored(id, time, host, List.copyOf(tags), List.copyOf(paths)));
  }

  private String snapshots(String host) {
    List<Map<String, Object>> entries = new ArrayList<>();
    for (Stored snapshot : stored) {
      if (snapshot.host.equals(host)) {
        entries.add(
            Map.of(
                "id", snapshot.id,
                "short_id", snapshot.id.substring(0, 8),
                "time", snapshot.time,
                "tags", snapshot.tags));
      }
    }
    return JSON.writeValueAsString(entries);
  }

  @Override
  public Result pipe(
      List<String> from,
      List<String> into,
      Map<String, String> environment,
      Duration timeout,
      Predicate<String> errors) {
    List<String> both = new ArrayList<>(from);
    both.add("|");
    both.addAll(into);
    return run(both, environment, timeout, errors);
  }
}
