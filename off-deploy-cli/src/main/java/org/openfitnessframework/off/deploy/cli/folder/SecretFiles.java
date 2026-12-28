package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Writes and checks the registered secrets in {@code secrets/}. Never reads their content. */
final class SecretFiles {

  static final String FOLDER = "secrets";
  static final Set<PosixFilePermission> FOLDER_MODE = PosixFilePermissions.fromString("rwx------");
  static final FileOwners.Owner SERVICE =
      new FileOwners.Owner(Secret.SERVICE_USER, Secret.SERVICE_USER);

  private SecretFiles() {}

  private static boolean exists(Path path) {
    return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
  }

  private static BasicFileAttributes attributes(Path path) throws IOException {
    return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
  }

  /** What {@code setup} must refuse before it writes: a secret or {@code secrets/} not a file. */
  static void checkTypes(Path folder, Registry registry, List<Finding> findings) {
    Path secrets = folder.resolve(FOLDER);
    if (!exists(secrets)) {
      return;
    }
    if (!Files.isDirectory(secrets, LinkOption.NOFOLLOW_LINKS)) {
      findings.add(notAFolder(secrets));
      return;
    }
    for (Secret secret : registry.secrets()) {
      Path file = secrets.resolve(secret.fileName());
      if (exists(file) && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
        findings.add(notAFile(file));
      }
    }
  }

  /** The errors of generated secrets that are missing and must not be created. */
  static void refusals(
      Path folder,
      Registry registry,
      java.util.Map<String, String> values,
      List<Finding> findings) {
    for (Secret secret : registry.secrets()) {
      Finding refused = refused(folder, secret, values);
      if (refused != null) {
        findings.add(refused);
      }
    }
  }

  private static @Nullable Finding refused(
      Path folder, Secret secret, java.util.Map<String, String> values) {
    Secret.Refusal refusal = secret.refusal();
    if (refusal == null || exists(folder.resolve(FOLDER).resolve(secret.fileName()))) {
      return null;
    }
    return refusal.refuse(folder, values);
  }

  private static Finding notAFolder(Path secrets) {
    return Finding.error(
        "SECRET_NOT_A_FILE",
        Quote.path(secrets)
            + " is not a folder (or is a symbolic link). Replace it with a folder that holds the"
            + " secrets, then run off-deploy setup");
  }

  private static Finding notAFile(Path file) {
    return Finding.error(
        "SECRET_NOT_A_FILE",
        Quote.path(file)
            + " is a symbolic link or not a regular file, which the services do not accept."
            + " Replace it with the file itself, or remove it and run off-deploy setup to create a"
            + " new one");
  }

  /**
   * Creates {@code secrets/} and every missing secret: in a temporary file with mode and owner,
   * then renamed into place.
   */
  static void write(Path folder, FolderTools tools, Secret.Context context, Report report)
      throws WriteFailure {
    if (createFolder(folder, tools)) {
      report.created(FOLDER + "/");
    }
    Path secrets = folder.resolve(FOLDER);
    for (Secret secret : tools.registry().secrets()) {
      Path file = secrets.resolve(secret.fileName());
      Secret.Generator generator = secret.generator();
      if (exists(file) || generator == null || refused(folder, secret, context.values()) != null) {
        continue;
      }
      writeOne(secrets, file, secret, tools, context);
      report.created(FOLDER + "/" + secret.fileName());
    }
  }

  /**
   * Creates {@code secrets/} with its mode and owner unless it exists.
   *
   * @return whether it was created
   */
  static boolean createFolder(Path folder, FolderTools tools) throws WriteFailure {
    Path secrets = folder.resolve(FOLDER);
    if (exists(secrets)) {
      return false;
    }
    try {
      Files.createDirectory(secrets, PosixFilePermissions.asFileAttribute(FOLDER_MODE));
      Files.setPosixFilePermissions(secrets, FOLDER_MODE);
    } catch (IOException e) {
      throw WriteFailure.notWritable(folder);
    }
    try {
      tools.owners().setOwner(secrets, SERVICE);
    } catch (IOException e) {
      try {
        Files.deleteIfExists(secrets);
      } catch (IOException ignored) {
        // the empty folder is completed by the next setup
      }
      throw WriteFailure.owner(secrets, SERVICE);
    }
    return true;
  }

  static void writeOne(
      Path secrets, Path file, Secret secret, FolderTools tools, Secret.Context context)
      throws WriteFailure {
    Path temp;
    try {
      temp =
          Files.createTempFile(
              secrets,
              "." + secret.fileName() + "-",
              ".tmp",
              PosixFilePermissions.asFileAttribute(Secret.PRIVATE));
    } catch (IOException e) {
      throw WriteFailure.notWritable(secrets);
    }
    try {
      byte[] content = java.util.Objects.requireNonNull(secret.generator()).generate(context);
      try {
        Files.write(temp, content);
      } finally {
        Arrays.fill(content, (byte) 0);
      }
      Files.setPosixFilePermissions(temp, secret.mode());
      try {
        tools.owners().setOwner(temp, new FileOwners.Owner(secret.uid(), secret.gid()));
      } catch (IOException e) {
        throw WriteFailure.owner(file, new FileOwners.Owner(secret.uid(), secret.gid()));
      }
      Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      throw WriteFailure.notWritable(file);
    } finally {
      try {
        Files.deleteIfExists(temp);
      } catch (IOException ignored) {
        // a left temporary file holds no partly written secret under the secret's name
      }
    }
  }

  /**
   * Checks {@code secrets/} and every registered secret: type, mode, owner, not empty. A secret the
   * operator provides is missing only when the settings require it, a generated one unless the
   * command creates it ({@code created}).
   */
  static void check(
      Path folder,
      FolderTools tools,
      java.util.Map<String, String> values,
      boolean created,
      List<Finding> findings) {
    Path secrets = folder.resolve(FOLDER);
    if (!exists(secrets)) {
      findings.add(
          Finding.error(
              "SECRET_MISSING",
              Quote.path(secrets)
                  + " is missing. Run off-deploy setup to create it with every secret"));
      return;
    }
    if (!Files.isDirectory(secrets, LinkOption.NOFOLLOW_LINKS)) {
      findings.add(notAFolder(secrets));
      return;
    }
    checkModeAndOwner(secrets, FOLDER_MODE, SERVICE, tools, findings);
    for (Secret secret : tools.registry().secrets()) {
      Path file = secrets.resolve(secret.fileName());
      if (!exists(file)) {
        Finding refused = refused(folder, secret, values);
        if (refused != null) {
          findings.add(refused);
        } else if (secret.generated()) {
          if (created) {
            continue;
          }
          findings.add(
              Finding.error(
                  "SECRET_MISSING",
                  Quote.path(file)
                      + " ("
                      + secret.description()
                      + ") is missing. Run off-deploy setup to create it"));
        } else if (secret.requiredBy(values)) {
          findings.add(missingOperatorSecret(secret));
        }
        continue;
      }
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
        findings.add(notAFile(file));
        continue;
      }
      checkModeAndOwner(
          file, secret.mode(), new FileOwners.Owner(secret.uid(), secret.gid()), tools, findings);
      try {
        if (attributes(file).size() == 0) {
          findings.add(
              Finding.error(
                  "SECRET_EMPTY",
                  Quote.path(file)
                      + (secret.generated()
                          ? " is empty. Remove it (sudo rm "
                              + Quote.path(file)
                              + ") and run off-deploy setup to create a new one"
                          : " is empty. Pipe its value into " + secret.setCommand())));
        }
      } catch (IOException e) {
        findings.add(unreadable(file));
      }
    }
  }

  /**
   * The error for a secret the operator provides that the settings require but that is missing.
   *
   * @param secret the secret
   * @return the finding, naming the command that sets it
   */
  static Finding missingOperatorSecret(Secret secret) {
    Secret.Requirement requirement = secret.requiredWhen();
    return Finding.error(
        "SECRET_MISSING",
        "secrets/"
            + secret.fileName()
            + " ("
            + secret.description()
            + ") is missing"
            + (requirement == null ? "" : ", and " + requirement.reason() + " needs it")
            + ". Pipe its value from your secrets store into "
            + secret.setCommand()
            + ", e.g. your-store get <name> | "
            + secret.setCommand());
  }

  private static void checkModeAndOwner(
      Path path,
      Set<PosixFilePermission> mode,
      FileOwners.Owner owner,
      FolderTools tools,
      List<Finding> findings) {
    try {
      Set<PosixFilePermission> actual =
          Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
      if (!actual.equals(mode)) {
        findings.add(
            Finding.error(
                "SECRET_MODE_WRONG",
                Quote.path(path)
                    + " has mode "
                    + Modes.octal(actual)
                    + ", but it must be "
                    + Modes.octal(mode)
                    + ". Run: sudo chmod "
                    + Modes.octal(mode)
                    + " "
                    + Quote.path(path)));
      }
      FileOwners.Owner actualOwner = tools.owners().owner(path);
      if (!actualOwner.equals(owner)) {
        findings.add(
            Finding.error(
                "SECRET_OWNER_WRONG",
                Quote.path(path)
                    + " is owned by "
                    + actualOwner
                    + ", but it must be owned by "
                    + owner
                    + ". Run: sudo chown "
                    + owner
                    + " "
                    + Quote.path(path)));
      }
    } catch (IOException e) {
      findings.add(unreadable(path));
    }
  }

  private static Finding unreadable(Path path) {
    return Finding.error(
        "FOLDER_NOT_READABLE",
        "the attributes of "
            + Quote.path(path)
            + " cannot be read. Check the folder's permissions and run the command again");
  }
}
