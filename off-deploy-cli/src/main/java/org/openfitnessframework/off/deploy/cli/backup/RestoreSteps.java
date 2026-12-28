package org.openfitnessframework.off.deploy.cli.backup;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.FileOwners;
import org.openfitnessframework.off.deploy.cli.folder.Secret;

/**
 * The steps of a restore in the backup service's container, which has the volumes writable for them
 * ({@code compose.restore.yml}). The CLI has stopped the stack before.
 */
final class RestoreSteps {

  private static final FileOwners.Owner SERVICES =
      new FileOwners.Owner(Secret.SERVICE_USER, Secret.SERVICE_USER);

  private final BackupSettings settings;
  private final Programs programs;
  private final FileOwners owners;

  RestoreSteps(BackupSettings settings, Programs programs) {
    this(settings, programs, FileOwners.posix());
  }

  RestoreSteps(BackupSettings settings, Programs programs, FileOwners owners) {
    this.settings = settings;
    this.programs = programs;
    this.owners = owners;
  }

  /** The parts of a backup, by name, in the repository. */
  private record Parts(Restic restic, Map<String, String> ids) {
    @Nullable String id(String part) {
      return ids.get(part);
    }
  }

  @SuppressWarnings("try") // the lock is held by the try block
  private Parts parts(String run) throws BackupException {
    String step = "opening the target";
    try (Closeable lock = BackupJob.lock(settings)) {
      if (lock == null) {
        throw new BackupException(step, "a backup of this stack is running");
      }
      Restic restic = Restic.of(settings, programs);
      if (restic.open() == Restic.Repository.MISSING) {
        throw new BackupException(step, settings.target().text() + " holds no backups");
      }
      restic.removeDeadLocks(new BackupState(settings.paths().state()).join(settings.hostname()));
      Map<String, String> ids = new LinkedHashMap<>();
      for (Restic.Snapshot snapshot : restic.snapshots()) {
        if (snapshot.tag("run").equals(run)) {
          ids.put(snapshot.tag("part"), snapshot.id());
        }
      }
      if (!ids.containsKey(BackupJob.MANIFEST)) {
        throw new BackupException(step, "the backup is no longer there");
      }
      return new Parts(restic, ids);
    } catch (IOException e) {
      throw new BackupException(step, "the volume backup-state cannot be written");
    }
  }

  /** Writes the folder's files to {@code secrets/.restore} and measures the disk. */
  Map<String, Object> fetch(String run) throws BackupException {
    String step = "reading the folder's files";
    Parts parts = parts(run);
    Path into = settings.paths().fetched();
    try {
      delete(into);
      Files.createDirectory(
          into, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    } catch (IOException e) {
      throw new BackupException(step, "secrets/" + FolderRestore.FETCHED + " cannot be written");
    }
    String id = parts.id(BackupJob.FOLDER);
    if (id != null) {
      parts.restic().restore(step, id, settings.paths().deployment(), into);
    }
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("result", "ok");
    try {
      BackupSettings.Paths paths = settings.paths();
      result.put("free", Files.getFileStore(paths.ofeData()).getUsableSpace());
      long replaced = 0;
      for (Path volume :
          List.of(paths.ofeData(), paths.ofeKeys(), paths.ofcBlobs(), paths.postgresData())) {
        replaced += size(volume);
      }
      result.put("replaced", replaced);
    } catch (IOException e) {
      throw new BackupException("measuring the free disk", e.getClass().getSimpleName());
    }
    return result;
  }

  /** Replaces the OFE's and the OFC's files. */
  Map<String, Object> files(String run) throws BackupException {
    Parts parts = parts(run);
    BackupSettings.Paths paths = settings.paths();
    String step = "replacing the OFE's data";
    replace(
        step,
        parts,
        paths.ofeData(),
        "rwxr-x---",
        List.of(BackupJob.OFE_REPORTS, BackupJob.OFE_DATA));
    try {
      dropRecordsWithoutReport(paths.ofeData());
    } catch (IOException e) {
      throw new BackupException(step, "the publication records cannot be read");
    }
    replace(step, parts, paths.ofeKeys(), "rwx------", List.of(BackupJob.OFE_DATA));
    if (parts.id(BackupJob.OFC_BLOBS) != null) {
      replace(
          "replacing the OFC's files",
          parts,
          paths.ofcBlobs(),
          "rwxr-xr-x",
          List.of(BackupJob.OFC_BLOBS));
    }
    return Map.of("result", "ok");
  }

  private void replace(String step, Parts parts, Path volume, String mode, List<String> from)
      throws BackupException {
    try {
      clear(volume);
    } catch (IOException e) {
      throw new BackupException(step, "the old files cannot be removed");
    }
    for (String part : from) {
      String id = parts.id(part);
      if (id != null) {
        parts.restic().restore(step, id, volume, volume);
      }
    }
    try {
      owners.setOwner(volume, SERVICES);
      Files.setPosixFilePermissions(volume, PosixFilePermissions.fromString(mode));
    } catch (IOException e) {
      throw new BackupException(step, "the volume's owner cannot be set");
    }
  }

  /**
   * A record of a report issued while the backup ran may be in it without the report. The OFE could
   * never publish it.
   */
  private static void dropRecordsWithoutReport(Path data) throws IOException {
    Path records = data.resolve("publications");
    if (!Files.isDirectory(records)) {
      return;
    }
    List<Path> files;
    try (Stream<Path> all = Files.list(records)) {
      files = all.toList();
    }
    for (Path record : files) {
      String name = record.getFileName().toString();
      if (name.matches("[0-9a-f]{64}\\.json")
          && !Files.exists(
              data.resolve("reports").resolve(name.replace(".json", ".jws")),
              LinkOption.NOFOLLOW_LINKS)) {
        Files.delete(record);
      }
    }
  }

  /** Loads both databases into the empty ones of a new PostgreSQL volume. */
  Map<String, Object> databases(String run) throws BackupException {
    Parts parts = parts(run);
    Databases databases = new Databases(settings);
    for (Map.Entry<String, String> database : BackupJob.DATABASES.entrySet()) {
      String name = database.getKey();
      String id = parts.id(database.getValue());
      String step = "loading the database " + name;
      if (id == null) {
        throw new BackupException(step, "the backup holds no dump of it");
      }
      parts
          .restic()
          .dump(step, id, name + ".dump", databases.environment(name), databases.load(name));
    }
    return Map.of("result", "ok");
  }

  private static long size(Path folder) throws IOException {
    if (!Files.isDirectory(folder)) {
      return 0;
    }
    long[] bytes = {0};
    Files.walkFileTree(
        folder,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
            bytes[0] += attributes.size();
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFileFailed(Path file, IOException e) {
            return FileVisitResult.CONTINUE;
          }
        });
    return bytes[0];
  }

  private static void clear(Path folder) throws IOException {
    List<Path> children;
    try (Stream<Path> all = Files.list(folder)) {
      children = all.toList();
    }
    for (Path child : children) {
      delete(child);
    }
  }

  /** Deletes a file or a folder with everything in it; symbolic links are not followed. */
  static void delete(Path path) throws IOException {
    if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    Files.walkFileTree(
        path,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
              throws IOException {
            Files.delete(file);
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult postVisitDirectory(Path folder, @Nullable IOException e)
              throws IOException {
            if (e != null) {
              throw e;
            }
            Files.delete(folder);
            return FileVisitResult.CONTINUE;
          }
        });
  }
}
