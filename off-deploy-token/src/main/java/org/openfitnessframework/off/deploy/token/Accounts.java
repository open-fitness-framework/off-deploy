package org.openfitnessframework.off.deploy.token;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Collection;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Checks the deployment folder's {@code accounts.yaml}.
 *
 * <p>For now only the frame is checked: a mapping with exactly the key {@code accounts}, holding a
 * list of mappings. Unknown top-level keys are errors. The fields of an account are checked by the
 * feature that issues tokens to accounts.
 */
public final class Accounts {

  private static final YAMLMapper MAPPER =
      YAMLMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

  private Accounts() {}

  /**
   * Reads and checks the accounts file.
   *
   * @param file the accounts file
   * @return the number of accounts
   * @throws TokenFileException if the file is missing, unreadable or not well formed
   */
  public static int check(Path file) throws TokenFileException {
    byte[] bytes;
    try {
      bytes = Files.readAllBytes(file);
    } catch (NoSuchFileException e) {
      throw new TokenFileException("the accounts file " + file + " is missing");
    } catch (AccessDeniedException e) {
      throw new TokenFileException("the accounts file " + file + " cannot be read: no access");
    } catch (IOException e) {
      throw new TokenFileException("the accounts file " + file + " cannot be read");
    }
    JsonNode root;
    try {
      root = MAPPER.readTree(bytes);
    } catch (JacksonException e) {
      throw invalid(file, "it is not valid YAML");
    }
    if (root == null || !root.isObject()) {
      throw invalid(file, "it must be a mapping with the key \"accounts\"");
    }
    Collection<String> keys = root.propertyNames();
    for (String key : keys) {
      if (!key.equals("accounts")) {
        throw invalid(file, "\"" + key + "\" is not a known key");
      }
    }
    JsonNode accounts = root.get("accounts");
    if (accounts == null || !accounts.isArray()) {
      throw invalid(file, "\"accounts\" must be a list");
    }
    for (int i = 0; i < accounts.size(); i++) {
      if (!accounts.get(i).isObject()) {
        throw invalid(file, "account " + (i + 1) + " must be a mapping");
      }
    }
    return accounts.size();
  }

  private static TokenFileException invalid(Path file, String reason) {
    return new TokenFileException("the accounts file " + file + " is not valid: " + reason);
  }
}
