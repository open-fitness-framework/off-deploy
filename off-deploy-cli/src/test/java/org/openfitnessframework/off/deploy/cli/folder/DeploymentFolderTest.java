package org.openfitnessframework.off.deploy.cli.folder;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.deploy.token.Accounts;
import org.openfitnessframework.off.deploy.token.SigningKeys;

class DeploymentFolderTest {

  private static final FileOwners.Owner OPERATOR = new FileOwners.Owner(1000, 1001);
  private static final FileOwners.Owner SERVICE = new FileOwners.Owner(10001, 10001);
  private static final String TAG = FakeDocker.REPOSITORY + ":1.0.0";

  @TempDir Path temp;

  private final FakeDocker docker = new FakeDocker();
  private final FakeOwners owners = new FakeOwners();
  private Registry registry = TestTools.registry();
  private OptionalInt ptrace = OptionalInt.of(1);
  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();

  private DeploymentFolder folder() {
    return new DeploymentFolder(
        TestTools.of(registry, docker, owners, () -> ptrace), TestTools.random("folder-test"));
  }

  private Report setup(Path dir, @Nullable String image, @Nullable String domain, boolean strict) {
    Report report =
        folder().setup(new DeploymentFolder.Options(dir, image, domain, strict, OPERATOR));
    report.print(new PrintWriter(out, true), new PrintWriter(err, true), false);
    return report;
  }

  private Report setup(Path dir) {
    return setup(dir, null, null, false);
  }

  private Report check(Path dir, boolean strict) {
    Report report = folder().check(dir, strict);
    report.print(new PrintWriter(out, true), new PrintWriter(err, true), false);
    return report;
  }

  private Report check(Path dir) {
    return check(dir, false);
  }

  private Path newFolder() {
    Path dir = temp.resolve("stack");
    Report report = setup(dir, TAG, null, false);
    assertThat(report.exitCode()).as(err.toString()).isZero();
    out.getBuffer().setLength(0);
    err.getBuffer().setLength(0);
    return dir;
  }

  private static List<String> codes(Report report) {
    return report.all().stream().map(Finding::code).toList();
  }

  private static String read(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8);
  }

  private static void write(Path file, String text) throws IOException {
    Files.writeString(file, text, StandardCharsets.UTF_8);
  }

  private static String mode(Path path) throws IOException {
    return PosixFilePermissions.toString(
        Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS));
  }

  /** Content, mode and owner of every file below the folder. */
  private Map<String, String> snapshot(Path dir) throws IOException {
    Map<String, String> files = new TreeMap<>();
    try (Stream<Path> walk = Files.walk(dir)) {
      for (Path path : walk.toList()) {
        String content =
            Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                ? new String(Files.readAllBytes(path), StandardCharsets.ISO_8859_1)
                : "";
        files.put(
            dir.relativize(path).toString(), mode(path) + " " + owners.owner(path) + " " + content);
      }
    }
    return files;
  }

  private void replaceInEnv(Path dir, String from, String to) throws IOException {
    Path env = dir.resolve(".env");
    String text = read(env);
    assertThat(text).contains(from);
    write(env, text.replace(from, to));
  }

  // AC-4, AC-5, AC-6, AC-7

  @Test
  void setupCreatesALocalFolderWithCommentedSettingsAndSecrets() throws Exception {
    Path dir = temp.resolve("stack");
    Files.createDirectory(dir);

    Report report = setup(dir, TAG, null, false);

    assertThat(report.exitCode()).as(err.toString()).isZero();
    assertThat(docker.pulled).containsExactly(TAG);
    assertThat(report.created())
        .containsExactly(
            "secrets/",
            "secrets/token-keys",
            "secrets/token-server-health-token",
            "accounts.yaml",
            ".gitignore",
            ".env");
    assertThat(out.toString())
        .contains("created .env\n", "created accounts.yaml\n", "created secrets/token-keys\n");

    String env = read(dir.resolve(".env"));
    assertThat(env)
        .contains(
            "\nOFF_DEPLOY_IMAGE=" + FakeDocker.RELEASE + "\n",
            "\nSTACK_NAME=stack\n",
            "\nMODE=local\n",
            "\nDOMAIN=\n",
            "\nOFE_HOST=\n",
            "\nAUTH_HOST=\n",
            "# ==== Release ====",
            "# ==== Identity ====",
            "# ==== Hosts and TLS ====");
    assertThat(env.indexOf("# ==== Release")).isLessThan(env.indexOf("# ==== Identity"));
    assertThat(env.indexOf("# ==== Identity")).isLessThan(env.indexOf("# ==== Hosts"));
    List<String> lines = env.lines().toList();
    for (Setting setting : registry.settings()) {
      int line =
          lines.indexOf(
              lines.stream()
                  .filter(l -> l.startsWith(setting.name() + "="))
                  .findFirst()
                  .orElseThrow());
      assertThat(lines.get(line - 3)).startsWith("# ").isNotEqualTo("# ");
      assertThat(lines.get(line - 2)).startsWith("# Default: ");
      assertThat(lines.get(line - 1)).startsWith("# Example: " + setting.name() + "=");
    }

    assertThat(Accounts.check(dir.resolve("accounts.yaml"))).isZero();
    assertThat(read(dir.resolve(".gitignore")).lines()).contains("secrets/");

    Path secrets = dir.resolve("secrets");
    assertThat(mode(secrets)).isEqualTo("rwx------");
    assertThat(owners.owner(secrets)).isEqualTo(SERVICE);
    for (String name : List.of("token-keys", "token-server-health-token")) {
      assertThat(mode(secrets.resolve(name))).isEqualTo("rw-------");
      assertThat(owners.owner(secrets.resolve(name))).isEqualTo(SERVICE);
    }
    assertThat(SigningKeys.read(secrets.resolve("token-keys")).size()).isEqualTo(1);
    String token = read(secrets.resolve("token-server-health-token"));
    assertThat(token).matches("[A-Za-z0-9_-]{43}");
    try (Stream<Path> listing = Files.list(secrets)) {
      assertThat(listing.map(p -> p.getFileName().toString()).toList())
          .containsExactlyInAnyOrder("token-keys", "token-server-health-token");
    }
    for (String name : List.of(".env", "accounts.yaml", ".gitignore")) {
      assertThat(owners.owner(dir.resolve(name))).as(name).isEqualTo(OPERATOR);
    }
    assertThat(out.toString() + err.toString()).doesNotContain(token);
  }

  // AC-8, AC-10

  @Test
  void domainModeDerivesAndOverridesHostNames() throws Exception {
    Path dir = temp.resolve("public");
    assertThat(setup(dir, TAG, "example.org", false).exitCode()).as(err.toString()).isZero();
    assertThat(read(dir.resolve(".env"))).contains("\nMODE=domain\n", "\nDOMAIN=example.org\n");

    Report report = check(dir);
    assertThat(report.exitCode()).as(err.toString()).isZero();
    assertThat(out.toString())
        .contains(
            "Mode        domain",
            "Host ofe    ofe.example.org",
            "Host ofc    ofc.example.org",
            "Host ova    ova.example.org",
            "Host auth   auth.example.org");

    replaceInEnv(dir, "\nOFE_HOST=\n", "\nOFE_HOST=issuer.example.net\n");
    out.getBuffer().setLength(0);
    assertThat(check(dir).exitCode()).isZero();
    assertThat(out.toString())
        .contains("Host ofe    issuer.example.net", "Host ofc    ofc.example.org");
  }

  // AC-9

  @Test
  void localModeUsesLocalhostAndWarnsAboutADomain() throws Exception {
    Path dir = newFolder();
    replaceInEnv(dir, "\nDOMAIN=\n", "\nDOMAIN=example.org\n");
    replaceInEnv(dir, "\nOVA_HOST=\n", "\nOVA_HOST=ova.example.net\n");

    Report report = check(dir);

    assertThat(report.exitCode()).isZero();
    assertThat(codes(report)).containsExactly("DOMAIN_IGNORED", "HOST_IGNORED");
    assertThat(err.toString()).contains("WARNING DOMAIN_IGNORED: DOMAIN is set to example.org");
    assertThat(out.toString())
        .contains(
            "Release     " + FakeDocker.RELEASE,
            "Mode        local",
            "Stack name  stack",
            "Host ofe    ofe.localhost",
            "Host ofc    ofc.localhost",
            "Host ova    ova.localhost",
            "Host auth   auth.localhost",
            "The folder is valid.");
  }

  // AC-11, AC-14

  @Test
  void aSecondSetupAndACheckChangeNothing() throws Exception {
    Path dir = newFolder();
    Map<String, String> before = snapshot(dir);

    Report again = setup(dir);
    assertThat(again.exitCode()).isZero();
    assertThat(again.created()).isEmpty();
    assertThat(again.added()).isEmpty();
    assertThat(out.toString()).contains("Nothing was added");
    assertThat(snapshot(dir)).isEqualTo(before);

    assertThat(check(dir).exitCode()).isZero();
    assertThat(snapshot(dir)).isEqualTo(before);
  }

  // AC-12

  @Test
  void setupAddsOnlyWhatIsMissing() throws Exception {
    Path dir = newFolder();
    String keys = read(dir.resolve("secrets/token-keys"));
    String env = read(dir.resolve(".env"));
    int end = env.indexOf("\nOFE_HOST=\n") + "\nOFE_HOST=\n".length();
    int start = env.lastIndexOf("\n# Overrides the host name of the OFE", end) + 1;
    String without = env.substring(0, start) + env.substring(end);
    write(dir.resolve(".env"), without);
    Files.delete(dir.resolve("secrets/token-server-health-token"));

    Report report = setup(dir);

    assertThat(report.exitCode()).as(err.toString()).isZero();
    assertThat(report.created()).containsExactly("secrets/token-server-health-token");
    assertThat(report.added()).containsExactly("setting OFE_HOST to .env");
    String after = read(dir.resolve(".env"));
    assertThat(after).startsWith(without);
    assertThat(after.substring(without.length()))
        .contains(
            "# Added by off-deploy setup.", "# Overrides the host name of the OFE", "\nOFE_HOST=\n")
        .doesNotContain("MODE=");
    assertThat(read(dir.resolve("secrets/token-keys"))).isEqualTo(keys);
    assertThat(owners.owner(dir.resolve("secrets/token-server-health-token"))).isEqualTo(SERVICE);
    assertThat(check(dir).exitCode()).as(err.toString()).isZero();
  }

  // AC-13

  @Test
  void setupRefusesToChangeTheRelease() throws Exception {
    Path dir = newFolder();
    Map<String, String> before = snapshot(dir);

    Report report = setup(dir, FakeDocker.REPOSITORY + ":2.0.0", null, false);

    assertThat(report.exitCode()).isEqualTo(2);
    assertThat(codes(report)).containsExactly("RELEASE_CHANGE_NOT_ALLOWED");
    assertThat(err.toString()).contains("off-deploy upgrade");
    assertThat(snapshot(dir)).isEqualTo(before);

    assertThat(codes(setup(dir, null, "example.org", false)))
        .containsExactly("SETTING_CHANGE_NOT_ALLOWED");
    assertThat(snapshot(dir)).isEqualTo(before);
  }

  // AC-3 (in the CLI), EC-7

  @Test
  void aFolderWithoutReleaseOrParentIsRefused() throws Exception {
    Report report = setup(temp);
    assertThat(codes(report)).containsExactly("RELEASE_UNKNOWN");
    assertThat(err.toString())
        .contains("off-deploy setup --image ghcr.io/open-fitness-framework/off-deploy:<version>");

    assertThat(codes(check(temp))).containsExactly("RELEASE_UNKNOWN");
    assertThat(codes(check(temp.resolve("missing")))).containsExactly("FOLDER_NOT_FOUND");
    assertThat(codes(setup(temp.resolve("a/b"), TAG, null, false)))
        .containsExactly("FOLDER_NOT_FOUND");
    write(temp.resolve("file"), "x");
    assertThat(codes(setup(temp.resolve("file"), TAG, null, false)))
        .containsExactly("FOLDER_NOT_FOUND");
    assertThat(docker.pulled).isEmpty();
  }

  // EC-1, EC-7, EC-8

  @Test
  void setupCreatesOneFolderLevelAndNormalisesTheStackName() throws Exception {
    Path dir = temp.resolve("My Stack ü");

    Report report = setup(dir, TAG, null, false);

    assertThat(report.exitCode()).as(err.toString()).isZero();
    assertThat(report.created()).first().isEqualTo("folder '" + dir + "'");
    assertThat(owners.owner(dir)).isEqualTo(OPERATOR);
    assertThat(read(dir.resolve(".env"))).contains("\nSTACK_NAME=my-stack--\n");
    assertThat(out.toString())
        .contains("STACK_NAME is my-stack--, made from the folder name My Stack ü");
    assertThat(check(dir).exitCode()).as(err.toString()).isZero();

    Files.delete(dir.resolve("secrets/token-keys"));
    err.getBuffer().setLength(0);
    check(dir);
    assertThat(err.toString()).contains("'" + dir.resolve("secrets/token-keys") + "'");
  }

  // AC-15

  @Test
  void unknownSettingsAreNamedWithASuggestion() throws Exception {
    Path dir = newFolder();
    write(dir.resolve(".env"), read(dir.resolve(".env")) + "OFC_HOTS=x.example.org\nFOO=1\n");

    Report checked = check(dir);
    assertThat(checked.exitCode()).isEqualTo(2);
    assertThat(codes(checked)).containsExactly("SETTING_UNKNOWN", "SETTING_UNKNOWN");
    assertThat(err.toString())
        .contains("ERROR SETTING_UNKNOWN: OFC_HOTS (.env line")
        .contains("is not a setting (did you mean OFC_HOST?). Fix the name in .env")
        .contains("FOO (.env line");
    assertThat(err.toString().lines().filter(l -> l.contains("FOO")).findFirst().orElseThrow())
        .doesNotContain("did you mean");

    Map<String, String> before = snapshot(dir);
    Report setUp = setup(dir);
    assertThat(setUp.exitCode()).isEqualTo(2);
    assertThat(codes(setUp)).containsExactly("SETTING_UNKNOWN", "SETTING_UNKNOWN");
    assertThat(snapshot(dir)).isEqualTo(before);
  }

  // AC-16

  @Test
  void everyInvalidValueIsReported() throws Exception {
    Path dir = newFolder();
    replaceInEnv(dir, "\nMODE=local\n", "\nMODE=public\n");
    replaceInEnv(dir, "\nDOMAIN=\n", "\nDOMAIN=https://example.org\n");
    replaceInEnv(dir, "\nOFE_HOST=\n", "\nOFE_HOST=ofe_.example.org\n");
    replaceInEnv(dir, "\nSTACK_NAME=stack\n", "\nSTACK_NAME=\"My Stack\"\n");
    replaceInEnv(dir, "@" + FakeDocker.DIGEST, "");

    Report report = check(dir);

    assertThat(report.exitCode()).isEqualTo(2);
    assertThat(codes(report)).filteredOn("SETTING_INVALID"::equals).hasSize(5);
    assertThat(err.toString())
        .contains("OFF_DEPLOY_IMAGE is " + TAG + ", but it must name a digest")
        .contains("STACK_NAME is My Stack, but it must be a valid Compose project name")
        .contains("MODE is public, but it must be local or domain")
        .contains("DOMAIN is https://example.org, but it must be a DNS name")
        .contains("OFE_HOST is ofe_.example.org, but it must be a DNS name");
  }

  // AC-17

  @Test
  void domainModeNeedsADomainOrAllHostNames() throws Exception {
    Path dir = newFolder();
    replaceInEnv(dir, "\nMODE=local\n", "\nMODE=domain\n");

    Report report = check(dir);
    assertThat(report.exitCode()).isEqualTo(2);
    assertThat(codes(report)).containsExactly("SETTING_MISSING");
    assertThat(err.toString()).contains("ERROR SETTING_MISSING: MODE=domain needs DOMAIN");

    for (String host : List.of("OFE", "OFC", "OVA", "AUTH")) {
      replaceInEnv(
          dir,
          "\n" + host + "_HOST=\n",
          "\n" + host + "_HOST=" + host.toLowerCase(java.util.Locale.ROOT) + ".example.net\n");
    }
    assertThat(check(dir).exitCode()).as(err.toString()).isZero();
  }

  @Test
  void aMissingOrEmptySettingIsReported() throws Exception {
    Path dir = newFolder();
    replaceInEnv(dir, "\nSTACK_NAME=stack\n", "\nSTACK_NAME=\n");
    replaceInEnv(dir, "\nAUTH_HOST=\n", "\n"); // has a default (PROJ-11, AC-19)

    Report report = check(dir);

    assertThat(codes(report)).containsExactly("SETTING_MISSING");
    assertThat(err.toString()).contains("STACK_NAME has no value");

    replaceInEnv(dir, "\nSTACK_NAME=\n", "\n");
    err.getBuffer().setLength(0);
    assertThat(codes(check(dir))).containsExactly("SETTING_MISSING");
    assertThat(err.toString()).contains("STACK_NAME is not in .env and has no default");
  }

  // AC-18, AC-24

  @Test
  void secretsWithWrongModeOwnerOrTypeAreNamedWithTheFix() throws Exception {
    Path dir = newFolder();
    Path secrets = dir.resolve("secrets");
    Path keys = secrets.resolve("token-keys");
    Path token = secrets.resolve("token-server-health-token");
    String tokenValue = read(token);
    Files.setPosixFilePermissions(keys, PosixFilePermissions.fromString("rw-r--r--"));
    owners.setOwner(token, OPERATOR);
    Files.setPosixFilePermissions(secrets, PosixFilePermissions.fromString("rwxr-xr-x"));

    Report report = check(dir);

    assertThat(report.exitCode()).isEqualTo(2);
    assertThat(codes(report))
        .containsExactly("SECRET_MODE_WRONG", "SECRET_MODE_WRONG", "SECRET_OWNER_WRONG");
    assertThat(err.toString())
        .contains("Run: sudo chmod 0700 '" + secrets + "'")
        .contains("has mode 0644, but it must be 0600. Run: sudo chmod 0600 '" + keys + "'")
        .contains(
            "is owned by 1000:1001, but it must be owned by 10001:10001. Run: sudo chown 10001:10001 '"
                + token
                + "'")
        .doesNotContain(tokenValue)
        .doesNotContain("\"d\"");

    Files.delete(token);
    write(keys, "");
    err.getBuffer().setLength(0);
    Report missing = check(dir);
    assertThat(codes(missing)).contains("SECRET_MISSING", "SECRET_EMPTY");
    assertThat(err.toString())
        .contains(
            "'"
                + token
                + "' (the token for the token server's /health) is missing. Run off-deploy setup to create it");

    deleteTree(secrets);
    assertThat(codes(check(dir))).containsExactly("SECRET_MISSING");
  }

  private static void deleteTree(Path path) throws IOException {
    try (Stream<Path> walk = Files.walk(path)) {
      for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
        Files.delete(p);
      }
    }
  }

  // EC-6

  @Test
  void aSymbolicLinkIsNeverFollowed() throws Exception {
    Path dir = newFolder();
    Path token = dir.resolve("secrets/token-server-health-token");
    Path elsewhere = temp.resolve("elsewhere");
    write(elsewhere, "not a secret");
    Files.delete(token);
    Files.createSymbolicLink(token, elsewhere);

    assertThat(codes(check(dir))).containsExactly("SECRET_NOT_A_FILE");
    Report report = setup(dir);
    assertThat(codes(report)).containsExactly("SECRET_NOT_A_FILE");
    assertThat(report.exitCode()).isEqualTo(2);
    assertThat(read(elsewhere)).isEqualTo("not a secret");
    assertThat(Files.isSymbolicLink(token)).isTrue();

    Path secrets = dir.resolve("secrets");
    deleteTree(secrets);
    Files.createSymbolicLink(secrets, temp);
    assertThat(codes(check(dir))).containsExactly("SECRET_NOT_A_FILE");
    assertThat(codes(setup(dir))).containsExactly("SECRET_NOT_A_FILE");
  }

  // AC-19

  @Test
  void anotherReleaseIsRefused() throws Exception {
    Path dir = newFolder();
    docker.self =
        new DockerHost.SelfImage(
            "sha256:other", List.of(FakeDocker.REPOSITORY + "@sha256:" + "b".repeat(64)));

    Report report = check(dir);
    assertThat(codes(report)).containsExactly("RELEASE_MISMATCH");
    assertThat(err.toString())
        .contains(FakeDocker.RELEASE)
        .contains("b".repeat(64))
        .contains("off-deploy wrapper")
        .contains("off-deploy upgrade");
    assertThat(codes(setup(dir))).containsExactly("RELEASE_MISMATCH");

    docker.self = new DockerHost.SelfImage("sha256:local", List.of());
    err.getBuffer().setLength(0);
    check(dir);
    assertThat(err.toString()).contains("the local image sha256:local");
    docker.self = null;
    err.getBuffer().setLength(0);
    check(dir);
    assertThat(err.toString()).contains("does not run in a container");
  }

  // AC-20

  @Test
  void anUnreachableOrUnsupportedEngineStops() throws Exception {
    Path dir = newFolder();
    DockerHost.Engine good = docker.engine;
    docker.engine = null;
    Report unreachable = check(dir);
    assertThat(unreachable.exitCode()).isEqualTo(4);
    assertThat(codes(unreachable)).containsExactly("DOCKER_UNREACHABLE");
    assertThat(setup(temp.resolve("other"), TAG, null, false).exitCode()).isEqualTo(4);
    assertThat(temp.resolve("other")).doesNotExist();

    docker.engine =
        new DockerHost.Engine(
            "24.0.7", "1.43", "linux", "arm64", 16_000_000_000L, 8, "/var/lib/docker", false);
    err.getBuffer().setLength(0);
    Report old = check(dir);
    assertThat(old.exitCode()).isEqualTo(2);
    assertThat(codes(old)).containsExactly("HOST_UNSUPPORTED", "HOST_UNSUPPORTED");
    assertThat(err.toString())
        .contains("runs on linux/arm64, but off-deploy needs linux/amd64")
        .contains(
            "version 24.0.7 (API 1.43), but this release needs Docker Engine 25.0 (API 1.44) or later");
    assertThat(good).isNotNull();
  }

  // AC-21

  @Test
  void aSmallHostWarnsAndFailsOnlyWithStrict() throws Exception {
    Path dir = newFolder();
    docker.engine =
        new DockerHost.Engine(
            "29.1.2", "1.52", "linux", "amd64", 4_000_000_000L, 2, "/var/lib/docker", false);
    docker.freeDisk = OptionalLong.of(10_000_000_000L);
    ptrace = OptionalInt.of(0);

    Report report = check(dir);
    assertThat(report.exitCode()).isZero();
    assertThat(codes(report))
        .containsExactly("HOST_MEMORY_LOW", "HOST_CPUS_LOW", "HOST_DISK_LOW", "PTRACE_SCOPE_LOW");
    assertThat(err.toString())
        .contains("WARNING HOST_MEMORY_LOW: the host has 4.0 GB of memory; at least 8.0 GB")
        .contains("WARNING HOST_CPUS_LOW: the host has 2 CPUs; at least 4")
        .contains("WARNING HOST_DISK_LOW: /var/lib/docker has 10.0 GB free; at least 40.0 GB")
        .contains("WARNING PTRACE_SCOPE_LOW: kernel.yama.ptrace_scope is 0; 1 or higher");

    assertThat(check(dir, true).exitCode()).isEqualTo(2);

    Path strictFolder = temp.resolve("strict");
    assertThat(setup(strictFolder, TAG, null, true).exitCode()).isEqualTo(2);
    assertThat(strictFolder).doesNotExist();

    docker.freeDisk = OptionalLong.empty();
    ptrace = OptionalInt.empty();
    assertThat(codes(check(dir))).contains("HOST_DISK_UNKNOWN", "PTRACE_SCOPE_LOW");
    docker.self = null;
    assertThat(codes(check(dir))).contains("HOST_DISK_UNKNOWN");
  }

  // AC-22

  @Test
  void aStackNameUsedByAnotherFolderIsRefused() throws Exception {
    Path dir = newFolder();
    docker.projects.put("stack", List.of(dir.toString()));
    assertThat(check(dir).exitCode()).as(err.toString()).isZero();

    docker.projects.put("stack", List.of(dir.toString(), "/srv/other stack"));
    Report report = check(dir);
    assertThat(codes(report)).containsExactly("STACK_NAME_IN_USE");
    assertThat(err.toString())
        .contains("was started from '/srv/other stack'. Set another STACK_NAME");

    Path second = temp.resolve("x").resolve("stack");
    Files.createDirectories(second);
    assertThat(codes(setup(second, TAG, null, false))).containsExactly("STACK_NAME_IN_USE");
    assertThat(second.resolve(".env")).doesNotExist();

    docker.listFailure =
        new DockerHost.DockerException(DockerHost.DockerException.Kind.FAILED, "boom");
    assertThat(codes(check(dir))).containsExactly("DOCKER_FAILED");
  }

  // EC-4

  @Test
  void anUnreachableRegistryWritesNothing() throws Exception {
    docker.pullFailure =
        new DockerHost.DockerException(
            DockerHost.DockerException.Kind.REGISTRY_UNREACHABLE, "timeout");
    Path dir = temp.resolve("stack");
    Files.createDirectory(dir);

    Report report = setup(dir, TAG, null, false);

    assertThat(report.exitCode()).isEqualTo(4);
    assertThat(codes(report)).containsExactly("REGISTRY_UNREACHABLE");
    try (Stream<Path> listing = Files.list(dir)) {
      assertThat(listing).isEmpty();
    }

    docker.pullFailure =
        new DockerHost.DockerException(DockerHost.DockerException.Kind.FAILED, "no digest");
    assertThat(codes(setup(dir, TAG, null, false))).containsExactly("DOCKER_FAILED");
  }

  @Test
  void aReferenceWithDigestIsNotPulledAndBadOptionsAreRefused() throws Exception {
    Path dir = temp.resolve("stack");
    assertThat(setup(dir, FakeDocker.RELEASE, null, false).exitCode()).isZero();
    assertThat(docker.pulled).isEmpty();

    assertThat(codes(setup(temp.resolve("a"), FakeDocker.REPOSITORY, null, false)))
        .containsExactly("SETTING_INVALID");
    assertThat(codes(setup(temp.resolve("b"), "Not An Image", null, false)))
        .containsExactly("SETTING_INVALID");
    assertThat(codes(setup(temp.resolve("c"), TAG, "-bad-", false)))
        .containsExactly("SETTING_INVALID");
    assertThat(temp.resolve("a")).doesNotExist();
  }

  // EC-5

  @Test
  void ownersThatCannotBeSetLeaveNoPartialSecret() throws Exception {
    Path dir = temp.resolve("stack");
    Files.createDirectory(dir);
    owners.failing = true;

    Report report = setup(dir, TAG, null, false);

    assertThat(report.exitCode()).isEqualTo(2);
    assertThat(codes(report)).containsExactly("OWNER_NOT_SETTABLE");
    assertThat(dir.resolve("secrets")).doesNotExist();
    assertThat(dir.resolve(".env")).doesNotExist();

    owners.failing = false;
    Files.createDirectory(
        dir.resolve("secrets"),
        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    owners.setOwner(dir.resolve("secrets"), SERVICE);
    owners.failing = true;
    assertThat(codes(setup(dir, TAG, null, false))).containsExactly("OWNER_NOT_SETTABLE");
    try (Stream<Path> listing = Files.list(dir.resolve("secrets"))) {
      assertThat(listing).isEmpty();
    }

    owners.failing = false;
    assertThat(setup(dir, TAG, null, false).exitCode()).as(err.toString()).isZero();
    assertThat(check(dir).exitCode()).as(err.toString()).isZero();
  }

  @Test
  void aRootlessEngineOrAReadOnlyFolderIsRefused() throws Exception {
    docker.engine =
        new DockerHost.Engine(
            "29.1.2",
            "1.52",
            "linux",
            "amd64",
            16_000_000_000L,
            8,
            "/home/op/.local/share/docker",
            true);
    Path dir = temp.resolve("stack");
    Files.createDirectory(dir);
    Report rootless = setup(dir, TAG, null, false);
    assertThat(codes(rootless)).containsExactly("OWNER_NOT_SETTABLE");
    assertThat(err.toString())
        .contains(
            "runs rootless, so '" + dir.resolve("secrets") + "' cannot be owned by 10001:10001");

    docker.engine = new FakeDocker().engine;
    Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("r-x------"));
    try {
      Report readOnly = setup(dir, TAG, null, false);
      assertThat(codes(readOnly)).containsExactly("FOLDER_NOT_WRITABLE");
    } finally {
      Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
    }
    assertThat(setup(dir, TAG, null, false).exitCode()).isZero();
  }

  // EC-2, EC-3

  @Test
  void envFilesAreReadLikeComposeAndKeptWhenAppending() throws Exception {
    Path dir = newFolder();
    String operatorText =
        "# my comment\r\n\r\nexport OFF_DEPLOY_IMAGE=\""
            + FakeDocker.RELEASE
            + "\"\r\nSTACK_NAME='stack'  # the name\r\nMODE=local # mode\r\n  DOMAIN=\r\n";
    write(dir.resolve(".env"), operatorText);

    assertThat(check(dir).exitCode()).as(err.toString()).isZero();
    Report report = setup(dir);
    assertThat(report.exitCode()).as(err.toString()).isZero();
    assertThat(report.added())
        .containsExactly(
            "setting OFE_HOST to .env",
            "setting OFC_HOST to .env",
            "setting OVA_HOST to .env",
            "setting AUTH_HOST to .env");
    String after = read(dir.resolve(".env"));
    assertThat(after).startsWith(operatorText);
    assertThat(after.substring(operatorText.length()))
        .contains("\r\nOFE_HOST=\r\n")
        .doesNotContain("\n\n");
    assertThat(check(dir).exitCode()).as(err.toString()).isZero();

    write(dir.resolve(".env"), read(dir.resolve(".env")) + "MODE=domain\nnot a setting\n");
    err.getBuffer().setLength(0);
    Report duplicate = check(dir);
    assertThat(codes(duplicate)).containsExactly("SETTING_LINE_INVALID", "SETTING_DUPLICATE");
    assertThat(err.toString()).contains("MODE is set twice in .env, on lines 5 and ");
  }

  @Test
  void anAccountsFileIsChecked() throws Exception {
    Path dir = newFolder();
    write(dir.resolve("accounts.yaml"), "users: []\n");
    assertThat(codes(check(dir))).containsExactly("ACCOUNTS_INVALID");
    Files.delete(dir.resolve("accounts.yaml"));
    assertThat(codes(check(dir))).containsExactly("ACCOUNTS_MISSING");
    write(dir.resolve(".gitignore"), "target/");
    assertThat(setup(dir).added()).containsExactly("secrets/ to .gitignore");
    assertThat(read(dir.resolve(".gitignore"))).isEqualTo("target/\nsecrets/\n");
  }

  // AC-25

  @Test
  void aNewlyRegisteredSettingAndSecretAreHandledLikeTheCoreOnes() throws Exception {
    Path dir = newFolder();
    FolderRegistration later =
        new FolderRegistration() {
          @Override
          public List<Setting> settings() {
            return List.of(
                Setting.optional(
                    "TEST_MEMORY",
                    SettingsGroup.RESOURCES,
                    "The memory limit of a test service",
                    "512M",
                    "1G",
                    value -> value.matches("[0-9]+[MG]") ? null : "be a size such as 512M or 1G"));
          }

          @Override
          public List<Secret> secrets() {
            return List.of(
                Secret.forServices(
                    "test-password",
                    "the test service's password",
                    random -> "pw".getBytes(StandardCharsets.US_ASCII)));
          }
        };
    registry = TestTools.registry(later);

    assertThat(codes(check(dir))).containsExactly("SECRET_MISSING");

    Report report = setup(dir);
    assertThat(report.exitCode()).as(err.toString()).isZero();
    assertThat(report.created()).containsExactly("secrets/test-password");
    assertThat(report.added()).containsExactly("setting TEST_MEMORY to .env");
    assertThat(read(dir.resolve(".env")))
        .contains(
            "# ==== Resources ====",
            "# The memory limit of a test service.",
            "# Default: 512M.",
            "# Example: TEST_MEMORY=1G",
            "\nTEST_MEMORY=512M\n");
    assertThat(owners.owner(dir.resolve("secrets/test-password"))).isEqualTo(SERVICE);
    assertThat(mode(dir.resolve("secrets/test-password"))).isEqualTo("rw-------");
    assertThat(check(dir).exitCode()).as(err.toString()).isZero();

    replaceInEnv(dir, "\nTEST_MEMORY=512M\n", "\nTEST_MEMORY=lots\n");
    err.getBuffer().setLength(0);
    assertThat(codes(check(dir))).containsExactly("SETTING_INVALID");
    assertThat(err.toString())
        .contains("TEST_MEMORY is lots, but it must be a size such as 512M or 1G");

    Path fresh = temp.resolve("fresh");
    assertThat(setup(fresh, TAG, null, false).created()).contains("secrets/test-password");
    String env = read(fresh.resolve(".env"));
    assertThat(env.indexOf("# ==== Hosts and TLS")).isLessThan(env.indexOf("# ==== Resources"));
  }
}
