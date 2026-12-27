package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.token.Accounts;
import org.openfitnessframework.off.deploy.token.ClientSecrets;
import org.openfitnessframework.off.deploy.token.TokenFileException;

/** {@code setup} and {@code check} of a deployment folder. */
public final class DeploymentFolder {

  /** The settings file. */
  static final String ENV = ".env";

  /** The accounts file. */
  static final String ACCOUNTS = "accounts.yaml";

  /** The git ignore file. */
  static final String GITIGNORE = ".gitignore";

  /** The image to name in messages that ask for {@code --image}. */
  static final String IMAGE_EXAMPLE = "ghcr.io/open-fitness-framework/off-deploy:<version>";

  /**
   * The options of a run.
   *
   * @param folder the deployment folder, absolute
   * @param image {@code --image}, or null
   * @param domain {@code --domain}, or null
   * @param strict {@code --strict}
   * @param operator the operator's uid and gid for files outside {@code secrets/}, or null to leave
   *     owners as they are
   */
  public record Options(
      Path folder,
      @Nullable String image,
      @Nullable String domain,
      boolean strict,
      FileOwners.@Nullable Owner operator) {}

  private final FolderTools tools;
  private final SecureRandom random;
  private final Clock clock;

  /**
   * Creates the commands' logic with the system clock.
   *
   * @param tools the tools
   * @param random the source of randomness for new secrets
   */
  public DeploymentFolder(FolderTools tools, SecureRandom random) {
    this(tools, random, Clock.systemUTC());
  }

  /**
   * Creates the commands' logic.
   *
   * @param tools the tools
   * @param random the source of randomness for new secrets
   * @param clock the clock for new keys
   */
  public DeploymentFolder(FolderTools tools, SecureRandom random, Clock clock) {
    this.tools = tools;
    this.random = random;
    this.clock = clock;
  }

  private static boolean exists(Path path) {
    return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
  }

  static Finding releaseUnknown(Path folder) {
    return Finding.error(
        "RELEASE_UNKNOWN",
        "the folder "
            + Quote.path(folder)
            + " has no .env that names an off-deploy release. Run off-deploy setup --image "
            + IMAGE_EXAMPLE
            + " --dir "
            + Quote.path(folder));
  }

  static @Nullable EnvFile readEnv(Path file, List<Finding> findings) {
    try {
      return EnvFile.parse(Files.readString(file, StandardCharsets.UTF_8));
    } catch (IOException e) {
      findings.add(
          Finding.error(
              "FOLDER_NOT_READABLE",
              Quote.path(file)
                  + " cannot be read as UTF-8 text. Check the file and its permissions"));
      return null;
    }
  }

  /**
   * Creates a deployment folder, or adds what is missing to an existing one.
   *
   * @param options the options
   * @return what was done and found
   */
  public Report setup(Options options) {
    Report report = new Report("setup", options.strict());
    List<Finding> findings = report.findings();
    Path folder = options.folder();
    boolean folderExists = Files.isDirectory(folder);
    if (!folderExists) {
      Path parent = folder.getParent();
      if (exists(folder) || parent == null || !Files.isDirectory(parent)) {
        findings.add(
            Finding.error(
                "FOLDER_NOT_FOUND",
                Quote.path(folder)
                    + (exists(folder)
                        ? " is not a folder. Name a folder with --dir"
                        : " and its parent do not exist. setup creates one folder level only;"
                            + " create the parent first")));
        return report;
      }
    }
    Path envFile = folder.resolve(ENV);
    boolean newFolder = !exists(envFile);
    ImageReference release;
    SettingsCheck.Result read = null;
    EnvFile env = null;
    if (newFolder) {
      if (options.image() == null) {
        findings.add(releaseUnknown(folder));
        return report;
      }
      ImageReference image = ImageReference.parse(options.image());
      if (image == null || image.tag() == null) {
        findings.add(
            Finding.error(
                "SETTING_INVALID",
                "--image is "
                    + options.image()
                    + ", but it must be an image reference with a tag, such as "
                    + IMAGE_EXAMPLE.replace("<version>", "1.0.0")
                    + ". Fix --image"));
        return report;
      }
      release = image;
      String domain = options.domain();
      String broken = domain == null ? null : Names.dnsName(domain);
      if (broken != null) {
        findings.add(
            Finding.error(
                "SETTING_INVALID",
                "--domain is " + domain + ", but it must " + broken + ". Fix --domain"));
        return report;
      }
    } else {
      if (options.image() != null) {
        findings.add(
            Finding.error(
                "RELEASE_CHANGE_NOT_ALLOWED",
                Quote.path(envFile)
                    + " exists, and setup never changes a folder's release. Run off-deploy upgrade"
                    + " to change it, or run setup without --image to add what is missing"));
        return report;
      }
      if (options.domain() != null) {
        findings.add(
            Finding.error(
                "SETTING_CHANGE_NOT_ALLOWED",
                Quote.path(envFile)
                    + " exists, and setup never changes a setting. Set MODE=domain and DOMAIN in"
                    + " .env, or run setup without --domain"));
        return report;
      }
      env = readEnv(envFile, findings);
      if (env == null) {
        return report;
      }
      read = SettingsCheck.read(env, tools.registry());
      findings.addAll(read.findings());
      if (read.hasErrors()) {
        return report;
      }
      String value = read.values().getOrDefault(CoreRegistration.IMAGE, "");
      if (value.isEmpty()) {
        findings.add(releaseUnknown(folder));
        return report;
      }
      String broken = Names.releaseImage(value);
      ImageReference image = ImageReference.parse(value);
      if (broken != null || image == null) {
        findings.add(
            Finding.error(
                "SETTING_INVALID",
                CoreRegistration.IMAGE + " is " + value + ", but it must " + broken + ". Fix it"));
        return report;
      }
      release = image;
    }

    String folderName = folder.getFileName() == null ? "" : folder.getFileName().toString();
    String stackName = Names.normaliseProjectName(folderName);
    String existingStackName = read == null ? null : read.values().get(CoreRegistration.STACK_NAME);
    if (existingStackName != null) {
      stackName = existingStackName;
    } else if (!stackName.equals(folderName)) {
      report.note(
          "STACK_NAME is "
              + stackName
              + ", made from the folder name "
              + folderName
              + " (a Compose project name has only lower-case letters, digits, '-' and '_').");
    }

    DockerHost.Engine engine = HostChecks.engine(tools, folder, findings);
    if (engine == null) {
      return report;
    }
    DockerHost.SelfImage self = self();
    HostChecks.disk(tools, engine, self, findings);
    HostChecks.ptrace(tools, findings);
    if (Names.projectName(stackName) == null) {
      HostChecks.stackName(tools, stackName, folder, findings);
    }
    if (!newFolder) {
      release(release, self, findings);
    }
    SecretFiles.checkTypes(folder, tools.registry(), findings);
    Map<String, String> given = new LinkedHashMap<>();
    if (read != null) {
      given.putAll(read.values());
    }
    given.put(CoreRegistration.STACK_NAME, stackName);
    if (options.domain() != null) {
      given.put(HostNames.MODE, HostNames.DOMAIN_MODE);
      given.put(HostNames.DOMAIN, options.domain());
    }
    FolderState state =
        new FolderState(folder, effective(given), tools, random, clock.instant(), true);
    if (!report.failed()) {
      SecretFiles.refusals(folder, tools.registry(), state.values(), findings);
      for (FolderCheck check : tools.registry().folderChecks()) {
        check.check(state, findings);
      }
    }
    if (report.failed()) {
      return report;
    }
    if (newFolder && release.digest() == null) {
      try {
        release = release.withDigest(tools.docker().pull(release));
      } catch (DockerHost.DockerException e) {
        findings.add(
            e.kind() == DockerHost.DockerException.Kind.FAILED
                ? Finding.error(
                    "DOCKER_FAILED",
                    "the digest of " + release + " cannot be read (" + e.getMessage() + ")")
                : Finding.unreachable(
                    "REGISTRY_UNREACHABLE",
                    release
                        + " cannot be pulled ("
                        + e.getMessage()
                        + "). Check the reference and the network, then run setup again"));
        return report;
      }
    }

    Map<String, String> initial = new LinkedHashMap<>();
    initial.put(CoreRegistration.IMAGE, release.toString());
    initial.put(CoreRegistration.STACK_NAME, stackName);
    if (options.domain() != null) {
      initial.put(HostNames.MODE, HostNames.DOMAIN_MODE);
      initial.put(HostNames.DOMAIN, options.domain());
    }
    try {
      if (!folderExists) {
        createFolder(folder, options.operator());
        report.created("folder " + Quote.path(folder));
      }
      SecretFiles.write(
          folder, tools, new Secret.Context(random, state.values(), state.now()), report);
      writeAccounts(folder, options.operator(), report);
      for (Map.Entry<String, String> file : tools.registry().files().entrySet()) {
        if (!exists(folder.resolve(file.getKey()))) {
          writeNew(folder.resolve(file.getKey()), file.getValue(), options.operator());
          report.created(file.getKey());
        }
      }
      writeGitignore(folder, options.operator(), report);
      if (newFolder) {
        writeNewEnv(envFile, initial, options.operator());
        report.created(ENV);
      } else if (env != null && read != null) {
        Map<String, String> known = new LinkedHashMap<>(read.values());
        known.putAll(initial);
        appendMissing(envFile, env, read.missing(), known, report);
      }
      for (SetupStep step : tools.registry().setupSteps()) {
        step.apply(state, report);
        if (report.failed()) {
          return report;
        }
      }
    } catch (WriteFailure e) {
      findings.add(e.finding());
      return report;
    }
    report.note("Next: run off-deploy check.");
    return report;
  }

  private DockerHost.@Nullable SelfImage self() {
    return self(tools);
  }

  static DockerHost.@Nullable SelfImage self(FolderTools tools) {
    try {
      return tools.docker().self();
    } catch (DockerHost.DockerException e) {
      return null;
    }
  }

  static void release(
      ImageReference release, DockerHost.@Nullable SelfImage self, List<Finding> findings) {
    String expected = release.repoDigest();
    if (self != null && expected != null && self.repoDigests().contains(expected)) {
      return;
    }
    String running;
    if (self == null) {
      running = "an image Docker does not name (the command does not run in a container)";
    } else if (self.repoDigests().isEmpty()) {
      running = "the local image " + self.id() + " (no registry digest)";
    } else {
      running = String.join(", ", self.repoDigests());
    }
    findings.add(
        Finding.error(
            "RELEASE_MISMATCH",
            "the folder names the release "
                + release
                + ", but this command runs from "
                + running
                + ". Run it through the off-deploy wrapper, which starts the folder's release, or"
                + " change the folder's release with off-deploy upgrade"));
  }

  private void own(Path path, FileOwners.@Nullable Owner operator) throws WriteFailure {
    if (operator == null) {
      return;
    }
    try {
      tools.owners().setOwner(path, operator);
    } catch (IOException e) {
      throw WriteFailure.owner(path, operator);
    }
  }

  private void createFolder(Path folder, FileOwners.@Nullable Owner operator) throws WriteFailure {
    try {
      Files.createDirectory(folder);
    } catch (IOException e) {
      throw WriteFailure.notWritable(folder);
    }
    own(folder, operator);
  }

  private void writeNew(Path file, String text, FileOwners.@Nullable Owner operator)
      throws WriteFailure {
    try {
      Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
    } catch (IOException e) {
      throw WriteFailure.notWritable(file);
    }
    own(file, operator);
  }

  private void writeAccounts(Path folder, FileOwners.@Nullable Owner operator, Report report)
      throws WriteFailure {
    Path file = folder.resolve(ACCOUNTS);
    if (exists(file)) {
      return;
    }
    writeNew(
        file,
        """
        # Accounts of the token server: who may get tokens for which service.
        # Add accounts with off-deploy client add; see the operator guide.
        accounts: []
        """,
        operator);
    report.created(ACCOUNTS);
  }

  private void writeGitignore(Path folder, FileOwners.@Nullable Owner operator, Report report)
      throws WriteFailure {
    Path file = folder.resolve(GITIGNORE);
    if (!exists(file)) {
      StringBuilder text =
          new StringBuilder("# The secrets of this stack never go into git.\nsecrets/\n");
      if (!tools.registry().ignored().isEmpty()) {
        text.append("# Files off-deploy downloads and rebuilds.\n");
        tools.registry().ignored().forEach(entry -> text.append(entry).append('\n'));
      }
      writeNew(file, text.toString(), operator);
      report.created(GITIGNORE);
      return;
    }
    ignore(file, "secrets/", report);
    for (String entry : tools.registry().ignored()) {
      ignore(file, entry, report);
    }
  }

  /** Adds a folder to {@code .gitignore} unless it is there in any spelling. */
  private static void ignore(Path file, String folder, Report report) throws WriteFailure {
    String text;
    try {
      text = Files.readString(file, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw WriteFailure.notWritable(file);
    }
    String name = folder.substring(0, folder.length() - 1);
    for (String line : text.split("\n", -1)) {
      if (List.of(folder, name, "/" + folder, "/" + name).contains(line.strip())) {
        return;
      }
    }
    String separator = text.contains("\r\n") ? "\r\n" : "\n";
    String appendix = (text.isEmpty() || text.endsWith("\n") ? "" : separator) + folder + separator;
    try {
      Files.writeString(file, appendix, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
    } catch (IOException e) {
      throw WriteFailure.notWritable(file);
    }
    report.added(folder + " to " + GITIGNORE);
  }

  /** Every registered setting's value as setup leaves it: the given one, else the default. */
  private Map<String, String> effective(Map<String, String> given) {
    Map<String, String> values = new LinkedHashMap<>();
    for (Setting setting : tools.registry().settings()) {
      String value = given.get(setting.name());
      values.put(setting.name(), value != null ? value : valueFor(setting, given));
    }
    return values;
  }

  private String valueFor(Setting setting, Map<String, String> initial) {
    String value = initial.get(setting.name());
    if (value != null) {
      return value;
    }
    Map<String, String> known = new LinkedHashMap<>();
    for (Setting other : tools.registry().settings()) {
      if (other.derivedDefault() == null) {
        known.put(other.name(), other.defaultValue());
      }
    }
    known.putAll(initial);
    return setting.defaultFor(known);
  }

  private void writeNewEnv(
      Path file, Map<String, String> initial, FileOwners.@Nullable Owner operator)
      throws WriteFailure {
    List<String> lines = new ArrayList<>();
    lines.add("# Settings of this off-deploy deployment folder, written by off-deploy setup.");
    lines.add("# One KEY=value per line. Run off-deploy check after every change.");
    lines.add("# Secrets are not here: they are files in secrets/, which never goes into git.");
    addGrouped(lines, tools.registry().settings(), initial);
    StringBuilder text = new StringBuilder();
    for (String line : lines) {
      text.append(line).append('\n');
    }
    writeNew(file, text.toString(), operator);
  }

  private void addGrouped(List<String> lines, List<Setting> settings, Map<String, String> initial) {
    SettingsGroup group = null;
    for (Setting setting : settings) {
      if (!setting.group().equals(group)) {
        group = setting.group();
        lines.add("");
        lines.addAll(EnvFile.heading(group));
      } else {
        lines.add("");
      }
      lines.addAll(EnvFile.block(setting, valueFor(setting, initial)));
    }
  }

  private void appendMissing(
      Path file, EnvFile env, List<Setting> missing, Map<String, String> initial, Report report)
      throws WriteFailure {
    if (missing.isEmpty()) {
      return;
    }
    List<String> lines = new ArrayList<>();
    lines.add("");
    lines.add("# Added by off-deploy setup.");
    addGrouped(lines, missing, initial);
    try {
      Files.writeString(
          file, env.appendix(lines), StandardCharsets.UTF_8, StandardOpenOption.APPEND);
    } catch (IOException e) {
      throw WriteFailure.notWritable(file);
    }
    for (Setting setting : missing) {
      report.added("setting " + setting.name() + " to " + ENV);
    }
  }

  /**
   * Checks a deployment folder and the host; changes nothing.
   *
   * @param folder the deployment folder, absolute
   * @param strict whether host warnings fail the check
   * @return what was found
   */
  public Report check(Path folder, boolean strict) {
    Report report = new Report("check", strict);
    List<Finding> findings = report.findings();
    if (!Files.isDirectory(folder)) {
      findings.add(
          Finding.error(
              "FOLDER_NOT_FOUND",
              "the folder "
                  + Quote.path(folder)
                  + " does not exist. Check --dir, or create it with off-deploy setup --image "
                  + IMAGE_EXAMPLE));
      return report;
    }
    Path envFile = folder.resolve(ENV);
    if (!exists(envFile)) {
      findings.add(releaseUnknown(folder));
      return report;
    }
    EnvFile env = readEnv(envFile, findings);
    if (env == null) {
      return report;
    }
    SettingsCheck.Result read = SettingsCheck.read(env, tools.registry());
    findings.addAll(SettingsCheck.validate(read, tools.registry()));
    Map<String, String> values = read.values();

    DockerHost.Engine engine = HostChecks.engine(tools, folder, findings);
    if (engine == null) {
      return report;
    }
    DockerHost.SelfImage self = self();
    HostChecks.disk(tools, engine, self, findings);
    HostChecks.ptrace(tools, findings);
    String stackName = values.getOrDefault(CoreRegistration.STACK_NAME, "");
    if (!stackName.isEmpty() && Names.projectName(stackName) == null) {
      HostChecks.stackName(tools, stackName, folder, findings);
    }
    String image = values.getOrDefault(CoreRegistration.IMAGE, "");
    ImageReference release = ImageReference.parse(image);
    if (release != null && Names.releaseImage(image) == null) {
      release(release, self, findings);
    }
    Map<String, String> all = new LinkedHashMap<>();
    for (Setting setting : tools.registry().settings()) {
      all.put(setting.name(), values.getOrDefault(setting.name(), ""));
    }
    SecretFiles.check(folder, tools, all, findings);
    checkAccounts(folder, findings);
    FolderState state = new FolderState(folder, all, tools, random, clock.instant(), false);
    for (FolderCheck check : tools.registry().folderChecks()) {
      check.check(state, findings);
    }
    if (!stackName.isEmpty()) {
      StackRegistration.publicUrlChange(tools, stackName, all, findings);
    }
    HostNames hosts = HostNames.derive(all, new ArrayList<>());
    if (!image.isEmpty()) {
      report.summary("release", image);
    }
    if (hosts != null) {
      report.summary("mode", hosts.mode());
    }
    if (!stackName.isEmpty()) {
      report.summary("stackName", stackName);
    }
    if (hosts != null) {
      report.summary("hosts", hosts.hosts());
    }
    return report;
  }

  private static void checkAccounts(Path folder, List<Finding> findings) {
    Path file = folder.resolve(ACCOUNTS);
    if (!exists(file)) {
      findings.add(
          Finding.error(
              "ACCOUNTS_MISSING",
              Quote.path(file) + " is missing. Run off-deploy setup to create it"));
      return;
    }
    Accounts accounts;
    try {
      accounts = Accounts.read(file);
    } catch (TokenFileException e) {
      List<String> problems = e.problems().isEmpty() ? List.of(e.getMessage()) : e.problems();
      for (String problem : problems) {
        findings.add(
            Finding.error(
                "ACCOUNTS_INVALID", Quote.path(file) + ": " + problem + ". Fix the file"));
      }
      return;
    }
    Path secretsFile = folder.resolve(SecretFiles.FOLDER).resolve(TokenRegistration.CLIENT_SECRETS);
    if (!Files.isRegularFile(secretsFile, LinkOption.NOFOLLOW_LINKS)) {
      return; // reported by the secrets check
    }
    ClientSecrets secrets;
    try {
      secrets = ClientSecrets.read(secretsFile);
    } catch (TokenFileException e) {
      findings.add(
          Finding.error(
              "CLIENT_SECRETS_INVALID",
              e.getMessage()
                  + ". Restore the file from a backup, or give every client listed in it a new"
                  + " secret with off-deploy client secret"));
      return;
    }
    List<String> differ = secrets.differences(accounts);
    if (!differ.isEmpty()) {
      findings.add(
          Finding.error(
              "ACCOUNTS_SECRETS_DIFFER",
              "accounts and secrets differ for "
                  + String.join(", ", differ)
                  + ": every active account in accounts.yaml needs a client secret, and every"
                  + " secret an active account. Run off-deploy client secret <id> for an account"
                  + " without a secret, or client add or client remove --yes"));
    }
  }
}
