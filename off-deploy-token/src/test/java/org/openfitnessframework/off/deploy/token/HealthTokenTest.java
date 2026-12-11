package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.deploy.token.internal.HealthToken;

class HealthTokenTest {

  private final HealthToken token = HealthToken.of("test-health-token");

  @Test
  void acceptsOnlyTheRightBearerToken() {
    assertThat(token.accepts("Bearer test-health-token")).isTrue();
    assertThat(token.accepts("bearer test-health-token")).isTrue();
    assertThat(token.accepts("Bearer test-health-token ")).isTrue();

    assertThat(token.accepts(null)).isFalse();
    assertThat(token.accepts("")).isFalse();
    assertThat(token.accepts("Bearer ")).isFalse();
    assertThat(token.accepts("Bearer")).isFalse();
    assertThat(token.accepts("Bearer wrong")).isFalse();
    assertThat(token.accepts("Bearer test-health-token-longer")).isFalse();
    assertThat(token.accepts("Basic test-health-token")).isFalse();
    assertThat(token.accepts("test-health-token")).isFalse();
  }

  @Test
  void withoutATokenEverythingIsRefused() {
    HealthToken none = HealthToken.none();

    assertThat(none.accepts("Bearer test-health-token")).isFalse();
    assertThat(none.accepts("Bearer ")).isFalse();
    assertThat(none).hasToString("HealthToken[none]");
  }

  @Test
  void neverShowsTheToken() {
    assertThat(token.toString()).isEqualTo("HealthToken[set]").doesNotContain("test-health-token");
  }

  @Test
  void anEmptyTokenIsRefused() {
    assertThatThrownBy(() -> HealthToken.of("")).isInstanceOf(IllegalArgumentException.class);
  }
}
