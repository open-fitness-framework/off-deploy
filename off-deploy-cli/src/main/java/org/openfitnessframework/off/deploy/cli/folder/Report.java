package org.openfitnessframework.off.deploy.cli.folder;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** What {@code setup} or {@code check} did and found, printed as text or as one JSON document. */
public final class Report {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final String command;
  private final boolean strict;
  private final List<String> created = new ArrayList<>();
  private final List<String> added = new ArrayList<>();
  private final List<String> replaced = new ArrayList<>();
  private final List<String> notes = new ArrayList<>();
  private final List<Finding> findings = new ArrayList<>();
  private final Map<String, Object> summary = new LinkedHashMap<>();

  Report(String command, boolean strict) {
    this.command = command;
    this.strict = strict;
  }

  List<Finding> findings() {
    return findings;
  }

  void created(String what) {
    created.add(what);
  }

  void added(String what) {
    added.add(what);
  }

  void replaced(String line) {
    replaced.add(line);
  }

  void note(String note) {
    notes.add(note);
  }

  void summary(String key, Object value) {
    summary.put(key, value);
  }

  /**
   * The files created.
   *
   * @return the files, relative to the folder
   */
  public List<String> created() {
    return List.copyOf(created);
  }

  /**
   * What was added to existing files.
   *
   * @return one entry per addition
   */
  public List<String> added() {
    return List.copyOf(added);
  }

  /**
   * What was replaced, one line each (only the OFE's signing key of another issuer).
   *
   * @return one line per replacement
   */
  public List<String> replaced() {
    return List.copyOf(replaced);
  }

  /**
   * The findings.
   *
   * @return errors and warnings in the order found
   */
  public List<Finding> all() {
    return List.copyOf(findings);
  }

  /**
   * Whether the command fails: an error, or with {@code --strict} a host warning.
   *
   * @return true if it fails
   */
  boolean failed() {
    return exitCode() != 0;
  }

  /**
   * The exit code: 4 for an unreachable dependency, 2 for another error or a host warning with
   * {@code --strict}, otherwise 0.
   *
   * @return the exit code
   */
  public int exitCode() {
    int code = 0;
    for (Finding finding : findings) {
      if (finding.level() == Finding.Level.ERROR) {
        code = Math.max(code, finding.exitCode());
      } else if (strict && finding.strict()) {
        code = Math.max(code, 2);
      }
    }
    return code;
  }

  /**
   * Prints the report.
   *
   * @param out results
   * @param err errors and warnings
   * @param json whether to print one JSON document to {@code out} instead
   */
  public void print(PrintWriter out, PrintWriter err, boolean json) {
    if (json) {
      out.println(JSON.writeValueAsString(document()));
      out.flush();
      return;
    }
    for (Finding finding : findings) {
      err.println(finding.line() + ".");
    }
    for (String file : created) {
      out.println("created " + file);
    }
    for (String addition : added) {
      out.println("added " + addition);
    }
    for (String line : replaced) {
      out.println(line);
    }
    for (String note : notes) {
      out.println(note);
    }
    if (command.equals("setup")
        && !failed()
        && created.isEmpty()
        && added.isEmpty()
        && replaced.isEmpty()) {
      out.println("Nothing was added: the folder already has every setting and secret.");
    }
    if (!summary.isEmpty()) {
      printSummary(out);
    }
    if (command.equals("check") && !failed()) {
      out.println("The folder is valid.");
    }
    out.flush();
    err.flush();
  }

  private void printSummary(PrintWriter out) {
    for (Map.Entry<String, Object> entry : summary.entrySet()) {
      if (entry.getValue() instanceof Map<?, ?> map) {
        for (Map.Entry<?, ?> host : map.entrySet()) {
          out.println(String.format("%-11s %s", "Host " + host.getKey(), host.getValue()));
        }
      } else {
        out.println(String.format("%-11s %s", label(entry.getKey()), entry.getValue()));
      }
    }
  }

  private static String label(String key) {
    return switch (key) {
      case "release" -> "Release";
      case "mode" -> "Mode";
      case "stackName" -> "Stack name";
      default -> key;
    };
  }

  private Map<String, Object> document() {
    Map<String, Object> document = new LinkedHashMap<>();
    document.put("command", command);
    document.put("exitCode", exitCode());
    document.putAll(summary);
    document.put("created", created);
    document.put("added", added);
    document.put("replaced", replaced);
    document.put("notes", notes);
    List<Map<String, Object>> warnings = new ArrayList<>();
    List<Map<String, Object>> errors = new ArrayList<>();
    for (Finding finding : findings) {
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("code", finding.code());
      entry.put("message", finding.message() + ".");
      if (finding.level() == Finding.Level.ERROR) {
        errors.add(entry);
      } else {
        entry.put("failsWithStrict", finding.strict());
        warnings.add(entry);
      }
    }
    document.put("warnings", warnings);
    document.put("errors", errors);
    return document;
  }
}
