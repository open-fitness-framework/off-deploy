package org.openfitnessframework.off.deploy.cli.backup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.EnvCompletion;
import org.openfitnessframework.off.deploy.cli.folder.FileOwners;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
import org.openfitnessframework.off.deploy.cli.folder.FolderTools;
import org.openfitnessframework.off.deploy.cli.folder.IssuerRecord;
import org.openfitnessframework.off.deploy.cli.folder.OfeRegistration;
import org.openfitnessframework.off.deploy.cli.folder.OfeSigningKey;

/**
 * What a restore does with the deployment folder's files (PROJ-10, AC-18): missing ones are written
 * with their mode and owner, none is overwritten, {@code .env} is completed setting by setting. The
 * backup's files were written to {@code secrets/.restore} before.
 */
final class FolderRestore {

  /** The folder in {@code secrets/} with the backup's files during a restore. */
  static final String FETCHED = ".restore";

  /** Added to the name of the backup's version of a file that differs. */
  static final String RESTORED = ".restored";

  private static final Pattern SECRET = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

  private final Path folder;
  private final Path fetched;
  private final FolderTools tools;
  private final List<Path> missing = new ArrayList<>();
  private final List<Path> differing = new ArrayList<>();
  private final @Nullable EnvCompletion env;

  /**
   * Compares the backup's files with the folder's. Changes nothing.
   *
   * @param folder the deployment folder
   * @param tools owners and the registry
   * @throws IOException if a file cannot be read
   */
  FolderRestore(Path folder, FolderTools tools) throws IOException {
    this.folder = folder;
    this.tools = tools;
    this.fetched = folder.resolve("secrets").resolve(FETCHED);
    Path savedEnv = fetched.resolve(".env");
    this.env =
        regular(savedEnv)
            ? EnvCompletion.of(
                Files.readAllBytes(folder.resolve(".env")),
                Files.readAllBytes(savedEnv),
                tools.registry())
            : null;
    List<Path> names = new ArrayList<>();
    for (String name : BackupJob.FOLDER_FILES) {
      if (!name.equals(".env")) {
        names.add(Path.of(name));
      }
    }
    Path secrets = fetched.resolve("secrets");
    if (Files.isDirectory(secrets, LinkOption.NOFOLLOW_LINKS)) {
      try (Stream<Path> files = Files.list(secrets)) {
        files
            .map(file -> file.getFileName().toString())
            .filter(FolderRestore::secretName)
            .sorted()
            .forEach(name -> names.add(Path.of("secrets", name)));
      }
    }
    for (Path name : names) {
      Path saved = fetched.resolve(name);
      Path present = folder.resolve(name);
      if (!regular(saved)) {
        continue;
      }
      if (!Files.exists(present, LinkOption.NOFOLLOW_LINKS)) {
        missing.add(name);
      } else if (!regular(present) || Files.mismatch(saved, present) >= 0) {
        differing.add(name);
      }
    }
  }

  private static boolean regular(Path file) {
    return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS);
  }

  private static boolean secret(Path name) {
    return name.getNameCount() > 1;
  }

  /** Whether a file of {@code secrets/} belongs into a backup: not the backup's own credentials. */
  static boolean secretName(String name) {
    return SECRET.matcher(name).matches() && !BackupRegistration.CREDENTIALS.contains(name);
  }

  /** The folder's settings, completed with the backup's; null if the backup has no {@code .env}. */
  @Nullable Map<String, String> settings() {
    EnvCompletion completion = env;
    return completion == null ? null : completion.values();
  }

  /**
   * The error if the folder's signing key is not the one the backup's reports were signed with
   * (AC-19).
   *
   * @return the error, or null
   */
  @Nullable Finding issuerKey() {
    IssuerRecord record;
    try {
      record = IssuerRecord.read(fetched);
    } catch (IssuerRecord.InvalidException e) {
      return null; // off-deploy check reports the file once it is in the folder
    }
    Path key = folder.resolve("secrets").resolve(OfeRegistration.SIGNING_KEY);
    if (record == null || !regular(key)) {
      return null;
    }
    String kid;
    try {
      kid = OfeSigningKey.kid(key);
    } catch (IOException e) {
      kid = null;
    }
    if (record.kid().equals(kid)) {
      return null;
    }
    return OfeRegistration.keyOfBackupDiffers(kid == null ? "unknown" : kid, record.kid());
  }

  /** Whether the folder will have the OFE's signing key after {@link #write}. */
  boolean hasSigningKey() {
    Path name = Path.of("secrets", OfeRegistration.SIGNING_KEY);
    return missing.contains(name) || regular(folder.resolve(name));
  }

  /**
   * Writes the missing files, the differing ones as {@code <name>.restored} and the missing
   * settings.
   *
   * @param access writes files whole
   * @param findings receives an error
   * @return what was done, one line each, or null after an error
   */
  @Nullable List<String> write(FolderAccess access, List<Finding> findings) throws IOException {
    List<String> done = new ArrayList<>();
    for (Path name : missing) {
      if (!copy(access, name, folder.resolve(name), findings)) {
        return null;
      }
      done.add("Restored " + name + ".");
    }
    for (Path name : differing) {
      if (secret(name)) {
        done.add("Kept " + name + ", which differs from the backup's.");
        continue;
      }
      String restored = name + RESTORED;
      if (!copy(access, name, folder.resolve(restored), findings)) {
        return null;
      }
      done.add(
          "Kept " + name + ", which differs from the backup's; the backup's is " + restored + ".");
    }
    EnvCompletion completion = env;
    if (completion != null) {
      if (!completion.added().isEmpty()) {
        if (!access.writeOperatorFile(
            folder.resolve(".env"),
            completion.content().getBytes(java.nio.charset.StandardCharsets.UTF_8),
            findings)) {
          return null;
        }
        done.add("Added to .env from the backup: " + String.join(", ", completion.added()) + ".");
      }
      if (!completion.differing().isEmpty()) {
        done.add(
            "Kept these settings in .env, which differ from the backup's: "
                + String.join(", ", completion.differing())
                + ".");
      }
    }
    return done;
  }

  private boolean copy(FolderAccess access, Path name, Path to, List<Finding> findings)
      throws IOException {
    Path saved = fetched.resolve(name);
    Set<PosixFilePermission> mode = Files.getPosixFilePermissions(saved, LinkOption.NOFOLLOW_LINKS);
    FileOwners.Owner owner = tools.owners().owner(saved);
    byte[] content = Files.readAllBytes(saved);
    try {
      return access.writeRestored(to, content, mode, owner, findings);
    } finally {
      java.util.Arrays.fill(content, (byte) 0);
    }
  }
}
