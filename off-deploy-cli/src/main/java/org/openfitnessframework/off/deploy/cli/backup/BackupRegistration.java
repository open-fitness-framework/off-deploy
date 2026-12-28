package org.openfitnessframework.off.deploy.cli.backup;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.FolderCheck;
import org.openfitnessframework.off.deploy.cli.folder.FolderRegistration;
import org.openfitnessframework.off.deploy.cli.folder.FolderState;
import org.openfitnessframework.off.deploy.cli.folder.HostNames;
import org.openfitnessframework.off.deploy.cli.folder.RestoreMarker;
import org.openfitnessframework.off.deploy.cli.folder.Secret;
import org.openfitnessframework.off.deploy.cli.folder.Setting;
import org.openfitnessframework.off.deploy.cli.folder.SettingsGroup;
import org.openfitnessframework.off.deploy.cli.folder.SettingsRule;
import org.openfitnessframework.off.deploy.cli.folder.StackRegistration;

/** PROJ-10's settings, secrets and checks: the backup's target, time, retention and credentials. */
public final class BackupRegistration implements FolderRegistration {

  /** Where backups go; empty for no backups. */
  public static final String TARGET = "BACKUP_TARGET";

  /** The time of the daily backup, UTC. */
  public static final String TIME = "BACKUP_TIME";

  /** How many daily backups are kept. */
  public static final String KEEP_DAILY = "BACKUP_KEEP_DAILY";

  /** How many weekly backups are kept. */
  public static final String KEEP_WEEKLY = "BACKUP_KEEP_WEEKLY";

  /** How many monthly backups are kept. */
  public static final String KEEP_MONTHLY = "BACKUP_KEEP_MONTHLY";

  /** Whether backups include {@code secrets/}. */
  public static final String SECRETS = "BACKUP_SECRETS";

  /** The memory limit of the backup service. */
  public static final String MEMORY = "BACKUP_MEMORY";

  /** The access key id of an S3 target. */
  public static final String S3_ACCESS_KEY_ID = "BACKUP_S3_ACCESS_KEY_ID";

  /** The backup's password in {@code secrets/}. */
  public static final String PASSWORD = "backup-password";

  /** The secret access key of an S3 target in {@code secrets/}. */
  public static final String S3_SECRET_KEY = "backup-s3-secret-key";

  /** The backup's own credentials, never part of a backup. */
  static final List<String> CREDENTIALS = List.of(PASSWORD, S3_SECRET_KEY);

  static final Pattern CLOCK_TIME = Pattern.compile("(?:[01][0-9]|2[0-3]):[0-5][0-9]");
  private static final Pattern COUNT = Pattern.compile("0|[1-9][0-9]{0,2}");
  private static final long MIN_MEMORY = 256L * 1024 * 1024;

  /** Creates the registration (for the ServiceLoader). */
  public BackupRegistration() {}

  private static Setting required(
      String name, String description, String value, String example, Setting.ValueRule rule) {
    return new Setting(name, SettingsGroup.BACKUP, description, value, value, example, rule, true);
  }

  @Override
  public List<Setting> settings() {
    return List.of(
        Setting.optional(
            TARGET,
            SettingsGroup.BACKUP,
            "Where the daily backup goes: a folder on this host (absolute path, on another disk) or"
                + " an S3 address s3:https://<host>/<bucket>/<folder>; empty for no backups. Needs"
                + " off-deploy secret set backup-password",
            "",
            "s3:https://s3.example.org/my-backups/off",
            BackupTarget::broken),
        required(
            TIME,
            "The time of the daily backup, in UTC",
            "03:00",
            "01:30",
            value -> CLOCK_TIME.matcher(value).matches() ? null : "be a time such as 03:00"),
        required(
            KEEP_DAILY, "How many daily backups are kept", "7", "14", BackupRegistration::count),
        required(
            KEEP_WEEKLY, "How many weekly backups are kept", "4", "8", BackupRegistration::count),
        required(
            KEEP_MONTHLY,
            "How many monthly backups are kept",
            "12",
            "24",
            BackupRegistration::count),
        required(
            SECRETS,
            "on: backups include secrets/, with the OFE's signing key; whoever has the backup and"
                + " its password can then sign reports in your name. off: keep a copy of secrets/"
                + " elsewhere yourself",
            "off",
            "on",
            value -> value.equals("on") || value.equals("off") ? null : "be on or off"),
        required(
            MEMORY,
            "The memory limit of the backup service, in bytes or with M or G; at least 256M",
            "512M",
            "1G",
            BackupRegistration::memory),
        Setting.optional(
            S3_ACCESS_KEY_ID,
            SettingsGroup.BACKUP,
            "The access key id of an S3 target; its secret key is secrets/backup-s3-secret-key"
                + " (off-deploy secret set backup-s3-secret-key)",
            "",
            "AKIAEXAMPLE",
            value ->
                value.matches("[\\x21-\\x7E]{1,128}")
                    ? null
                    : "be 1 to 128 printable characters without spaces"));
  }

  private static @Nullable String count(String value) {
    return COUNT.matcher(value).matches() ? null : "be a whole number from 0 to 999";
  }

  private static @Nullable String memory(String value) {
    String broken = StackRegistration.memoryLimit(value);
    if (broken != null) {
      return broken;
    }
    return StackRegistration.memoryBytes(value) < MIN_MEMORY ? "be at least 256M" : null;
  }

  @Override
  public List<Secret> secrets() {
    return List.of(
        Secret.fromOperator(
            PASSWORD,
            "the password that encrypts the backups; keep a copy outside this host, because no"
                + " backup can be read without it",
            new Secret.Requirement(TARGET, TARGET, value -> !value.isEmpty())),
        Secret.fromOperator(
            S3_SECRET_KEY,
            "the secret access key of " + S3_ACCESS_KEY_ID,
            new Secret.Requirement(TARGET, "an S3 address in " + TARGET, BackupTarget::isS3)));
  }

  @Override
  public List<SettingsRule> rules() {
    return List.of(BackupRegistration::accessKey);
  }

  /** An S3 target needs its access key id. */
  static List<Finding> accessKey(Map<String, String> values) {
    if (!BackupTarget.isS3(values.getOrDefault(TARGET, ""))
        || !values.getOrDefault(S3_ACCESS_KEY_ID, "").isEmpty()) {
      return List.of();
    }
    return List.of(
        Finding.error(
            "SETTING_MISSING",
            "an S3 address in "
                + TARGET
                + " needs "
                + S3_ACCESS_KEY_ID
                + ", but it is empty. Set it in .env"));
  }

  @Override
  public List<FolderCheck> folderChecks() {
    return List.of(BackupRegistration::check);
  }

  private static void check(FolderState state, List<Finding> findings) {
    if (state.setup()) {
      return;
    }
    Finding incomplete = RestoreMarker.finding(state.folder());
    if (incomplete != null) {
      findings.add(incomplete);
    }
    Finding off = off(state.values());
    if (off != null) {
      findings.add(off);
    }
  }

  /**
   * The warning that nothing is backed up.
   *
   * @param values the settings' values, empty when unset
   * @return the warning in domain mode without a target, otherwise null
   */
  public static @Nullable Finding off(Map<String, String> values) {
    if (!values.getOrDefault(TARGET, "").isEmpty()
        || !HostNames.DOMAIN_MODE.equals(values.get(HostNames.MODE))) {
      return null;
    }
    return Finding.warning(
        "BACKUP_OFF",
        "nothing is backed up, because "
            + TARGET
            + " is empty. If this host or its disk is lost, so are all reports. Set "
            + TARGET
            + " in .env to a folder on another disk or an S3 address, then run off-deploy secret"
            + " set "
            + PASSWORD
            + " and off-deploy up");
  }
}
