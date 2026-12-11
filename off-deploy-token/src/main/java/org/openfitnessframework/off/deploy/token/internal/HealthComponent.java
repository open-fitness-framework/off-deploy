package org.openfitnessframework.off.deploy.token.internal;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * One component of {@code /health}.
 *
 * @param name the name from {@code health.components}
 * @param critical whether its failure makes {@code /readyz} fail and {@code /health} {@code down}
 * @param probe its check
 */
public record HealthComponent(String name, boolean critical, Probe probe) {

  /** Checks the values. */
  public HealthComponent {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(probe, "probe");
  }

  /** The check of a component. */
  @FunctionalInterface
  public interface Probe {
    /**
     * Checks the component once.
     *
     * @return up, or down with a fixed error text
     */
    Outcome check();
  }

  /**
   * What a probe found.
   *
   * @param error a short fixed text when down (never a path, URL, secret or exception message),
   *     null when up
   * @param detail more for the log only (a file problem, an exception type), never a secret
   */
  public record Outcome(@Nullable String error, @Nullable String detail) {

    /** The component is up. */
    public static final Outcome UP = new Outcome(null, null);

    /**
     * The component is down.
     *
     * @param error the fixed error text
     * @return the outcome
     */
    public static Outcome down(String error) {
      return new Outcome(error, null);
    }

    /**
     * The component is down, with a detail for the log.
     *
     * @param error the fixed error text
     * @param detail the detail for the log
     * @return the outcome
     */
    public static Outcome down(String error, @Nullable String detail) {
      return new Outcome(error, detail);
    }

    /**
     * Whether the component is up.
     *
     * @return true when up
     */
    public boolean up() {
      return error == null;
    }
  }
}
