package org.openfitnessframework.off.deploy.cli.backup;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Where backups go: a folder on the host or a bucket of an S3 store.
 *
 * @param text the value of {@code BACKUP_TARGET}
 */
public record BackupTarget(String text) {

  private static final Pattern S3 =
      Pattern.compile(
          "s3:https://[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?(?::[0-9]{1,5})?"
              + "/[a-z0-9][a-z0-9.-]{1,61}[a-z0-9](?:/[A-Za-z0-9._-]+)*/?");
  private static final Pattern PATH = Pattern.compile("/[^/,\"\\p{Cntrl}][^,\"\\p{Cntrl}]*");

  /**
   * The rule for {@code BACKUP_TARGET}.
   *
   * @param value the value, not empty
   * @return what it must be, or null if it is valid
   */
  static @Nullable String broken(String value) {
    boolean path = PATH.matcher(value).matches() && !(value + "/").contains("/../");
    return path || S3.matcher(value).matches()
        ? null
        : "be a folder on this host as an absolute path, such as /mnt/backup, or an S3 address over"
            + " HTTPS, such as s3:https://s3.example.org/bucket/folder";
  }

  /**
   * Whether the target is an S3 store.
   *
   * @return false for a folder on the host
   */
  public boolean s3() {
    return isS3(text);
  }

  static boolean isS3(String value) {
    return value.startsWith("s3:");
  }
}
