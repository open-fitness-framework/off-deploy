package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TokenServerSettingsTest {

  private static final Path FOLDER = Path.of("/deployment");

  @Test
  void filesDefaultToTheDeploymentFolder() {
    TokenServerSettings settings = TokenServerSettings.of(Map.of(), FOLDER);

    assertThat(settings.port()).isEqualTo(8080);
    assertThat(settings.keysFile()).isEqualTo(Path.of("/deployment/secrets/token-keys"));
    assertThat(settings.accountsFile()).isEqualTo(Path.of("/deployment/accounts.yaml"));
  }

  @Test
  void environmentNamesOtherFiles() {
    TokenServerSettings settings =
        TokenServerSettings.of(
            Map.of(
                "OFF_DEPLOY_TOKEN_KEYS_FILE", "/run/keys",
                "OFF_DEPLOY_ACCOUNTS_FILE", "/etc/accounts.yaml"),
            FOLDER);

    assertThat(settings.keysFile()).isEqualTo(Path.of("/run/keys"));
    assertThat(settings.accountsFile()).isEqualTo(Path.of("/etc/accounts.yaml"));
  }

  @Test
  void blankValuesFallBackToTheDefaults() {
    TokenServerSettings settings =
        TokenServerSettings.of(Map.of("OFF_DEPLOY_TOKEN_KEYS_FILE", " "), FOLDER);

    assertThat(settings.keysFile()).isEqualTo(Path.of("/deployment/secrets/token-keys"));
  }

  @Test
  void portIsChecked() {
    TokenServerSettings settings = TokenServerSettings.of(Map.of(), FOLDER);

    assertThat(settings.withPort(0).port()).isZero();
    assertThatThrownBy(() -> settings.withPort(-1)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> settings.withPort(65_536))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
