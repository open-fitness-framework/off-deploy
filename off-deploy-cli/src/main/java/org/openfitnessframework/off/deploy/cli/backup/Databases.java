package org.openfitnessframework.off.deploy.cli.backup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * The PostgreSQL client's calls. Each database is dumped and loaded by the role that owns it; its
 * password goes to the client in a file in memory.
 */
final class Databases {

  private final BackupSettings settings;
  private final String host;
  private final String port;

  Databases(BackupSettings settings) {
    this.settings = settings;
    int colon = settings.database().lastIndexOf(':');
    this.host = settings.database().substring(0, colon);
    this.port = settings.database().substring(colon + 1);
  }

  /** The variables for a database's client: the file with the password of its role. */
  Map<String, String> environment(String database) throws BackupException {
    String secret = database + "-db-password";
    Path file = settings.paths().run().resolve("pgpass-" + database);
    try {
      String password =
          Files.readString(
                  settings.paths().deploymentSecrets().resolve(secret), StandardCharsets.UTF_8)
              .strip();
      Files.createDirectories(settings.paths().run());
      Restic.writePrivate(
          file, "*:*:*:*:" + password.replace("\\", "\\\\").replace(":", "\\:") + "\n");
    } catch (IOException e) {
      throw new BackupException(
          "the database " + database, "secrets/" + secret + " cannot be read");
    }
    return Map.of("PGPASSFILE", file.toString(), "PGCONNECT_TIMEOUT", "30");
  }

  /** Writes a dump to standard output; restic compresses it. */
  List<String> dump(String database) {
    return List.of(
        "pg_dump",
        "--host",
        host,
        "--port",
        port,
        "--username",
        database,
        "--no-password",
        "--format=custom",
        "--compress=none",
        database);
  }

  /** Loads a dump from standard input into an empty database, whole or not at all. */
  List<String> load(String database) {
    return List.of(
        "pg_restore",
        "--host",
        host,
        "--port",
        port,
        "--username",
        database,
        "--no-password",
        "--no-owner",
        "--exit-on-error",
        "--single-transaction",
        "--dbname",
        database);
  }
}
