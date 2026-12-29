package org.openfitnessframework.off.deploy.cli.folder;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** PROJ-13, AC-11. */
class GuideTest {

  @ParameterizedTest
  @CsvSource({
    "1.2.3, v1.2.3",
    "0.1.0-rc.1, v0.1.0-rc.1",
    "0.1.0-SNAPSHOT, main",
    "0.0.0, main",
    "main, main",
    "'', main"
  })
  void theAddressIsThatOfTheInstalledRelease(String version, String ref) {
    assertThat(Guide.of(Map.of("APP_VERSION", version)).address(Guide.Page.GO_LIVE))
        .isEqualTo(
            "https://github.com/open-fitness-framework/off-deploy/blob/"
                + ref
                + "/docs/guide/go-live.md");
  }
}
