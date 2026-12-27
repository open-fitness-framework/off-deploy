package org.openfitnessframework.off.deploy.cli.folder;

import java.util.List;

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
  default java.util.Map<String, String> files() {
    return java.util.Map.of();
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
