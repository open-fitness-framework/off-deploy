package org.openfitnessframework.off.deploy.cli.folder;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * PROJ-6's settings and secrets: the proxy's ports, the operator details, the OFC's artifact store,
 * metrics, the memory limits of the services, the database passwords, the services' health tokens
 * and the operator's S3 secret key.
 */
public final class StackRegistration implements FolderRegistration {

  /** The host port for HTTP. */
  public static final String HTTP_PORT = "HTTP_PORT";

  /** The host port for HTTPS. */
  public static final String HTTPS_PORT = "HTTPS_PORT";

  /** The operator's name. */
  public static final String OPERATOR_NAME = "OPERATOR_NAME";

  /** The operator's web site. */
  public static final String OPERATOR_URL = "OPERATOR_URL";

  /** The operator's legal notice. */
  public static final String LEGAL_NOTICE_URL = "LEGAL_NOTICE_URL";

  /** The operator's privacy statement. */
  public static final String PRIVACY_URL = "PRIVACY_URL";

  /** The operator's contact address. */
  public static final String CONTACT_EMAIL = "CONTACT_EMAIL";

  /** The OFC's artifact store: {@code file} or {@code s3}. */
  public static final String OFC_BLOB_STORE = "OFC_BLOB_STORE";

  /** The S3 endpoint. */
  public static final String S3_ENDPOINT = "S3_ENDPOINT";

  /** The S3 region. */
  public static final String S3_REGION = "S3_REGION";

  /** The S3 bucket. */
  public static final String S3_BUCKET = "S3_BUCKET";

  /** The S3 access key id. */
  public static final String S3_ACCESS_KEY_ID = "S3_ACCESS_KEY_ID";

  /** Path-style S3 addressing. */
  public static final String S3_PATH_STYLE = "S3_PATH_STYLE";

  /** Metrics on an internal network: {@code on} or {@code off}. */
  public static final String METRICS = "METRICS";

  /** The S3 store. */
  public static final String S3 = "s3";

  /** The file store. */
  public static final String FILE = "file";

  /** Metrics on. */
  public static final String ON = "on";

  /** The PostgreSQL superuser's password in {@code secrets/}. */
  public static final String POSTGRES_PASSWORD = "postgres-password";

  /** The OFC's database password in {@code secrets/}. */
  public static final String OFC_DB_PASSWORD = "ofc-db-password";

  /** The OVA's database password in {@code secrets/}. */
  public static final String OVA_DB_PASSWORD = "ova-db-password";

  /** The OFC's health token in {@code secrets/}. */
  public static final String OFC_HEALTH_TOKEN = "ofc-health-token";

  /** The OVA's health token in {@code secrets/}. */
  public static final String OVA_HEALTH_TOKEN = "ova-health-token";

  /** The operator's S3 secret access key in {@code secrets/}. */
  public static final String S3_SECRET_KEY = "s3-secret-key";

  /** The memory limit setting per service of the stack, in order. */
  public static final Map<String, String> MEMORY = memory();

  /** The group of the artifact store settings. */
  static final SettingsGroup STORAGE = new SettingsGroup("Artifact storage", 35);

  /** The group of the metrics setting. */
  static final SettingsGroup METRICS_GROUP = new SettingsGroup("Metrics", 45);

  private static final Pattern PORT = Pattern.compile("[1-9][0-9]{0,4}");
  private static final Pattern SIZE = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)([MG]?)");
  private static final Pattern EMAIL =
      Pattern.compile("[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+");
  private static final long MIN_MEMORY = 64L * 1024 * 1024;
  private static final int NAME_LENGTH = 200;

  /** Creates the registration (for the ServiceLoader). */
  public StackRegistration() {}

  private static Map<String, String> memory() {
    Map<String, String> limits = new java.util.LinkedHashMap<>();
    limits.put("PROXY_MEMORY", "128M");
    limits.put("OFC_MEMORY", "512M");
    limits.put("OVA_MEMORY", "1G");
    limits.put("POSTGRES_MEMORY", "1G");
    limits.put("TOKEN_SERVER_MEMORY", "256M");
    return java.util.Collections.unmodifiableMap(limits);
  }

  @Override
  public List<Setting> settings() {
    List<Setting> settings = new ArrayList<>();
    settings.add(
        required(
            HTTP_PORT,
            SettingsGroup.HOSTS,
            "The host port the proxy answers HTTP on (redirects to HTTPS); domain mode needs 80",
            "80",
            "8080",
            StackRegistration::port));
    settings.add(
        required(
            HTTPS_PORT,
            SettingsGroup.HOSTS,
            "The host port the proxy answers HTTPS on; domain mode needs 443, local mode puts it"
                + " into the URLs",
            "443",
            "8443",
            StackRegistration::port));
    settings.add(
        Setting.optional(
            OPERATOR_NAME,
            SettingsGroup.OPERATOR,
            "Who operates this stack, shown in the OFC's page footer",
            "",
            "Example Mapping Agency",
            StackRegistration::name));
    settings.add(
        Setting.optional(
            OPERATOR_URL,
            SettingsGroup.OPERATOR,
            "The operator's web site, linked in the OFC's page footer",
            "",
            "https://example.org/",
            StackRegistration::url));
    settings.add(
        Setting.optional(
            LEGAL_NOTICE_URL,
            SettingsGroup.OPERATOR,
            "The operator's legal notice, linked in the OFC's page footer",
            "",
            "https://example.org/legal-notice",
            StackRegistration::url));
    settings.add(
        Setting.optional(
            PRIVACY_URL,
            SettingsGroup.OPERATOR,
            "The operator's privacy statement, linked in the OFC's page footer",
            "",
            "https://example.org/privacy",
            StackRegistration::url));
    settings.add(
        Setting.optional(
            CONTACT_EMAIL,
            SettingsGroup.OPERATOR,
            "A public contact address, shown in the OFC's page footer; in domain mode also the"
                + " address the ACME CA writes to",
            "",
            "catalogue@example.org",
            StackRegistration::email));
    settings.add(
        required(
            OFC_BLOB_STORE,
            STORAGE,
            "Where the OFC stores artifacts: file (a volume of the stack) or s3 (an S3-compatible"
                + " bucket, with the settings below and off-deploy secret set s3-secret-key)",
            FILE,
            S3,
            value -> value.equals(FILE) || value.equals(S3) ? null : "be file or s3"));
    settings.add(
        Setting.optional(
            S3_ENDPOINT,
            STORAGE,
            "The S3 endpoint with s3 (empty: AWS)",
            "",
            "https://s3.eu-central-1.example.net",
            StackRegistration::url));
    settings.add(
        Setting.optional(
            S3_REGION,
            STORAGE,
            "The S3 region with s3",
            "us-east-1",
            "eu-central-1",
            value -> value.matches("[A-Za-z0-9-]+") ? null : "be a region name such as eu-west-1"));
    settings.add(
        Setting.optional(
            S3_BUCKET,
            STORAGE,
            "The bucket with s3, with versioning and object lock in governance mode",
            "",
            "ofc-artifacts",
            value ->
                value.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")
                    ? null
                    : "be an S3 bucket name (3 to 63 characters of a-z, 0-9, '.' and '-')"));
    settings.add(
        Setting.optional(
            S3_ACCESS_KEY_ID,
            STORAGE,
            "The access key id with s3; its secret key is secrets/s3-secret-key",
            "",
            "AKIAEXAMPLE",
            value ->
                value.matches("[\\x21-\\x7E]{1,128}")
                    ? null
                    : "be 1 to 128 printable characters without spaces"));
    settings.add(
        Setting.optional(
            S3_PATH_STYLE,
            STORAGE,
            "true for path-style addressing (most S3-compatible stores such as MinIO), false for"
                + " virtual-hosted style (AWS)",
            "false",
            "true",
            value -> value.equals("true") || value.equals("false") ? null : "be true or false"));
    for (Map.Entry<String, String> limit : MEMORY.entrySet()) {
      settings.add(
          required(
              limit.getKey(),
              SettingsGroup.RESOURCES,
              "The memory limit of "
                  + limit
                      .getKey()
                      .substring(0, limit.getKey().length() - "_MEMORY".length())
                      .toLowerCase(Locale.ROOT)
                      .replace('_', '-')
                  + ", in bytes or with M or G",
              limit.getValue(),
              limit.getValue().endsWith("G") ? "2G" : "768M",
              StackRegistration::memoryLimit));
    }
    settings.add(
        required(
            METRICS,
            METRICS_GROUP,
            "on: the OFC, the OVA and the token server serve metrics on port 9464 on the internal"
                + " network <STACK_NAME>-metrics, for your own Prometheus; nothing is published",
            "off",
            ON,
            value -> value.equals(ON) || value.equals("off") ? null : "be on or off"));
    return List.copyOf(settings);
  }

  @Override
  public List<Secret> secrets() {
    return List.of(
        Secret.forServices(
            POSTGRES_PASSWORD,
            "the password of the stack's PostgreSQL superuser",
            CoreRegistration::token),
        Secret.forServices(
            OFC_DB_PASSWORD,
            "the password of the OFC's database role ofc",
            CoreRegistration::token),
        Secret.forServices(
            OVA_DB_PASSWORD,
            "the password of the OVA's database role ova",
            CoreRegistration::token),
        Secret.forServices(
            OFC_HEALTH_TOKEN, "the token for the OFC's /health", CoreRegistration::token),
        Secret.forServices(
            OVA_HEALTH_TOKEN, "the token for the OVA's /health", CoreRegistration::token),
        Secret.fromOperator(
            S3_SECRET_KEY,
            "the secret access key of S3_ACCESS_KEY_ID, read by the OFC",
            new Secret.Requirement(OFC_BLOB_STORE, S3)));
  }

  @Override
  public List<SettingsRule> rules() {
    return List.of(
        StackRegistration::ports, StackRegistration::storage, StackRegistration::operator);
  }

  private static Setting required(
      String name,
      SettingsGroup group,
      String description,
      String defaultValue,
      String example,
      Setting.ValueRule rule) {
    return new Setting(name, group, description, defaultValue, defaultValue, example, rule, true);
  }

  static @Nullable String port(String value) {
    return PORT.matcher(value).matches() && Integer.parseInt(value) <= 65535
        ? null
        : "be a port number from 1 to 65535";
  }

  static @Nullable String name(String value) {
    if (value.length() > NAME_LENGTH) {
      return "be at most 200 characters";
    }
    return value.chars().anyMatch(Character::isISOControl) ? "have no control characters" : null;
  }

  static @Nullable String url(String value) {
    try {
      URI uri = new URI(value);
      String scheme = uri.getScheme();
      if (scheme != null
          && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
          && uri.getHost() != null
          && uri.getRawUserInfo() == null) {
        return null;
      }
    } catch (URISyntaxException e) {
      // reported below
    }
    return "be an absolute http or https URL such as https://example.org/";
  }

  static @Nullable String email(String value) {
    return EMAIL.matcher(value).matches()
        ? null
        : "be a plain e-mail address such as contact@example.org";
  }

  /**
   * The rule for a memory limit.
   *
   * @param value the value
   * @return what the value must be, or null if it is valid
   */
  public static @Nullable String memoryLimit(String value) {
    java.util.regex.Matcher matcher = SIZE.matcher(value);
    if (!matcher.matches()
        || matcher.group(1).length() > 12
        || (matcher.group(1).startsWith("0") && !matcher.group(1).startsWith("0."))
        || (matcher.group(1).contains(".") && matcher.group(2).isEmpty())) {
      return "be a size in bytes or with M or G, such as 512M or 2.5G";
    }
    return memoryBytes(value) < MIN_MEMORY ? "be at least 64M" : null;
  }

  /**
   * A memory limit in bytes.
   *
   * @param value a valid value such as {@code 512M}
   * @return the bytes
   */
  public static long memoryBytes(String value) {
    java.util.regex.Matcher matcher = SIZE.matcher(value);
    if (!matcher.matches()) {
      return 0;
    }
    java.math.BigDecimal number = new java.math.BigDecimal(matcher.group(1));
    long unit =
        switch (matcher.group(2)) {
          case "M" -> 1024L * 1024;
          case "G" -> 1024L * 1024 * 1024;
          default -> 1;
        };
    return number.multiply(java.math.BigDecimal.valueOf(unit)).longValue();
  }

  private static List<Finding> ports(Map<String, String> values) {
    List<Finding> findings = new ArrayList<>();
    String http = values.getOrDefault(HTTP_PORT, "");
    String https = values.getOrDefault(HTTPS_PORT, "");
    if (!http.isEmpty() && http.equals(https)) {
      findings.add(
          Finding.error(
              "SETTING_INVALID",
              "HTTP_PORT and HTTPS_PORT are both "
                  + http
                  + ", but they must differ. Fix one of them in .env"));
    }
    if (HostNames.DOMAIN_MODE.equals(values.get(HostNames.MODE))
        && (!(http.isEmpty() || http.equals("80")) || !(https.isEmpty() || https.equals("443")))) {
      findings.add(
          Finding.error(
              "SETTING_INVALID",
              "MODE=domain needs HTTP_PORT=80 and HTTPS_PORT=443, because the ACME CA checks the"
                  + " host names on these ports before it issues certificates, but they are "
                  + (http.isEmpty() ? "80" : http)
                  + " and "
                  + (https.isEmpty() ? "443" : https)
                  + ". Set them to 80 and 443 in .env, or use MODE=local"));
    }
    return findings;
  }

  private static List<Finding> storage(Map<String, String> values) {
    if (!S3.equals(values.get(OFC_BLOB_STORE))) {
      return List.of();
    }
    List<String> missing = new ArrayList<>();
    for (String name : List.of(S3_REGION, S3_BUCKET, S3_ACCESS_KEY_ID)) {
      if (values.getOrDefault(name, "").isEmpty()) {
        missing.add(name);
      }
    }
    if (missing.isEmpty()) {
      return List.of();
    }
    return List.of(
        Finding.error(
            "SETTING_MISSING",
            "OFC_BLOB_STORE=s3 needs "
                + String.join(", ", missing)
                + ", but "
                + (missing.size() == 1 ? "it is" : "they are")
                + " empty. Set "
                + (missing.size() == 1 ? "it" : "them")
                + " in .env, e.g. S3_BUCKET=ofc-artifacts, or set OFC_BLOB_STORE=file"));
  }

  private static List<Finding> operator(Map<String, String> values) {
    if (!HostNames.DOMAIN_MODE.equals(values.get(HostNames.MODE))) {
      return List.of();
    }
    List<String> empty = new ArrayList<>();
    for (String name : List.of(OPERATOR_NAME, LEGAL_NOTICE_URL, PRIVACY_URL)) {
      if (values.getOrDefault(name, "").isEmpty()) {
        empty.add(name);
      }
    }
    if (empty.isEmpty()) {
      return List.of();
    }
    return List.of(
        Finding.warning(
            "OPERATOR_DETAILS_MISSING",
            String.join(", ", empty)
                + (empty.size() == 1 ? " is" : " are")
                + " empty. A publicly reachable catalogue usually needs its operator's name, legal"
                + " notice and privacy statement; set them in .env, the OFC shows them in its page"
                + " footer"));
  }

  /**
   * The stack's host names from the settings.
   *
   * @param values the settings' values, empty when unset
   * @return the host names, or null if they cannot be derived ({@code check} says why)
   */
  public static @Nullable HostNames hosts(Map<String, String> values) {
    return HostNames.derive(values, new ArrayList<>());
  }

  /**
   * The public base URL of a service: {@code https://<host>/}, with {@code HTTPS_PORT} when it is
   * not 443.
   *
   * @param hosts the host names
   * @param service {@code ofe}, {@code ofc}, {@code ova} or {@code auth}
   * @param values the settings' values, empty when unset
   * @return the URL, ending in {@code /}
   */
  public static String publicUrl(HostNames hosts, String service, Map<String, String> values) {
    String port = values.getOrDefault(HTTPS_PORT, "");
    return "https://"
        + hosts.hosts().get(service)
        + (port.isEmpty() || port.equals("443") ? "" : ":" + port)
        + "/";
  }

  /**
   * Warns when the OFC of this stack ran with another public base URL than the settings give now:
   * the OFC's published links carry it (EC-4).
   */
  static void publicUrlChange(
      FolderTools tools, String stackName, Map<String, String> values, List<Finding> findings) {
    HostNames hosts = hosts(values);
    if (hosts == null) {
      return;
    }
    String before = tools.docker().serviceEnvironment(stackName, "ofc").get("OFC_PUBLIC_BASE_URL");
    String now = publicUrl(hosts, "ofc", values);
    if (before != null && !before.isEmpty() && !before.equals(now)) {
      findings.add(
          Finding.warning(
              "PUBLIC_URL_CHANGED",
              "the OFC of this stack ran at "
                  + before
                  + ", and the settings now give "
                  + now
                  + ". Links the OFC already handed out (Location, href) keep the old address;"
                  + " change MODE, DOMAIN, OFC_HOST or HTTPS_PORT back if that is not intended"));
    }
  }
}
