package org.openfitnessframework.off.deploy.cli.folder;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * An image reference: repository, tag and digest.
 *
 * @param repository the repository, e.g. {@code ghcr.io/open-fitness-framework/off-deploy}
 * @param tag the tag, or null
 * @param digest the digest {@code sha256:<64 hex>}, or null
 */
public record ImageReference(String repository, @Nullable String tag, @Nullable String digest) {

  private static final String COMPONENT = "[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*";
  private static final Pattern REFERENCE =
      Pattern.compile(
          "(?<repository>(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?"
              + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*(?::[0-9]+)?/)?"
              + COMPONENT
              + "(?:/"
              + COMPONENT
              + ")*)"
              + "(?::(?<tag>[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}))?"
              + "(?:@(?<digest>sha256:[a-f0-9]{64}))?");

  /**
   * Parses a reference.
   *
   * @param text the reference
   * @return the reference, or null if it is not a valid image reference
   */
  public static @Nullable ImageReference parse(String text) {
    Matcher matcher = REFERENCE.matcher(text);
    if (!matcher.matches()) {
      return null;
    }
    return new ImageReference(
        matcher.group("repository"), matcher.group("tag"), matcher.group("digest"));
  }

  /**
   * The same reference with another digest.
   *
   * @param newDigest the digest
   * @return the reference
   */
  public ImageReference withDigest(String newDigest) {
    return new ImageReference(repository, tag, newDigest);
  }

  /**
   * The reference as {@code repository@digest}, as Docker lists it in an image's repo digests.
   *
   * @return the repo digest, or null without a digest
   */
  public @Nullable String repoDigest() {
    return digest == null ? null : repository + "@" + digest;
  }

  @Override
  public String toString() {
    return repository + (tag == null ? "" : ":" + tag) + (digest == null ? "" : "@" + digest);
  }
}
