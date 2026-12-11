package org.openfitnessframework.off.deploy.cli.folder;

import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Rules for names in the settings. */
public final class Names {

  private static final Pattern DNS_NAME =
      Pattern.compile(
          "(?=.{1,253}$)[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
              + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*");
  private static final Pattern PROJECT_NAME = Pattern.compile("[a-z0-9][a-z0-9_-]*");

  private Names() {}

  /**
   * Checks a DNS name such as {@code example.org}.
   *
   * @param value the value
   * @return the rule broken, or null
   */
  public static @Nullable String dnsName(String value) {
    return DNS_NAME.matcher(value).matches()
        ? null
        : "be a DNS name such as example.org (letters, digits and hyphens in dot-separated parts"
            + " of at most 63 characters, no scheme, port or trailing dot)";
  }

  /**
   * Checks a Compose project name.
   *
   * @param value the value
   * @return the rule broken, or null
   */
  public static @Nullable String projectName(String value) {
    return PROJECT_NAME.matcher(value).matches()
        ? null
        : "be a valid Compose project name: lower-case letters, digits, '-' and '_', starting with"
            + " a letter or digit";
  }

  /**
   * A valid Compose project name made from a folder name: lower case, every other character
   * replaced by {@code -}, without leading {@code -} or {@code _}.
   *
   * @param folderName the folder name
   * @return the project name, {@code off} if nothing is left
   */
  public static String normaliseProjectName(String folderName) {
    String lower = folderName.toLowerCase(Locale.ROOT);
    StringBuilder name = new StringBuilder();
    for (int i = 0; i < lower.length(); i++) {
      char c = lower.charAt(i);
      boolean valid = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
      name.append(valid ? c : '-');
    }
    int start = 0;
    while (start < name.length() && (name.charAt(start) == '-' || name.charAt(start) == '_')) {
      start++;
    }
    String result = name.substring(start);
    return result.isEmpty() ? "off" : result;
  }

  /**
   * Checks the release reference: repository, tag and digest.
   *
   * @param value the value
   * @return the rule broken, or null
   */
  public static @Nullable String releaseImage(String value) {
    ImageReference reference = ImageReference.parse(value);
    if (reference == null || reference.tag() == null) {
      return "be an image reference with tag and digest, such as"
          + " ghcr.io/open-fitness-framework/off-deploy:1.0.0@sha256:<digest>";
    }
    if (reference.digest() == null) {
      return "name a digest (…@sha256:<64 hex digits>) after the tag, so that the folder runs"
          + " exactly the tested release";
    }
    return null;
  }
}
