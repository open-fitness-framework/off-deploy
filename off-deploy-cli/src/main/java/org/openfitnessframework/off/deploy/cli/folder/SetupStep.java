package org.openfitnessframework.off.deploy.cli.folder;

/**
 * Something a feature adds to the folder in {@code setup}, after the settings, secrets and {@code
 * accounts.yaml} are written; runs again on every {@code setup} and changes nothing when there is
 * nothing to do.
 */
@FunctionalInterface
public interface SetupStep {

  /**
   * Adds what is missing.
   *
   * @param state the folder and its settings
   * @param report receives what was created or added, and problems
   * @throws WriteFailure if a file cannot be written
   */
  void apply(FolderState state, Report report) throws WriteFailure;
}
