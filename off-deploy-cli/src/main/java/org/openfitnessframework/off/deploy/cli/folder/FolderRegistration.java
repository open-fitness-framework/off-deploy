package org.openfitnessframework.off.deploy.cli.folder;

import java.util.List;
import java.util.Map;

/**
 * What a feature adds to the deployment folder: its settings, secrets and rules. Each feature
 * implements this once and lists the class in {@code
 * META-INF/services/org.openfitnessframework.off.deploy.cli.folder.FolderRegistration}; {@code
 * setup} and {@code check} then handle them without changes of their own.
 */
public interface FolderRegistration {

  /**
   * The feature's settings.
   *
   * @return the settings, in the order they are written within their group
   */
  List<Setting> settings();

  /**
   * The feature's secrets.
   *
   * @return the secrets
   */
  default List<Secret> secrets() {
    return List.of();
  }

  /**
   * The feature's settings that got another name within the major version. The value under the old
   * name applies, with a warning (PROJ-11, AC-20).
   *
   * @return the new name by old name
   */
  default Map<String, String> renamed() {
    return Map.of();
  }

  /**
   * The feature's settings that were removed within the major version. They are ignored with a
   * warning (PROJ-11, AC-21).
   *
   * @return what the operator does now, as a sentence without its full stop, by name
   */
  default Map<String, String> removed() {
    return Map.of();
  }

  /**
   * The feature's checks across settings.
   *
   * @return the rules
   */
  default List<SettingsRule> rules() {
    return List.of();
  }

  /**
   * The feature's checks of the folder beyond its settings (files, accounts).
   *
   * @return the checks
   */
  default List<FolderCheck> folderChecks() {
    return List.of();
  }

  /**
   * The operator's files {@code setup} creates when they are missing and never changes.
   *
   * @return the content by file name
   */
  default Map<String, String> files() {
    return Map.of();
  }

  /**
   * The feature's folders that never go into git.
   *
   * @return entries for {@code .gitignore}, such as {@code packs/}
   */
  default List<String> ignored() {
    return List.of();
  }

  /**
   * What the feature adds to the folder in {@code setup} after the secrets and accounts file.
   *
   * @return the steps, in order
   */
  default List<SetupStep> setupSteps() {
    return List.of();
  }
}
