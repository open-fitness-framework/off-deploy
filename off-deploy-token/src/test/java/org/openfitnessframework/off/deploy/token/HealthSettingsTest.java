package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HealthSettingsTest {

  @Test
  void withoutSettingsNothingIsConfigured() throws Exception {
    HealthSettings settings = HealthSettings.of(Map.of());

    assertThat(settings.tokenFile()).isNull();
    assertThat(settings.publicJwksUrl()).isNull();
    assertThat(settings.caFile()).isNull();
    assertThat(settings.version()).isEqualTo("development");
    assertThat(settings.commit()).isEqualTo("unknown");
    assertThat(HealthSettings.none()).isEqualTo(settings);
  }

  @Test
  void readsEverySetting() throws Exception {
    HealthSettings settings =
        HealthSettings.of(
            Map.of(
                "HEALTH_TOKEN_FILE", "/run/secrets/health-token",
                "OFF_DEPLOY_PUBLIC_JWKS_URL", " https://auth.example.org/.well-known/jwks.json ",
                "OFF_DEPLOY_CA_FILE", "/deployment/ca.pem",
                "APP_VERSION", "1.2.3",
                "GIT_COMMIT", "0123456789abcdef0123456789abcdef01234567"));

    assertThat(settings.tokenFile()).isEqualTo(Path.of("/run/secrets/health-token"));
    assertThat(settings.publicJwksUrl())
        .isEqualTo(URI.create("https://auth.example.org/.well-known/jwks.json"));
    assertThat(settings.caFile()).isEqualTo(Path.of("/deployment/ca.pem"));
    assertThat(settings.version()).isEqualTo("1.2.3");
    assertThat(settings.commit()).isEqualTo("0123456789abcdef0123456789abcdef01234567");
  }

  @Test
  void blankValuesCountAsUnset() throws Exception {
    HealthSettings settings =
        HealthSettings.of(
            Map.of(
                "HEALTH_TOKEN_FILE", " ",
                "OFF_DEPLOY_PUBLIC_JWKS_URL", "",
                "OFF_DEPLOY_CA_FILE", " ",
                "APP_VERSION", "",
                "GIT_COMMIT", " "));

    assertThat(settings).isEqualTo(HealthSettings.none());
  }

  @ParameterizedTest
  @ValueSource(strings = {"some-token-value", ""})
  void aHealthTokenVariableIsRefusedAndNamedButNotShown(String value) {
    assertThatThrownBy(() -> HealthSettings.of(Map.of("HEALTH_TOKEN", value)))
        .isInstanceOfSatisfying(
            SettingsException.class,
            e -> {
              assertThat(e.code()).isEqualTo("HEALTH_TOKEN_IN_ENVIRONMENT");
              assertThat(e.getMessage()).contains("HEALTH_TOKEN ").contains("HEALTH_TOKEN_FILE");
              if (!value.isEmpty()) {
                assertThat(e.getMessage()).doesNotContain(value);
              }
            });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://auth.example.org/.well-known/jwks.json",
        "auth.example.org/jwks.json",
        "https:///jwks.json",
        "https://user:pass@auth.example.org/jwks.json",
        "https://auth example.org/jwks.json"
      })
  void thePublicJwksUrlMustBeHttps(String value) {
    assertThatThrownBy(() -> HealthSettings.of(Map.of("OFF_DEPLOY_PUBLIC_JWKS_URL", value)))
        .isInstanceOfSatisfying(
            SettingsException.class,
            e -> {
              assertThat(e.code()).isEqualTo("SETTING_INVALID");
              assertThat(e.getMessage())
                  .contains("OFF_DEPLOY_PUBLIC_JWKS_URL")
                  .doesNotContain(value);
            });
  }

  @Test
  void theSchemeIsCaseInsensitive() throws Exception {
    assertThat(
            HealthSettings.of(Map.of("OFF_DEPLOY_PUBLIC_JWKS_URL", "HTTPS://auth.example.org/j"))
                .publicJwksUrl())
        .isNotNull();
  }
}
