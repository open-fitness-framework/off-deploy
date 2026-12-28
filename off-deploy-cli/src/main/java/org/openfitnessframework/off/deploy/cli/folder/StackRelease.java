package org.openfitnessframework.off.deploy.cli.folder;

import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * A release of off-deploy a stack runs or ran with.
 *
 * @param image the reference {@code OFF_DEPLOY_IMAGE} had, with tag and digest
 * @param version its version as its backups name it; empty if unknown
 * @param services the versions of the OFE, the OFC and the OVA, by service
 * @param database its PostgreSQL image; empty if unknown
 */
public record StackRelease(
    String image, String version, Map<String, String> services, String database) {

  /** Copies the versions. */
  public StackRelease {
    services = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(services));
  }

  /**
   * Whether an image is this release: only the digest counts.
   *
   * @param other the image
   * @return true if both have the same digest
   */
  public boolean is(ImageReference other) {
    ImageReference mine = ImageReference.parse(image);
    return mine != null && mine.digest() != null && mine.digest().equals(other.digest());
  }

  /**
   * The reference, parsed.
   *
   * @return the image
   */
  public ImageReference reference() {
    ImageReference parsed = ImageReference.parse(image);
    if (parsed == null) {
      throw new IllegalStateException("not an image reference: " + image);
    }
    return parsed;
  }

  /**
   * The name for people: the image's tag.
   *
   * @return e.g. {@code 1.2.0}
   */
  public String name() {
    return name(reference());
  }

  /**
   * The name of a release for people.
   *
   * @param image the release's image
   * @return its tag, or the whole reference without one
   */
  public static String name(ImageReference image) {
    String tag = image.tag();
    return tag == null ? image.toString() : tag;
  }

  Map<String, Object> json() {
    Map<String, Object> json = new LinkedHashMap<>();
    json.put("image", image);
    json.put("version", version);
    json.put("services", services);
    json.put("database", database);
    return json;
  }

  static StackRelease of(JsonNode json) {
    Map<String, String> services = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> service : json.path("services").properties()) {
      services.put(service.getKey(), service.getValue().asString(""));
    }
    StackRelease release =
        new StackRelease(
            json.path("image").asString(""),
            json.path("version").asString(""),
            services,
            json.path("database").asString(""));
    release.reference();
    return release;
  }
}
