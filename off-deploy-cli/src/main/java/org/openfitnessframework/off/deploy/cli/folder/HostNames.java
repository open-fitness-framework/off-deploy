package org.openfitnessframework.off.deploy.cli.folder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The stack's host names: in local mode {@code ofe.localhost} and so on, in domain mode {@code
 * ofe.}, {@code ofc.}, {@code ova.} and {@code auth.} under {@code DOMAIN}, each overridable.
 *
 * @param mode {@code local} or {@code domain}
 * @param hosts the host name per service: {@code ofe}, {@code ofc}, {@code ova}, {@code auth}
 */
public record HostNames(String mode, Map<String, String> hosts) {

  /** The local mode. */
  public static final String LOCAL = "local";

  /** The domain mode. */
  public static final String DOMAIN_MODE = "domain";

  /** The setting naming the domain. */
  public static final String DOMAIN = "DOMAIN";

  /** The setting naming the mode. */
  public static final String MODE = "MODE";

  /** The services with a host name, in order, and the setting overriding each. */
  static final Map<String, String> OVERRIDES =
      orderedOverrides(
          "ofe", "OFE_HOST", "ofc", "OFC_HOST", "ova", "OVA_HOST", "auth", "AUTH_HOST");

  /** Copies the map. */
  public HostNames {
    hosts = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(hosts));
  }

  private static Map<String, String> orderedOverrides(String... pairs) {
    Map<String, String> map = new LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) {
      map.put(pairs[i], pairs[i + 1]);
    }
    return java.util.Collections.unmodifiableMap(map);
  }

  /**
   * Derives the host names and reports what is ignored or missing.
   *
   * @param values the settings' values, empty when unset
   * @param findings receives warnings and errors
   * @return the host names, or null if the mode is invalid or names are missing
   */
  static @Nullable HostNames derive(Map<String, String> values, List<Finding> findings) {
    String mode = values.getOrDefault(MODE, "");
    String domain = values.getOrDefault(DOMAIN, "");
    Map<String, String> hosts = new LinkedHashMap<>();
    if (mode.equals(LOCAL)) {
      if (!domain.isEmpty()) {
        findings.add(
            Finding.warning(
                "DOMAIN_IGNORED",
                "DOMAIN is set to "
                    + domain
                    + ", but MODE=local uses *.localhost. Set MODE=domain to use it, or remove"
                    + " DOMAIN from .env"));
      }
      for (Map.Entry<String, String> service : OVERRIDES.entrySet()) {
        String override = values.getOrDefault(service.getValue(), "");
        if (!override.isEmpty()) {
          findings.add(
              Finding.warning(
                  "HOST_IGNORED",
                  service.getValue()
                      + " is set to "
                      + override
                      + ", but MODE=local uses "
                      + service.getKey()
                      + ".localhost. Set MODE=domain to use it, or remove "
                      + service.getValue()
                      + " from .env"));
        }
        hosts.put(service.getKey(), service.getKey() + ".localhost");
      }
      return new HostNames(mode, hosts);
    }
    if (!mode.equals(DOMAIN_MODE)) {
      return null;
    }
    List<String> missing = new ArrayList<>();
    for (Map.Entry<String, String> service : OVERRIDES.entrySet()) {
      String override = values.getOrDefault(service.getValue(), "");
      if (!override.isEmpty()) {
        hosts.put(service.getKey(), override);
      } else if (!domain.isEmpty()) {
        hosts.put(service.getKey(), service.getKey() + "." + domain);
      } else {
        missing.add(service.getValue());
      }
    }
    if (!missing.isEmpty()) {
      findings.add(
          Finding.error(
              "SETTING_MISSING",
              "MODE=domain needs DOMAIN (or all of OFE_HOST, OFC_HOST, OVA_HOST and AUTH_HOST),"
                  + " but DOMAIN is empty and "
                  + String.join(", ", missing)
                  + (missing.size() == 1 ? " is" : " are")
                  + " not set. Set DOMAIN in .env, e.g. DOMAIN=example.org, or set MODE=local"));
      return null;
    }
    return new HostNames(mode, hosts);
  }
}
