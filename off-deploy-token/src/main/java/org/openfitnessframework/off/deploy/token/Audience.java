package org.openfitnessframework.off.deploy.token;

import java.util.Locale;
import java.util.Optional;

/**
 * The services a token can be issued for. Each service has its own audience, so that a token for
 * one service is refused by the others.
 */
public enum Audience {
  /** The OFF Engine (OFE). */
  OFE,
  /** The OFF Catalogue (OFC). */
  OFC,
  /** The OFF Evaluator (OVA). */
  OVA;

  /** The name used in requests and settings, e.g. {@code ofe}. */
  public String id() {
    return name().toLowerCase(Locale.ROOT);
  }

  /**
   * The audience with the given name, compared exactly.
   *
   * @param id the name as used in requests, e.g. {@code ofe}
   * @return the audience, or empty if no service has that name
   */
  public static Optional<Audience> fromId(String id) {
    for (Audience audience : values()) {
      if (audience.id().equals(id)) {
        return Optional.of(audience);
      }
    }
    return Optional.empty();
  }
}
