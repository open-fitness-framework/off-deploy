package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the deployment folder remembers about its releases, in {@value #FILE} in {@code secrets/}
 * (PROJ-11): the release the stack last ran with, the last upgrade and the backups of upgrades the
 * retention keeps. Never in git and never in a backup, because it describes this host's volumes.
 *
 * @param current the release the stack last ran with, or null if it never ran
 * @param upgrade the last upgrade, or null
 * @param kept the backups of earlier upgrades that are still protected
 */
public record ReleaseRecord(
    @Nullable StackRelease current, @Nullable Upgrade upgrade, List<UpgradeBackup> kept) {

  /** The record's file name in {@code secrets/}. */
  public static final String FILE = ".release.json";

  /** How long the retention does not remove an upgrade's backup (AC-17). */
  public static final Duration PROTECTED = Duration.ofDays(30);

  /** Nothing remembered. */
  public static final ReleaseRecord EMPTY = new ReleaseRecord(null, null, List.of());

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** How far an upgrade is. */
  public enum State {
    /** It has its backup, and the new release has not been ready yet. */
    STARTED,
    /** The new release was ready. */
    DONE,
    /** {@code rollback --yes} has begun to replace the data. */
    ROLLING_BACK,
    /** The previous release's data is back. */
    ROLLED_BACK
  }

  /**
   * The backup of an upgrade.
   *
   * @param id its id
   * @param time when it was made
   * @param target the value of {@code BACKUP_TARGET} it was made to
   */
  public record UpgradeBackup(String id, Instant time, String target) {}

  /**
   * An upgrade.
   *
   * @param from the release before
   * @param to the new release
   * @param backup the backup made before anything changed, or null after {@code --no-backup}
   * @param state how far it is
   */
  public record Upgrade(
      StackRelease from, StackRelease to, @Nullable UpgradeBackup backup, State state) {

    /**
     * The same upgrade in another state.
     *
     * @param next the state
     * @return the upgrade
     */
    public Upgrade in(State next) {
      return new Upgrade(from, to, backup, next);
    }
  }

  /** Copies the list. */
  public ReleaseRecord {
    kept = List.copyOf(kept);
  }

  /**
   * The last upgrade if it is in this state.
   *
   * @param state the state
   * @return the upgrade, or null
   */
  public @Nullable Upgrade upgradeIn(State state) {
    return upgrade != null && upgrade.state() == state ? upgrade : null;
  }

  /**
   * The record after the stack became ready with a release: an upgrade that had begun has
   * succeeded, so the backups of earlier ones are no longer protected.
   *
   * @return the record
   */
  public ReleaseRecord ready() {
    Upgrade begun = upgradeIn(State.STARTED);
    return begun == null ? this : new ReleaseRecord(current, begun.in(State.DONE), List.of());
  }

  /**
   * The ids of the backups the retention must not remove.
   *
   * @param now the time
   * @return the ids
   */
  public Set<String> protectedBackups(Instant now) {
    List<UpgradeBackup> all = new ArrayList<>(kept);
    if (upgrade != null && upgrade.backup() != null) {
      all.add(upgrade.backup());
    }
    Set<String> ids = new LinkedHashSet<>();
    for (UpgradeBackup backup : all) {
      if (backup.time().plus(PROTECTED).isAfter(now)) {
        ids.add(backup.id());
      }
    }
    return ids;
  }

  /**
   * Reads the record.
   *
   * @param folder the deployment folder
   * @return the record, {@link #EMPTY} without one
   * @throws IOException if it cannot be read
   */
  public static ReleaseRecord read(Path folder) throws IOException {
    Path file = folder.resolve(SecretFiles.FOLDER).resolve(FILE);
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      return EMPTY;
    }
    try {
      JsonNode json = JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
      List<UpgradeBackup> kept = new ArrayList<>();
      for (JsonNode backup : json.path("keptBackups")) {
        kept.add(backup(backup));
      }
      JsonNode upgrade = json.path("upgrade");
      return new ReleaseRecord(
          json.path("current").isObject() ? StackRelease.of(json.path("current")) : null,
          upgrade.isObject()
              ? new Upgrade(
                  StackRelease.of(upgrade.path("from")),
                  StackRelease.of(upgrade.path("to")),
                  upgrade.path("backup").isObject() ? backup(upgrade.path("backup")) : null,
                  State.valueOf(
                      upgrade
                          .path("state")
                          .asString("")
                          .toUpperCase(Locale.ROOT)
                          .replace('-', '_')))
              : null,
          kept);
    } catch (JacksonException
        | DateTimeException
        | IllegalArgumentException
        | IllegalStateException e) {
      throw new IOException("secrets/" + FILE + " is not a release record", e);
    }
  }

  private static UpgradeBackup backup(JsonNode json) {
    return new UpgradeBackup(
        json.path("id").asString(""),
        Instant.parse(json.path("time").asString("")),
        json.path("target").asString(""));
  }

  private static Map<String, Object> json(UpgradeBackup backup) {
    Map<String, Object> json = new LinkedHashMap<>();
    json.put("id", backup.id());
    json.put("time", backup.time().toString());
    json.put("target", backup.target());
    return json;
  }

  /**
   * The error when the record cannot be read.
   *
   * @return the error
   */
  public static Finding unreadable() {
    return Finding.error(
        "RELEASE_RECORD_INVALID",
        "secrets/"
            + FILE
            + ", which says which release the stack last ran with, cannot be read. Restore the"
            + " file or its permissions; if it is damaged and .env names the release the stack last"
            + " ran with, remove it");
  }

  /**
   * Writes the record whole.
   *
   * @param folder the deployment folder
   * @param access writes the file
   * @param findings receives an error
   * @return whether it was written
   */
  public boolean write(Path folder, FolderAccess access, List<Finding> findings) {
    Map<String, Object> json = new LinkedHashMap<>();
    if (current != null) {
      json.put("current", current.json());
    }
    if (upgrade != null) {
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("from", upgrade.from().json());
      entry.put("to", upgrade.to().json());
      if (upgrade.backup() != null) {
        entry.put("backup", json(upgrade.backup()));
      }
      entry.put("state", upgrade.state().name().toLowerCase(Locale.ROOT).replace('_', '-'));
      json.put("upgrade", entry);
    }
    json.put("keptBackups", kept.stream().map(ReleaseRecord::json).toList());
    byte[] content = (JSON.writeValueAsString(json) + "\n").getBytes(StandardCharsets.UTF_8);
    return access.writeSecret(folder.resolve(SecretFiles.FOLDER).resolve(FILE), content, findings);
  }
}
