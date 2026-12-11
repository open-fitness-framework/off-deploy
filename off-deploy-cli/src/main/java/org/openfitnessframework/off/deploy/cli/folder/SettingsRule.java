package org.openfitnessframework.off.deploy.cli.folder;

import java.util.List;
import java.util.Map;

/** A check across several settings, registered with them. */
@FunctionalInterface
public interface SettingsRule {

  /**
   * Checks the settings.
   *
   * @param values the value of every registered setting in {@code .env}; empty when unset
   * @return the problems found, empty if none
   */
  List<Finding> check(Map<String, String> values);
}
