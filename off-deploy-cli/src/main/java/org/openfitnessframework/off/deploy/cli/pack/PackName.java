package org.openfitnessframework.off.deploy.cli.pack;

import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The name of a pack: its GitHub repository. GitHub ignores case in names, so two names that differ
 * only in case are the same pack ({@link #key()}).
 *
 * @param owner the GitHub owner
 * @param name the repository name
 */
public record PackName(String owner, String name) {

  /** The owner of a name written without one. */
  public static final String DEFAULT_OWNER = "open-fitness-framework";

  private static final Pattern OWNER = Pattern.compile("[A-Za-z0-9](-?[A-Za-z0-9]){0,38}");
  private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._-]{0,99}");
  private static final Pattern VERSION =
      Pattern.compile("[0-9]{1,9}\\.[0-9]{1,9}\\.[0-9]{1,9}(-[0-9A-Za-z][0-9A-Za-z.-]{0,63})?");

  /**
   * Reads {@code owner/name}.
   *
   * @param text the text
   * @return the name, or null if it is not a repository name
   */
  public static @Nullable PackName parseFull(String text) {
    int slash = text.indexOf('/');
    if (slash < 0) {
      return null;
    }
    String owner = text.substring(0, slash);
    String name = text.substring(slash + 1);
    return validOwner(owner) && NAME.matcher(name).matches() && !name.endsWith(".git")
        ? new PackName(owner, name)
        : null;
  }

  /**
   * Reads {@code owner/name}, or {@code name} for a pack of {@link #DEFAULT_OWNER}.
   *
   * @param text the text
   * @return the name, or null if it is not a repository name
   */
  public static @Nullable PackName parse(String text) {
    return parseFull(text.indexOf('/') < 0 ? DEFAULT_OWNER + "/" + text : text);
  }

  static boolean validOwner(String owner) {
    return OWNER.matcher(owner).matches();
  }

  /**
   * Whether a text is a pack version: {@code 1.2.3}, optionally with a pre-release suffix.
   *
   * @param text the text
   * @return true if it is a version
   */
  public static boolean validVersion(String text) {
    return VERSION.matcher(text).matches() && !text.contains("..");
  }

  /** The same for every spelling of one pack; safe as a file name. */
  String key() {
    return (owner + "." + name).toLowerCase(Locale.ROOT);
  }

  @Override
  public String toString() {
    return owner + "/" + name;
  }
}
