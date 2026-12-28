package org.openfitnessframework.off.deploy.cli.stack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.CoreRegistration;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
import org.openfitnessframework.off.deploy.cli.folder.HostNames;
import org.openfitnessframework.off.deploy.cli.folder.OfeRegistration;
import org.openfitnessframework.off.deploy.cli.folder.Registry;
import org.openfitnessframework.off.deploy.cli.folder.Setting;
import org.openfitnessframework.off.deploy.cli.folder.StackRegistration;
import org.openfitnessframework.off.deploy.cli.folder.TokenRegistration;

/**
 * What Compose needs from a deployment folder: the settings, the values derived from them and the
 * bundle files to use.
 *
 * @param project the Compose project name ({@code STACK_NAME})
 * @param folder the deployment folder, the project directory
 * @param values every registered setting: its value in {@code .env}, or its default
 * @param hosts the host names
 * @param variables the environment of {@code docker compose}: the settings plus the derived values
 * @param files the bundle files, in order
 */
public record StackEnvironment(
    String project,
    Path folder,
    Map<String, String> values,
    HostNames hosts,
    Map<String, String> variables,
    List<String> files) {

  /** The base file of the bundle. */
  public static final String BASE = "compose.yml";

  /** The bundle file for local mode. */
  public static final String LOCAL = "compose.local.yml";

  /** The variable with the revision of the services {@code ofe} and {@code runner}. */
  public static final String OFE_REVISION = "OFF_DEPLOY_OFE_REVISION";

  /** The bundle file for {@code OFC_BLOB_STORE=s3}. */
  public static final String S3 = "compose.s3.yml";

  /** The bundle file for {@code METRICS=on}. */
  public static final String METRICS = "compose.metrics.yml";

  /** The bundle file for a stack with check packs: the label that recreates their services. */
  public static final String PACKS = "compose.packs.yml";

  /** The bundle file for check packs with plug-in JARs. */
  public static final String PLUGINS = "compose.plugins.yml";

  /** The bundle file for check packs with artifacts. */
  public static final String ARTIFACTS = "compose.artifacts.yml";

  /** The bundle file for check packs with definitions. */
  public static final String DEFINITIONS = "compose.definitions.yml";

  /** The bundle file with the backup service, for a stack with {@code BACKUP_TARGET}. */
  public static final String BACKUP = "compose.backup.yml";

  /** The bundle file for a {@code BACKUP_TARGET} that is a folder on the host. */
  public static final String BACKUP_FOLDER = "compose.backup-folder.yml";

  /** The bundle file that lets the steps of a restore write. */
  public static final String RESTORE = "compose.restore.yml";

  /** Every bundle file. */
  static final List<String> BUNDLE =
      List.of(
          BASE,
          LOCAL,
          S3,
          METRICS,
          PACKS,
          PLUGINS,
          ARTIFACTS,
          DEFINITIONS,
          BACKUP,
          BACKUP_FOLDER,
          RESTORE);

  /** The file the CLI writes the set operator details to, in its working folder. */
  public static final String OPERATOR_ENV = "ofc-operator.env";

  /** Where the token server finds the proxy's internal root certificate in local mode. */
  public static final String CA_FILE = "/run/caddy-ca/root.crt";

  /** Copies the collections. */
  public StackEnvironment {
    values = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(values));
    variables = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(variables));
    files = List.copyOf(files);
  }

  /**
   * Derives the environment.
   *
   * @param opened the folder
   * @param registry the registered settings
   * @param workDir the CLI's working folder with the bundle files
   * @param findings receives an error if the host names cannot be derived
   * @return the environment, or null after an error
   */
  public static @Nullable StackEnvironment of(
      FolderAccess.Opened opened, Registry registry, Path workDir, List<Finding> findings) {
    Map<String, String> defaults = new LinkedHashMap<>();
    for (Setting setting : registry.settings()) {
      if (setting.derivedDefault() == null) {
        defaults.put(setting.name(), setting.defaultValue());
      }
    }
    defaults.putAll(opened.values());
    Map<String, String> values = new LinkedHashMap<>();
    for (Setting setting : registry.settings()) {
      String value = opened.values().get(setting.name());
      values.put(setting.name(), value == null ? setting.defaultFor(defaults) : value);
    }
    HostNames hosts = StackRegistration.hosts(values);
    String project = values.getOrDefault(CoreRegistration.STACK_NAME, "");
    if (hosts == null || project.isEmpty()) {
      findings.add(
          Finding.error(
              "SETTING_INVALID",
              "the stack's name and host names cannot be derived from .env. Run off-deploy check"
                  + " and fix what it reports"));
      return null;
    }
    Map<String, String> variables = new LinkedHashMap<>(values);
    String auth = StackRegistration.publicUrl(hosts, "auth", values);
    for (String service : List.of("ofe", "ofc", "ova", "auth")) {
      String key = service.toUpperCase(java.util.Locale.ROOT);
      variables.put("OFF_DEPLOY_HOST_" + key, hosts.hosts().get(service));
      variables.put("OFF_DEPLOY_URL_" + key, StackRegistration.publicUrl(hosts, service, values));
    }
    variables.put("OFF_DEPLOY_ISSUER", auth);
    for (String service : List.of("ofe", "ofc", "ova")) {
      variables.put(
          "OFF_DEPLOY_AUDIENCE_" + service.toUpperCase(java.util.Locale.ROOT),
          StackRegistration.publicUrl(hosts, service, values));
    }
    String httpsPort = values.getOrDefault(StackRegistration.HTTPS_PORT, "443");
    variables.put("OFF_DEPLOY_HTTPS_PORT_SUFFIX", httpsPort.equals("443") ? "" : ":" + httpsPort);
    boolean local = hosts.mode().equals(HostNames.LOCAL);
    String email = values.getOrDefault(StackRegistration.CONTACT_EMAIL, "");
    variables.put(
        "OFF_DEPLOY_CADDY_CERTIFICATES",
        local ? "local_certs" : email.isEmpty() ? "" : "email " + email);
    variables.put("OFF_DEPLOY_CA_FILE", local ? CA_FILE : "");
    variables.put("OFF_DEPLOY_WORK_DIR", workDir.toString());
    variables.put(
        "OFF_DEPLOY_S3_SECRET_REVISION",
        revision(opened.folder().resolve("secrets").resolve(StackRegistration.S3_SECRET_KEY)));
    variables.putIfAbsent(TokenRegistration.STACK_ORG, "");
    long ofeMemory =
        StackRegistration.memoryBytes(values.getOrDefault(OfeRegistration.OFE_MEMORY, ""));
    variables.put("OFF_DEPLOY_OFE_HEAP", Math.max(64, ofeMemory / 2 / (1024 * 1024)) + "m");
    variables.put(OFE_REVISION, "");

    List<String> files = new ArrayList<>();
    files.add(BASE);
    if (local) {
      files.add(LOCAL);
    }
    if (StackRegistration.S3.equals(values.get(StackRegistration.OFC_BLOB_STORE))) {
      files.add(S3);
    }
    if (StackRegistration.ON.equals(values.get(StackRegistration.METRICS))) {
      files.add(METRICS);
    }
    String backupTarget = values.getOrDefault("BACKUP_TARGET", "");
    if (!backupTarget.isEmpty()) {
      files.add(BACKUP);
      if (backupTarget.startsWith("/")) {
        files.add(BACKUP_FOLDER);
      }
    }
    return new StackEnvironment(project, opened.folder(), values, hosts, variables, files);
  }

  /**
   * The same environment with one more variable.
   *
   * @param name the variable
   * @param value its value
   * @return the environment
   */
  public StackEnvironment with(String name, String value) {
    Map<String, String> more = new LinkedHashMap<>(variables);
    more.put(name, value);
    return new StackEnvironment(project, folder, values, hosts, more, files);
  }

  /**
   * The environment with more bundle files and variables.
   *
   * @param moreFiles the bundle files, added after the others
   * @param moreVariables the variables they use
   * @return the new environment
   */
  public StackEnvironment with(List<String> moreFiles, Map<String, String> moreVariables) {
    List<String> allFiles = new ArrayList<>(files);
    allFiles.addAll(moreFiles);
    Map<String, String> allVariables = new LinkedHashMap<>(variables);
    allVariables.putAll(moreVariables);
    return new StackEnvironment(project, folder, values, hosts, allVariables, allFiles);
  }

  /**
   * The same environment without the backup service.
   *
   * @return the environment
   */
  public StackEnvironment withoutBackup() {
    List<String> others = new ArrayList<>(files);
    others.removeAll(List.of(BACKUP, BACKUP_FOLDER));
    return new StackEnvironment(project, folder, values, hosts, variables, others);
  }

  /**
   * Which file or directory this is now, without its content: inode and modification time. A secret
   * replaced by {@code secret set} gets another one.
   *
   * @param file the file or directory
   * @return the revision, or an empty text if there is none
   */
  public static String revision(Path file) {
    try {
      BasicFileAttributes attributes =
          Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      Object key = attributes.fileKey();
      return (key == null ? "" : key.toString().replaceAll("[^0-9a-z=,]", ""))
          + "-"
          + attributes.lastModifiedTime().toMillis();
    } catch (IOException e) {
      return "";
    }
  }

  /**
   * The operator details the OFC shows, only those that are set ({@code OFC_…=value} lines).
   *
   * @return the content of {@link #OPERATOR_ENV}
   */
  public String operatorDetails() {
    StringBuilder text = new StringBuilder();
    Map<String, String> names = new LinkedHashMap<>();
    names.put(StackRegistration.OPERATOR_NAME, "OFC_OPERATOR_NAME");
    names.put(StackRegistration.OPERATOR_URL, "OFC_OPERATOR_URL");
    names.put(StackRegistration.LEGAL_NOTICE_URL, "OFC_LEGAL_NOTICE_URL");
    names.put(StackRegistration.PRIVACY_URL, "OFC_PRIVACY_URL");
    names.put(StackRegistration.CONTACT_EMAIL, "OFC_CONTACT_EMAIL");
    for (Map.Entry<String, String> name : names.entrySet()) {
      String value = values.getOrDefault(name.getKey(), "");
      if (!value.isEmpty()) {
        text.append(name.getValue()).append('=').append(quoted(value)).append('\n');
      }
    }
    return text.toString();
  }

  /** A value for Compose's env file: literal in single quotes, or escaped in double quotes. */
  static String quoted(String value) {
    if (!value.contains("'")) {
      return "'" + value + "'";
    }
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\"";
  }

  /**
   * The public base URL of a service.
   *
   * @param service {@code ofe}, {@code ofc}, {@code ova} or {@code auth}
   * @return the URL, ending in {@code /}
   */
  public String url(String service) {
    return StackRegistration.publicUrl(hosts, service, values);
  }

  /**
   * Whether the stack runs in local mode.
   *
   * @return true in local mode
   */
  public boolean local() {
    return hosts.mode().equals(HostNames.LOCAL);
  }

  /**
   * The name of the stack's private network.
   *
   * @return {@code <STACK_NAME>_default}
   */
  public String network() {
    return project + "_default";
  }
}
