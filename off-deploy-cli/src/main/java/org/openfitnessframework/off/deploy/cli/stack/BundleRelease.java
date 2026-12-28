package org.openfitnessframework.off.deploy.cli.stack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.StackRelease;

/** The release this command belongs to, with the versions its bundle pins. */
public final class BundleRelease {

  /** The services whose versions a release names, with the names of their images. */
  private static final Map<String, String> IMAGES = images();

  private BundleRelease() {}

  private static Map<String, String> images() {
    Map<String, String> images = new LinkedHashMap<>();
    images.put("ofe", "off-engine");
    images.put("ofc", "off-catalogue");
    images.put("ova", "off-evaluator");
    return java.util.Collections.unmodifiableMap(images);
  }

  /**
   * This release.
   *
   * @param image the reference of its image, with tag and digest
   * @param version its version
   * @return the release with the versions of its bundle
   */
  public static StackRelease of(String image, String version) {
    String bundle;
    try (InputStream in =
        BundleRelease.class.getResourceAsStream("/bundle/" + StackEnvironment.BASE)) {
      bundle = in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      bundle = "";
    }
    Map<String, String> versions = new LinkedHashMap<>();
    for (Map.Entry<String, String> service : IMAGES.entrySet()) {
      Matcher matcher = Pattern.compile("/" + service.getValue() + ":([^@\\s]+)@").matcher(bundle);
      if (matcher.find()) {
        versions.put(service.getKey(), matcher.group(1));
      }
    }
    Matcher database = Pattern.compile("image: (postgres:\\S+)").matcher(bundle);
    return new StackRelease(image, version, versions, database.find() ? database.group(1) : "");
  }

  /**
   * The release of existing containers, for a stack without a release record.
   *
   * @param images the image of each service's container
   * @param version the version in the token server's environment
   * @return the release, or null if they do not name one with a digest
   */
  public static @Nullable StackRelease ofContainers(Map<String, String> images, String version) {
    String image = images.getOrDefault("token-server", "");
    if (!image.contains("@sha256:")) {
      return null;
    }
    Map<String, String> versions = new LinkedHashMap<>();
    for (Map.Entry<String, String> service : IMAGES.entrySet()) {
      Matcher matcher =
          Pattern.compile("/" + service.getValue() + ":([^@\\s]+)")
              .matcher(images.getOrDefault(service.getKey(), ""));
      if (matcher.find()) {
        versions.put(service.getKey(), matcher.group(1));
      }
    }
    return new StackRelease(image, version, versions, images.getOrDefault("postgres", ""));
  }
}
