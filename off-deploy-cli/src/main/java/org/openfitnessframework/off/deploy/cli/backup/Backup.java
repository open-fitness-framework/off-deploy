package org.openfitnessframework.off.deploy.cli.backup;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * A complete backup of a stack.
 *
 * @param id its id, the short id of its manifest
 * @param run what its parts have in common
 * @param time when it was started
 * @param release the off-deploy release that made it
 * @param secrets whether it includes {@code secrets/}
 * @param blobStore the value of {@code OFC_BLOB_STORE}
 * @param files the bytes of its files
 * @param dumps the bytes of its database dumps
 */
public record Backup(
    String id,
    String run,
    Instant time,
    String release,
    boolean secrets,
    String blobStore,
    long files,
    long dumps) {

  /**
   * Its size before compression.
   *
   * @return the bytes of its files and dumps
   */
  public long size() {
    return files + dumps;
  }

  /**
   * As the container's steps print it.
   *
   * @return the fields
   */
  Map<String, Object> json() {
    Map<String, Object> json = new LinkedHashMap<>();
    json.put("id", id);
    json.put("run", run);
    json.put("time", time.toString());
    json.put("release", release);
    json.put("secrets", secrets);
    json.put("blobStore", blobStore);
    json.put("files", files);
    json.put("dumps", dumps);
    return json;
  }

  /**
   * Reads what {@link #json} gave.
   *
   * @param json the fields
   * @return the backup
   */
  static Backup of(JsonNode json) {
    return new Backup(
        json.path("id").asString(""),
        json.path("run").asString(""),
        Instant.parse(json.path("time").asString("")),
        json.path("release").asString(""),
        json.path("secrets").asBoolean(false),
        json.path("blobStore").asString(""),
        json.path("files").asLong(0),
        json.path("dumps").asLong(0));
  }

  /**
   * A size for people.
   *
   * @param bytes the bytes
   * @return e.g. {@code 1.2 GB}
   */
  static String readable(long bytes) {
    if (bytes < 1000) {
      return bytes + " B";
    }
    double value = bytes;
    int unit = -1;
    while (value >= 999.95 && unit < 3) {
      value /= 1000;
      unit++;
    }
    return String.format(java.util.Locale.ROOT, "%.1f %sB", value, "kMGT".charAt(unit));
  }
}
