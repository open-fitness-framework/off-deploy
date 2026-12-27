package org.openfitnessframework.off.deploy.cli.pack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.deploy.cli.folder.FakeOwners;

/** Unsafe archives, size limits and GitHub's failures (AC-25, EC-1). */
class PackStoreTest {

  private static final TestSigstore SIGSTORE = new TestSigstore();
  private static final PackName NAME = new PackName("owner", "demo");
  private static final long MIB = 1024 * 1024;

  @TempDir Path folder;
  private final TestGitHub github;

  PackStoreTest() throws IOException {
    github = new TestGitHub();
  }

  @AfterEach
  void stop() {
    github.close();
  }

  private PackStore store(long download, long unpacked) {
    return new PackStore(
        folder, new FakeOwners(), null, github.tools(SIGSTORE), download, unpacked);
  }

  private PackException refused(PackStore store) throws IOException {
    PackException e =
        catchThrowableOfType(PackException.class, () -> store.fetch(NAME, "1.0.0", null));
    assertThat(e).isNotNull();
    try (Stream<Path> left = Files.walk(folder.resolve("packs"))) {
      assertThat(left.filter(Files::isRegularFile)).as("nothing left behind").isEmpty();
    }
    try (Stream<Path> left = Files.list(folder.resolve("packs/store"))) {
      assertThat(left).isEmpty();
    }
    return e;
  }

  private void archive(byte[] archive) {
    github.publish(new TestPack("owner/demo", "1.0.0").artifacts("a.tar.gz", archive), SIGSTORE);
  }

  private static byte[] with(TestPack.Entries more) {
    return TestPack.archive(tar -> {
      TestPack.put(tar, new TarArchiveEntry("artifacts.json"), TestPack.bytes("{}"));
      more.write(tar);
    });
  }

  private static TestPack.Entries special(String name, byte type) {
    return tar -> {
      TarArchiveEntry entry = new TarArchiveEntry(name, type);
      entry.setLinkName("artifacts.json");
      TestPack.put(tar, entry, new byte[0]);
    };
  }

  @Test
  void unsafeArchivesAreRefused() throws Exception {
    byte[] file = TestPack.bytes("x");
    String deep = "d/".repeat(80);
    Map<String, byte[]> archives = new LinkedHashMap<>();
    archives.put(
        "absolute", with(tar -> TestPack.put(tar, new TarArchiveEntry("/etc/x", true), file)));
    // names over 100 characters are in an extended header, where the library drops the slash
    archives.put(
        "absolute, pax",
        with(tar -> TestPack.put(tar, new TarArchiveEntry("/" + deep + "x", true), file)));
    archives.put(
        "absolute, GNU",
        with(tar -> {
          tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU);
          TestPack.put(tar, new TarArchiveEntry("/" + deep + "x", true), file);
        }));
    for (String name : List.of("../x", "a/../../x", "a/..", "a\\..\\x", deep + "../x")) {
      archives.put(name, with(tar -> TestPack.put(tar, new TarArchiveEntry(name), file)));
    }
    archives.put("link", with(special("l", TarConstants.LF_SYMLINK)));
    archives.put("hard link", with(special("l", TarConstants.LF_LINK)));
    archives.put("character device", with(special("l", TarConstants.LF_CHR)));
    archives.put("block device", with(special("l", TarConstants.LF_BLK)));
    archives.put("fifo", with(special("l", TarConstants.LF_FIFO)));
    archives.put("unknown type", with(special("l", (byte) 'Z')));
    archives.put(
        "twice", with(tar -> TestPack.put(tar, new TarArchiveEntry("./artifacts.json"), file)));
    archives.put(
        "file as directory",
        with(tar -> TestPack.put(tar, new TarArchiveEntry("artifacts.json/x"), file)));
    archives.put(
        "nothing in it",
        TestPack.archive(tar -> TestPack.put(tar, new TarArchiveEntry("x"), file)));
    archives.put(
        "two directories",
        TestPack.archive(tar -> {
          TestPack.put(tar, new TarArchiveEntry("a/artifacts.json"), file);
          TestPack.put(tar, new TarArchiveEntry("b/artifacts.json"), file);
        }));
    archives.put("no gzip", file);
    ByteArrayOutputStream gzip = new ByteArrayOutputStream();
    try (GZIPOutputStream out = new GZIPOutputStream(gzip)) {
      out.write(new byte[700]);
      out.write(file);
    }
    archives.put("no tar", gzip.toByteArray());
    byte[] whole = TestPack.artifacts("t", files -> files.put("big", new byte[100_000]));
    archives.put("cut off", java.util.Arrays.copyOf(whole, whole.length - 60));

    PackStore store = store(MIB, MIB);
    List<String> accepted = new ArrayList<>();
    for (Map.Entry<String, byte[]> archive : archives.entrySet()) {
      archive(archive.getValue());
      try {
        PackException e = refused(store);
        assertThat(e.finding().line()).as(archive.getKey()).contains("PACK_INVALID");
      } catch (AssertionError e) {
        accepted.add(archive.getKey() + ": " + e.getMessage());
      }
    }
    assertThat(accepted).isEmpty();
    assertThat(Files.exists(folder.resolve("x"))).isFalse();
  }

  @Test
  void safeArchivesAreUnpackedAsTheyAre() throws Exception {
    String deep = "e/".repeat(80) + "x.json";
    for (byte[] archive :
        List.of(
            with(tar -> TestPack.put(tar, new TarArchiveEntry(deep), TestPack.bytes("deep"))),
            TestPack.artifacts("top", files -> files.put(deep, TestPack.bytes("deep"))),
            TestPack.archive(tar -> {
              tar.putArchiveEntry(new TarArchiveEntry("./"));
              tar.closeArchiveEntry();
              tar.putArchiveEntry(new TarArchiveEntry("./sha-256/"));
              tar.closeArchiveEntry();
              TestPack.put(tar, new TarArchiveEntry("./" + deep), TestPack.bytes("deep"));
            }))) {
      archive(archive);
      PackStore store = store(MIB, MIB);
      PackStore.Stored stored = store.fetch(NAME, "1.0.0", null);
      PackStore.PackSet set = Objects.requireNonNull(store.set(List.of(stored), Map.of()));
      Path dir = set.dir().resolve("artifacts/owner.demo@1.0.0");
      assertThat(dir.resolve(deep)).hasContent("deep");
      assertThat(set.allowlist()).isEmpty();
    }
  }

  @Test
  void tooLargePacksAreRefused() throws Exception {
    // the limits themselves: 256 MiB and 1 GiB; here smaller ones, so that the test is quick
    assertThat(PackSource.MAX_DOWNLOAD).isEqualTo(256 * MIB);
    assertThat(ArtifactsArchive.MAX_UNPACKED).isEqualTo(1024 * MIB);

    byte[] archive = TestPack.artifacts("t", files -> files.put("zeros", new byte[2 << 20]));
    archive(archive);
    assertThat(refused(store(MIB, 2 * MIB)).finding().line())
        .contains("PACK_INVALID", "unpacked files exceed 2 MiB");
    assertThat(store(MIB, 3 * MIB).fetch(NAME, "1.0.0", null)).isNotNull();
    PackStore.delete(folder.resolve("packs"));

    byte[] noise = new byte[2 << 20];
    new java.util.Random(1).nextBytes(noise);
    github.publish(new TestPack("owner/demo", "1.0.0").plugin("p.jar", noise), SIGSTORE);
    assertThat(refused(store(MIB, MIB)).finding().line())
        .contains("PACK_INVALID", "downloads exceed 1 MiB");
  }

  @Test
  void documentsMustBeJsonWithAnId() throws Exception {
    for (String text : List.of("[]", "{}", "{\"id\":7}", "{\"id\":\"a\",\"id\":\"b\"}", "x")) {
      github.publish(
          new TestPack("owner/demo", "1.0.0")
              .plugin("p.jar", TestPack.bytes("jar"))
              .definition("d.json", TestPack.bytes(text)),
          SIGSTORE);
      assertThat(refused(store(MIB, MIB)).finding().line()).as(text).contains("definition d.json");
      github.publish(
          new TestPack("owner/demo", "1.0.0")
              .artifacts(
                  "a.tar.gz", TestPack.artifacts("t", f -> f.put("p.json", TestPack.bytes(text))))
              .profiles("t/p.json"),
          SIGSTORE);
      assertThat(refused(store(MIB, MIB)).finding().line()).as(text).contains("profile t/p.json");
    }
  }

  @Test
  void checksumsAreReadStrictly() throws Exception {
    TestPack pack = new TestPack("owner/demo", "1.0.0").plugin("p.jar", TestPack.bytes("jar"));
    // two digests for one file, whichever is right
    github.publish(pack, pack.release(SIGSTORE, sums -> sums + "0".repeat(64) + "  p.jar\n"));
    assertThat(refused(store(MIB, MIB)).finding().line()).contains("PACK_CHECKSUM_MISMATCH");
    // the same line twice, binary mode, Windows line ends
    github.publish(
        pack,
        pack.release(SIGSTORE, sums -> (sums + sums.replace("  ", " *")).replace("\n", "\r\n")));
    assertThat(store(MIB, MIB).fetch(NAME, "1.0.0", null)).isNotNull();
  }

  @Test
  void aSilentOrEndlessGitHubIsUnreachable() throws Exception {
    int closed;
    try (ServerSocket socket = new ServerSocket(0)) {
      closed = socket.getLocalPort();
    }
    URI nobody = URI.create("http://127.0.0.1:" + closed + "/");
    PackSource source = new PackSource(nobody, nobody);
    PackSource.Budget budget = new PackSource.Budget(MIB);
    Path target = folder.resolve("file");
    PackException e =
        catchThrowableOfType(
            PackException.class, () -> source.download(NAME, "1.0.0", "x", target, budget));
    assertThat(e.finding().line()).contains("GITHUB_UNREACHABLE", "127.0.0.1");

    com.sun.net.httpserver.HttpServer slow =
        com.sun.net.httpserver.HttpServer.create(
            new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
    java.util.concurrent.CountDownLatch end = new java.util.concurrent.CountDownLatch(1);
    slow.createContext(
        "/",
        exchange -> {
          exchange.sendResponseHeaders(200, 100);
          exchange.getResponseBody().write(1);
          exchange.getResponseBody().flush();
          try {
            end.await();
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
          exchange.close();
        });
    slow.start();
    try {
      URI uri = URI.create("http://127.0.0.1:" + slow.getAddress().getPort() + "/");
      PackSource impatient = new PackSource(uri, uri, Duration.ofMillis(200));
      PackException late =
          catchThrowableOfType(
              PackException.class, () -> impatient.download(NAME, "1.0.0", "x", target, budget));
      assertThat(late.finding().line()).contains("GITHUB_UNREACHABLE");
    } finally {
      end.countDown();
      slow.stop(0);
    }
  }
}
