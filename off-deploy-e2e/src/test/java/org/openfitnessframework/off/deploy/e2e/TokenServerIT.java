package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** End-to-end tests against the token server at {@code BASE_URL}, read like a third party would. */
class TokenServerIT {

  private static HttpClient client = HttpClient.newHttpClient();
  private static String baseUrl = "";

  @BeforeAll
  static void baseUrl() {
    String value = System.getenv("BASE_URL");
    assertThat(value).as("BASE_URL names the token server under test").isNotBlank();
    baseUrl = value.replaceAll("/+$", "");
    client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  }

  @AfterAll
  static void close() {
    client.close();
  }

  private static HttpResponse<String> get(String path) throws Exception {
    return client.send(
        HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(10)).build(),
        HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void jwksHoldsOneEcP256SigningKey() throws Exception {
    HttpResponse<String> response = get("/.well-known/jwks.json");

    assertThat(response.statusCode()).isEqualTo(200);
    JWKSet jwks = JWKSet.parse(response.body());
    assertThat(jwks.getKeys()).hasSize(1);
    JWK key = jwks.getKeys().get(0);
    assertThat(key).isInstanceOf(ECKey.class);
    ECKey ecKey = (ECKey) key;
    assertThat(ecKey.getCurve()).isEqualTo(Curve.P_256);
    assertThat(ecKey.isPrivate()).as("no private key material is published").isFalse();
    assertThat(ecKey.getKeyID()).isEqualTo(ecKey.computeThumbprint().toString());
    assertThat(ecKey.getAlgorithm()).isEqualTo(JWSAlgorithm.ES256);
    assertThat(ecKey.toECPublicKey()).isNotNull();
  }

  @Test
  void livezAndReadyzAnswer200() throws Exception {
    assertThat(get("/livez").statusCode()).isEqualTo(200);
    assertThat(get("/readyz").statusCode()).isEqualTo(200);
  }
}
