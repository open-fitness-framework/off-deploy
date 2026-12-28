package org.openfitnessframework.off.deploy.cli.folder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Checks {@code .env} against the registry. */
final class SettingsCheck {

  /**
   * The result of reading the settings.
   *
   * @param values the value of each registered setting found, in file order
   * @param missing the registered settings not in the file
   * @param findings the problems
   */
  record Result(Map<String, String> values, List<Setting> missing, List<Finding> findings) {

    boolean hasErrors() {
      return findings.stream().anyMatch(f -> f.level() == Finding.Level.ERROR);
    }
  }

  private SettingsCheck() {}

  /**
   * Reads the file: unreadable lines, duplicate, unknown, renamed and removed keys.
   *
   * @param file the settings file
   * @param registry the registry
   * @return the values and the findings
   */
  static Result read(EnvFile file, Registry registry) {
    List<Finding> findings = new ArrayList<>();
    for (int line : file.invalidLines()) {
      findings.add(
          Finding.error(
              "SETTING_LINE_INVALID",
              ".env line "
                  + line
                  + " is not a setting. Write it as KEY=value, or start it with # to make it a"
                  + " comment"));
    }
    Map<String, EnvFile.Entry> firsts = new HashMap<>();
    Map<String, String> values = new LinkedHashMap<>();
    for (EnvFile.Entry entry : file.entries()) {
      String removed = registry.removed().get(entry.key());
      if (removed != null) {
        findings.add(
            Finding.warning(
                "SETTING_REMOVED",
                entry.key()
                    + " (.env line "
                    + entry.line()
                    + ") is no longer a setting and is ignored. "
                    + removed
                    + ", then remove the line"));
        continue;
      }
      String name = registry.renamed().getOrDefault(entry.key(), entry.key());
      EnvFile.Entry first = firsts.putIfAbsent(name, entry);
      if (first != null && !first.key().equals(entry.key())) {
        findings.add(
            Finding.error(
                "SETTING_DUPLICATE",
                first.key()
                    + " (.env line "
                    + first.line()
                    + ") and "
                    + entry.key()
                    + " (line "
                    + entry.line()
                    + ") are the same setting, which is now called "
                    + name
                    + ". Keep only "
                    + name));
        continue;
      }
      if (first != null) {
        findings.add(
            Finding.error(
                "SETTING_DUPLICATE",
                entry.key()
                    + " is set twice in .env, on lines "
                    + first.line()
                    + " and "
                    + entry.line()
                    + ". Remove one of them"));
        continue;
      }
      if (!name.equals(entry.key())) {
        findings.add(
            Finding.warning(
                "SETTING_RENAMED",
                entry.key()
                    + " (.env line "
                    + entry.line()
                    + ") is now called "
                    + name
                    + ". Its value still applies; rename it in .env"));
      }
      if (registry.setting(name).isEmpty()) {
        String suggestion = suggestion(entry.key(), registry);
        findings.add(
            Finding.error(
                "SETTING_UNKNOWN",
                entry.key()
                    + " (.env line "
                    + entry.line()
                    + ") is not a setting"
                    + (suggestion == null ? "" : " (did you mean " + suggestion + "?)")
                    + ". Fix the name in .env or remove the line"));
        continue;
      }
      values.put(name, entry.value());
    }
    List<Setting> missing = new ArrayList<>();
    for (Setting setting : registry.settings()) {
      if (!values.containsKey(setting.name())) {
        missing.add(setting);
      }
    }
    return new Result(values, missing, findings);
  }

  /**
   * Checks the values: missing settings, each value's rule and the rules across settings.
   *
   * @param read the result of {@link #read}
   * @param registry the registry
   * @return the findings of {@code read} and of this check
   */
  static List<Finding> validate(Result read, Registry registry) {
    List<Finding> findings = new ArrayList<>(read.findings());
    Map<String, String> all = registry.effective(read.values());
    for (Setting setting : read.missing()) {
      if (setting.check(all.getOrDefault(setting.name(), "")) == null) {
        continue; // its default applies
      }
      findings.add(
          Finding.error(
              "SETTING_MISSING",
              setting.name()
                  + " is not in .env and has no default. Run off-deploy setup to add it, or add it"
                  + " yourself"));
    }
    for (Map.Entry<String, String> value : read.values().entrySet()) {
      Optional<Setting> setting = registry.setting(value.getKey());
      String broken = setting.isPresent() ? setting.get().check(value.getValue()) : null;
      if (broken != null) {
        findings.add(
            value.getValue().isEmpty()
                ? Finding.error(
                    "SETTING_MISSING",
                    value.getKey() + " has no value. Set it in .env, e.g. " + example(setting))
                : Finding.error(
                    "SETTING_INVALID",
                    value.getKey()
                        + " is "
                        + value.getValue()
                        + ", but it must "
                        + broken
                        + ". Fix it in .env"));
      }
    }
    for (SettingsRule rule : registry.rules()) {
      findings.addAll(rule.check(Map.copyOf(all)));
    }
    return findings;
  }

  private static String example(Optional<Setting> setting) {
    return setting.map(s -> s.name() + "=" + s.example()).orElse("");
  }

  static @Nullable String suggestion(String key, Registry registry) {
    String best = null;
    int bestDistance = 3;
    for (Setting setting : registry.settings()) {
      int distance = distance(key, setting.name());
      if (distance < bestDistance) {
        best = setting.name();
        bestDistance = distance;
      }
    }
    return best;
  }

  /** The optimal string alignment distance: edits, with swaps of neighbours counting as one. */
  static int distance(String a, String b) {
    int[][] d = new int[a.length() + 1][b.length() + 1];
    for (int i = 0; i <= a.length(); i++) {
      d[i][0] = i;
    }
    for (int j = 0; j <= b.length(); j++) {
      d[0][j] = j;
    }
    for (int i = 1; i <= a.length(); i++) {
      for (int j = 1; j <= b.length(); j++) {
        int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
        d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
        if (i > 1
            && j > 1
            && a.charAt(i - 1) == b.charAt(j - 2)
            && a.charAt(i - 2) == b.charAt(j - 1)) {
          d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
        }
      }
    }
    return d[a.length()][b.length()];
  }
}
