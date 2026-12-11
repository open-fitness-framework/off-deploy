package org.openfitnessframework.off.deploy.token;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * A local HTTPS server for tests. Its certificate (EC P-256, {@code localhost}) is made at test
 * time with the JDK's keytool; nothing is committed. The CA file is the certificate itself.
 */
final class TestTls implements AutoCloseable {

  /** A canned answer. */
  record Answer(int status, Map<String, String> headers, String text) {
    static Answer ok(String body) {
      return new Answer(200, Map.of("Content-Type", "application/json"), body);
    }

    byte[] body() {
      return utf8(text);
    }
  }

  private final HttpsServer server;
  private final Path caFile;
  private final Map<String, Answer> answers = new ConcurrentHashMap<>();

  private TestTls(HttpsServer server, Path caFile) {
    this.server = server;
    this.caFile = caFile;
  }

  static TestTls start(Path folder) throws Exception {
    String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
    String password = UUID.randomUUID().toString();
    Path keystore = folder.resolve("server.p12");
    Path caFile = folder.resolve("ca.pem");
    run(
        keytool,
        "-genkeypair",
        "-alias",
        "server",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=localhost",
        "-ext",
        "san=dns:localhost,ip:127.0.0.1",
        "-validity",
        "2",
        "-storetype",
        "PKCS12",
        "-keystore",
        keystore.toString(),
        "-storepass",
        password,
        "-keypass",
        password);
    run(
        keytool,
        "-exportcert",
        "-rfc",
        "-alias",
        "server",
        "-keystore",
        keystore.toString(),
        "-storepass",
        password,
        "-file",
        caFile.toString());

    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(keystore)) {
      store.load(in, password.toCharArray());
    }
    KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    keys.init(store, password.toCharArray());
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(keys.getKeyManagers(), null, null);

    HttpsServer server =
        HttpsServer.create(new InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
    server.setHttpsConfigurator(new HttpsConfigurator(context));
    TestTls tls = new TestTls(server, caFile);
    server.createContext(
        "/",
        exchange -> {
          Answer answer =
              tls.answers.getOrDefault(
                  exchange.getRequestURI().getPath(), new Answer(404, Map.of(), ""));
          answer.headers().forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
          exchange.sendResponseHeaders(
              answer.status(), answer.body().length == 0 ? -1 : answer.body().length);
          if (answer.body().length > 0) {
            exchange.getResponseBody().write(answer.body());
          }
          exchange.close();
        });
    server.start();
    return tls;
  }

  private static void run(String... command) throws Exception {
    Process process = new ProcessBuilder(List.of(command)).redirectErrorStream(true).start();
    byte[] output = process.getInputStream().readAllBytes();
    if (!process.waitFor(60, TimeUnit.SECONDS) || process.exitValue() != 0) {
      throw new IllegalStateException(
          "keytool failed: " + new String(output, StandardCharsets.UTF_8));
    }
  }

  static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  void answer(String path, Answer answer) {
    answers.put(path, answer);
  }

  String url(String path) {
    return "https://localhost:" + server.getAddress().getPort() + path;
  }

  Path caFile() {
    return caFile;
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
