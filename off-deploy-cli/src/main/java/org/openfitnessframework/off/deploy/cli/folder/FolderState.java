package org.openfitnessframework.off.deploy.cli.folder;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Map;

/**
 * What a folder check or a setup step sees.
 *
 * @param folder the deployment folder, absolute
 * @param values every registered setting: its value in {@code .env} (or, in {@code setup}, the
 *     value it writes); empty when unset
 * @param tools Docker, owners and the registry
 * @param random the source of randomness for new secrets
 * @param now the time
 * @param setup whether {@code setup} runs (false: {@code check}, and {@code up} through it)
 */
public record FolderState(
    Path folder,
    Map<String, String> values,
    FolderTools tools,
    SecureRandom random,
    Instant now,
    boolean setup) {

  /** Copies the values. */
  public FolderState {
    values = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(values));
  }
}
