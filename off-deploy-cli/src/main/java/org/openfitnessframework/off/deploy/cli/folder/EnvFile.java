package org.openfitnessframework.off.deploy.cli.folder;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The settings file {@code .env}, read the way Docker Compose reads it: {@code KEY=value} lines,
 * blank lines and {@code #} comments, CRLF or LF, optional {@code export} prefixes, values in
 * double or single quotes, and {@code #} comments after an unquoted value.
 */
final class EnvFile {

  private static final Pattern LINE =
      Pattern.compile("\\s*(?:export\\s+)?([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*(.*)");
  private static final Pattern PLAIN = Pattern.compile("[A-Za-z0-9._:/@+=,<>-]*");

  /**
   * One setting line.
   *
   * @param line the line number, from 1
   * @param key the key
   * @param value the value without quotes
   */
  record Entry(int line, String key, String value) {}

  private final String text;
  private final List<Entry> entries;
  private final List<Integer> invalidLines;
  private final String lineSeparator;

  private EnvFile(
      String text, List<Entry> entries, List<Integer> invalidLines, String lineSeparator) {
    this.text = text;
    this.entries = List.copyOf(entries);
    this.invalidLines = List.copyOf(invalidLines);
    this.lineSeparator = lineSeparator;
  }

  static EnvFile parse(String text) {
    List<Entry> entries = new ArrayList<>();
    List<Integer> invalid = new ArrayList<>();
    String[] lines = text.split("\n", -1);
    for (int i = 0; i < lines.length; i++) {
      String line = lines[i];
      if (line.endsWith("\r")) {
        line = line.substring(0, line.length() - 1);
      }
      String stripped = line.strip();
      if (stripped.isEmpty() || stripped.startsWith("#")) {
        continue;
      }
      Matcher matcher = LINE.matcher(line);
      String value = matcher.matches() ? value(matcher.group(2)) : null;
      if (value == null) {
        invalid.add(i + 1);
      } else {
        entries.add(new Entry(i + 1, matcher.group(1), value));
      }
    }
    return new EnvFile(text, entries, invalid, text.contains("\r\n") ? "\r\n" : "\n");
  }

  private static @Nullable String value(String raw) {
    if (raw.startsWith("\"")) {
      StringBuilder value = new StringBuilder();
      for (int i = 1; i < raw.length(); i++) {
        char c = raw.charAt(i);
        if (c == '\\' && i + 1 < raw.length()) {
          char next = raw.charAt(++i);
          value.append(next == 'n' ? '\n' : next);
        } else if (c == '"') {
          return restIsComment(raw.substring(i + 1)) ? value.toString() : null;
        } else {
          value.append(c);
        }
      }
      return null;
    }
    if (raw.startsWith("'")) {
      int end = raw.indexOf('\'', 1);
      return end > 0 && restIsComment(raw.substring(end + 1)) ? raw.substring(1, end) : null;
    }
    int comment = raw.indexOf(" #");
    int tab = raw.indexOf("\t#");
    if (tab >= 0 && (comment < 0 || tab < comment)) {
      comment = tab;
    }
    return (comment >= 0 ? raw.substring(0, comment) : raw).strip();
  }

  private static boolean restIsComment(String rest) {
    String stripped = rest.strip();
    return stripped.isEmpty() || stripped.startsWith("#");
  }

  /**
   * The text with another value for a setting; every other character stays, also the value's quotes
   * and a comment after it.
   *
   * @param key the setting; the file has it
   * @param value the value, without characters that need quotes
   * @return the text
   */
  String with(String key, String value) {
    int offset = 0;
    int start = -1;
    int end = -1;
    for (String line : text.split("\n", -1)) {
      Matcher matcher =
          LINE.matcher(line.endsWith("\r") ? line.substring(0, line.length() - 1) : line);
      if (matcher.matches() && matcher.group(1).equals(key)) {
        String raw = matcher.group(2);
        char quote = raw.isEmpty() ? ' ' : raw.charAt(0);
        boolean quoted = quote == '"' || quote == '\'';
        start = offset + matcher.start(2) + (quoted ? 1 : 0);
        String old = value(raw);
        end =
            quoted
                ? offset + matcher.start(2) + raw.indexOf(quote, 1)
                : start + (old == null ? raw : old).length();
      }
      offset += line.length() + 1;
    }
    if (start < 0 || end < start) {
      throw new IllegalArgumentException(".env has no line for " + key);
    }
    return text.substring(0, start) + value + text.substring(end);
  }

  List<Entry> entries() {
    return entries;
  }

  List<Integer> invalidLines() {
    return invalidLines;
  }

  String text() {
    return text;
  }

  String lineSeparator() {
    return lineSeparator;
  }

  /**
   * The text to append so that the given lines follow the file's last line.
   *
   * @param lines the lines to add
   * @return the text, in the file's line endings
   */
  String appendix(List<String> lines) {
    StringBuilder appendix = new StringBuilder();
    if (!text.isEmpty() && !text.endsWith("\n")) {
      appendix.append(lineSeparator);
    }
    for (String line : lines) {
      appendix.append(line).append(lineSeparator);
    }
    return appendix.toString();
  }

  /**
   * The lines of a setting: three comment lines and {@code KEY=value}.
   *
   * @param setting the setting
   * @param value its value
   * @return the lines
   */
  static List<String> block(Setting setting, String value) {
    return List.of(
        "# " + setting.description() + ".",
        "# Default: " + setting.defaultText() + ".",
        "# Example: " + setting.name() + "=" + setting.example(),
        setting.name() + "=" + quote(value));
  }

  /**
   * The heading of a group.
   *
   * @param group the group
   * @return the lines
   */
  static List<String> heading(SettingsGroup group) {
    return List.of("# ==== " + group.title() + " ====", "");
  }

  static String quote(String value) {
    if (PLAIN.matcher(value).matches()) {
      return value;
    }
    if (value.indexOf('\'') < 0 && value.indexOf('\n') < 0) {
      return "'" + value + "'";
    }
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
  }
}
