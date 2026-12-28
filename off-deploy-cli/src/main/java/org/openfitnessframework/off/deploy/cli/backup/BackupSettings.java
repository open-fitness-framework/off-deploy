package org.openfitnessframework.off.deploy.cli.backup;

import java.nio.file.Path;
import java.time.LocalTime;
import java.util.Map;
import org.openfitnessframework.off.deploy.cli.folder.StackRegistration;

/**
 * What the backup service gets from {@code compose.backup.yml}.
 *
 * @param target where backups go
 * @param stack the stack's name, which marks its backups in a shared target
 * @param release the off-deploy release the backups are of
 * @param time the time of the daily backup, UTC
 * @param keep how many backups are kept
 * @param secrets whether backups include {@code secrets/}
 * @param accessKeyId the access key id of an S3 target, or empty
 * @param blobStore the value of {@code OFC_BLOB_STORE}
 * @param memory the container's memory limit in bytes
 * @param hostname the container's host name, which restic puts into its locks
 * @param database the PostgreSQL server as {@code host:port}
 * @param paths where the container finds the data
 */
record BackupSettings(
    BackupTarget target,
    String stack,
    String release,
    LocalTime time,
    Retention.Keep keep,
    boolean secrets,
    String accessKeyId,
    String blobStore,
    long memory,
    String hostname,
    String database,
    Paths paths) {

  /** The variable with a folder that replaces {@code /backup} in tests. */
  static final String ROOT = "OFF_DEPLOY_BACKUP_ROOT";

  /**
   * The variable with the release a backup is of, when a newer release makes it (PROJ-11, EC-2).
   */
  static final String RELEASE = "OFF_DEPLOY_BACKUP_RELEASE";

  /** The variable with a PostgreSQL server that replaces the stack's in tests. */
  static final String DATABASE = "OFF_DEPLOY_BACKUP_DATABASE";

  /**
   * Where the container finds the data.
   *
   * @param root the folder with the mounted volumes
   */
  record Paths(Path root) {
    Path ofeData() {
      return root.resolve("ofe-data");
    }

    Path ofeKeys() {
      return root.resolve("ofe-keys");
    }

    Path ofcBlobs() {
      return root.resolve("ofc-blobs");
    }

    Path postgresData() {
      return root.resolve("postgres-data");
    }

    Path deployment() {
      return root.resolve("deployment");
    }

    Path deploymentSecrets() {
      return deployment().resolve("secrets");
    }

    Path fetched() {
      return deploymentSecrets().resolve(FolderRestore.FETCHED);
    }

    Path target() {
      return root.resolve("target");
    }

    Path state() {
      return root.resolve("state");
    }

    Path run() {
      return root.resolve("run");
    }
  }

  /** The repository as restic names it. */
  String repository() {
    return target.s3() ? target.text() : paths.target().toString();
  }

  /**
   * Reads the variables. The CLI has checked the settings before.
   *
   * @param environment the environment variables
   * @return the settings
   */
  static BackupSettings of(Map<String, String> environment) {
    return new BackupSettings(
        new BackupTarget(environment.getOrDefault(BackupRegistration.TARGET, "")),
        environment.getOrDefault("STACK_NAME", ""),
        environment.getOrDefault(RELEASE, environment.getOrDefault("APP_VERSION", "")),
        LocalTime.parse(environment.getOrDefault(BackupRegistration.TIME, "03:00")),
        new Retention.Keep(
            Integer.parseInt(environment.getOrDefault(BackupRegistration.KEEP_DAILY, "7")),
            Integer.parseInt(environment.getOrDefault(BackupRegistration.KEEP_WEEKLY, "4")),
            Integer.parseInt(environment.getOrDefault(BackupRegistration.KEEP_MONTHLY, "12"))),
        "on".equals(environment.get(BackupRegistration.SECRETS)),
        environment.getOrDefault(BackupRegistration.S3_ACCESS_KEY_ID, ""),
        environment.getOrDefault(StackRegistration.OFC_BLOB_STORE, StackRegistration.FILE),
        StackRegistration.memoryBytes(environment.getOrDefault(BackupRegistration.MEMORY, "512M")),
        environment.getOrDefault("HOSTNAME", ""),
        environment.getOrDefault(DATABASE, "postgres:5432"),
        new Paths(Path.of(environment.getOrDefault(ROOT, "/backup"))));
  }
}
