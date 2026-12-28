package org.openfitnessframework.off.deploy.cli.folder;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * How a restore completes {@code .env} from the backup's: a setting the folder lacks is added with
 * the backup's value, a setting it has keeps its value (PROJ-10, AC-18).
 *
 * @param values the folder's settings, completed
 * @param added the settings to add, in the backup's order
 * @param differing the names of the settings whose values differ from the backup's
 * @param content the completed file
 */
public record EnvCompletion(
    Map<String, String> values, List<String> added, List<String> differing, String content) {

  /** Copies the collections. */
  public EnvCompletion {
    values = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(values));
    added = List.copyOf(added);
    differing = List.copyOf(differing);
  }

  /**
   * Compares the two files. Changes nothing.
   *
   * @param current the folder's {@code .env}
   * @param backup the backup's {@code .env}
   * @param registry the settings the folder's release knows
   * @return what to add and what differs
   */
  public static EnvCompletion of(byte[] current, byte[] backup, Registry registry) {
    EnvFile file = EnvFile.parse(new String(current, StandardCharsets.UTF_8));
    Map<String, String> values = new LinkedHashMap<>(SettingsCheck.read(file, registry).values());
    Map<String, String> saved =
        SettingsCheck.read(EnvFile.parse(new String(backup, StandardCharsets.UTF_8)), registry)
            .values();
    List<String> added = new ArrayList<>();
    List<String> differing = new ArrayList<>();
    List<String> lines = new ArrayList<>(List.of("", "# Added by off-deploy restore."));
    for (Map.Entry<String, String> entry : saved.entrySet()) {
      String name = entry.getKey();
      Optional<Setting> setting = registry.setting(name);
      if (name.equals(CoreRegistration.IMAGE) || setting.isEmpty()) {
        continue; // the folder names its release itself
      }
      String value = values.get(name);
      if (value == null) {
        values.put(name, entry.getValue());
        added.add(name);
        lines.add("");
        lines.addAll(EnvFile.block(setting.get(), entry.getValue()));
      } else if (!value.equals(entry.getValue())) {
        differing.add(name);
      }
    }
    String text = file.text() + (added.isEmpty() ? "" : file.appendix(lines));
    return new EnvCompletion(values, added, differing, text);
  }
}
