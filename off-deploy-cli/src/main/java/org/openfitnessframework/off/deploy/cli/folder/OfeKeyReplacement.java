package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The one exception to "a generated secret is never replaced": while the folder has no {@link
 * IssuerRecord}, {@code setup} and {@code up} replace an OFE signing key whose {@code kid} names
 * another issuer than the settings give (EC-6), because the OFE refuses such a key. The old key is
 * never deleted: it is moved to {@code secrets/ofe-signing-key.replaced-<UTC timestamp>}, keeping
 * its mode and owner, so the replacement can be undone by hand.
 */
public final class OfeKeyReplacement {

  /** The prefix of a moved-aside key's file name in {@code secrets/}. */
  public static final String REPLACED_PREFIX = OfeRegistration.SIGNING_KEY + ".replaced-";

  private static final DateTimeFormatter STAMP =
      DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

  private OfeKeyReplacement() {}

  /**
   * Replaces the signing key if it belongs to another issuer and no issuer record exists.
   *
   * @param folder the deployment folder
   * @param issuer the issuer the settings give
   * @param tools Docker, owners and the registry
   * @param random the source of randomness for the new key
   * @param now the time; names the moved-aside file
   * @param findings receives an error if the key cannot be replaced
   * @return the line to print about the replacement, or null if nothing was replaced
   */
  @SuppressWarnings("try") // the lock is held by the try block
  public static @Nullable String replace(
      Path folder,
      String issuer,
      FolderTools tools,
      SecureRandom random,
      Instant now,
      List<Finding> findings) {
    if (IssuerRecord.exists(folder)) {
      return null; // the record protects the key; check reports a mismatch
    }
    Path secrets = folder.resolve(SecretFiles.FOLDER);
    Path key = secrets.resolve(OfeRegistration.SIGNING_KEY);
    if (!Files.isRegularFile(key, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    try (java.io.Closeable lock = FolderAccess.lock(secrets)) {
      String kid = OfeSigningKey.kid(key);
      if (kid == null || OfeSigningKey.belongsTo(kid, issuer) || IssuerRecord.exists(folder)) {
        return null; // an invalid key is reported by check and never replaced
      }
      Path aside = secrets.resolve(REPLACED_PREFIX + STAMP.format(now));
      if (Files.exists(aside, LinkOption.NOFOLLOW_LINKS)) {
        findings.add(
            Finding.error(
                "FOLDER_NOT_WRITABLE",
                "secrets/"
                    + OfeRegistration.SIGNING_KEY
                    + " belongs to another issuer and would be moved to secrets/"
                    + aside.getFileName()
                    + ", but that file exists. Run the command again in a second"));
        return null;
      }
      // A rename in the same folder keeps the file's mode and owner.
      Files.move(key, aside, StandardCopyOption.ATOMIC_MOVE);
      byte[] content = OfeSigningKey.generate(issuer, random, now);
      boolean written;
      try {
        written = new FolderAccess(tools).writeSecret(key, content, findings);
      } finally {
        java.util.Arrays.fill(content, (byte) 0);
      }
      if (!written) {
        Files.move(aside, key, StandardCopyOption.ATOMIC_MOVE);
        return null;
      }
      return "Replaced the OFE's signing key: secrets/"
          + OfeRegistration.SIGNING_KEY
          + " named the issuer "
          + OfeSigningKey.issuerOf(kid)
          + ", the settings give "
          + issuer
          + "; the old key is now secrets/"
          + aside.getFileName()
          + " (there is no "
          + IssuerRecord.FILE
          + ", so no report was recorded under it).";
    } catch (IOException e) {
      findings.add(WriteFailure.notWritable(key).finding());
      return null;
    }
  }

  /** {@code setup}'s step: replaces a key of another issuer (after the secrets are written). */
  static void setup(FolderState state, Report report) {
    String issuer = OfeRegistration.issuer(state.values());
    if (issuer == null) {
      return;
    }
    String line =
        replace(
            state.folder(), issuer, state.tools(), state.random(), state.now(), report.findings());
    if (line != null) {
      report.replaced(line);
    }
  }
}
