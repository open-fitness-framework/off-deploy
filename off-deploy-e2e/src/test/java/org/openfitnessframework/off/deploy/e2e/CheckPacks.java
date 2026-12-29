package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.openfitnessframework.off.deploy.cli.PackTestMain;
import org.openfitnessframework.off.deploy.cli.pack.TestGitHub;
import org.openfitnessframework.off.deploy.cli.pack.TestPack;
import org.openfitnessframework.off.deploy.cli.pack.TestSigstore;

/**
 * Packs for the stack tests: the unchanged files of the real off-checks-inspire-tn, attested with
 * keys made when the test runs, and a second pack with the same JAR; also the example road networks
 * from the pack's repository.
 */
final class CheckPacks {

  static final String INSPIRE_NAME = "open-fitness-framework/off-checks-inspire-tn";

  /** The version all tests use; a newer one changes this and the three digests below. */
  static final String VERSION = "0.1.1";

  /** The SHA-256 of the release's SHA256SUMS, which has the digests of all its files. */
  static final String SUMS_SHA256 =
      "d2e7cd7e99805630ca45e17e98fd9e47c4e3a03b2859e7fc7177de2510932354";

  /** The example road networks with their SHA-256. */
  private static final Map<String, String> ROAD_NETWORKS =
      Map.of(
          QuickStart.VALID,
          "926c6e87b5db335b5db79b9863bc2ad422d1dcdc2efd4215630ee1ba2d3ab889",
          QuickStart.DANGLING_NODE,
          "2d2454a9d793c46d495290827e34323cc1ccef3c67c11e47484ec5df59c78c0b");

  static final String INSPIRE = INSPIRE_NAME + "@" + VERSION;
  static final String DUPLICATE = "open-fitness-framework/e2e-duplicate@1.0.0";
  static final String JAR = "off-checks-inspire-tn-" + VERSION + ".jar";
  static final String PROFILE =
      "off-checks-inspire-tn-artifacts-" + VERSION + "/profiles/inspire-tn-road-routing-1.json";

  private static final String ARTIFACTS = "off-checks-inspire-tn-artifacts-" + VERSION + ".tar.gz";
  private static final String SUMS = "SHA256SUMS";

  /** Where downloads are kept, by digest: two test classes need them. */
  private static final Path DOWNLOADS = Path.of("target", "downloads");

  private CheckPacks() {}

  /**
   * The releases.
   *
   * @param packs the releases to write
   * @param definitions the real pack's definitions
   * @param published everything the real pack publishes, its example profile last
   */
  record Released(List<TestPack> packs, List<byte[]> definitions, List<byte[]> published) {
    byte[] profile() {
      return published.getLast();
    }
  }

  /** The files of the release by name, exactly as on GitHub. */
  static Map<String, byte[]> download() throws Exception {
    String release = "https://github.com/" + INSPIRE_NAME + "/releases/download/v" + VERSION + "/";
    Map<String, byte[]> files = new LinkedHashMap<>();
    byte[] sums = download(release + SUMS, SUMS_SHA256);
    files.put(SUMS, sums);
    for (String line : new String(sums, StandardCharsets.UTF_8).lines().toList()) {
      String[] entry = line.split(" [ *]", 2);
      files.put(entry[1], download(release + entry[1], entry[0]));
    }
    return files;
  }

  /** The example road networks by name, from the pack's repository at the release's tag. */
  static Map<String, byte[]> roadNetworks() throws Exception {
    Map<String, byte[]> networks = new LinkedHashMap<>();
    for (Map.Entry<String, String> network : ROAD_NETWORKS.entrySet()) {
      networks.put(
          network.getKey(), download(roadNetworkAddress(network.getKey()), network.getValue()));
    }
    return networks;
  }

  /** Where an example road network is in the pack's repository, at the release's tag. */
  static String roadNetworkAddress(String network) {
    return "https://raw.githubusercontent.com/"
        + INSPIRE_NAME
        + "/v"
        + VERSION
        + "/src/test/resources/fixtures/e2e/"
        + network
        + "/road-network.gml";
  }

  static String roadNetworkSha256(String network) {
    return Objects.requireNonNull(ROAD_NETWORKS.get(network));
  }

  private static byte[] download(String url, String sha256) throws Exception {
    Path kept = DOWNLOADS.resolve(sha256);
    if (Files.exists(kept)) {
      byte[] content = Files.readAllBytes(kept);
      if (QuickStart.sha256(content).equals(sha256)) {
        return content;
      }
    }
    try (HttpClient client =
        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
      byte[] content = download(client, URI.create(url));
      assertThat(QuickStart.sha256(content)).as(url).isEqualTo(sha256);
      Files.createDirectories(DOWNLOADS);
      Files.write(kept, content);
      return content;
    }
  }

  private static byte[] download(HttpClient client, URI uri) throws Exception {
    HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).build();
    for (int attempt = 1; ; attempt++) {
      try {
        HttpResponse<byte[]> response =
            client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() == 200) {
          return response.body();
        }
        if (attempt == 5) {
          throw new AssertionError(uri + " answers " + response.statusCode());
        }
      } catch (IOException e) {
        if (attempt == 5) {
          throw e;
        }
      }
      Thread.sleep(2000L * attempt);
    }
  }

  static Released packs(Map<String, byte[]> files) throws IOException {
    TestPack inspire = TestPack.released(INSPIRE_NAME, VERSION, files);
    TestPack duplicate =
        new TestPack("open-fitness-framework/e2e-duplicate", "1.0.0")
            .plugin("same.jar", Objects.requireNonNull(files.get(JAR)));
    List<byte[]> definitions = new ArrayList<>();
    files.forEach((name, content) -> {
      if (name.endsWith("-1.0.json")) {
        definitions.add(content);
      }
    });
    List<byte[]> published = new ArrayList<>(definitions);
    published.add(profile(Objects.requireNonNull(files.get(ARTIFACTS))));
    return new Released(List.of(inspire, duplicate), definitions, published);
  }

  private static byte[] profile(byte[] archive) throws IOException {
    try (TarArchiveInputStream tar =
        new TarArchiveInputStream(new GZIPInputStream(new ByteArrayInputStream(archive)))) {
      TarArchiveEntry entry = tar.getNextEntry();
      while (entry != null) {
        if (entry.getName().equals(PROFILE)) {
          return tar.readAllBytes();
        }
        entry = tar.getNextEntry();
      }
    }
    throw new AssertionError("no " + PROFILE);
  }

  /** What the test's image adds: the releases, and the classes that serve them. */
  private static void write(Path dir, Released released) throws Exception {
    Files.createDirectories(dir);
    TestGitHub.write(dir.resolve("releases"), new TestSigstore(), released.packs());
    Path tests =
        Path.of(PackTestMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    assertThat(tests).as("the test JAR of off-deploy-cli (./mvnw install)").isRegularFile();
    Files.copy(tests, dir.resolve("tests.jar"), StandardCopyOption.REPLACE_EXISTING);
  }

  /** Runs docker with these arguments, fails unless it exits 0, and returns its output. */
  @FunctionalInterface
  interface Docker {
    String run(String... arguments) throws Exception;
  }

  /**
   * An image like the release's, whose commands get packs from the test's releases instead of
   * GitHub, pushed to the test registry.
   *
   * @param docker runs docker
   * @param work a folder for the image's additional files
   * @param release the pushed release, {@code localhost:5000/<name>:<tag>}
   * @param released the packs
   * @return the image with tag and digest; the tag is the release's with {@code -packs}
   */
  static String image(Docker docker, Path work, String release, Released released)
      throws Exception {
    Path content = work.resolve("pack-test");
    write(content, released);
    String repository = release.substring(0, release.lastIndexOf(':'));
    String reference = release + "-packs";
    String container = docker.run("create", release);
    try {
      docker.run("cp", content.toString(), container + ":/opt/off-deploy/pack-test");
      docker.run(
          "commit",
          "--change",
          "ENTRYPOINT [\"java\", \"-XX:MaxRAMPercentage=75\", \"-XX:TieredStopAtLevel=1\","
              + " \"-cp\", \"/opt/off-deploy/off-deploy.jar:/opt/off-deploy/pack-test/tests.jar\","
              + " \"org.openfitnessframework.off.deploy.cli.PackTestMain\","
              + " \"/opt/off-deploy/pack-test/releases\"]",
          "--change",
          "CMD [\"token\", \"serve\"]",
          container,
          reference);
    } finally {
      docker.run("rm", container);
    }
    docker.run("push", reference);
    String digests =
        docker.run("inspect", "--format", "{{range .RepoDigests}}{{println .}}{{end}}", reference);
    for (String digest : digests.lines().toList()) {
      if (digest.startsWith(repository + "@")) {
        return reference + digest.substring(repository.length());
      }
    }
    throw new AssertionError("no digest: " + digests);
  }
}
