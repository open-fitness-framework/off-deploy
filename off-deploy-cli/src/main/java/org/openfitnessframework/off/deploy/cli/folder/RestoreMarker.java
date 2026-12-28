package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

/**
 * The note {@value #FILE} in {@code secrets/}: a restore has begun to replace the stack's data and
 * has not finished. While it exists, nothing starts or saves the stack (PROJ-10, AC-20).
 */
public final class RestoreMarker {

  /** The note's file name in {@code secrets/}. */
  public static final String FILE = ".restore-incomplete";

  private RestoreMarker() {}

  private static Path file(Path folder) {
    return folder.resolve(SecretFiles.FOLDER).resolve(FILE);
  }

  /**
   * Whether a restore is unfinished.
   *
   * @param folder the deployment folder
   * @return true if the note exists
   */
  public static boolean exists(Path folder) {
    return Files.exists(file(folder), LinkOption.NOFOLLOW_LINKS);
  }

  /**
   * Notes that a restore begins to replace data.
   *
   * @param folder the deployment folder
   * @param backup the backup's id
   * @throws IOException if the note cannot be written
   */
  public static void write(Path folder, String backup) throws IOException {
    Files.writeString(file(folder), backup + "\n", StandardCharsets.UTF_8);
  }

  /**
   * Removes the note after a finished restore.
   *
   * @param folder the deployment folder
   * @throws IOException if it cannot be removed
   */
  public static void delete(Path folder) throws IOException {
    Files.deleteIfExists(file(folder));
  }

  /**
   * The error while the note exists.
   *
   * @param folder the deployment folder
   * @return the error, or null if no restore is unfinished
   */
  public static @Nullable Finding finding(Path folder) {
    if (!exists(folder)) {
      return null;
    }
    String backup;
    try {
      backup = Files.readString(file(folder), StandardCharsets.UTF_8).strip();
    } catch (IOException e) {
      backup = "";
    }
    if (!backup.matches("[0-9a-f]{4,64}")) {
      backup = "latest";
    }
    return Finding.error(
        "RESTORE_INCOMPLETE",
        "a restore of the backup "
            + backup
            + " did not finish, so the stack's data is incomplete and nothing is started or backed"
            + " up. Run off-deploy restore "
            + backup
            + " --yes, which starts again from the beginning");
  }
}
