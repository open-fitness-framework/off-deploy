package org.openfitnessframework.off.deploy.cli.folder;

import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A secret file in the deployment folder's {@code secrets/}, registered by the feature that needs
 * it. A generated secret is created once by {@code setup} when it is missing and never changed. A
 * secret provided by the operator has no generator: {@code setup} never creates it, {@code
 * off-deploy secret set} writes it, and it may be required only when a setting has a certain value.
 * {@code check} checks type, mode and owner without reading it.
 *
 * @param fileName the file name inside {@code secrets/}
 * @param description what it is for
 * @param generator creates the content, or null for a secret the operator provides
 * @param mode the file mode
 * @param uid the owner's user id
 * @param gid the owner's group id
 * @param requiredWhen for a secret the operator provides: the setting value that requires it, or
 *     null if it is always required
 * @param refusal for a generated secret: what refuses to create it when it is missing, or null
 */
public record Secret(
    String fileName,
    String description,
    @Nullable Generator generator,
    Set<PosixFilePermission> mode,
    int uid,
    int gid,
    @Nullable Requirement requiredWhen,
    @Nullable Refusal refusal) {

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
     * @param context randomness, the settings and the time
     * @return the content; never logged or printed
     */
    byte[] generate(Context context);
  }

  /**
   * What a generator may use.
   *
   * @param random the source of randomness
   * @param values the settings' values as {@code setup} writes them, empty when unset
   * @param now the time
   */
  public record Context(SecureRandom random, java.util.Map<String, String> values, Instant now) {
    /** Copies the values. */
    public Context {
      values = java.util.Map.copyOf(values);
    }
  }

  /** Refuses to create a missing generated secret, e.g. a key that earlier data depends on. */
  @FunctionalInterface
  public interface Refusal {
    /**
     * Whether a missing secret must not be created.
     *
     * @param folder the deployment folder
     * @param values the settings' values, empty when unset
     * @return the error {@code setup} and {@code check} report instead of creating it, or null to
     *     create it
     */
    @Nullable Finding refuse(java.nio.file.Path folder, java.util.Map<String, String> values);
  }

  /**
   * When the operator must provide a secret: only when a setting has certain values.
   *
   * @param setting the setting
   * @param reason what needs the secret, for messages, e.g. {@code OFC_BLOB_STORE=s3}
   * @param when whether a value of the setting needs the secret
   */
  public record Requirement(
      String setting, String reason, java.util.function.Predicate<String> when) {
    /**
     * A secret needed when a setting has one value.
     *
     * @param setting the setting
     * @param value the value that needs the secret
     */
    public Requirement(String setting, String value) {
      this(setting, setting + "=" + value, value::equals);
    }
  }

  /**
   * A generated secret that is always required.
   *
   * @param fileName the file name inside {@code secrets/}
   * @param description what it is for
   * @param generator creates the content
   * @param mode the file mode
   * @param uid the owner's user id
   * @param gid the owner's group id
   */
  public Secret(
      String fileName,
      String description,
      Generator generator,
      Set<PosixFilePermission> mode,
      int uid,
      int gid) {
    this(fileName, description, generator, mode, uid, gid, null, null);
  }

  /** Checks the fields. */
  public Secret {
    if (generator != null && requiredWhen != null) {
      throw new IllegalArgumentException("a generated secret is always required: " + fileName);
    }
    if (generator == null && refusal != null) {
      throw new IllegalArgumentException("only a generated secret can be refused: " + fileName);
    }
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
   * A secret the operator provides through {@code off-deploy secret set}, read by an OFF service:
   * mode {@code 0600}, owner {@code 10001:10001}, never generated.
   *
   * @param fileName the file name inside {@code secrets/}
   * @param description what it is for
   * @param requiredWhen the setting value that requires it, or null if always required
   * @return the secret
   */
  public static Secret fromOperator(
      String fileName, String description, @Nullable Requirement requiredWhen) {
    return new Secret(
        fileName, description, null, PRIVATE, SERVICE_USER, SERVICE_USER, requiredWhen, null);
  }

  /**
   * The same secret, not created while the refusal says so.
   *
   * @param newRefusal decides whether a missing secret may be created
   * @return the secret
   */
  public Secret refusedWhen(Refusal newRefusal) {
    return new Secret(fileName, description, generator, mode, uid, gid, requiredWhen, newRefusal);
  }

  /**
   * Whether {@code setup} generates this secret.
   *
   * @return true if it has a generator
   */
  public boolean generated() {
    return generator != null;
  }

  /**
   * Whether the folder needs this secret with these settings.
   *
   * @param values the settings' values, empty when unset
   * @return true if it must exist
   */
  public boolean requiredBy(java.util.Map<String, String> values) {
    Requirement requirement = requiredWhen;
    return requirement == null
        || requirement.when().test(values.getOrDefault(requirement.setting(), ""));
  }

  /**
   * The command that sets this secret, for messages.
   *
   * @return {@code off-deploy secret set <name>}
   */
  public String setCommand() {
    return "off-deploy secret set " + fileName;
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
