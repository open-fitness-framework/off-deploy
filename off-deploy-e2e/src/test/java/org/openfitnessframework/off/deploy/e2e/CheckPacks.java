package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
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
 * Packs for the stack test: the files of the real off-checks-inspire-tn 0.1.0 with the descriptor
 * that release does not have yet, attested with keys made when the test runs, and a second pack
 * with the same JAR.
 */
final class CheckPacks {

  static final String INSPIRE_NAME = "open-fitness-framework/off-checks-inspire-tn";
  static final String INSPIRE = INSPIRE_NAME + "@0.1.0";
  static final String DUPLICATE = "open-fitness-framework/e2e-duplicate@1.0.0";
  static final String JAR = "off-checks-inspire-tn-0.1.0.jar";
  static final String PROFILE =
      "off-checks-inspire-tn-artifacts-0.1.0/profiles/inspire-tn-road-routing-1.json";

  private static final String ARTIFACTS = "off-checks-inspire-tn-artifacts-0.1.0.tar.gz";

  /** The release's files with the digests its SHA256SUMS lists. */
  private static final Map<String, String> FILES =
      Map.of(
          JAR,
          "3762a7831b139cdf8ae83345a27dd54b17768679c21c6ba0e803756af48c7ae4",
          ARTIFACTS,
          "1b81aa8d3ef3314b4dae4393b40cea56d4072a158056ab78172c7d1de4ae34ea",
          "codelist-conformance-1.0.json",
          "87323ba5948e4990ecf7abeacc7b22a4d974ca14c67aea88fa141ea72b092a77",
          "inspire-tn-link-node-geometry-1.0.json",
          "49988e6587fff96f5c3ddfead9f9212d45c30c935226f13a65074adfee4a7391",
          "xml-reference-resolution-1.0.json",
          "5069fefab8e573bd165c22082a10eb56dc7a8ed8602395ffc163c7fd274d6f0a",
          "xml-schema-conformity-1.0.json",
          "4e30507575ecd792d00328ce1dcb6c74427492389ac3b6f0365c257030bf5b99");

  private CheckPacks() {}

  /**
   * The releases.
   *
   * @param packs the releases to write
   * @param definitions the real pack's definitions
   * @param published everything the real pack publishes
   */
  record Released(List<TestPack> packs, List<byte[]> definitions, List<byte[]> published) {}

  static Map<String, byte[]> download() throws Exception {
    Map<String, byte[]> files = new LinkedHashMap<>();
    try (HttpClient client =
        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
      for (Map.Entry<String, String> file : FILES.entrySet()) {
        URI uri =
            URI.create(
                "https://github.com/"
                    + INSPIRE_NAME
                    + "/releases/download/v0.1.0/"
                    + file.getKey());
        byte[] content = download(client, uri);
        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)))
            .as(file.getKey())
            .isEqualTo(file.getValue());
        files.put(file.getKey(), content);
      }
    }
    return files;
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
    byte[] jar = Objects.requireNonNull(files.get(JAR));
    byte[] archive = Objects.requireNonNull(files.get(ARTIFACTS));
    TestPack inspire =
        new TestPack(INSPIRE_NAME, "0.1.0")
            .plugin(JAR, jar)
            .artifacts(ARTIFACTS, archive)
            .profiles(PROFILE);
    List<byte[]> definitions = new ArrayList<>();
    files.forEach((name, content) -> {
      if (name.endsWith(".json")) {
        inspire.definition(name, content);
        definitions.add(content);
      }
    });
    List<byte[]> published = new ArrayList<>(definitions);
    published.add(profile(archive));
    TestPack duplicate =
        new TestPack("open-fitness-framework/e2e-duplicate", "1.0.0").plugin("same.jar", jar);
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
  static void write(Path dir, Released released) throws Exception {
    Files.createDirectories(dir);
    TestGitHub.write(dir.resolve("releases"), new TestSigstore(), released.packs());
    Path tests =
        Path.of(PackTestMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    assertThat(tests).as("the test JAR of off-deploy-cli (./mvnw install)").isRegularFile();
    Files.copy(tests, dir.resolve("tests.jar"), StandardCopyOption.REPLACE_EXISTING);
  }
}
