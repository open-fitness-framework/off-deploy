package org.openfitnessframework.off.deploy.cli.pack;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import org.openfitnessframework.off.deploy.cli.pack.TestPack.Release;

/** GitHub's release files, releases and attestations of public repositories, on a local port. */
public final class TestGitHub implements AutoCloseable {

  /** The path of every request, in order. */
  public final List<String> requests = new CopyOnWriteArrayList<>();

  /** Answers every request with this status; 0 for normal answers. */
  public volatile int failure;

  private final Map<String, Release> releases = new ConcurrentHashMap<>();
  private final Map<String, String> attestations = new ConcurrentHashMap<>();
  private final HttpServer server;

  /**
   * Starts the server.
   *
   * @throws IOException if no port is free
   */
  public TestGitHub() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", this::answer);
    server.start();
  }

  private URI base(String path) {
    return URI.create(
        "http://"
            + server.getAddress().getAddress().getHostAddress()
            + ":"
            + server.getAddress().getPort()
            + path);
  }

  /**
   * Tools that use this GitHub and trust a test Sigstore.
   *
   * @param sigstore the Sigstore
   * @return the tools
   */
  public PackTools tools(TestSigstore sigstore) {
    return tools(sigstore.trustedRoot());
  }

  private PackTools tools(String trustedRoot) {
    return new PackTools(base("/api/"), base("/web/"), cache -> TestSigstore.trust(trustedRoot));
  }

  private static final String TRUSTED_ROOT = "trusted-root.json";
  private static final String ATTESTATION = "attestation.json";

  /**
   * Writes releases and their trust root to a directory, for {@link #serve}.
   *
   * @param dir the directory
   * @param sigstore who attests the releases
   * @param packs the releases
   * @throws IOException if a file cannot be written
   */
  public static void write(Path dir, TestSigstore sigstore, List<TestPack> packs)
      throws IOException {
    Files.createDirectories(dir);
    Files.writeString(dir.resolve(TRUSTED_ROOT), sigstore.trustedRoot());
    for (TestPack pack : packs) {
      Release release = pack.release(sigstore);
      Path folder = dir.resolve(pack.name).resolve(pack.version);
      Files.createDirectories(folder);
      Files.writeString(folder.resolve(ATTESTATION), release.attestation());
      for (Map.Entry<String, byte[]> file : release.files().entrySet()) {
        Files.write(folder.resolve(file.getKey()), file.getValue());
      }
    }
  }

  /**
   * Serves the releases in a directory until the process ends.
   *
   * @param dir a directory written by {@link #write}
   * @return tools that use them
   * @throws IOException if the directory cannot be read
   */
  public static PackTools serve(Path dir) throws IOException {
    TestGitHub github = new TestGitHub();
    List<Path> attestations;
    try (Stream<Path> paths = Files.walk(dir)) {
      attestations = paths.filter(p -> p.endsWith(ATTESTATION)).toList();
    }
    for (Path attestation : attestations) {
      Path folder = attestation.resolveSibling("");
      Map<String, byte[]> files = new HashMap<>();
      try (Stream<Path> paths = Files.list(folder)) {
        for (Path file : paths.filter(p -> !p.endsWith(ATTESTATION)).toList()) {
          files.put(file.getFileName().toString(), Files.readAllBytes(file));
        }
      }
      Path release = dir.relativize(folder);
      github.publish(
          new TestPack(release.subpath(0, 2).toString(), release.getName(2).toString()),
          new Release(files, Files.readString(attestation)));
    }
    return github.tools(Files.readString(dir.resolve(TRUSTED_ROOT)));
  }

  /**
   * Publishes a release, replacing one of the same version.
   *
   * @param pack the pack
   * @param sigstore who attests it
   * @return the release
   */
  public Release publish(TestPack pack, TestSigstore sigstore) {
    return publish(pack, pack.release(sigstore));
  }

  Release publish(TestPack pack, Release release) {
    releases.put(pack.name + "/v" + pack.version, release);
    if (release.files().containsKey(Descriptor.SUMS)) {
      attestations.put(pack.name + "/sha256:" + release.sums(), release.attestation());
    }
    return release;
  }

  /**
   * Publishes a release with one file changed after SHA256SUMS was made.
   *
   * @param pack the pack
   * @param sigstore who attests it
   * @param file the file
   */
  public void tamper(TestPack pack, TestSigstore sigstore, String file) {
    publish(pack, sigstore).files().put(file, new byte[] {1});
  }

  /**
   * Deletes a release.
   *
   * @param pack the pack
   */
  public void withdraw(TestPack pack) {
    releases.remove(pack.name + "/v" + pack.version);
  }

  /** Deletes every attestation. */
  public void withdrawAttestations() {
    attestations.clear();
  }

  private void answer(HttpExchange exchange) throws IOException {
    String path = exchange.getRequestURI().getPath();
    requests.add(path);
    if (failure != 0) {
      send(exchange, failure, new byte[0]);
      return;
    }
    if (path.startsWith("/web/")) {
      // as GitHub does: a redirect to another place
      exchange.getResponseHeaders().add("Location", path.replaceFirst("/web/", "/files/"));
      boolean known = file(path.substring("/web/".length())) != null;
      send(exchange, known ? 302 : 404, new byte[0]);
      return;
    }
    byte[] body = null;
    if (path.startsWith("/files/")) {
      body = file(path.substring("/files/".length()));
    } else if (path.startsWith("/api/repos/")) {
      String[] parts = path.substring("/api/repos/".length()).split("/", 4);
      String repository = parts[0] + "/" + parts[1];
      if (parts[2].equals("attestations")) {
        String bundle = attestations.get(repository + "/" + parts[3]);
        body =
            bundle == null
                ? null
                : ("{\"attestations\":[{\"repository_id\":1,\"bundle\":" + bundle + "}]}")
                    .getBytes(StandardCharsets.UTF_8);
      } else if (releases.containsKey(repository + "/" + parts[3].replaceFirst("tags/", ""))) {
        body = "{}".getBytes(StandardCharsets.UTF_8);
      }
    }
    send(exchange, body == null ? 404 : 200, body == null ? new byte[0] : body);
  }

  /** {@code owner/name/releases/download/v1.0.0/file}. */
  private byte @org.jspecify.annotations.Nullable [] file(String path) {
    String[] parts = path.split("/", 6);
    Release release = releases.get(parts[0] + "/" + parts[1] + "/" + parts[4]);
    return release == null ? null : release.files().get(parts[5]);
  }

  private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
    exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
    if (body.length > 0) {
      exchange.getResponseBody().write(body);
    }
    exchange.close();
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
