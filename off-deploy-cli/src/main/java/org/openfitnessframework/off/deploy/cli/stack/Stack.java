package org.openfitnessframework.off.deploy.cli.stack;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.CoreRegistration;
import org.openfitnessframework.off.deploy.cli.folder.DockerHost;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.FolderTools;
import org.openfitnessframework.off.deploy.cli.folder.Guide;
import org.openfitnessframework.off.deploy.cli.folder.OfeRegistration;
import org.openfitnessframework.off.deploy.cli.folder.ProcessRunner;
import org.openfitnessframework.off.deploy.cli.folder.StackRegistration;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs the stack of one deployment folder with {@code docker compose}: up, down, logs, status, the
 * internal CA's root certificate and the generated configuration.
 */
public final class Stack {

  /** The services with {@code /readyz} and {@code /health} on port 8080, and their health token. */
  public static final Map<String, String> SERVICES = services();

  /** The services {@code logs} accepts. */
  public static final List<String> LOG_SERVICES =
      List.of(
          "proxy",
          "postgres",
          "ofe",
          "runner",
          "token-refresh",
          "ofc",
          "ova",
          "token-server",
          "backup");

  /** The services whose container's health counts for readiness, without an HTTP probe. */
  static final List<String> CONTAINERS = List.of("proxy", "postgres", "runner", "token-refresh");

  /** Checks or prepares something right before the services start; returns an error or null. */
  @FunctionalInterface
  public interface BeforeStart {
    /**
     * Runs before {@code docker compose up}.
     *
     * @param environment the folder's environment
     * @return the error that stops {@code up}, or null to go on
     */
    @Nullable Finding run(StackEnvironment environment);
  }

  /** Finishes a start; returns an error or null. */
  @FunctionalInterface
  public interface AfterReady {
    /**
     * Runs when every service is ready.
     *
     * @return the error {@code up} ends with, or null
     */
    @Nullable Finding run();
  }

  /** Where the proxy keeps its internal CA's root certificate. */
  static final String ROOT_CERTIFICATE = "/data/caddy/pki/authorities/local/root.crt";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Duration SHORT = Duration.ofSeconds(60);
  private static final Duration LONG = Duration.ofMinutes(30);
  private static final Duration PROBE = Duration.ofSeconds(3);
  private static final Duration HEALTH = Duration.ofSeconds(8);
  private static final long POLL_MILLIS = 2000;
  private static final int LOG_LINES = 20;
  private static final java.util.regex.Pattern ERROR_CODE =
      java.util.regex.Pattern.compile("\\b[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+\\b");
  private static final java.util.regex.Pattern SETTING_NAME =
      java.util.regex.Pattern.compile("(?:OFE|OFC|OVA|JAVA|HEALTH_TOKEN)_");

  /** Turns the error an upgrade ends with into its own (PROJ-11, AC-12). */
  @FunctionalInterface
  public interface Failures {
    /**
     * Describes an error.
     *
     * @param finding the error
     * @return the error to report
     */
    Finding describe(Finding finding);
  }

  private StackEnvironment environment;
  private BeforeStart beforeSteps = unchanged -> null;
  private @Nullable Failures failures;
  private final StackTools tools;
  private final FolderTools folderTools;
  private final Path workDir;
  private final PrintWriter out;
  private final PrintWriter err;
  private final Clock clock;

  /**
   * Creates the stack of one folder.
   *
   * @param environment the folder's environment
   * @param tools Docker, the probe and standard input
   * @param folderTools the Docker Engine as {@code check} sees it (the CLI's own image)
   * @param workDir the CLI's working folder with the bundle files
   * @param out results
   * @param err progress and problems
   * @param clock the clock for {@code --timeout}
   */
  public Stack(
      StackEnvironment environment,
      StackTools tools,
      FolderTools folderTools,
      Path workDir,
      PrintWriter out,
      PrintWriter err,
      Clock clock) {
    this.environment = environment;
    this.tools = tools;
    this.folderTools = folderTools;
    this.workDir = workDir;
    this.out = out;
    this.err = err;
    this.clock = clock;
  }

  private static Map<String, String> services() {
    Map<String, String> services = new LinkedHashMap<>();
    services.put("ofe", OfeRegistration.HEALTH_TOKEN);
    services.put("ofc", StackRegistration.OFC_HEALTH_TOKEN);
    services.put("ova", StackRegistration.OVA_HEALTH_TOKEN);
    services.put("token-server", CoreRegistration.HEALTH_TOKEN);
    return java.util.Collections.unmodifiableMap(services);
  }

  /**
   * Writes the bundle files and the operator details into the working folder.
   *
   * @param environment the folder's environment
   * @param workDir the working folder
   * @throws IOException if they cannot be written
   */
  public static void writeBundle(StackEnvironment environment, Path workDir) throws IOException {
    for (String file : StackEnvironment.BUNDLE) {
      try (InputStream in = Stack.class.getResourceAsStream("/bundle/" + file)) {
        if (in == null) {
          throw new IOException("the bundle file " + file + " is missing from the release");
        }
        Files.write(workDir.resolve(file), in.readAllBytes());
      }
    }
    Files.writeString(workDir.resolve("empty.env"), "", StandardCharsets.UTF_8);
    Files.writeString(
        workDir.resolve(StackEnvironment.OPERATOR_ENV),
        environment.operatorDetails(),
        StandardCharsets.UTF_8);
  }

  /**
   * The {@code docker compose} command line for this folder.
   *
   * @param arguments the Compose command and its arguments
   * @return the command line
   */
  public List<String> compose(String... arguments) {
    List<String> command = new ArrayList<>();
    command.add("docker");
    command.add("compose");
    command.add("--project-name");
    command.add(environment.project());
    command.add("--project-directory");
    command.add(environment.folder().toString());
    command.add("--env-file");
    command.add(workDir.resolve("empty.env").toString());
    for (String file : environment.files()) {
      command.add("-f");
      command.add(workDir.resolve(file).toString());
    }
    Path override = environment.folder().resolve("compose.override.yml");
    if (Files.isRegularFile(override)) {
      command.add("-f");
      command.add(override.toString());
    }
    command.addAll(List.of(arguments));
    return command;
  }

  private ProcessRunner.Result run(Duration timeout, String... arguments) {
    return tools.commands().run(compose(arguments), environment.variables(), timeout);
  }

  /**
   * Runs a Compose command for this folder and collects its output.
   *
   * @param timeout how long it may run
   * @param arguments the Compose command and its arguments
   * @return the outcome
   */
  public ProcessRunner.Result compose(Duration timeout, String... arguments) {
    return run(timeout, arguments);
  }

  private ProcessRunner.Result docker(Duration timeout, String... arguments) {
    List<String> command = new ArrayList<>();
    command.add("docker");
    command.addAll(List.of(arguments));
    return tools.commands().run(command, Map.of(), timeout);
  }

  private int fail(Finding finding) {
    Finding described = described(finding);
    err.println(described.line() + ".");
    err.flush();
    return described.exitCode();
  }

  /**
   * An error as {@link #upgrading} describes it.
   *
   * @param finding the error or warning
   * @return the error to report
   */
  public Finding described(Finding finding) {
    return failures == null || finding.level() != Finding.Level.ERROR
        ? finding
        : failures.describe(finding);
  }

  /**
   * Runs something right before {@link #up} changes data for the first time, when the images are
   * there and the ports are free.
   *
   * @param work the work; its error stops {@code up}
   */
  public void beforeSteps(BeforeStart work) {
    this.beforeSteps = work;
  }

  /**
   * From now on this start belongs to an upgrade: errors are described by {@code describe}, and the
   * container of a failed step is kept for {@code docker logs}.
   *
   * @param describe describes the errors
   */
  public void upgrading(Failures describe) {
    this.failures = describe;
  }

  /** The container of a step during an upgrade. */
  private String stepContainer(String step) {
    return environment.project() + "-" + step;
  }

  private ProcessRunner.Result step(String step) {
    if (failures == null) {
      return run(LONG, "run", "--rm", "-T", step);
    }
    String container = stepContainer(step);
    docker(SHORT, "rm", "--force", container); // of an earlier attempt
    ProcessRunner.Result result = run(LONG, "run", "-T", "--name", container, step);
    if (result.exitCode() == 0) {
      docker(SHORT, "rm", "--force", container);
    }
    return result;
  }

  private static Finding notReady(String code, String message) {
    return new Finding(Finding.Level.ERROR, code, message, 1, false);
  }

  static String lastLines(String text, int count) {
    String[] lines = text.strip().split("\n", -1);
    int from = Math.max(0, lines.length - count);
    return String.join("\n", java.util.Arrays.asList(lines).subList(from, lines.length));
  }

  static String firstLine(String text) {
    String stripped = text.strip();
    int end = stripped.indexOf('\n');
    return end < 0 ? stripped : stripped.substring(0, end).strip();
  }

  // up

  /**
   * Pulls, migrates, starts and waits for readiness. {@code check} has run before.
   *
   * @param timeout how long to wait for readiness
   * @return the exit code
   */
  public int up(Duration timeout) {
    return up(timeout, environment -> null);
  }

  /**
   * Pulls, migrates, starts and waits for readiness. {@code check} has run before.
   *
   * @param timeout how long to wait for readiness
   * @param beforeStart runs right before the services start (e.g. records the OFE's issuer)
   * @return the exit code
   */
  public int up(Duration timeout, BeforeStart beforeStart) {
    return up(timeout, beforeStart, () -> null, "");
  }

  /**
   * Pulls, migrates, starts, waits for readiness and finishes. {@code check} has run before.
   *
   * @param timeout how long to wait for readiness
   * @param beforeStart runs right before the services start (e.g. records the OFE's issuer)
   * @param afterReady runs when every service is ready (e.g. publishes check packs)
   * @param change what this start applies besides the settings, for the message when a service does
   *     not become ready; empty for nothing
   * @return the exit code
   */
  public int up(Duration timeout, BeforeStart beforeStart, AfterReady afterReady, String change) {
    Instant start = clock.instant();
    Finding obstacle = prepare();
    if (obstacle == null) {
      obstacle = beforeSteps.run(environment);
    }
    if (obstacle != null) {
      return fail(obstacle);
    }
    for (String step : List.of("ofc-blobs-init", "ofe-init", "ofc-migrate", "ova-migrate")) {
      err.println("Running " + step + "…");
      err.flush();
      ProcessRunner.Result result = step(step);
      if (result.exitCode() != 0) {
        return stepFailed(step, result);
      }
    }
    if (environment.local()) {
      Finding exported = exportCa();
      if (exported != null) {
        return fail(exported);
      }
    }
    Finding revision = ofeRevision();
    if (revision != null) {
      return fail(revision);
    }
    Finding refused = beforeStart.run(environment);
    if (refused != null) {
      return fail(refused);
    }
    err.println("Starting the stack…");
    err.flush();
    // Compose waits here for the services others depend on, without an end while one restarts
    boolean limited = !change.isEmpty() || failures != null;
    ProcessRunner.Result started =
        run(limited ? atLeastAMinute(timeout) : LONG, "up", "--detach", "--remove-orphans");
    if (started.exitCode() != 0 && !(started.exitCode() == -1 && limited)) {
      err.println(lastLines(started.err() + "\n" + started.out(), LOG_LINES));
      return fail(
          notReady(
              "STACK_NOT_STARTED",
              "docker compose up failed (the lines above). "
                  + notHealthy()
                  + (change.isEmpty() ? "" : change + ". ")
                  + "Fix the cause and run off-deploy up again"));
    }
    Finding joined = joinNetwork();
    if (joined != null) {
      return fail(joined);
    }
    Instant deadline = start.plus(timeout);
    List<String> waiting = notReady();
    while (!waiting.isEmpty()) {
      if (!clock.instant().isBefore(deadline)) {
        return fail(
            notReady(
                "NOT_READY",
                String.join(", ", waiting)
                    + (waiting.size() == 1 ? " is" : " are")
                    + " not ready after "
                    + describe(timeout)
                    + (change.isEmpty() ? "" : lastCodes(waiting) + ". " + change)
                    + ". See off-deploy status and off-deploy logs "
                    + waiting.get(0)));
      }
      try {
        tools.sleeper().sleep(POLL_MILLIS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return fail(notReady("NOT_READY", "interrupted while waiting for the stack"));
      }
      waiting = notReady();
    }
    Finding unfinished = afterReady.run();
    if (unfinished != null) {
      return fail(unfinished);
    }
    out.println("The stack is ready.");
    out.println(String.format("%-14s %s", "Engine", environment.url("ofe")));
    out.println(String.format("%-14s %s", "Catalogue", environment.url("ofc")));
    out.println(String.format("%-14s %s", "Evaluator", environment.url("ova")));
    out.println(String.format("%-14s %stoken", "Token endpoint", environment.url("auth")));
    out.println(String.format("%-14s %s.well-known/jwks.json", "JWKS", environment.url("auth")));
    if (environment.local()) {
      out.println(
          "Local mode: reports of this stack are for trying OFF out only, because their issuer "
              + environment.url("ofe")
              + " cannot be reached from other machines.");
      out.println(
          "Local mode: trust the certificates with off-deploy ca, see "
              + folderTools.guide().address(Guide.Page.SETTINGS));
    }
    out.flush();
    return 0;
  }

  /**
   * Checks the ports and pulls the images that are missing; the running stack does not change.
   *
   * @return the error, or null
   */
  public @Nullable Finding prepare() {
    Finding ports = portsInUse();
    if (ports != null) {
      return ports;
    }
    err.println("Pulling the images that are missing…");
    err.flush();
    ProcessRunner.Result pulled = run(LONG, "pull", "--quiet", "--policy", "missing");
    if (pulled.exitCode() == 0) {
      return null;
    }
    String output = pulled.err() + "\n" + pulled.out();
    String full = output.lines().filter(l -> l.contains("no space left")).findFirst().orElse(null);
    if (full != null) {
      return Finding.unreachable(
          "DISK_FULL",
          "the stack's images cannot be pulled, because Docker's disk is full ("
              + full.strip()
              + "). Free some space, then run off-deploy up again");
    }
    return Finding.unreachable(
        "REGISTRY_UNREACHABLE",
        "the stack's images cannot be pulled ("
            + firstLine(output)
            + "). Check the network and the registry, then run off-deploy up again");
  }

  /**
   * Local mode: starts the proxy and copies its internal root certificate into the volume caddy-ca
   * before the services start, because the OFE, the OFC and the OVA refuse to start without it.
   */
  private @Nullable Finding exportCa() {
    err.println("Starting the proxy and exporting its internal root certificate…");
    err.flush();
    ProcessRunner.Result proxy = run(LONG, "up", "--detach", "proxy");
    if (proxy.exitCode() != 0) {
      err.println(lastLines(proxy.err() + "\n" + proxy.out(), LOG_LINES));
      return notReady(
          "STACK_NOT_STARTED",
          "the proxy did not start (the lines above). Fix the cause and run off-deploy up again");
    }
    ProcessRunner.Result exported = run(Duration.ofMinutes(3), "run", "--rm", "-T", "ca-export");
    if (exported.exitCode() != 0) {
      return notReady(
          "CA_NOT_EXPORTED",
          "the proxy's internal root certificate could not be copied for the services"
              + " ("
              + firstLine(exported.err())
              + "), so they were not started. See off-deploy logs proxy and run off-deploy up"
              + " again");
    }
    return null;
  }

  /**
   * One revision of the services ofe and runner from Compose's hashes of both, put on both as a
   * label, so that a change of either recreates both (AC-7).
   */
  private @Nullable Finding ofeRevision() {
    ProcessRunner.Result hashes = run(SHORT, "config", "--hash", "ofe,runner");
    if (hashes.exitCode() != 0 || hashes.out().isBlank()) {
      return Finding.error(
          "CONFIG_INVALID",
          "the configuration of ofe and runner cannot be generated ("
              + firstLine(hashes.err())
              + "). Run off-deploy check and fix what it reports");
    }
    environment = environment.with(StackEnvironment.OFE_REVISION, revision(hashes.out()));
    return null;
  }

  /** The SHA-256 of Compose's hash lines, sorted, as 16 hex digits. */
  static String revision(String hashLines) {
    List<String> lines = new ArrayList<>();
    for (String line : hashLines.strip().split("\n", -1)) {
      if (!line.isBlank()) {
        lines.add(line.strip());
      }
    }
    java.util.Collections.sort(lines);
    try {
      byte[] digest =
          java.security.MessageDigest.getInstance("SHA-256")
              .digest(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
      return java.util.HexFormat.of().formatHex(digest, 0, 8);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  /** Names the services that did not start, with the command that shows why. */
  private String notHealthy() {
    List<String> broken = new ArrayList<>();
    states()
        .forEach((service, state) -> {
          if (LOG_SERVICES.contains(service)
              && (state.failed() || state.health().equals("unhealthy"))) {
            broken.add(service);
          }
        });
    return broken.isEmpty()
        ? ""
        : String.join(", ", broken)
            + (broken.size() == 1 ? " is" : " are")
            + " not healthy. See off-deploy logs "
            + broken.get(0)
            + ". ";
  }

  private static String describe(Duration timeout) {
    long seconds = timeout.toSeconds();
    return seconds % 60 == 0 ? seconds / 60 + " min" : seconds + " s";
  }

  private int stepFailed(String step, ProcessRunner.Result result) {
    Map<String, ServiceState> states = states();
    ServiceState postgres = states.get("postgres");
    if (!step.equals("ofc-blobs-init") && (postgres == null || !postgres.healthy())) {
      ProcessRunner.Result logs = run(SHORT, "logs", "--no-color", "--tail", "20", "postgres");
      err.println(lastLines(logs.out() + "\n" + logs.err(), LOG_LINES));
      return fail(
          notReady(
              "DATABASE_NOT_READY",
              "PostgreSQL did not become ready, so "
                  + step
                  + " did not run and nothing was started (its last log lines are above; a volume"
                  + " made by another PostgreSQL major version is never converted). See off-deploy"
                  + " logs postgres, fix the cause and run off-deploy up again"));
    }
    err.println(lastLines(result.out() + "\n" + result.err(), LOG_LINES));
    return fail(
        notReady(
            step.endsWith("-migrate") ? "MIGRATION_FAILED" : "STEP_FAILED",
            step
                + " failed with exit code "
                + result.exitCode()
                + " (its last lines are above), so no service was started or changed. "
                + (failures == null ? "" : "See docker logs " + stepContainer(step) + ". ")
                + "Fix the cause and run off-deploy up again"));
  }

  /** A port the stack needs that something else holds (EC-1). */
  private @Nullable Finding portsInUse() {
    String image;
    try {
      DockerHost.SelfImage self = folderTools.docker().self();
      if (self == null) {
        return null;
      }
      image = self.id();
    } catch (DockerHost.DockerException e) {
      return null;
    }
    ProcessRunner.Result proxy =
        docker(
            SHORT,
            "ps",
            "--filter",
            "label=com.docker.compose.project=" + environment.project(),
            "--filter",
            "label=com.docker.compose.service=proxy",
            "--format",
            "{{.Ports}}");
    String held = proxy.exitCode() == 0 ? proxy.out() : "";
    for (String name : List.of(StackRegistration.HTTP_PORT, StackRegistration.HTTPS_PORT)) {
      String port = environment.values().getOrDefault(name, "");
      if (port.isEmpty() || held.contains(":" + port + "->")) {
        continue;
      }
      ProcessRunner.Result probe =
          docker(
              SHORT, "run", "--rm", "--publish", port + ":" + port, "--entrypoint", "true", image);
      String message = probe.err();
      if (probe.exitCode() != 0
          && (message.contains("already in use") || message.contains("already allocated"))) {
        return Finding.error(
            "PORT_IN_USE",
            name
                + " is "
                + port
                + ", but that port is already in use on this host, so nothing was started. Stop"
                + " what uses it, or set another "
                + name
                + " in .env (local mode only)");
      }
    }
    return null;
  }

  private static Duration atLeastAMinute(Duration timeout) {
    return timeout.compareTo(Duration.ofMinutes(1)) < 0 ? Duration.ofMinutes(1) : timeout;
  }

  // check packs

  /**
   * Uses another environment from now on (e.g. with the bundle files of check packs).
   *
   * @param changed the environment
   */
  public void use(StackEnvironment changed) {
    this.environment = changed;
  }

  /**
   * Whether the stack runs: a container of a service that uses check packs is up or restarting.
   *
   * @return true or false; null if Docker does not say
   */
  public @Nullable Boolean running() {
    Map<String, ServiceState> states = states(run(SHORT, "ps", "--all", "--format", "json"));
    if (states == null) {
      return null;
    }
    return List.of("ofe", "runner", "ova", "ofc").stream()
        .map(states::get)
        .anyMatch(s -> s != null && (s.running() || s.state().equals("restarting")));
  }

  /**
   * The services of the stack with a running or restarting container, the containers of single
   * steps included.
   *
   * @return their names, sorted; null if Docker does not say
   */
  public @Nullable List<String> activeServices() {
    ProcessRunner.Result listed =
        docker(
            SHORT,
            "ps",
            "--filter",
            "label=com.docker.compose.project=" + environment.project(),
            "--format",
            "{{.Label \"com.docker.compose.service\"}}");
    return listed.exitCode() != 0
        ? null
        : listed
            .out()
            .lines()
            .map(String::strip)
            .filter(l -> !l.isEmpty())
            .sorted()
            .distinct()
            .toList();
  }

  /**
   * Whether a service's container runs.
   *
   * @param service the service
   * @return true if it runs
   */
  public boolean serviceRuns(String service) {
    ServiceState state = states().get(service);
    return state != null && state.running();
  }

  /**
   * Removes volumes of the stopped stack; one that does not exist is no error.
   *
   * @param names their names in the bundle
   */
  public void removeVolumes(List<String> names) {
    List<String> arguments = new ArrayList<>(List.of("volume", "rm", "--force"));
    names.forEach(name -> arguments.add(environment.project() + "_" + name));
    docker(SHORT, arguments.toArray(String[]::new));
  }

  /**
   * Whether a folder exists on the host, which the CLI's container does not see.
   *
   * @param path the absolute path, without commas and quotes
   * @return true or false; null if Docker does not say
   */
  public @Nullable Boolean hostFolderExists(String path) {
    String image;
    try {
      DockerHost.SelfImage self = folderTools.docker().self();
      if (self == null) {
        return null;
      }
      image = self.id();
    } catch (DockerHost.DockerException e) {
      return null;
    }
    ProcessRunner.Result probe =
        docker(
            SHORT,
            "run",
            "--rm",
            "--network",
            "none",
            "--mount",
            "type=bind,source=" + path + ",target=/target,readonly",
            "--entrypoint",
            "test",
            image,
            "-d",
            "/target");
    if (probe.exitCode() == 0) {
      return true;
    }
    boolean missing = probe.exitCode() == 1 || probe.err().contains("does not exist");
    return missing ? false : null;
  }

  /**
   * A service that did not become ready.
   *
   * @param service the service
   * @param reason why, with its last error code if its log has one
   */
  public record Failure(String service, String reason) {}

  /**
   * Restarts the OFE, its runner and the OVA with the environment in use and waits until all three
   * are ready. The OFE is stopped first and started last, so it never works with a runner that has
   * other packs.
   *
   * @param timeout how long to wait
   * @return the service that failed, or null
   */
  public @Nullable Failure restartForPacks(Duration timeout) {
    Instant deadline = clock.instant().plus(timeout);
    if (ofeRevision() != null) {
      return new Failure("ofe", "its configuration cannot be generated");
    }
    ProcessRunner.Result stopped = run(Duration.ofMinutes(3), "stop", "ofe");
    if (stopped.exitCode() != 0) {
      return new Failure("ofe", "it cannot be stopped (" + firstLine(stopped.err()) + ")");
    }
    Failure failure = start(List.of("runner", "ova"), deadline, timeout);
    return failure != null ? failure : start(List.of("ofe"), deadline, timeout);
  }

  /** Starts services without the ones they depend on and waits for them. */
  private @Nullable Failure start(List<String> services, Instant deadline, Duration timeout) {
    List<String> arguments = new ArrayList<>(List.of("up", "--detach", "--no-deps"));
    arguments.addAll(services);
    ProcessRunner.Result started = run(LONG, arguments.toArray(String[]::new));
    if (started.exitCode() != 0) {
      return new Failure(
          services.get(0), "docker compose up failed (" + firstLine(started.err()) + ")");
    }
    while (true) {
      Map<String, ServiceState> states = states();
      List<String> waiting = new ArrayList<>();
      for (String service : services) {
        ServiceState state = states.get(service);
        if (state != null && state.failed()) {
          return new Failure(
              service, "it stopped with exit code " + state.exitCode() + code(service));
        }
        if (!ready(service, state)) {
          waiting.add(service);
        }
      }
      if (waiting.isEmpty()) {
        return null;
      }
      if (!clock.instant().isBefore(deadline)) {
        return new Failure(
            waiting.get(0), "it is not ready after " + describe(timeout) + code(waiting.get(0)));
      }
      try {
        tools.sleeper().sleep(POLL_MILLIS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return new Failure(waiting.get(0), "the command was interrupted");
      }
    }
  }

  private boolean ready(String service, @Nullable ServiceState state) {
    if (state == null || !state.healthy()) {
      return false;
    }
    return CONTAINERS.contains(service) || answersReady(service);
  }

  private String lastCodes(List<String> services) {
    List<String> codes = new ArrayList<>();
    for (String service : services) {
      String code = lastErrorCode(service);
      if (code != null) {
        codes.add(service + ": " + code);
      }
    }
    return codes.isEmpty() ? "" : " (last error codes: " + String.join(", ", codes) + ")";
  }

  private String code(String service) {
    String code = lastErrorCode(service);
    return code == null ? "" : ", last error code " + code;
  }

  /** The last error code in a service's log; only the code, never the line. */
  private @Nullable String lastErrorCode(String service) {
    ProcessRunner.Result logs =
        run(SHORT, "logs", "--no-color", "--no-log-prefix", "--tail", "100", service);
    return logs.exitCode() == 0 ? errorCode(logs.out() + "\n" + logs.err()) : null;
  }

  static @Nullable String errorCode(String log) {
    String last = null;
    for (String line : log.split("\n", -1)) {
      java.util.regex.Matcher matcher = ERROR_CODE.matcher(line);
      while (matcher.find()) {
        if (!SETTING_NAME.matcher(matcher.group()).lookingAt()) {
          last = matcher.group();
        }
      }
    }
    return last;
  }

  /**
   * The state of the OFE's own artifacts at the OFC, which it publishes after every start.
   *
   * @return {@code pending}, {@code published} or {@code failed}, or an empty text if unknown
   */
  public String ofeArtifacts() {
    return health("ofe", OfeRegistration.HEALTH_TOKEN)
        .checks()
        .path("ofc")
        .path("artifacts")
        .path("status")
        .asString("");
  }

  /**
   * Starts only the database, with the image of the release the stack last ran with, and waits
   * until it is ready.
   *
   * @param image that release's PostgreSQL image; empty for the one in use
   * @return the error, or null
   */
  public @Nullable Finding startDatabase(String image) {
    StackEnvironment used = environment;
    if (!image.isEmpty()) {
      environment =
          environment.with(
              List.of(StackEnvironment.DATABASE), Map.of(StackEnvironment.DATABASE_IMAGE, image));
    }
    ProcessRunner.Result started =
        run(LONG, "up", "--detach", "--no-deps", "--wait", "--wait-timeout", "300", "postgres");
    environment = used;
    return started.exitCode() == 0
        ? null
        : notReady(
            "BACKUP_FAILED",
            "the database of the stopped stack does not start ("
                + firstLine(started.err())
                + "), so nothing was backed up or changed. See off-deploy logs postgres and fix the"
                + " cause");
  }

  /** Stops and removes the database {@link #startDatabase} started. */
  public void stopDatabase() {
    run(SHORT, "rm", "--stop", "--force", "postgres");
  }

  /** Joins this command's container to the stack's private network. */
  public @Nullable Finding joinNetwork() {
    String self = tools.hostname();
    if (self == null || self.isBlank()) {
      return Finding.unreachable(
          "STACK_UNREACHABLE",
          "this command does not run in a container, so it cannot reach the stack's private"
              + " network. Run it through the off-deploy wrapper");
    }
    ProcessRunner.Result joined = docker(SHORT, "network", "connect", environment.network(), self);
    String message = joined.err() + joined.out();
    if (joined.exitCode() != 0 && !message.contains("already exists")) {
      return Finding.unreachable(
          "STACK_UNREACHABLE",
          "the stack's network "
              + environment.network()
              + " cannot be joined ("
              + firstLine(message)
              + "). Start the stack with off-deploy up");
    }
    return null;
  }

  /** The state of a service's container, from {@code docker compose ps}. */
  record ServiceState(String state, String health, int exitCode) {
    boolean running() {
      return state.equals("running");
    }

    /** Stopped by itself; Docker restarts it, which does not help if it fails again. */
    boolean failed() {
      return state.equals("restarting") || state.equals("exited") || state.equals("dead");
    }

    boolean healthy() {
      return running() && (health.isEmpty() || health.equals("healthy"));
    }
  }

  Map<String, ServiceState> states() {
    Map<String, ServiceState> states = states(run(SHORT, "ps", "--all", "--format", "json"));
    return states == null ? Map.of() : states;
  }

  private static @Nullable Map<String, ServiceState> states(ProcessRunner.Result listed) {
    Map<String, ServiceState> states = new LinkedHashMap<>();
    if (listed.exitCode() != 0) {
      return null;
    }
    String text = listed.out().strip();
    List<JsonNode> entries = new ArrayList<>();
    try {
      if (text.startsWith("[")) {
        JSON.readTree(text).forEach(entries::add);
      } else {
        for (String line : text.split("\n", -1)) {
          if (!line.isBlank()) {
            entries.add(JSON.readTree(line));
          }
        }
      }
    } catch (JacksonException e) {
      return states;
    }
    for (JsonNode entry : entries) {
      states.put(
          entry.path("Service").asString(""),
          new ServiceState(
              entry.path("State").asString(""),
              entry.path("Health").asString(""),
              entry.path("ExitCode").asInt(0)));
    }
    return states;
  }

  private List<String> notReady() {
    List<String> waiting = new ArrayList<>();
    Map<String, ServiceState> states = states();
    for (String service : CONTAINERS) {
      ServiceState state = states.get(service);
      if (state == null || !state.healthy()) {
        waiting.add(service);
      }
    }
    for (String service : SERVICES.keySet()) {
      if (!answersReady(service)) {
        waiting.add(service);
      }
    }
    return waiting;
  }

  private boolean answersReady(String service) {
    try {
      return tools
              .probe()
              .get(URI.create("http://" + service + ":8080/readyz"), null, PROBE)
              .status()
          == 200;
    } catch (IOException e) {
      return false;
    }
  }

  // down, logs, config, ca

  /**
   * Stops and removes the stack's containers; volumes and the folder stay.
   *
   * @return the exit code
   */
  public int down() {
    int code =
        tools.commands().attach(compose("down", "--remove-orphans"), environment.variables());
    if (code != 0) {
      return fail(
          Finding.unreachable(
              "DOCKER_FAILED",
              "docker compose down failed (its message is above). Check the Docker Engine and run"
                  + " off-deploy down again"));
    }
    out.println(
        "The stack is down. Its volumes and this folder are kept; off-deploy up starts it.");
    out.flush();
    return 0;
  }

  /**
   * Shows the log lines Docker keeps.
   *
   * @param service one service, or null for all
   * @param follow whether to follow
   * @param tail the number of lines from the end, or null for all
   * @return the exit code
   */
  public int logs(@Nullable String service, boolean follow, @Nullable Integer tail) {
    List<String> arguments = new ArrayList<>(List.of("logs", "--no-color"));
    if (follow) {
      arguments.add("--follow");
    }
    if (tail != null) {
      arguments.add("--tail");
      arguments.add(Integer.toString(tail));
    }
    if (service != null) {
      arguments.add("--no-log-prefix");
      arguments.add(service);
    }
    out.flush();
    int code =
        tools.commands().attach(compose(arguments.toArray(String[]::new)), environment.variables());
    return code == 0 || code == 130
        ? 0
        : fail(
            Finding.unreachable(
                "DOCKER_FAILED",
                "docker compose logs failed (its message is above). Check the Docker Engine"));
  }

  /**
   * Prints the generated Compose configuration.
   *
   * @return the exit code
   */
  public int config() {
    ProcessRunner.Result result = run(SHORT, "config");
    if (result.exitCode() != 0) {
      return fail(
          Finding.error(
              "CONFIG_INVALID",
              "the stack's configuration cannot be generated ("
                  + firstLine(result.err())
                  + "). Run off-deploy check and fix what it reports"));
    }
    out.print(result.out());
    out.flush();
    return 0;
  }

  /**
   * Prints the proxy's internal root certificate (local mode).
   *
   * @return the exit code
   */
  public int ca() {
    if (!environment.local()) {
      return fail(
          Finding.error(
              "CA_NOT_USED",
              "MODE=domain uses public certificates from an ACME CA, which browsers already"
                  + " trust; there is no internal CA to print"));
    }
    ProcessRunner.Result result = run(SHORT, "exec", "-T", "proxy", "cat", ROOT_CERTIFICATE);
    if (result.exitCode() != 0 || !result.out().contains("BEGIN CERTIFICATE")) {
      return fail(
          notReady(
              "STACK_NOT_RUNNING",
              "the proxy does not run or has no internal CA yet. Run off-deploy up first"));
    }
    out.print(result.out());
    out.flush();
    return 0;
  }

  // status

  /**
   * A line of {@code status} besides the services with {@code /health}.
   *
   * @param name its name, also the key in the JSON document
   * @param status e.g. {@code up} or {@code degraded}; never changes the exit code
   * @param detail the details for people
   * @param json the details for programs
   */
  public record Extra(String name, String status, String detail, Map<String, Object> json) {}

  /** What one service's {@code /health} said. */
  record ServiceHealth(
      String service, boolean reachable, String status, String detail, JsonNode checks) {}

  /**
   * Prints every component of every service's {@code /health}.
   *
   * @param json whether to print one JSON document
   * @param extras the lines besides the services: the backup, a changed release
   * @return 0 when all are up or degraded, 1 when a critical component is down, 4 when a service
   *     cannot be reached
   */
  public int status(boolean json, List<Extra> extras) {
    Finding joined = joinNetwork();
    List<ServiceHealth> results = new ArrayList<>();
    for (Map.Entry<String, String> service : SERVICES.entrySet()) {
      results.add(
          joined == null
              ? health(service.getKey(), service.getValue())
              : new ServiceHealth(
                  service.getKey(),
                  false,
                  "unreachable",
                  joined.message(),
                  JSON.createObjectNode()));
    }
    int code = 0;
    for (ServiceHealth result : results) {
      if (!result.reachable()) {
        code = 4;
      } else if (result.status().equals("down") && code == 0) {
        code = 1;
      }
    }
    if (json) {
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("exitCode", code);
      List<Map<String, Object>> services = new ArrayList<>();
      for (ServiceHealth result : results) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("service", result.service());
        entry.put("reachable", result.reachable());
        entry.put("status", result.status());
        if (!result.detail().isEmpty()) {
          entry.put("detail", result.detail());
        }
        entry.put("checks", result.checks());
        services.add(entry);
      }
      document.put("services", services);
      extras.forEach(extra -> document.put(extra.name(), extra.json()));
      out.println(JSON.writeValueAsString(document));
    } else {
      out.println(
          String.format(
              "%-13s %-16s %-11s %-8s %s", "SERVICE", "COMPONENT", "STATUS", "CRITICAL", "DETAIL"));
      for (ServiceHealth result : results) {
        out.println(
            String.format(
                "%-13s %-16s %-11s %-8s %s",
                result.service(), "(service)", result.status(), "", result.detail()));
        for (Map.Entry<String, JsonNode> check : result.checks().properties()) {
          JsonNode value = check.getValue();
          String detail =
              value.has("latencyMs")
                  ? value.path("latencyMs").asString("") + " ms"
                  : value.path("error").asString("");
          out.println(
              String.format(
                  "%-13s %-16s %-11s %-8s %s",
                  result.service(),
                  check.getKey(),
                  value.path("status").asString(""),
                  value.path("critical").asBoolean(false) ? "yes" : "no",
                  detail));
        }
      }
      for (Extra extra : extras) {
        out.println(
            String.format(
                "%-13s %-16s %-11s %-8s %s",
                extra.name(), "(service)", extra.status(), "", extra.detail()));
      }
    }
    out.flush();
    return code;
  }

  private ServiceHealth health(String service, String tokenFile) {
    String token;
    try {
      token =
          Files.readString(
                  environment.folder().resolve("secrets").resolve(tokenFile),
                  StandardCharsets.UTF_8)
              .strip();
    } catch (IOException e) {
      return new ServiceHealth(
          service,
          false,
          "unreachable",
          "secrets/" + tokenFile + " cannot be read; run off-deploy check",
          JSON.createObjectNode());
    }
    ServiceProbe.Response response;
    try {
      response = tools.probe().get(URI.create("http://" + service + ":8080/health"), token, HEALTH);
    } catch (IOException e) {
      return new ServiceHealth(
          service, false, "unreachable", "does not answer", JSON.createObjectNode());
    }
    if (response.status() == 401) {
      return new ServiceHealth(
          service,
          false,
          "unreachable",
          "refuses the health token in secrets/" + tokenFile + "; run off-deploy up",
          JSON.createObjectNode());
    }
    try {
      JsonNode body = JSON.readTree(response.body());
      String status = body.path("status").asString("");
      if (status.isEmpty()) {
        throw new IllegalStateException("no status");
      }
      String version = body.path("version").asString("");
      return new ServiceHealth(
          service,
          true,
          status,
          version.isEmpty() ? "" : "version " + version,
          body.path("checks").isObject() ? body.path("checks") : JSON.createObjectNode());
    } catch (JacksonException | IllegalStateException e) {
      return new ServiceHealth(
          service,
          false,
          "unreachable",
          "answers HTTP " + response.status() + " without a health document",
          JSON.createObjectNode());
    }
  }
}
