package org.openfitnessframework.off.deploy.cli.folder;

import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A secret file in the deployment folder's {@code secrets/}, registered by the feature that needs
 * it. {@code setup} generates it once when it is missing and never changes it; {@code check} checks
 * its type, mode and owner without reading it.
 *
 * @param fileName the file name inside {@code secrets/}
 * @param description what it is for
 * @param generator creates the content
 * @param mode the file mode
 * @param uid the owner's user id
 * @param gid the owner's group id
 */
public record Secret(
    String fileName,
    String description,
    Generator generator,
    Set<PosixFilePermission> mode,
    int uid,
    int gid) {

  /** The user and group every OFF service runs as. */
  public static final int SERVICE_USER = 10001;

  /** The mode of a secret read by a service: {@code 0600}. */
  public static final Set<PosixFilePermission> PRIVATE =
      PosixFilePermissions.fromString("rw-------");

  private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

  /** Creates the content of a new secret. */
  @FunctionalInterface
  public interface Generator {
    /**
     * Creates the content.
     *
     * @param random the source of randomness
     * @return the content; never logged or printed
     */
    byte[] generate(SecureRandom random);
  }

  /** Checks the fields. */
  public Secret {
    if (!FILE_NAME.matcher(fileName).matches()) {
      throw new IllegalArgumentException("not a valid secret file name: " + fileName);
    }
    mode = Set.copyOf(mode);
    if (uid < 0 || gid < 0) {
      throw new IllegalArgumentException("uid and gid must not be negative");
    }
  }

  /**
   * A secret read by an OFF service: mode {@code 0600}, owner {@code 10001:10001}.
   *
   * @param fileName the file name inside {@code secrets/}
   * @param description what it is for
   * @param generator creates the content
   * @return the secret
   */
  public static Secret forServices(String fileName, String description, Generator generator) {
    return new Secret(fileName, description, generator, PRIVATE, SERVICE_USER, SERVICE_USER);
  }

  /**
   * The mode as an octal number, e.g. {@code 0600}.
   *
   * @return the mode
   */
  public String octalMode() {
    return Modes.octal(mode);
  }
}
