package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * An HTTPS server with one CSV file for the stack tests (PROJ-8), and the example road networks for
 * the quick start (PROJ-12), added to the stack only through the test's own {@code
 * compose.override.yml}. It has a private address, so the override also allows the OFE to download
 * from exactly this host and to trust its certificate, which is made when the test runs.
 */
final class SampleServer {

  static final String HOST = "sample.test";
  static final String URL = "https://" + HOST + "/roads.csv";

  /** Three of the four records have a name. */
  static final String CSV = "id,name\n1,Main Street\n2,\n3,Station Road\n4,Mill Lane\n";

  private static final String ALIAS = "sample";

  private SampleServer() {}

  /**
   * Writes the server's files and returns the override that adds it.
   *
   * @param folder where the files go, at the same path on the Docker host
   * @param caddyImage the image the stack's proxy runs
   * @return the text of {@code compose.override.yml}
   */
  static String create(Path folder, String caddyImage) throws Exception {
    return create(folder, caddyImage, Map.of());
  }

  /**
   * As {@link #create(Path, String)}, with more files.
   *
   * @param folder where the files go, at the same path on the Docker host
   * @param caddyImage the image the stack's proxy runs
   * @param files the files by name, served at {@code https://}{@value #HOST}{@code /<name>}
   * @return the text of {@code compose.override.yml}
   */
  static String create(Path folder, String caddyImage, Map<String, byte[]> files) throws Exception {
    Path site = Files.createDirectories(folder.resolve("site"));
    Files.writeString(site.resolve("roads.csv"), CSV);
    for (Map.Entry<String, byte[]> file : files.entrySet()) {
      Files.write(site.resolve(file.getKey()), file.getValue());
    }
    certificate(folder, HOST);
    Files.writeString(
        folder.resolve("Caddyfile"),
        """
        {
        	admin off
        	auto_https off
        }
        https://%s {
        	tls /sample/cert.pem /sample/key.pem
        	root * /sample/site
        	file_server
        }
        """
            .formatted(HOST));
    return """
    # E2E only: a data server at a private address, which the bundle's OFE would refuse
    services:
      sample:
        image: %1$s
        command: ["caddy", "run", "--config", "/sample/Caddyfile", "--adapter", "caddyfile"]
        volumes:
          - %2$s:/sample:ro
        networks:
          default:
            aliases:
              - %3$s
        healthcheck:
          test: ["CMD", "nc", "-z", "127.0.0.1", "443"]
          interval: 1s
          timeout: 3s
          retries: 60
      ofe:
        environment:
          OFE_DOWNLOAD_ALLOWLIST: %3$s:443
          OFE_DOWNLOAD_CA_FILE: /run/sample-ca.pem
        volumes:
          - %2$s/cert.pem:/run/sample-ca.pem:ro
        depends_on:
          sample:
            condition: service_healthy
    """
        .formatted(caddyImage, folder, HOST);
  }

  /**
   * A self-signed certificate for the host and its key as {@code cert.pem} and {@code key.pem},
   * made with the JDK's keytool.
   */
  static void certificate(Path folder, String host) throws Exception {
    Path store = folder.resolve("sample.p12");
    Files.deleteIfExists(store);
    String password = UUID.randomUUID().toString();
    Process keytool =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair",
                "-alias",
                ALIAS,
                "-keyalg",
                "EC",
                "-groupname",
                "secp256r1",
                "-dname",
                "CN=" + host,
                "-ext",
                "bc:c=ca:true",
                "-ext",
                "san=dns:" + host,
                "-validity",
                "2",
                "-storetype",
                "PKCS12",
                "-keystore",
                store.toString(),
                "-storepass",
                password)
            .redirectErrorStream(true)
            .redirectOutput(folder.resolve("keytool.log").toFile())
            .start();
    assertThat(keytool.waitFor(60, TimeUnit.SECONDS)).isTrue();
    assertThat(keytool.exitValue()).as(Files.readString(folder.resolve("keytool.log"))).isZero();
    KeyStore keys = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(store)) {
      keys.load(in, password.toCharArray());
    }
    pem(folder.resolve("cert.pem"), "CERTIFICATE", keys.getCertificate(ALIAS).getEncoded());
    pem(
        folder.resolve("key.pem"),
        "PRIVATE KEY",
        keys.getKey(ALIAS, password.toCharArray()).getEncoded());
    Files.delete(store);
  }

  private static void pem(Path file, String type, byte[] der) throws IOException {
    String body =
        Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
    Files.writeString(
        file, "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n");
  }
}
