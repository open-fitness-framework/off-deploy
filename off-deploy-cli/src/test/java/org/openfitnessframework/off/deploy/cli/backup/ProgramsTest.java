package org.openfitnessframework.off.deploy.cli.backup;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Running programs: output, errors, time limits and pipes. */
class ProgramsTest {

  private static final Duration LONG = Duration.ofSeconds(60);

  private final Programs programs = Programs.system();
  private final List<String> errors = new ArrayList<>();

  private static List<String> sh(String script) {
    return List.of("sh", "-c", script);
  }

  @Test
  void collectsOutputErrorsAndTheExitCode() {
    Programs.Result result =
        programs.run(
            sh("echo $A; echo no >&2"),
            Map.of("A", "yes"),
            LONG,
            line -> {
              errors.add(line);
              return false;
            });
    assertThat(result).isEqualTo(new Programs.Result(0, "yes\n"));
    assertThat(errors).containsExactly("no");
    assertThat(programs.run(sh("exit 7"), Map.of(), LONG, line -> false).exitCode()).isEqualTo(7);
  }

  /** restic names the snapshot it wrote also when it ends with 3 (PROJ-10, EC-3). */
  @Test
  void theOutputOfAFailedProgramIsKept() {
    assertThat(programs.run(sh("echo summary; exit 3"), Map.of(), LONG, line -> false))
        .isEqualTo(new Programs.Result(3, "summary\n"));
  }

  @Test
  void stopsAfterTheTimeLimitOrWhenALineSaysSo() {
    assertThat(
            programs
                .run(sh("exec sleep 60"), Map.of(), Duration.ofMillis(200), l -> false)
                .exitCode())
        .isEqualTo(Programs.NOT_RUN);
    long start = System.nanoTime();
    Programs.Result stopped =
        programs.run(sh("echo stop >&2; exec sleep 60"), Map.of(), LONG, "stop"::equals);
    assertThat(stopped.exitCode()).isNotZero();
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(30));
  }

  @Test
  void aProgramThatDoesNotExistFails() {
    Programs.Result result =
        programs.run(
            List.of("off-deploy-no-such-program"),
            Map.of(),
            LONG,
            line -> {
              errors.add(line);
              return false;
            });
    assertThat(result.exitCode()).isNotZero();
    assertThat(errors).containsExactly("off-deploy-no-such-program cannot be run");
  }

  @Test
  void aPipeFailsWhenEitherProgramFails() {
    assertThat(programs.pipe(sh("echo in"), sh("cat; echo end"), Map.of(), LONG, l -> false))
        .isEqualTo(new Programs.Result(0, "in\nend\n"));
    assertThat(
            programs.pipe(sh("echo in; exit 3"), sh("cat"), Map.of(), LONG, l -> false).exitCode())
        .isEqualTo(3);
    assertThat(
            programs.pipe(sh("echo in"), sh("cat; exit 4"), Map.of(), LONG, l -> false).exitCode())
        .isEqualTo(4);
  }
}
