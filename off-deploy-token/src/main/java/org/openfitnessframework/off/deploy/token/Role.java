package org.openfitnessframework.off.deploy.token;

import java.util.Optional;

/** The roles of the services' token contract, each belonging to one service. */
public enum Role {
  /** Submit jobs to the OFE. */
  OFE_SUBMIT("ofe:submit", Audience.OFE),
  /** Publish to the OFC. */
  OFC_PUBLISH("ofc:publish", Audience.OFC),
  /** Evaluate with the OVA. */
  OVA_EVALUATE("ova:evaluate", Audience.OVA),
  /** Administer trust policies of the OVA. */
  OVA_POLICY_ADMIN("ova:policy-admin", Audience.OVA);

  private final String id;
  private final Audience audience;

  Role(String id, Audience audience) {
    this.id = id;
    this.audience = audience;
  }

  /**
   * The name used in {@code accounts.yaml} and in tokens, e.g. {@code ofe:submit}.
   *
   * @return the name
   */
  public String id() {
    return id;
  }

  /**
   * The service this role belongs to.
   *
   * @return the audience
   */
  public Audience audience() {
    return audience;
  }

  /**
   * The role with the given name, compared exactly.
   *
   * @param id the name, e.g. {@code ofe:submit}
   * @return the role, or empty
   */
  public static Optional<Role> fromId(String id) {
    for (Role role : values()) {
      if (role.id.equals(id)) {
        return Optional.of(role);
      }
    }
    return Optional.empty();
  }
}
