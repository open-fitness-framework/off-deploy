package org.openfitnessframework.off.deploy.cli.folder;

import java.util.List;

/**
 * A check of the deployment folder beyond its settings, registered by a feature: run by {@code
 * check} (and so by {@code up}), and by {@code setup} before it writes anything, where an error
 * stops it.
 */
@FunctionalInterface
public interface FolderCheck {

  /**
   * Checks the folder; changes nothing.
   *
   * @param state the folder and its settings
   * @param findings receives the problems
   */
  void check(FolderState state, List<Finding> findings);
}
