package org.openfitnessframework.off.deploy.cli.folder;

import java.util.Map;
import java.util.regex.Pattern;
import org.openfitnessframework.off.deploy.token.HealthSettings;

/**
 * The addresses of the operator guide's pages for the installed release: messages and generated
 * files name the page that matches what the operator runs.
 *
 * @param version the version of the release; anything that is not a released version, also empty,
 *     leads to the guide on the branch {@code main}
 */
public record Guide(String version) {

  private static final String REPOSITORY =
      "https://github.com/open-fitness-framework/off-deploy/blob/";

  /** A release has the tag {@code v<version>}; snapshots and builds of a branch have none. */
  private static final Pattern RELEASE =
      Pattern.compile("(?!0\\.0\\.0$)\\d+\\.\\d+\\.\\d+(-rc\\.\\d+)?");

  /** The pages the CLI refers to. */
  public enum Page {
    /** Page 1: from a server to a stack on an own domain, and why the issuer is permanent. */
    GO_LIVE("go-live"),
    /** Page 3: clients, roles and tokens. */
    CLIENTS("clients-and-tokens"),
    /** Page 2: every setting, the deployment folder, and the certificates of local mode. */
    SETTINGS("settings");

    private final String file;

    Page(String file) {
      this.file = file;
    }

    /**
     * The page's file in the repository.
     *
     * @return the path from the repository's root
     */
    public String path() {
      return "docs/guide/" + file + ".md";
    }
  }

  /**
   * The guide of the release that runs.
   *
   * @param environment the environment variables; the image names its version there
   * @return the guide
   */
  public static Guide of(Map<String, String> environment) {
    return new Guide(environment.getOrDefault(HealthSettings.VERSION_VARIABLE, ""));
  }

  /**
   * The address of a page.
   *
   * @param page the page
   * @return the address on GitHub
   */
  public String address(Page page) {
    String ref = RELEASE.matcher(version).matches() ? "v" + version : "main";
    return REPOSITORY + ref + "/" + page.path();
  }
}
