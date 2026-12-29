package org.openfitnessframework.off.deploy.cli.folder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.stream.Stream;

/**
 * Writes the test data {@code previous-release/}: the deployment folder this release's {@code
 * setup} makes, without its secrets (PROJ-19, AC-13). Called by {@code scripts/release/prepare.py}
 * with the version and the target folder; {@link CompatibilityTest} checks the result with every
 * later build.
 */
public final class ReleaseFolder {

  /** The files of the test data and their names in a deployment folder; nothing else is copied. */
  static final Map<String, String> FILES =
      Map.of(
          "env", ".env",
          "gitignore", ".gitignore",
          "accounts.yaml", "accounts.yaml",
          "packs.yaml", "packs.yaml");

  private ReleaseFolder() {}

  /**
   * Writes the files.
   *
   * @param args the version and the target folder
   * @throws IOException if a file cannot be written
   */
  public static void main(String[] args) throws IOException {
    if (args.length != 2) {
      throw new IllegalArgumentException("usage: ReleaseFolder <version> <folder>");
    }
    write(args[0], Path.of(args[1]));
  }

  static void write(String version, Path target) throws IOException {
    Path work = Files.createTempDirectory("off-deploy-release-folder");
    try {
      // the stack's name comes from the folder's
      Path dir = work.resolve("oldfolder");
      DeploymentFolder folder =
          new DeploymentFolder(
              TestTools.of(
                  Registry.load(),
                  new FakeDocker(),
                  new FakeOwners(),
                  () -> OptionalInt.of(1),
                  version),
              TestTools.random("release-folder"));
      Report report =
          folder.setup(
              new DeploymentFolder.Options(
                  dir, FakeDocker.REPOSITORY + ":" + version, null, false, null));
      if (report.exitCode() != 0) {
        throw new IllegalStateException(
            "setup failed: " + report.all().stream().map(Finding::line).toList());
      }
      Files.createDirectories(target);
      for (Map.Entry<String, String> file : FILES.entrySet()) {
        Files.copy(
            dir.resolve(file.getValue()),
            target.resolve(file.getKey()),
            StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      List<Path> made;
      try (Stream<Path> paths = Files.walk(work)) {
        made = paths.sorted(Comparator.reverseOrder()).toList();
      }
      for (Path path : made) {
        Files.delete(path);
      }
    }
  }
}
