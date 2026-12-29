package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.token.Account;
import org.openfitnessframework.off.deploy.token.Audience;
import org.openfitnessframework.off.deploy.token.TokenSettings;

/**
 * What the commands that work on an existing folder share ({@code client …}, {@code token mint},
 * {@code token rotate}): reading {@code .env} with the release check, the stack's organisation and
 * host names, a lock while writing, and writing a file whole through a temporary file.
 */
public final class FolderAccess {

  /** The lock file in the folder that holds the files a command writes. */
  public static final String LOCK_FILE = ".lock";

  private static final long LOCK_RETRY_MILLIS = 20;

  /** The folders whose lock this thread holds. */
  private static final ThreadLocal<Set<Path>> HELD =
      ThreadLocal.withInitial(java.util.HashSet::new);

  private final FolderTools tools;

  /**
   * Creates the access.
   *
   * @param tools Docker, owners and the registry
   */
  public FolderAccess(FolderTools tools) {
    this.tools = tools;
  }

  /**
   * A folder opened for a command.
   *
   * @param folder the folder, absolute
   * @param values the registered settings found in {@code .env}; empty without {@code .env}
   * @param hasEnv whether the folder has a {@code .env}
   */
  public record Opened(Path folder, Map<String, String> values, boolean hasEnv) {
    /** Copies the values. */
    public Opened {
      values = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }
  }

  /**
   * Reads {@code .env} and checks that the command runs from the folder's release.
   *
   * @param folder the folder, absolute
   * @param envRequired whether a folder without {@code .env} is an error; without it and when not
   *     required, there is no release check
   * @param findings receives the errors
   * @return the opened folder, or null after an error
   */
  public @Nullable Opened open(Path folder, boolean envRequired, List<Finding> findings) {
    return open(folder, envRequired, null, findings);
  }

  /**
   * Opens the folder for {@code upgrade} or {@code rollback}: the command runs from the release the
   * folder is to have, while {@code .env} may still name another one.
   *
   * @param folder the folder, absolute
   * @param release the release the command must run from
   * @param findings receives the errors
   * @return the folder with that release as {@code OFF_DEPLOY_IMAGE}, or null after an error
   */
  public @Nullable Opened openFor(Path folder, ImageReference release, List<Finding> findings) {
    return open(folder, true, release, findings);
  }

  /**
   * The settings {@code .env} has, without any check.
   *
   * @param folder the folder
   * @return the values; empty if it cannot be read
   */
  public Map<String, String> settings(Path folder) {
    Path file = folder.resolve(DeploymentFolder.ENV);
    EnvFile env =
        Files.isRegularFile(file)
            ? DeploymentFolder.readEnv(file, new java.util.ArrayList<>())
            : null;
    return env == null ? Map.of() : SettingsCheck.read(env, tools.registry()).values();
  }

  /**
   * The release {@code .env} names.
   *
   * @param folder the folder
   * @return the release, or null if it names none
   */
  public @Nullable ImageReference releaseLine(Path folder) {
    String image = settings(folder).getOrDefault(CoreRegistration.IMAGE, "");
    return Names.releaseImage(image) == null ? ImageReference.parse(image) : null;
  }

  /**
   * Changes the release {@code .env} names; every other byte stays (PROJ-11, AC-8).
   *
   * @param folder the folder
   * @param release the release, with tag and digest
   * @param findings receives an error
   * @return whether {@code .env} names the release now
   */
  public boolean writeRelease(Path folder, ImageReference release, List<Finding> findings) {
    Path file = folder.resolve(DeploymentFolder.ENV);
    EnvFile env = DeploymentFolder.readEnv(file, findings);
    if (env == null) {
      return false;
    }
    byte[] content =
        env.with(CoreRegistration.IMAGE, release.toString())
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    return writeOperatorFile(file, content, findings);
  }

  /**
   * Creates the generated secrets the folder does not have, as {@code setup} does; overwrites none
   * (PROJ-11, AC-22).
   *
   * @param folder the folder
   * @param values every setting's value
   * @param random the source of randomness
   * @param now the time
   * @param findings receives an error
   * @return the files created
   */
  public List<String> createMissingSecrets(
      Path folder,
      Map<String, String> values,
      java.security.SecureRandom random,
      java.time.Instant now,
      List<Finding> findings) {
    Report report = new Report("upgrade", false);
    try {
      SecretFiles.write(folder, tools, new Secret.Context(random, values, now), report);
    } catch (WriteFailure e) {
      findings.add(e.finding());
    }
    return report.created();
  }

  private @Nullable Opened open(
      Path folder, boolean envRequired, @Nullable ImageReference changed, List<Finding> findings) {
    if (!Files.isDirectory(folder)) {
      findings.add(
          Finding.error(
              "FOLDER_NOT_FOUND",
              "the folder "
                  + Quote.path(folder)
                  + " does not exist. Check --dir, or create it with off-deploy setup --image "
                  + DeploymentFolder.IMAGE_EXAMPLE));
      return null;
    }
    Path envFile = folder.resolve(DeploymentFolder.ENV);
    if (!Files.exists(envFile, LinkOption.NOFOLLOW_LINKS)) {
      if (envRequired) {
        findings.add(DeploymentFolder.releaseUnknown(folder));
        return null;
      }
      return new Opened(folder, Map.of(), false);
    }
    EnvFile env = DeploymentFolder.readEnv(envFile, findings);
    if (env == null) {
      return null;
    }
    Map<String, String> values = SettingsCheck.read(env, tools.registry()).values();
    String image = values.getOrDefault(CoreRegistration.IMAGE, "");
    ImageReference release = ImageReference.parse(image);
    if (image.isEmpty() || release == null || Names.releaseImage(image) != null) {
      findings.add(
          Finding.error(
              "RELEASE_UNKNOWN",
              CoreRegistration.IMAGE
                  + " in "
                  + Quote.path(envFile)
                  + " does not name a release with tag and digest. Run off-deploy check and fix"
                  + " what it reports"));
      return null;
    }
    if (changed != null) {
      release = changed;
      values.put(CoreRegistration.IMAGE, changed.toString());
    }
    int before = findings.size();
    DeploymentFolder.release(release, DeploymentFolder.self(tools), findings);
    return findings.size() > before ? null : new Opened(folder, values, true);
  }

  /**
   * The stack's organisation from {@code STACK_ORG}.
   *
   * @param opened the folder
   * @param findings receives an error if it is missing or invalid
   * @return the organisation, or null after an error
   */
  public static @Nullable String stackOrg(Opened opened, List<Finding> findings) {
    String org = opened.values().get(TokenRegistration.STACK_ORG);
    if (org == null) {
      org = opened.hasEnv() ? TokenRegistration.defaultOrg(opened.values()) : "";
    }
    if (org.isEmpty()) {
      findings.add(
          Finding.error(
              "SETTING_MISSING",
              TokenRegistration.STACK_ORG
                  + " is not set in .env. Run off-deploy setup to add it with its default"));
      return null;
    }
    if (!Account.validId(org)) {
      findings.add(
          Finding.error(
              "SETTING_INVALID",
              TokenRegistration.STACK_ORG
                  + " is "
                  + org
                  + ", but it must be 1 to 64 characters of a-z, 0-9, '.', '_' and '-'. Fix it in"
                  + " .env"));
      return null;
    }
    return org;
  }

  /**
   * The token settings of the folder: the issuer {@code https://<auth host>/}, the audiences {@code
   * https://<service host>/} and {@code STACK_ORG}, as the bundle gives them to the token server.
   *
   * @param opened the folder
   * @param findings receives errors
   * @return the settings, or null after an error
   */
  public @Nullable TokenSettings tokenSettings(Opened opened, List<Finding> findings) {
    String org = stackOrg(opened, findings);
    Map<String, String> all = tools.registry().effective(opened.values());
    int before = findings.size();
    HostNames hosts = HostNames.derive(all, new java.util.ArrayList<>(findings.size()));
    if (hosts == null) {
      findings.add(
          Finding.error(
              "SETTING_INVALID",
              "the host names cannot be derived from MODE, DOMAIN and the host settings. Run"
                  + " off-deploy check and fix what it reports"));
    }
    if (org == null || hosts == null || findings.size() > before) {
      return null;
    }
    Map<Audience, String> audiences = new EnumMap<>(Audience.class);
    for (Audience audience : Audience.values()) {
      audiences.put(audience, StackRegistration.publicUrl(hosts, audience.id(), all));
    }
    return new TokenSettings(StackRegistration.publicUrl(hosts, "auth", all), audiences, org);
  }

  /**
   * Waits for and takes the lock of a folder holding files a command writes, so that two commands
   * never write at the same time. A command that holds the lock may take it again on the same
   * thread, e.g. {@code up} when it replaces a key.
   *
   * @param folder the folder holding the files; created with mode {@code 0700} when missing
   * @return the lock; closing it releases the lock
   * @throws IOException if the lock file cannot be created or locked
   */
  public static java.io.Closeable lock(Path folder) throws IOException {
    Files.createDirectories(folder, PosixFilePermissions.asFileAttribute(SecretFiles.FOLDER_MODE));
    Path key = folder.toRealPath();
    if (!HELD.get().add(key)) {
      return () -> {}; // the outer command releases it
    }
    try {
      java.io.Closeable lock = lockFile(folder);
      return () -> {
        HELD.get().remove(key);
        lock.close();
      };
    } catch (IOException | RuntimeException e) {
      HELD.get().remove(key);
      throw e;
    }
  }

  /**
   * Takes a lock without waiting. Not a second lock of the deployment folder: the backup service
   * keeps its own runs apart with it, in its own volume.
   *
   * @param file the lock file; created when missing
   * @return the lock, or null if another process holds it; closing it releases the lock
   * @throws IOException if the lock file cannot be created or locked
   */
  public static java.io.@Nullable Closeable tryLock(Path file) throws IOException {
    FileChannel channel =
        FileChannel.open(
            file,
            Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE),
            PosixFilePermissions.asFileAttribute(Secret.PRIVATE));
    FileLock lock;
    try {
      lock = channel.tryLock();
    } catch (OverlappingFileLockException e) {
      lock = null;
    } catch (IOException | RuntimeException e) {
      channel.close();
      throw e;
    }
    if (lock == null) {
      channel.close();
      return null;
    }
    FileLock held = lock;
    return () -> {
      held.release();
      channel.close();
    };
  }

  /**
   * Creates {@code secrets/} with mode {@code 0700} and owner {@code 10001:10001} unless it exists,
   * e.g. on a new host before {@code setup} has run.
   *
   * @param folder the deployment folder
   * @param findings receives an error
   * @return whether the folder is there
   */
  public boolean createSecrets(Path folder, List<Finding> findings) {
    try {
      SecretFiles.createFolder(folder, tools);
      return true;
    } catch (WriteFailure e) {
      findings.add(e.finding());
      return false;
    }
  }

  /**
   * Generates a registered secret unless its file exists.
   *
   * @param folder the deployment folder
   * @param name the secret's file name
   * @param random the source of randomness
   * @param now the time
   * @param findings receives an error
   * @return whether the secret is there
   */
  public boolean generateMissing(
      Path folder,
      String name,
      java.security.SecureRandom random,
      java.time.Instant now,
      List<Finding> findings) {
    Path secrets = folder.resolve(SecretFiles.FOLDER);
    Path file = secrets.resolve(name);
    if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      return true;
    }
    Secret secret =
        tools.registry().secrets().stream()
            .filter(s -> s.fileName().equals(name) && s.generated())
            .findFirst()
            .orElseThrow();
    try {
      SecretFiles.writeOne(secrets, file, secret, tools, new Secret.Context(random, Map.of(), now));
      return true;
    } catch (WriteFailure e) {
      findings.add(e.finding());
      return false;
    }
  }

  /**
   * Checks the settings of one group and the secrets the operator provides for them, for a command
   * that uses them without a whole {@code check}.
   *
   * @param folder the deployment folder
   * @param values every registered setting's value
   * @param group the group
   * @param secrets the file names of the secrets
   * @param findings receives the errors
   */
  public void checkGroup(
      Path folder,
      Map<String, String> values,
      SettingsGroup group,
      List<String> secrets,
      List<Finding> findings) {
    for (Setting setting : tools.registry().settings()) {
      String value = values.getOrDefault(setting.name(), "");
      String broken = setting.group().equals(group) ? setting.check(value) : null;
      if (broken != null) {
        findings.add(
            Finding.error(
                "SETTING_INVALID",
                setting.name()
                    + " is "
                    + (value.isEmpty() ? "empty" : value)
                    + ", but it must "
                    + broken
                    + ". Fix it in .env"));
      }
    }
    for (Secret secret : tools.registry().secrets()) {
      if (secrets.contains(secret.fileName())
          && secret.requiredBy(values)
          && !Files.isRegularFile(
              folder.resolve(SecretFiles.FOLDER).resolve(secret.fileName()),
              LinkOption.NOFOLLOW_LINKS)) {
        findings.add(SecretFiles.missingOperatorSecret(secret));
      }
    }
  }

  private static java.io.Closeable lockFile(Path folder) throws IOException {
    FileChannel channel =
        FileChannel.open(
            folder.resolve(LOCK_FILE),
            Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE),
            PosixFilePermissions.asFileAttribute(Secret.PRIVATE));
    try {
      while (true) {
        try {
          FileLock lock = channel.lock();
          return () -> {
            lock.release();
            channel.close();
          };
        } catch (OverlappingFileLockException e) {
          // another command of this process holds it: wait as another process would
          Thread.sleep(LOCK_RETRY_MILLIS);
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      channel.close();
      throw new IOException("interrupted while waiting for the lock", e);
    } catch (IOException | RuntimeException e) {
      channel.close();
      throw e;
    }
  }

  /**
   * Writes a secret whole: through a temporary file with mode {@code 0600} and owner {@code
   * 10001:10001}, renamed into place.
   *
   * @param file the file
   * @param content the content; never printed
   * @param findings receives an error, or a warning if the owner could not be set but the file
   *     keeps the owner it had
   * @return whether the file was written
   */
  public boolean writeSecret(Path file, byte[] content, List<Finding> findings) {
    return write(file, content, Secret.PRIVATE, SecretFiles.SERVICE, true, findings);
  }

  /**
   * Writes a secret outside a deployment folder (such as CI's key volume) whole, with mode {@code
   * 0600}, keeping the owner of an existing file; a new file belongs to the user running the
   * command.
   *
   * @param file the file
   * @param content the content; never printed
   * @param findings receives an error
   * @return whether the file was written
   */
  public boolean writeLooseSecret(Path file, byte[] content, List<Finding> findings) {
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      return write(file, content, Secret.PRIVATE, null, false, findings);
    }
    try {
      return write(file, content, Secret.PRIVATE, tools.owners().owner(file), false, findings);
    } catch (IOException e) {
      findings.add(WriteFailure.notWritable(file).finding());
      return false;
    }
  }

  /**
   * Writes a file of the operator's (such as {@code packs.yaml}) whole, keeping its mode and owner.
   * Not for {@code accounts.yaml}, see {@link #writeAccounts}.
   *
   * @param file the file; it exists
   * @param content the content
   * @param findings receives an error
   * @return whether the file was written
   */
  public boolean writeOperatorFile(Path file, byte[] content, List<Finding> findings) {
    try {
      Set<PosixFilePermission> mode =
          Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS);
      FileOwners.Owner owner = tools.owners().owner(file);
      return write(file, content, mode, owner, false, findings);
    } catch (IOException e) {
      findings.add(WriteFailure.notWritable(file).finding());
      return false;
    }
  }

  /**
   * Writes {@code accounts.yaml} into the existing file. The token server's container has it
   * mounted as a single file: a file renamed into its place would stay invisible there until the
   * container restarts. The caller holds the folder's lock. The new content goes over the old one
   * and only then the rest is cut off, so the file is never empty; if writing fails, the old
   * content is put back.
   *
   * @param file the accounts file; it exists
   * @param content the content
   * @param findings receives an error
   * @return whether the file was written
   */
  public boolean writeAccounts(Path file, byte[] content, List<Finding> findings) {
    try {
      byte[] before = Files.readAllBytes(file);
      try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
        try {
          overwrite(channel, content);
        } catch (IOException e) {
          overwrite(channel, before);
          throw e;
        }
      }
      return true;
    } catch (IOException e) {
      findings.add(WriteFailure.notWritable(file).finding());
      return false;
    }
  }

  private static void overwrite(FileChannel channel, byte[] content) throws IOException {
    ByteBuffer buffer = ByteBuffer.wrap(content);
    channel.position(0);
    while (buffer.hasRemaining()) {
      channel.write(buffer);
    }
    channel.truncate(content.length);
    channel.force(true);
  }

  /**
   * Writes a restored file whole with the mode and owner it had.
   *
   * @param file the file
   * @param content the content
   * @param mode the mode
   * @param owner the owner
   * @param findings receives an error
   * @return whether the file was written
   */
  public boolean writeRestored(
      Path file,
      byte[] content,
      Set<PosixFilePermission> mode,
      FileOwners.Owner owner,
      List<Finding> findings) {
    return write(file, content, mode, owner, false, findings);
  }

  private boolean write(
      Path file,
      byte[] content,
      Set<PosixFilePermission> mode,
      FileOwners.@Nullable Owner owner,
      boolean secret,
      List<Finding> findings) {
    Path folder = file.toAbsolutePath().getParent();
    Path temp;
    try {
      Files.createDirectories(
          folder, PosixFilePermissions.asFileAttribute(SecretFiles.FOLDER_MODE));
      temp =
          Files.createTempFile(
              folder,
              "." + file.getFileName() + "-",
              ".tmp",
              PosixFilePermissions.asFileAttribute(Secret.PRIVATE));
    } catch (IOException e) {
      findings.add(WriteFailure.notWritable(file).finding());
      return false;
    }
    try {
      Files.write(temp, content);
      Files.setPosixFilePermissions(temp, mode);
      if (owner != null && !own(temp, file, owner, secret, findings)) {
        return false;
      }
      Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      return true;
    } catch (IOException e) {
      findings.add(WriteFailure.notWritable(file).finding());
      return false;
    } finally {
      try {
        Files.deleteIfExists(temp);
      } catch (IOException ignored) {
        // a left temporary file is never read as the file itself
      }
    }
  }

  /** Sets the owner; if that is not allowed, goes on only if the file keeps the owner it had. */
  private boolean own(
      Path temp, Path file, FileOwners.Owner owner, boolean secret, List<Finding> findings)
      throws IOException {
    try {
      tools.owners().setOwner(temp, owner);
      return true;
    } catch (IOException e) {
      FileOwners.Owner mine = tools.owners().owner(temp);
      if (mine.equals(owner)) {
        return true;
      }
      if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)
          && tools.owners().owner(file).equals(mine)) {
        if (secret) {
          findings.add(
              Finding.warning(
                  "SECRET_OWNER_WRONG",
                  Quote.path(file)
                      + " stays owned by "
                      + mine
                      + ", but it must be owned by "
                      + owner
                      + ". Run: sudo chown "
                      + owner
                      + " "
                      + Quote.path(file)));
        }
        return true;
      }
      findings.add(WriteFailure.owner(file, owner).finding());
      return false;
    }
  }
}
