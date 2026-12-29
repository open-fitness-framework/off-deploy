package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The record of the OFE's issuer and signing key in the deployment folder ({@value #FILE}), written
 * by the first {@code up} that starts the OFE and never changed by a command; {@code check} and
 * {@code up} compare the settings and the key with it.
 *
 * @param issuer the issuer the OFE started with
 * @param kid the {@code kid} of its signing key
 * @param recordedAt when it was recorded
 */
public record IssuerRecord(String issuer, String kid, String recordedAt) {

  /** The file in the deployment folder. */
  public static final String FILE = "ofe-issuer.yaml";

  private static final Set<String> KEYS = Set.of("issuer", "kid", "recordedAt");

  /** A record that cannot be read. */
  public static final class InvalidException extends Exception {
    private static final long serialVersionUID = 1L;

    InvalidException(String message) {
      super(message);
    }
  }

  /**
   * Whether the folder has a record (even an unreadable one).
   *
   * @param folder the deployment folder
   * @return true if the file exists
   */
  public static boolean exists(Path folder) {
    return Files.exists(folder.resolve(FILE), LinkOption.NOFOLLOW_LINKS);
  }

  /**
   * Reads the record.
   *
   * @param folder the deployment folder
   * @return the record, or null if there is none
   * @throws InvalidException if it exists but cannot be read
   */
  public static @Nullable IssuerRecord read(Path folder) throws InvalidException {
    Path file = folder.resolve(FILE);
    if (!exists(folder)) {
      return null;
    }
    String text;
    try {
      text = Files.readString(file, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new InvalidException(FILE + " cannot be read as UTF-8 text");
    }
    Map<String, String> values = new LinkedHashMap<>();
    for (String raw : text.split("\n", -1)) {
      String line = raw.strip();
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      int colon = line.indexOf(':');
      String key = colon < 0 ? line : line.substring(0, colon).strip();
      if (colon < 0 || !KEYS.contains(key) || values.containsKey(key)) {
        throw new InvalidException(
            FILE + " has the line \"" + line + "\", but it holds only issuer, kid and recordedAt");
      }
      values.put(key, unquote(line.substring(colon + 1).strip()));
    }
    String issuer = values.getOrDefault("issuer", "");
    String kid = values.getOrDefault("kid", "");
    if (issuer.isEmpty() || kid.isEmpty()) {
      throw new InvalidException(FILE + " needs both issuer and kid");
    }
    return new IssuerRecord(issuer, kid, values.getOrDefault("recordedAt", ""));
  }

  private static String unquote(String value) {
    if (value.length() >= 2
        && ((value.startsWith("\"") && value.endsWith("\""))
            || (value.startsWith("'") && value.endsWith("'")))) {
      return value.substring(1, value.length() - 1);
    }
    return value;
  }

  /**
   * Writes a new record; never replaces one.
   *
   * @param folder the deployment folder
   * @param issuer the issuer
   * @param kid the signing key's {@code kid}
   * @param now the time
   * @param owners sets the owner
   * @param operator the operator's uid and gid, or null to keep the writer's
   * @param guide the operator guide the comment refers to
   * @throws IOException if it cannot be written or exists already
   */
  public static void write(
      Path folder,
      String issuer,
      String kid,
      Instant now,
      FileOwners owners,
      FileOwners.@Nullable Owner operator,
      Guide guide)
      throws IOException {
    String text =
        "# The OFE's issuer identity, recorded by off-deploy up when it first started the OFE.\n"
            + "# check and up refuse another issuer or signing key while this file exists, because"
            + " reports\n"
            + "# issued under it stay verifiable only with this issuer and key. Keep it in git."
            + " Delete it\n"
            + "# only if no report was issued under this issuer. When that is safe:\n# "
            + guide.address(Guide.Page.GO_LIVE)
            + "\n"
            + "issuer: \""
            + issuer
            + "\"\n"
            + "kid: \""
            + kid
            + "\"\n"
            + "recordedAt: \""
            + now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
            + "\"\n";
    Path file = folder.resolve(FILE);
    Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
    if (operator != null) {
      owners.setOwner(file, operator);
    }
  }
}
