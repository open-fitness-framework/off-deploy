package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.deploy.token.internal.HealthChecks;
import org.openfitnessframework.off.deploy.token.internal.HealthChecks.Report;
import org.openfitnessframework.off.deploy.token.internal.HealthComponent;
import org.openfitnessframework.off.deploy.token.internal.HealthComponent.Outcome;

class HealthChecksTest {

  private static final Duration LONG = Duration.ofHours(1);

  private static HealthComponent up(String name, boolean critical) {
    return new HealthComponent(name, critical, () -> Outcome.UP);
  }

  private static HealthComponent down(String name, boolean critical) {
    return new HealthComponent(name, critical, () -> Outcome.down("broken"));
  }

  private static HealthChecks.Check check(Report report, String name) {
    return java.util.Objects.requireNonNull(report.checks().get(name), name);
  }

  private static Report run(boolean criticalOnly, HealthComponent... components) {
    try (HealthChecks checks = new HealthChecks(List.of(components))) {
      return checks.run(criticalOnly);
    }
  }

  @Test
  void allUpIsUp() {
    Report report = run(false, up("a", true), up("b", false));

    assertThat(report.status()).isEqualTo("up");
    assertThat(report.checks()).containsOnlyKeys("a", "b");
    assertThat(check(report, "a").up()).isTrue();
    assertThat(check(report, "a").critical()).isTrue();
    assertThat(check(report, "a").error()).isNull();
    assertThat(check(report, "a").latencyMs()).isNotNegative();
  }

  @Test
  void onlyANonCriticalComponentDownIsDegraded() {
    Report report = run(false, up("a", true), down("b", false));

    assertThat(report.status()).isEqualTo("degraded");
    assertThat(check(report, "b").error()).isEqualTo("broken");
    assertThat(check(report, "b").critical()).isFalse();
  }

  @Test
  void aCriticalComponentDownIsDown() {
    assertThat(run(false, down("a", true), down("b", false)).status()).isEqualTo("down");
    assertThat(run(false, down("b", false), down("a", true)).status()).isEqualTo("down");
  }

  @Test
  void criticalOnlyLeavesTheOthersOut() {
    Report report = run(true, up("a", true), down("b", false), up("c", true));

    assertThat(report.checks().keySet()).containsExactly("a", "c");
    assertThat(report.status()).isEqualTo("up");
  }

  @Test
  void keepsTheOrderOfTheComponents() {
    Report report = run(false, up("z", true), up("a", true), up("m", false));

    assertThat(report.checks().keySet()).containsExactly("z", "a", "m");
  }

  @Test
  void anUnexpectedFailureIsCheckFailed() {
    HealthComponent failing =
        new HealthComponent(
            "a",
            true,
            () -> {
              throw new IllegalStateException("secret detail");
            });

    Report report = run(false, failing);

    assertThat(check(report, "a").error()).isEqualTo("check failed");
    assertThat(report.status()).isEqualTo("down");
  }

  @Test
  void aComponentThatDoesNotAnswerTimesOut() {
    CountDownLatch never = new CountDownLatch(1);
    HealthComponent hanging =
        new HealthComponent(
            "slow",
            false,
            () -> {
              try {
                never.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return Outcome.UP;
            });

    try (HealthChecks checks =
        new HealthChecks(List.of(up("a", true), hanging), Duration.ofMillis(200), LONG)) {
      Report report = checks.run(false);

      HealthChecks.Check slow = check(report, "slow");
      assertThat(slow.up()).isFalse();
      assertThat(slow.error()).isEqualTo("timeout");
      assertThat(slow.latencyMs()).isEqualTo(200);
      assertThat(report.status()).isEqualTo("degraded");
    }
  }

  @Test
  void resultsAreReusedWhileFresh() {
    AtomicInteger calls = new AtomicInteger();
    HealthComponent counted =
        new HealthComponent(
            "a",
            true,
            () -> {
              calls.incrementAndGet();
              return Outcome.UP;
            });

    try (HealthChecks checks = new HealthChecks(List.of(counted), Duration.ofSeconds(3), LONG)) {
      checks.run(false);
      checks.run(true);
      checks.run(false);
    }
    assertThat(calls).hasValue(1);

    try (HealthChecks checks =
        new HealthChecks(List.of(counted), Duration.ofSeconds(3), Duration.ZERO)) {
      checks.run(false);
      checks.run(false);
    }
    assertThat(calls).hasValue(3);
  }

  @Test
  void concurrentRequestsShareOneRunningCheck() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch started = new CountDownLatch(1);
    HealthComponent slow =
        new HealthComponent(
            "a",
            true,
            () -> {
              calls.incrementAndGet();
              started.countDown();
              try {
                release.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return Outcome.UP;
            });

    try (HealthChecks checks =
        new HealthChecks(List.of(slow), Duration.ofSeconds(10), Duration.ZERO)) {
      List<CompletableFuture<Report>> requests =
          java.util.stream.IntStream.range(0, 20)
              .mapToObj(i -> CompletableFuture.supplyAsync(() -> checks.run(false)))
              .toList();
      started.await();
      Thread.sleep(100);
      release.countDown();
      for (CompletableFuture<Report> request : requests) {
        assertThat(request.get().status()).isEqualTo("up");
      }
    }
    assertThat(calls).hasValue(1);
  }

  @Test
  void aHangingCheckIsNotStartedAgain() {
    AtomicInteger calls = new AtomicInteger();
    CountDownLatch never = new CountDownLatch(1);
    HealthComponent hanging =
        new HealthComponent(
            "a",
            true,
            () -> {
              calls.incrementAndGet();
              try {
                never.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return Outcome.UP;
            });

    try (HealthChecks checks =
        new HealthChecks(List.of(hanging), Duration.ofMillis(50), Duration.ZERO)) {
      assertThat(check(checks.run(false), "a").error()).isEqualTo("timeout");
      assertThat(check(checks.run(false), "a").error()).isEqualTo("timeout");
    }
    assertThat(calls).hasValue(1);
  }

  @Test
  void aChangeIsLoggedOnceWithItsDetail() {
    AtomicReference<Outcome> next = new AtomicReference<>(Outcome.down("broken", "file x"));
    HealthComponent flapping = new HealthComponent("a", true, next::get);

    try (LogCapture log = new LogCapture();
        HealthChecks checks =
            new HealthChecks(List.of(flapping), Duration.ofSeconds(3), Duration.ZERO)) {
      checks.run(false);
      checks.run(false);
      next.set(Outcome.UP);
      checks.run(false);
      checks.run(false);
      next.set(Outcome.down("broken"));
      checks.run(false);

      String text = log.text();
      assertThat(text.split("health component a is down", -1)).hasSize(3);
      assertThat(text).contains("is down: broken (file x)");
      assertThat(text.split("health component a is up again", -1)).hasSize(2);
    }
  }

  @Test
  void aComponentIsListedOnce() {
    assertThatThrownBy(() -> new HealthChecks(List.of(up("a", true), up("a", false))))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
