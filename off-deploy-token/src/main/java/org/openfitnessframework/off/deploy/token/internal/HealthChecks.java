package org.openfitnessframework.off.deploy.token.internal;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs the health components for {@code /readyz} and {@code /health}.
 *
 * <ul>
 *   <li>Components run in parallel on virtual threads.
 *   <li>A request waits at most {@code timeout} per component; a component that has not answered by
 *       then counts as down with {@code timeout}.
 *   <li>A result is reused for {@code cacheFor}; a probe that is still running is shared by every
 *       request instead of being started again, so concurrent requests never check the same
 *       component in parallel and a hanging component never piles up threads.
 *   <li>A change between up and down is logged once, with the fixed error and its detail.
 * </ul>
 */
public final class HealthChecks implements AutoCloseable {

  /** How long a request waits for a component. */
  public static final Duration TIMEOUT = Duration.ofSeconds(3);

  /** How long a result is reused. */
  public static final Duration CACHE = Duration.ofSeconds(2);

  /** The error of a component that did not answer in time. */
  public static final String TIMEOUT_ERROR = "timeout";

  /** The error of a component whose check failed unexpectedly. */
  public static final String CHECK_FAILED_ERROR = "check failed";

  private static final Logger LOG = LoggerFactory.getLogger(HealthChecks.class);

  private final List<HealthComponent> components;
  private final Map<String, Slot> slots = new LinkedHashMap<>();
  private final Duration timeout;
  private final long cacheNanos;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

  /**
   * The result of one component.
   *
   * @param critical whether the component is critical
   * @param up whether it is up
   * @param latencyMs how long its check took, or the timeout
   * @param error the fixed error text when down
   */
  public record Check(boolean critical, boolean up, long latencyMs, @Nullable String error) {}

  /**
   * The overall result.
   *
   * @param checks one entry per component asked, in the order of the components
   */
  public record Report(Map<String, Check> checks) {

    /** Keeps the order. */
    public Report {
      checks = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(checks));
    }

    /**
     * {@code down} when a critical component is down, {@code degraded} when only a non-critical one
     * is, otherwise {@code up}.
     *
     * @return the status
     */
    public String status() {
      boolean degraded = false;
      for (Check check : checks.values()) {
        if (!check.up()) {
          if (check.critical()) {
            return "down";
          }
          degraded = true;
        }
      }
      return degraded ? "degraded" : "up";
    }
  }

  /** The state of one component; guarded by {@code lock}, never held while logging or waiting. */
  private static final class Slot {
    final ReentrantLock lock = new ReentrantLock();
    @Nullable CompletableFuture<Check> running;
    @Nullable Check last;
    long lastAt;
    @Nullable Boolean wasUp;
  }

  /**
   * The checks with {@link #TIMEOUT} and {@link #CACHE}.
   *
   * @param components the components, in the order of {@code health.components}
   */
  public HealthChecks(List<HealthComponent> components) {
    this(components, TIMEOUT, CACHE);
  }

  /**
   * The checks with another timeout and cache duration.
   *
   * @param components the components, in the order of {@code health.components}
   * @param timeout how long a request waits for a component
   * @param cacheFor how long a result is reused
   */
  public HealthChecks(List<HealthComponent> components, Duration timeout, Duration cacheFor) {
    this.components = List.copyOf(components);
    this.timeout = timeout;
    this.cacheNanos = cacheFor.toNanos();
    for (HealthComponent component : this.components) {
      if (slots.put(component.name(), new Slot()) != null) {
        throw new IllegalArgumentException("component " + component.name() + " is listed twice");
      }
    }
  }

  /**
   * Checks the components.
   *
   * @param criticalOnly true for {@code /readyz}: only the critical components
   * @return the report, after at most about the timeout
   */
  public Report run(boolean criticalOnly) {
    Map<String, CompletableFuture<Check>> futures = new LinkedHashMap<>();
    for (HealthComponent component : components) {
      if (!criticalOnly || component.critical()) {
        futures.put(component.name(), future(component));
      }
    }
    Map<String, Check> checks = new LinkedHashMap<>();
    futures.forEach((name, future) -> checks.put(name, future.join()));
    return new Report(checks);
  }

  private CompletableFuture<Check> future(HealthComponent component) {
    Slot slot = slots.get(component.name());
    if (slot == null) {
      throw new IllegalStateException("unknown component " + component.name());
    }
    CompletableFuture<Check> running;
    boolean start = false;
    slot.lock.lock();
    try {
      Check last = slot.last;
      if (last != null && System.nanoTime() - slot.lastAt < cacheNanos) {
        return CompletableFuture.completedFuture(last);
      }
      running = slot.running;
      if (running == null) {
        running = new CompletableFuture<>();
        slot.running = running;
        start = true;
      }
    } finally {
      slot.lock.unlock();
    }
    if (start) {
      CompletableFuture<Check> promise = running;
      try {
        executor.execute(() -> promise.complete(probe(component, slot)));
      } catch (RejectedExecutionException e) {
        // closed: the request gets the timeout result
      }
    }
    return running
        .copy()
        .completeOnTimeout(
            new Check(component.critical(), false, timeout.toMillis(), TIMEOUT_ERROR),
            timeout.toNanos(),
            TimeUnit.NANOSECONDS);
  }

  private Check probe(HealthComponent component, Slot slot) {
    long start = System.nanoTime();
    HealthComponent.Outcome outcome;
    try {
      outcome = component.probe().check();
    } catch (RuntimeException e) {
      outcome = HealthComponent.Outcome.down(CHECK_FAILED_ERROR, e.getClass().getSimpleName());
    }
    long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    Check check = new Check(component.critical(), outcome.up(), latencyMs, outcome.error());
    Boolean before;
    slot.lock.lock();
    try {
      before = slot.wasUp;
      slot.wasUp = outcome.up();
      slot.last = check;
      slot.lastAt = System.nanoTime();
      slot.running = null;
    } finally {
      slot.lock.unlock();
    }
    if (!outcome.up() && !Boolean.FALSE.equals(before)) {
      String detail = outcome.detail();
      LOG.warn(
          "health component {} is down: {}{}",
          component.name(),
          outcome.error(),
          detail == null ? "" : " (" + detail + ")");
    } else if (outcome.up() && Boolean.FALSE.equals(before)) {
      LOG.info("health component {} is up again", component.name());
    }
    return check;
  }

  /** Stops running probes. */
  @Override
  public void close() {
    executor.shutdownNow();
  }
}
