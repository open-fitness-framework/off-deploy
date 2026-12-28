package org.openfitnessframework.off.deploy.cli.backup;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Compares off-deploy releases by the rules of Semantic Versioning. */
public final class Release {

  private static final Pattern VERSION =
      Pattern.compile(
          "([0-9]{1,9})\\.([0-9]{1,9})\\.([0-9]{1,9})(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?");

  private Release() {}

  /**
   * Whether a release is newer than another.
   *
   * @param version the release
   * @param than the other one
   * @return true if both are versions and the first is newer
   */
  public static boolean newer(String version, String than) {
    Matcher a = VERSION.matcher(version);
    Matcher b = VERSION.matcher(than);
    if (!a.matches() || !b.matches()) {
      return false; // a development build has no order
    }
    for (int i = 1; i <= 3; i++) {
      int order = Integer.compare(Integer.parseInt(a.group(i)), Integer.parseInt(b.group(i)));
      if (order != 0) {
        return order > 0;
      }
    }
    String left = a.group(4);
    String right = b.group(4);
    if (left == null || right == null) {
      return left == null && right != null;
    }
    return prerelease(left, right) > 0;
  }

  private static int prerelease(String left, String right) {
    String[] a = left.split("\\.", -1);
    String[] b = right.split("\\.", -1);
    for (int i = 0; i < Math.min(a.length, b.length); i++) {
      boolean numberA = a[i].matches("[0-9]{1,9}");
      boolean numberB = b[i].matches("[0-9]{1,9}");
      int order;
      if (numberA && numberB) {
        order = Integer.compare(Integer.parseInt(a[i]), Integer.parseInt(b[i]));
      } else if (numberA != numberB) {
        order = numberA ? -1 : 1;
      } else {
        order = a[i].compareTo(b[i]);
      }
      if (order != 0) {
        return order;
      }
    }
    return Integer.compare(a.length, b.length);
  }
}
