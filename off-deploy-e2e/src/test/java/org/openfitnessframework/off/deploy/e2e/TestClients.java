package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;

/**
 * The test clients of {@code deploy/test/accounts.yaml}. Their secrets are derived from the client
 * id at test time; the test environment holds only the SHA-256 hashes of these secrets.
 */
final class TestClients {

  static final String ISSUER = "https://auth.localhost/";

  /** The services as a request names them; their audience values follow below. */
  static final String OFE = "ofe";

  static final String OFC = "ofc";
  static final String OVA = "ova";
  static final String OFC_AUDIENCE = "https://ofc.localhost/";
  static final String OVA_AUDIENCE = "https://ova.localhost/";
  static final int COUNT = 100;

  private TestClients() {}

  /** Base URL of the token server under test, without a trailing slash. */
  static String baseUrl() {
    String value = System.getenv("BASE_URL");
    assertThat(value).as("BASE_URL names the token server under test").isNotBlank();
    return value.replaceAll("/+$", "");
  }

  /** Id of the n-th test client (1 to 100). */
  static String id(int n) {
    return String.format(Locale.ROOT, "e2e-%03d", n);
  }

  /** A service the test client has a role for: e2e-002 only publishes to the OFC. */
  static String service(String id) {
    return id.equals(id(2)) ? OFC : OFE;
  }

  /** The secret of a test client: base64url of SHA-256 over a readable seed. */
  static String secret(String id) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256")
              .digest(("off-deploy e2e client " + id).getBytes(StandardCharsets.UTF_8));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static String form(String... pairs) {
    StringBuilder body = new StringBuilder();
    for (int i = 0; i < pairs.length; i += 2) {
      if (body.length() > 0) {
        body.append('&');
      }
      body.append(URLEncoder.encode(pairs[i], StandardCharsets.UTF_8))
          .append('=')
          .append(URLEncoder.encode(pairs[i + 1], StandardCharsets.UTF_8));
    }
    return body.toString();
  }

  /** A token request with the credentials in the body. */
  static HttpRequest tokenRequest(String baseUrl, String id, String secret, String audience) {
    return post(
        baseUrl,
        form(
            "grant_type", "client_credentials",
            "client_id", id,
            "client_secret", secret,
            "audience", audience));
  }

  static HttpRequest post(String baseUrl, String body) {
    return HttpRequest.newBuilder(URI.create(baseUrl + "/token"))
        .timeout(Duration.ofSeconds(10))
        .header("Content-Type", "application/x-www-form-urlencoded")
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build();
  }
}
