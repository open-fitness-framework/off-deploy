package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TokenSettingsTest {

  private static Map<String, String> valid() {
    Map<String, String> environment = new HashMap<>();
    environment.put("OFF_DEPLOY_ISSUER", "https://auth.example.org/");
    environment.put("OFF_DEPLOY_AUDIENCE_OFE", "https://ofe.example.org/");
    environment.put("OFF_DEPLOY_AUDIENCE_OFC", "https://ofc.example.org/");
    environment.put("OFF_DEPLOY_AUDIENCE_OVA", " https://ova.example.org/ ");
    environment.put("OFF_DEPLOY_STACK_ORG", "example.org");
    return environment;
  }

  @Test
  void readsEverySetting() throws Exception {
    TokenSettings settings = TokenSettings.of(valid());

    assertThat(settings.issuer()).isEqualTo("https://auth.example.org/");
    assertThat(settings.audience(Audience.OVA)).isEqualTo("https://ova.example.org/");
    assertThat(settings.stackOrg()).isEqualTo("example.org");
  }

  // AC-14

  @Test
  void missingOrInvalidSettingsAreNamed() {
    for (String name :
        List.of(
            "OFF_DEPLOY_ISSUER",
            "OFF_DEPLOY_AUDIENCE_OFE",
            "OFF_DEPLOY_AUDIENCE_OFC",
            "OFF_DEPLOY_AUDIENCE_OVA",
            "OFF_DEPLOY_STACK_ORG")) {
      Map<String, String> missing = valid();
      missing.remove(name);
      assertThatThrownBy(() -> TokenSettings.of(missing))
          .isInstanceOfSatisfying(
              SettingsException.class, e -> assertThat(e.code()).isEqualTo("SETTING_MISSING"))
          .hasMessageStartingWith(name + " is not set");
      Map<String, String> blank = valid();
      blank.put(name, " ");
      assertThatThrownBy(() -> TokenSettings.of(blank)).hasMessageStartingWith(name);
    }
    for (String value :
        List.of(
            "http://auth.example.org/",
            "https://auth.example.org",
            "https://user@auth.example.org/",
            "https://auth.example.org/?a=1",
            "https://auth.example.org/#x",
            "https:///",
            "https://exa mple.org/",
            "auth.example.org/")) {
      Map<String, String> invalid = valid();
      invalid.put("OFF_DEPLOY_AUDIENCE_OFC", value);
      assertThatThrownBy(() -> TokenSettings.of(invalid), value)
          .isInstanceOfSatisfying(
              SettingsException.class, e -> assertThat(e.code()).isEqualTo("SETTING_INVALID"))
          .hasMessageStartingWith("OFF_DEPLOY_AUDIENCE_OFC must be an https URL ending in /");
    }
    Map<String, String> org = valid();
    org.put("OFF_DEPLOY_STACK_ORG", "Example Org");
    assertThatThrownBy(() -> TokenSettings.of(org))
        .hasMessageStartingWith("OFF_DEPLOY_STACK_ORG must be");
  }

  @Test
  void everyServiceNeedsAnAudience() {
    assertThatThrownBy(
            () -> new TokenSettings("https://a/", Map.of(Audience.OFE, "https://o/"), "local"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(TokenSettings.audienceVariable(Audience.OFE)).isEqualTo("OFF_DEPLOY_AUDIENCE_OFE");
    assertThat(Role.fromId("nope")).isEmpty();
  }
}
