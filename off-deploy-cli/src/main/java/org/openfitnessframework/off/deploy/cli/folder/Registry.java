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
  private final List<Secret> secrets;
  private final List<SettingsRule> rules;
  private final List<FolderCheck> folderChecks;
  private final List<SetupStep> setupSteps;

  private Registry(List<FolderRegistration> registrations) {
    List<Setting> allSettings = new ArrayList<>();
    List<Secret> allSecrets = new ArrayList<>();
    List<SettingsRule> allRules = new ArrayList<>();
    List<FolderCheck> allChecks = new ArrayList<>();
    List<SetupStep> allSteps = new ArrayList<>();
    for (FolderRegistration registration : registrations) {
      allSettings.addAll(registration.settings());
      allSecrets.addAll(registration.secrets());
      allRules.addAll(registration.rules());
      allChecks.addAll(registration.folderChecks());
      allSteps.addAll(registration.setupSteps());
    }
    allSettings.sort(Comparator.comparingInt(s -> s.group().order()));
    Map<String, Setting> names = new LinkedHashMap<>();
    for (Setting setting : allSettings) {
      if (names.put(setting.name(), setting) != null) {
        throw new IllegalStateException("the setting " + setting.name() + " is registered twice");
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
    this.secrets = List.copyOf(allSecrets);
    this.rules = List.copyOf(allRules);
    this.folderChecks = List.copyOf(allChecks);
    this.setupSteps = List.copyOf(allSteps);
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
   * The steps {@code setup} runs after the secrets and accounts file.
   *
   * @return the steps
   */
  public List<SetupStep> setupSteps() {
    return setupSteps;
  }
}
