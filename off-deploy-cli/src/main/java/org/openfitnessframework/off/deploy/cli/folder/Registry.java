package org.openfitnessframework.off.deploy.cli.folder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;

/** Every setting, secret and rule the features of this release registered. */
public final class Registry {

  private final List<Setting> settings;
  private final Map<String, Setting> byName;
  private final Map<String, String> renamed;
  private final Map<String, String> removed;
  private final List<Secret> secrets;
  private final List<SettingsRule> rules;
  private final List<FolderCheck> folderChecks;
  private final List<SetupStep> setupSteps;
  private final Map<String, String> files;
  private final List<String> ignored;

  private Registry(List<FolderRegistration> registrations) {
    List<Setting> allSettings = new ArrayList<>();
    Map<String, String> allRenamed = new LinkedHashMap<>();
    Map<String, String> allRemoved = new LinkedHashMap<>();
    List<Secret> allSecrets = new ArrayList<>();
    List<SettingsRule> allRules = new ArrayList<>();
    List<FolderCheck> allChecks = new ArrayList<>();
    List<SetupStep> allSteps = new ArrayList<>();
    Map<String, String> allFiles = new LinkedHashMap<>();
    List<String> allIgnored = new ArrayList<>();
    for (FolderRegistration registration : registrations) {
      allSettings.addAll(registration.settings());
      allRenamed.putAll(registration.renamed());
      allRemoved.putAll(registration.removed());
      allSecrets.addAll(registration.secrets());
      allRules.addAll(registration.rules());
      allChecks.addAll(registration.folderChecks());
      allSteps.addAll(registration.setupSteps());
      allFiles.putAll(registration.files());
      allIgnored.addAll(registration.ignored());
    }
    allSettings.sort(Comparator.comparingInt(s -> s.group().order()));
    Map<String, Setting> names = new LinkedHashMap<>();
    for (Setting setting : allSettings) {
      if (names.put(setting.name(), setting) != null) {
        throw new IllegalStateException("the setting " + setting.name() + " is registered twice");
      }
    }
    for (Map.Entry<String, String> entry : allRenamed.entrySet()) {
      if (names.containsKey(entry.getKey()) || !names.containsKey(entry.getValue())) {
        throw new IllegalStateException(
            "the setting " + entry.getKey() + " cannot be renamed to " + entry.getValue());
      }
    }
    for (String name : allRemoved.keySet()) {
      if (names.containsKey(name) || allRenamed.containsKey(name)) {
        throw new IllegalStateException("the removed setting " + name + " is still registered");
      }
    }
    Set<String> files = new HashSet<>();
    for (Secret secret : allSecrets) {
      if (!files.add(secret.fileName())) {
        throw new IllegalStateException("the secret " + secret.fileName() + " is registered twice");
      }
    }
    this.settings = List.copyOf(allSettings);
    this.byName = Map.copyOf(names);
    this.renamed = Map.copyOf(allRenamed);
    this.removed = Map.copyOf(allRemoved);
    this.secrets = List.copyOf(allSecrets);
    this.rules = List.copyOf(allRules);
    this.folderChecks = List.copyOf(allChecks);
    this.setupSteps = List.copyOf(allSteps);
    this.files = java.util.Collections.unmodifiableMap(allFiles);
    this.ignored = List.copyOf(allIgnored);
  }

  /**
   * The registrations found on the class path.
   *
   * @return the registry
   */
  public static Registry load() {
    List<FolderRegistration> registrations = new ArrayList<>();
    ServiceLoader.load(FolderRegistration.class, Registry.class.getClassLoader())
        .forEach(registrations::add);
    return of(registrations);
  }

  /**
   * A registry of the given registrations.
   *
   * @param registrations the registrations, in order
   * @return the registry
   * @throws IllegalStateException if a setting or secret is registered twice
   */
  public static Registry of(List<FolderRegistration> registrations) {
    return new Registry(registrations);
  }

  /**
   * The settings, ordered by group, then in the order they were registered.
   *
   * @return the settings
   */
  public List<Setting> settings() {
    return settings;
  }

  /**
   * A setting by name.
   *
   * @param name the key
   * @return the setting, if registered
   */
  public Optional<Setting> setting(String name) {
    return Optional.ofNullable(byName.get(name));
  }

  /**
   * The settings that got another name.
   *
   * @return the new name by old name
   */
  public Map<String, String> renamed() {
    return renamed;
  }

  /**
   * The settings that were removed.
   *
   * @return what the operator does now, by name
   */
  public Map<String, String> removed() {
    return removed;
  }

  /**
   * Every registered setting's value: the given one, else its default. A deployment folder of an
   * earlier release lacks later settings, which then have their defaults (PROJ-11, AC-19).
   *
   * @param given the settings found in {@code .env}
   * @return the values, in the settings' order
   */
  public Map<String, String> effective(Map<String, String> given) {
    Map<String, String> known = new LinkedHashMap<>();
    for (Setting setting : settings) {
      if (setting.derivedDefault() == null) {
        known.put(setting.name(), setting.defaultValue());
      }
    }
    known.putAll(given);
    Map<String, String> values = new LinkedHashMap<>();
    for (Setting setting : settings) {
      String value = given.get(setting.name());
      values.put(setting.name(), value == null ? setting.defaultFor(known) : value);
    }
    return values;
  }

  /**
   * The secrets.
   *
   * @return the secrets
   */
  public List<Secret> secrets() {
    return secrets;
  }

  /**
   * The rules across settings.
   *
   * @return the rules
   */
  public List<SettingsRule> rules() {
    return rules;
  }

  /**
   * The checks of the folder beyond its settings.
   *
   * @return the checks
   */
  public List<FolderCheck> folderChecks() {
    return folderChecks;
  }

  /**
   * The operator's files {@code setup} creates when they are missing.
   *
   * @return the content by file name
   */
  public Map<String, String> files() {
    return files;
  }

  /**
   * The folders besides {@code secrets/} that never go into git.
   *
   * @return entries for {@code .gitignore}
   */
  public List<String> ignored() {
    return ignored;
  }

  /**
   * The steps {@code setup} runs after the secrets and accounts file.
   *
   * @return the steps
   */
  public List<SetupStep> setupSteps() {
    return setupSteps;
  }
}
