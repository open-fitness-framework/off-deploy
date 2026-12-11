package org.openfitnessframework.off.deploy.token;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * One account of {@code accounts.yaml}: a machine client of the token endpoint, or a tombstone once
 * removed.
 *
 * @param id the account and client id
 * @param org the organisation, or null for the stack's organisation ({@code STACK_ORG})
 * @param roles the roles, in the order of the file
 * @param label the publisher label for the OFC, or null
 * @param removed whether the account is removed (its id is never used again)
 */
public record Account(
    String id, @Nullable String org, List<Role> roles, @Nullable String label, boolean removed) {

  /** The rule for ids and organisations: 1 to 64 characters of {@code [a-z0-9._-]}. */
  public static final Pattern ID = Pattern.compile("[a-z0-9._-]{1,64}");

  /** The longest label. */
  public static final int MAX_LABEL_LENGTH = 128;

  /** Copies the roles. */
  public Account {
    Objects.requireNonNull(id, "id");
    roles = List.copyOf(roles);
  }

  /**
   * Whether a text is a valid id or organisation.
   *
   * @param value the text
   * @return true if valid
   */
  public static boolean validId(@Nullable String value) {
    return value != null && ID.matcher(value).matches();
  }

  /**
   * The rule a label breaks, or null if it is valid.
   *
   * @param label the label
   * @param roles the account's roles
   * @return the rule broken, as a phrase completing "the label must …", or null
   */
  public static @Nullable String labelProblem(String label, List<Role> roles) {
    int length = label.codePointCount(0, label.length());
    if (length < 1 || length > MAX_LABEL_LENGTH) {
      return "be 1 to " + MAX_LABEL_LENGTH + " characters long";
    }
    if (label.codePoints().anyMatch(Character::isISOControl)) {
      return "not contain control characters";
    }
    if (!roles.contains(Role.OFC_PUBLISH)) {
      return "only be given to an account with the role " + Role.OFC_PUBLISH.id();
    }
    return null;
  }

  /**
   * The organisation the account speaks for.
   *
   * @param stackOrg the stack's organisation
   * @return {@link #org()}, or {@code stackOrg} when the account names none
   */
  public String organisation(String stackOrg) {
    String own = org;
    return own == null ? stackOrg : own;
  }

  /**
   * The account's roles for one service.
   *
   * @param audience the service
   * @return the roles, in the order of the file; empty if it has none there
   */
  public List<Role> rolesFor(Audience audience) {
    return roles.stream().filter(r -> r.audience() == audience).toList();
  }

  /**
   * The same account marked removed.
   *
   * @return the tombstone
   */
  public Account asRemoved() {
    return new Account(id, org, roles, label, true);
  }
}
