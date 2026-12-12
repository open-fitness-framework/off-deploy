package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * PROJ-7's settings, secrets and checks: the memory and CPU limits of the OFE and its runner, the
 * OFE's signing key, health token and client secret, the record of its issuer and the reserved
 * account {@code ofe}.
 */
public final class OfeRegistration implements FolderRegistration {

  /** The OFE's memory limit. */
  public static final String OFE_MEMORY = "OFE_MEMORY";

  /** The runner's memory limit. */
  public static final String RUNNER_MEMORY = "RUNNER_MEMORY";

  /** The runner's CPU limit. */
  public static final String RUNNER_CPUS = "RUNNER_CPUS";

  /** The OFE's signing key in {@code secrets/}. */
  public static final String SIGNING_KEY = "ofe-signing-key";

  /** The OFE's health token in {@code secrets/}. */
  public static final String HEALTH_TOKEN = "ofe-health-token";

  /** The client secret of the reserved account in {@code secrets/}. */
  public static final String CLIENT_SECRET = "ofe-client-secret";

  /** The smallest {@code OFE_MEMORY}: the OFE's heap is half of it. */
  static final long MIN_OFE_MEMORY = 512L * 1024 * 1024;

  /**
   * The smallest {@code RUNNER_MEMORY} by the OFE's sizing rule for the built-in checks and one
   * plug-in: the runner's heap 512 MiB + 150 MiB, plus two workers of 768 MiB + 150 MiB each.
   */
  public static final long MIN_RUNNER_MEMORY = (512L + 150 + 2 * (768 + 150)) * 1024 * 1024;

  private static final Pattern CPUS = Pattern.compile("[0-9]{1,4}(\\.[0-9]{1,2})?");

  /** Creates the registration (for the ServiceLoader). */
  public OfeRegistration() {}

  @Override
  public List<Setting> settings() {
    return List.of(
        new Setting(
            OFE_MEMORY,
            SettingsGroup.RESOURCES,
            "The memory limit of the OFE (engine), in bytes or with M or G; its heap is half of it",
            "1G",
            "1G",
            "2G",
            value -> atLeast(value, MIN_OFE_MEMORY, "512M"),
            true),
        new Setting(
            RUNNER_MEMORY,
            SettingsGroup.RESOURCES,
            "The memory limit of the OFE's check runner, in bytes or with M or G; at least 2498M"
                + " (the runner and two check workers of 768 MiB)",
            "2.5G",
            "2.5G",
            "4G",
            value ->
                atLeast(
                    value,
                    MIN_RUNNER_MEMORY,
                    "2498M (the OFE's sizing rule: the runner's heap of 512 MiB plus 150 MiB, and"
                        + " two check workers of 768 MiB plus 150 MiB each)"),
            true),
        new Setting(
            RUNNER_CPUS,
            SettingsGroup.RESOURCES,
            "The CPUs the OFE's check runner may use; it runs that many checks at once",
            "2",
            "2",
            "1.5",
            OfeRegistration::cpus,
            true));
  }

  private static @Nullable String atLeast(String value, long minimum, String text) {
    String broken = StackRegistration.memoryLimit(value);
    if (broken != null) {
      return broken;
    }
    return StackRegistration.memoryBytes(value) < minimum ? "be at least " + text : null;
  }

  static @Nullable String cpus(String value) {
    if (!CPUS.matcher(value).matches()) {
      return "be a number of CPUs such as 2 or 1.5";
    }
    BigDecimal cpus = new BigDecimal(value);
    return cpus.signum() > 0 && cpus.compareTo(BigDecimal.valueOf(1024)) <= 0
        ? null
        : "be more than 0 and at most 1024";
  }

  @Override
  public List<Secret> secrets() {
    return List.of(
        Secret.forServices(
                SIGNING_KEY, "the OFE's issuer signing key", OfeRegistration::newSigningKey)
            .refusedWhen(OfeRegistration::refuseNewKey),
        Secret.forServices(
            HEALTH_TOKEN, "the token for the OFE's /health", CoreRegistration::token),
        Secret.forServices(
            CLIENT_SECRET,
            "the client secret of the reserved account ofe, with which the OFE publishes to the"
                + " OFC",
            CoreRegistration::token));
  }

  @Override
  public List<FolderCheck> folderChecks() {
    return List.of(OfeRegistration::issuer, ReservedAccount::check);
  }

  @Override
  public List<SetupStep> setupSteps() {
    return List.of(OfeRegistration::replaceUnusedKey, ReservedAccount::setup);
  }

  /**
   * The OFE's issuer: its public URL {@code https://<OFE host>/}, with the port when {@code
   * HTTPS_PORT} is not 443.
   *
   * @param values the settings' values, empty when unset
   * @return the issuer, or null if the host names cannot be derived
   */
  public static @Nullable String issuer(Map<String, String> values) {
    HostNames hosts = StackRegistration.hosts(values);
    return hosts == null ? null : StackRegistration.publicUrl(hosts, "ofe", values);
  }

  private static byte[] newSigningKey(Secret.Context context) {
    String issuer = issuer(context.values());
    if (issuer == null) {
      throw new IllegalStateException("the refusal lets no key be made without an issuer");
    }
    return OfeSigningKey.generate(issuer, context.random(), context.now());
  }

  private static @Nullable Finding refuseNewKey(Path folder, Map<String, String> values) {
    if (IssuerRecord.exists(folder)) {
      return Finding.error(
          "ISSUER_KEY_MISSING",
          "secrets/"
              + SIGNING_KEY
              + " is missing, but "
              + IssuerRecord.FILE
              + " records that the OFE has issued reports with it. Restore secrets/ from your"
              + " backup: a new key would leave every earlier report unverifiable, so no key is"
              + " generated");
    }
    if (issuer(values) == null) {
      return Finding.error(
          "ISSUER_UNKNOWN",
          "secrets/"
              + SIGNING_KEY
              + " is not generated, because the OFE's host name cannot be derived from MODE,"
              + " DOMAIN and OFE_HOST. Run off-deploy check and fix what it reports, then run"
              + " off-deploy setup");
    }
    return null;
  }

  /** The issuer and the key against the record (AC-10, AC-11) and against each other. */
  static void issuer(FolderState state, List<Finding> findings) {
    if (state.setup()) {
      return; // setup refuses only a missing key, through the secret's refusal
    }
    String issuer = issuer(state.values());
    if (issuer == null) {
      return; // check reports the host names
    }
    IssuerRecord record;
    try {
      record = IssuerRecord.read(state.folder());
    } catch (IssuerRecord.InvalidException e) {
      findings.add(
          Finding.error(
              "ISSUER_RECORD_INVALID",
              e.getMessage()
                  + ". Restore it from the deployment repository's git; it protects the OFE's"
                  + " issuer and key"));
      return;
    }
    if (record != null && !record.issuer().equals(issuer)) {
      findings.add(
          Finding.error(
              "ISSUER_CHANGED",
              "the OFE's issuer is recorded as "
                  + record.issuer()
                  + " in "
                  + IssuerRecord.FILE
                  + ", but the settings now give "
                  + issuer
                  + " (from MODE, DOMAIN, OFE_HOST and HTTPS_PORT), so nothing is started. Change"
                  + " the settings back. Delete "
                  + IssuerRecord.FILE
                  + " only if no report was issued under "
                  + record.issuer()
                  + "; then also delete secrets/"
                  + SIGNING_KEY
                  + " (its kid names the recorded issuer) and run off-deploy setup and up"));
    }
    Path key = state.folder().resolve(SecretFiles.FOLDER).resolve(SIGNING_KEY);
    if (!Files.isRegularFile(key, LinkOption.NOFOLLOW_LINKS)) {
      return; // reported by the secrets check
    }
    String kid;
    try {
      kid = OfeSigningKey.kid(key);
    } catch (IOException e) {
      return; // the secrets check reports what it can see; a root CLI can read the file
    }
    if (kid == null) {
      findings.add(
          Finding.error(
              "ISSUER_KEY_INVALID",
              "secrets/"
                  + SIGNING_KEY
                  + " is not a private JWK with a kid, as the OFE needs. Restore it from your"
                  + " backup"));
      return;
    }
    if (record != null) {
      if (!record.kid().equals(kid)) {
        findings.add(
            Finding.error(
                "ISSUER_KEY_CHANGED",
                "secrets/"
                    + SIGNING_KEY
                    + " has the kid "
                    + kid
                    + ", but "
                    + IssuerRecord.FILE
                    + " records "
                    + record.kid()
                    + ", the key the OFE issued reports with. Restore that key from your backup;"
                    + " a key rotation keeps the recorded key in the OFE's key history and is not"
                    + " done by replacing this file"));
      }
      return;
    }
    if (!OfeSigningKey.belongsTo(kid, issuer)) {
      findings.add(
          Finding.warning(
              "ISSUER_KEY_UNUSED",
              "secrets/"
                  + SIGNING_KEY
                  + " belongs to the issuer "
                  + OfeSigningKey.issuerOf(kid)
                  + " (its kid), but the settings give the issuer "
                  + issuer
                  + ". The OFE has not started with it (there is no "
                  + IssuerRecord.FILE
                  + "), so off-deploy setup or up replaces it with a new key for "
                  + issuer));
    }
  }

  /**
   * Replaces a signing key the OFE never started with (no issuer record) whose {@code kid} names
   * another issuer than the settings give, e.g. after {@code HTTPS_PORT} or {@code DOMAIN} changed
   * between {@code setup} and the first {@code up}. With a record nothing is replaced.
   *
   * @param folder the deployment folder
   * @param values the settings' values
   * @param random the source of randomness
   * @param now the time
   * @param tools owners and the registry
   * @param findings receives a write error
   * @return what was replaced, for the command's output, or null if nothing was
   */
  public static @Nullable String replaceUnusedKey(
      Path folder,
      Map<String, String> values,
      SecureRandom random,
      Instant now,
      FolderTools tools,
      List<Finding> findings) {
    String issuer = issuer(values);
    Path key = folder.resolve(SecretFiles.FOLDER).resolve(SIGNING_KEY);
    if (issuer == null
        || IssuerRecord.exists(folder)
        || !Files.isRegularFile(key, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    String kid;
    try {
      kid = OfeSigningKey.kid(key);
    } catch (IOException e) {
      return null;
    }
    if (kid == null || OfeSigningKey.belongsTo(kid, issuer)) {
      return null;
    }
    byte[] content = OfeSigningKey.generate(issuer, random, now);
    try {
      if (!new FolderAccess(tools).writeSecret(key, content, findings)) {
        return null;
      }
    } finally {
      Arrays.fill(content, (byte) 0);
    }
    return "a new secrets/"
        + SIGNING_KEY
        + " for the issuer "
        + issuer
        + " (the OFE never started with the one for "
        + OfeSigningKey.issuerOf(kid)
        + ")";
  }

  /** {@code setup}: the unused key of another issuer replaced. */
  static void replaceUnusedKey(FolderState state, Report report) {
    String replaced =
        replaceUnusedKey(
            state.folder(),
            state.values(),
            state.random(),
            state.now(),
            state.tools(),
            report.findings());
    if (replaced != null) {
      report.added(replaced);
    }
  }
}
