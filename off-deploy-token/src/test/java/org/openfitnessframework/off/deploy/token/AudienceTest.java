package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AudienceTest {

  @Test
  void everyAudienceIsFoundByItsId() {
    for (Audience audience : Audience.values()) {
      assertThat(Audience.fromId(audience.id())).contains(audience);
    }
  }

  @Test
  void idsAreComparedExactly() {
    assertThat(Audience.fromId("OFE")).isEmpty();
    assertThat(Audience.fromId("gateway")).isEmpty();
  }
}
