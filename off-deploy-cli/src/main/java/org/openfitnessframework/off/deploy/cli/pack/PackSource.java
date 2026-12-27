package org.openfitnessframework.off.deploy.cli.pack;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The releases of packs on GitHub, read without an account: the files of a release and the
 * attestations GitHub stores for a digest.
 */
final class PackSource {

  /** The most bytes of one pack's downloads together. */
  static final long MAX_DOWNLOAD = 256L * 1024 * 1024;

  private static final int MAX_ATTESTATIONS = 32 * 1024 * 1024;
  private static final Duration ANSWER = Duration.ofSeconds(30);
  private static final Duration TRANSFER = Duration.ofMinutes(10);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final URI api;
  private final URI web;
  private final Duration transfer;

  /**
   * Creates the source.
   *
   * @param api GitHub's API, ending in {@code /}
   * @param web GitHub's web site with the release files, ending in {@code /}
   */
  PackSource(URI api, URI web) {
    this(api, web, TRANSFER);
  }

  PackSource(URI api, URI web, Duration transfer) {
    this.api = api;
    this.web = web;
    this.transfer = transfer;
  }

  /** How many bytes one pack may still download. */
  static final class Budget {
    private long left;

    Budget(long bytes) {
      this.left = bytes;
    }

    void take(long bytes) throws TooLargeException {
      left -= bytes;
      if (left < 0) {
        throw new TooLargeException();
      }
    }
  }

  /** More bytes than allowed. */
  static final class TooLargeException extends Exception {
    private static final long serialVersionUID = 1L;
  }

  private URI file(PackName pack, String version, String file) {
    return web.resolve(
        pack.owner()
            + "/"
            + pack.name()
            + "/releases/download/v"
            + version
            + "/"
            + file.replace("+", "%2B"));
  }

  /**
   * Downloads a file of a release.
   *
   * @return whether the file exists
   */
  boolean download(PackName pack, String version, String file, Path target, Budget budget)
      throws PackException, TooLargeException {
    return get(file(pack, version, file), "application/octet-stream", target, budget);
  }

  /** Whether a public release with this version's tag exists. */
  boolean releaseExists(PackName pack, String version, Path scratch) throws PackException {
    URI uri =
        api.resolve("repos/" + pack.owner() + "/" + pack.name() + "/releases/tags/v" + version);
    try {
      return get(uri, "application/vnd.github+json", scratch, new Budget(MAX_ATTESTATIONS));
    } catch (TooLargeException e) {
      return true;
    }
  }

  /** The Sigstore bundles GitHub stores for a file of the pack's repository. */
  List<String> attestations(PackName pack, String sha256, Path scratch) throws PackException {
    URI uri =
        api.resolve(
            "repos/"
                + pack.owner()
                + "/"
                + pack.name()
                + "/attestations/sha256:"
                + sha256
                + "?per_page=100");
    List<String> bundles = new ArrayList<>();
    try {
      if (!get(uri, "application/vnd.github+json", scratch, new Budget(MAX_ATTESTATIONS))) {
        return bundles;
      }
      for (JsonNode attestation : JSON.readTree(Files.readAllBytes(scratch)).path("attestations")) {
        JsonNode bundle = attestation.path("bundle");
        if (bundle.isObject()) {
          bundles.add(bundle.toString());
        }
      }
      return bundles;
    } catch (IOException e) {
      throw PackStore.notWritable(scratch);
    } catch (JacksonException | TooLargeException e) {
      throw unreachable("its answer about attestations cannot be read");
    }
  }

  private static PackException unreachable(String problem) {
    return PackException.unreachable(
        "GITHUB_UNREACHABLE",
        "GitHub cannot be asked for the pack ("
            + problem
            + "), so nothing was changed. Check the network and run the command again");
  }

  /** GET with redirects; false for 404. */
  private boolean get(URI uri, String accept, Path target, Budget budget)
      throws PackException, TooLargeException {
    HttpRequest request =
        HttpRequest.newBuilder(uri)
            .timeout(ANSWER)
            .header("Accept", accept)
            .header("User-Agent", "off-deploy")
            .GET()
            .build();
    HttpClient client =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(ANSWER)
            .build();
    try {
      HttpResponse<InputStream> response =
          client.send(request, HttpResponse.BodyHandlers.ofInputStream());
      try (InputStream body = response.body()) {
        int status = response.statusCode();
        if (status == 404) {
          return false;
        }
        if (status != 200) {
          throw unreachable(
              "it answers HTTP "
                  + status
                  + (status == 403 || status == 429
                      ? "; without an account it allows 60 requests per hour and address"
                      : ""));
        }
        copy(body, target, budget);
        return true;
      }
    } catch (IOException e) {
      throw unreachable(uri.getHost() + " does not answer");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw unreachable("the command was interrupted");
    } finally {
      client.shutdownNow();
    }
  }

  /** Copies the body; a transfer that takes too long is ended by closing the stream. */
  private void copy(InputStream body, Path target, Budget budget)
      throws IOException, PackException, TooLargeException {
    AtomicBoolean late = new AtomicBoolean();
    try (ScheduledExecutorService watch =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());
        OutputStream out = create(target)) {
      var unused =
          watch.schedule(
              () -> {
                late.set(true);
                close(body);
              },
              transfer.toMillis(),
              TimeUnit.MILLISECONDS);
      try {
        byte[] buffer = new byte[64 * 1024];
        int count = body.read(buffer);
        while (count >= 0) {
          budget.take(count);
          write(out, buffer, count, target);
          count = body.read(buffer);
        }
        if (late.get()) {
          throw new IOException("the transfer took too long");
        }
      } finally {
        watch.shutdownNow();
      }
    }
  }

  private static void close(@Nullable InputStream stream) {
    try {
      if (stream != null) {
        stream.close();
      }
    } catch (IOException e) {
      // the reader sees the closed stream
    }
  }

  private static OutputStream create(Path target) throws PackException {
    try {
      return Files.newOutputStream(target);
    } catch (IOException e) {
      throw PackStore.notWritable(target);
    }
  }

  private static void write(OutputStream out, byte[] buffer, int count, Path target)
      throws PackException {
    try {
      out.write(buffer, 0, count);
    } catch (IOException e) {
      throw PackStore.notWritable(target);
    }
  }
}
