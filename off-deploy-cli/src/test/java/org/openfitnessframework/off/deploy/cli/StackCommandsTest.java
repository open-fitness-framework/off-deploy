package org.openfitnessframework.off.deploy.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.deploy.cli.folder.FakeDocker;
import org.openfitnessframework.off.deploy.cli.folder.FakeOwners;
import org.openfitnessframework.off.deploy.cli.folder.FileOwners;
import org.openfitnessframework.off.deploy.cli.folder.IssuerRecord;
import org.openfitnessframework.off.deploy.cli.folder.OfeSigningKey;
import org.openfitnessframework.off.deploy.cli.folder.ProcessRunner;
import org.openfitnessframework.off.deploy.cli.folder.Registry;
import org.openfitnessframework.off.deploy.cli.folder.TestTools;
import org.openfitnessframework.off.deploy.cli.stack.Commands;
import org.openfitnessframework.off.deploy.cli.stack.ServiceProbe;
import org.openfitnessframework.off.deploy.cli.stack.StackTools;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** up, down, status, logs, ca, config and secret set with fakes for Compose and the services. */
class StackCommandsTest {

  private static final ProcessRunner.Result OK = new ProcessRunner.Result(0, "", "");
  private static final String HEALTHY =
      """
      {"Service":"proxy","State":"running","Health":""}
      {"Service":"postgres","State":"running","Health":"healthy"}
      {"Service":"runner","State":"running","Health":"healthy"}
      {"Service":"token-refresh","State":"running","Health":"healthy"}
      """;

  @TempDir Path temp;

  private final FakeDocker docker = new FakeDocker();
  private final FakeOwners owners = new FakeOwners();
  private final Map<String, String> environment = new HashMap<>();
  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();
  private final FakeCommands commands = new FakeCommands();
  private final Map<String, ServiceProbe.Response> answers = new HashMap<>();
  private final List<String> bearers = new ArrayList<>();
  private final MutableClock clock = new MutableClock();
  private InputStream in = new ByteArrayInputStream(new byte[0]);
  private boolean terminal;
  private @Nullable String hostname = "cli-container";
  private boolean stopSleeping;

  /** Records the command lines and answers them. */
  static final class FakeCommands implements Commands {
    final List<List<String>> calls = new ArrayList<>();
    final List<Map<String, String>> environments = new ArrayList<>();
    Function<String, ProcessRunner.Result> responder = line -> OK;
    int attachCode;
    java.util.function.@Nullable ToIntFunction<List<String>> attached;

    @Override
    public ProcessRunner.Result run(
        List<String> command, Map<String, String> environment, Duration timeout) {
      calls.add(command);
      environments.add(environment);
      String line = String.join(" ", command);
      ProcessRunner.Result result = responder.apply(line);
      if (line.endsWith(" config --hash ofe,runner")
          && result.exitCode() == 0
          && result.out().isBlank()) {
        return new ProcessRunner.Result(0, "ofe " + ofeHash + "\nrunner 5678\n", "");
      }
      return result;
    }

    String ofeHash = "1234";

    @Override
    public int attach(List<String> command, Map<String, String> environment) {
      calls.add(command);
      environments.add(environment);
      return attached == null ? attachCode : attached.applyAsInt(command);
    }

    List<String> lines() {
      return calls.stream().map(c -> String.join(" ", c)).toList();
    }

    int index(String part) {
      List<String> lines = lines();
      for (int i = 0; i < lines.size(); i++) {
        if (lines.get(i).contains(part)) {
          return i;
        }
      }
      return -1;
    }
  }

  /** A clock the readiness wait moves forward. */
  static final class MutableClock extends Clock {
    Instant now = Instant.parse("2026-12-12T10:00:00Z");

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private int run(String... args) {
    out.getBuffer().setLength(0);
    err.getBuffer().setLength(0);
    StackTools stack =
        new StackTools(
            commands,
            (uri, bearer, timeout) -> {
              if (bearer != null) {
                bearers.add(bearer);
              }
              ServiceProbe.Response response = answers.get(uri.toString());
              if (response == null) {
                throw new IOException("unreachable");
              }
              return response;
            },
            in,
            terminal,
            hostname,
            millis -> {
              if (stopSleeping) {
                throw new InterruptedException("stopped");
              }
              clock.now = clock.now.plusMillis(millis);
            });
    CliContext context =
        new CliContext(
            environment,
            new PrintWriter(out, true),
            new PrintWriter(err, true),
            TestTools.random("stack-commands"),
            0,
            server -> {
              throw new AssertionError("not expected to serve");
            },
            TestTools.of(Registry.load(), docker, owners, () -> OptionalInt.of(1)),
            clock,
            stack);
    return Main.run(context, args);
  }

  private Path setup(String... more) throws IOException {
    Path folder = temp.resolve("stack");
    List<String> args =
        new ArrayList<>(
            List.of(
                "setup", "--image", FakeDocker.REPOSITORY + ":1.0.0", "--dir", folder.toString()));
    args.addAll(List.of(more));
    assertThat(run(args.toArray(String[]::new))).as(err.toString()).isZero();
    environment.put("OFF_DEPLOY_DIR", folder.toString());
    commands.calls.clear();
    commands.environments.clear();
    return folder;
  }

  /** After a change of the issuer before the OFE's first start: setup replaces the key. */
  private void newIssuerKey() {
    assertThat(run("setup")).as(err::toString).isZero();
    assertThat(out.toString()).contains("Replaced the OFE's signing key");
    commands.calls.clear();
    commands.environments.clear();
  }

  private static void set(Path folder, String name, String value) throws IOException {
    Path env = folder.resolve(".env");
    String text = Files.readString(env, StandardCharsets.UTF_8);
    Files.writeString(
        env, text.replaceAll("(?m)^" + name + "=.*$", name + "=" + value), StandardCharsets.UTF_8);
  }

  private void allReady() {
    for (String service : List.of("ofe", "ofc", "ova", "token-server")) {
      answers.put(
          "http://" + service + ":8080/readyz", new ServiceProbe.Response(200, "{\"ready\":1}"));
    }
  }

  private static ProcessRunner.Result fail(String err) {
    return new ProcessRunner.Result(1, "", err);
  }

  // AC-1, AC-9 (URLs with HTTPS_PORT), AC-27 (order of the steps)

  @Test
  void upPullsMigratesStartsAndWaitsUntilEverythingIsReady() throws Exception {
    Path folder = setup();
    set(folder, "HTTP_PORT", "18080");
    set(folder, "HTTPS_PORT", "18443");
    newIssuerKey();
    allReady();
    commands.responder = line -> line.endsWith("ps --all --format json") ? ok(HEALTHY) : OK;

    int code = run("up");

    assertThat(code).as(err.toString()).isZero();
    int probe = commands.index("--publish 18080:18080 --entrypoint true sha256:image");
    int pull = commands.index("pull --quiet --policy missing");
    int blobs = commands.index("run --rm -T ofc-blobs-init");
    int ofc = commands.index("run --rm -T ofc-migrate");
    int ova = commands.index("run --rm -T ova-migrate");
    int ofe = commands.index("run --rm -T ofe-init");
    int proxy = commands.index("up --detach proxy");
    int ca = commands.index("run --rm -T ca-export");
    int hash = commands.index("config --hash ofe,runner");
    int up = commands.index("up --detach --remove-orphans");
    int join = commands.index("docker network connect stack_default cli-container");
    assertThat(List.of(probe, pull, blobs, ofe, ofc, ova, proxy, ca, hash, up, join))
        .isSorted()
        .doesNotContain(-1);
    assertThat(commands.index("--publish 18443:18443")).isPositive();

    List<String> pullCommand = commands.calls.get(pull);
    assertThat(pullCommand.subList(0, 6))
        .containsExactly(
            "docker",
            "compose",
            "--project-name",
            "stack",
            "--project-directory",
            folder.toString());
    assertThat(String.join(" ", pullCommand)).contains("compose.yml").doesNotContain("s3");
    Map<String, String> variables = commands.environments.get(pull);
    assertThat(variables)
        .containsEntry("OFF_DEPLOY_ISSUER", "https://auth.localhost:18443/")
        .containsEntry("OFF_DEPLOY_AUDIENCE_OFC", "https://ofc.localhost:18443/")
        .containsEntry("OFF_DEPLOY_URL_OVA", "https://ova.localhost:18443/")
        .containsEntry("OFF_DEPLOY_HOST_AUTH", "auth.localhost")
        .containsEntry("OFF_DEPLOY_HTTPS_PORT_SUFFIX", ":18443")
        .containsEntry("OFF_DEPLOY_CADDY_CERTIFICATES", "local_certs")
        .containsEntry("OFF_DEPLOY_CA_FILE", "/run/caddy-ca/root.crt")
        .containsEntry("OFC_MEMORY", "512M")
        .containsEntry("STACK_NAME", "stack");
    for (String value : variables.values()) {
      assertThat(value).doesNotContain(Files.readString(folder.resolve("secrets/ofc-db-password")));
    }
    assertThat(out.toString())
        .contains(
            "The stack is ready.",
            "Catalogue      https://ofc.localhost:18443/",
            "Evaluator      https://ova.localhost:18443/",
            "Token endpoint https://auth.localhost:18443/token",
            "JWKS           https://auth.localhost:18443/.well-known/jwks.json",
            "off-deploy ca");
  }

  // AC-13, AC-16: the command behind the token-refresh service; its cadence is TokenRefreshTest's

  @Test
  void tokenRefreshNeedsItsSettingsAndStopsWhenInterrupted() throws Exception {
    assertThat(run("token", "refresh")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR SETTING_MISSING", "OFF_DEPLOY_REFRESH_TOKEN_URL");

    Path secret = temp.resolve("client-secret");
    Files.writeString(secret, "not-a-real-secret-" + System.nanoTime() + "\n");
    Path token = temp.resolve("token/token");
    Files.createDirectories(token.getParent());
    environment.put("OFF_DEPLOY_REFRESH_TOKEN_URL", "http://127.0.0.1:1/token");
    environment.put("OFF_DEPLOY_REFRESH_CLIENT_ID", "ofe");
    environment.put("OFF_DEPLOY_REFRESH_CLIENT_SECRET_FILE", secret.toString());
    environment.put("OFF_DEPLOY_REFRESH_AUDIENCE", "ofc");
    environment.put("OFF_DEPLOY_REFRESH_TOKEN_FILE", token.toString());
    stopSleeping = true;
    try {
      assertThat(run("token", "refresh")).isZero();
    } finally {
      assertThat(Thread.interrupted()).isTrue();
    }
    assertThat(Files.exists(token)).isFalse();

    environment.put("OFF_DEPLOY_REFRESH_AUDIENCE", "nobody");
    assertThat(run("token", "refresh")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR SETTING_INVALID", "OFF_DEPLOY_REFRESH_AUDIENCE");
  }

  // AC-1 (Engine line and note), AC-7 (revision of ofe and runner), AC-9 (issuer recorded before
  // the start), AC-11 (another issuer refused), a key of another issuer before the first start

  @Test
  void upRecordsTheIssuerBeforeTheOfeStartsAndLabelsOfeAndRunnerWithOneRevision() throws Exception {
    Path folder = setup();
    Path key = folder.resolve("secrets/ofe-signing-key");
    assertThat(OfeSigningKey.kid(key)).startsWith("https://ofe.localhost/#key-");
    set(folder, "HTTP_PORT", "18080");
    set(folder, "HTTPS_PORT", "18443");
    allReady();
    commands.responder = line -> line.endsWith("ps --all --format json") ? ok(HEALTHY) : OK;

    // the key setup made for port 443 belongs to another issuer and there is no record: up moves
    // it aside and generates one for the issuer on port 18443 before the OFE starts (EC-6)
    byte[] old = Files.readAllBytes(key);
    assertThat(run("up")).as(err.toString()).isZero();
    assertThat(err.toString())
        .contains("WARNING ISSUER_KEY_MISMATCH")
        .contains(
            "Replaced the OFE's signing key: secrets/ofe-signing-key named the issuer"
                + " https://ofe.localhost/, the settings give https://ofe.localhost:18443/; the old"
                + " key is now secrets/ofe-signing-key.replaced-");
    Path aside;
    try (var files = Files.list(folder.resolve("secrets"))) {
      aside =
          files
              .filter(p -> p.getFileName().toString().startsWith("ofe-signing-key.replaced-"))
              .findFirst()
              .orElseThrow();
    }
    assertThat(Files.readAllBytes(aside)).isEqualTo(old);
    assertThat(owners.owner(aside)).isEqualTo(new FileOwners.Owner(10001, 10001));
    assertThat(err.toString().indexOf("Replaced the OFE's signing key"))
        .isLessThan(err.toString().indexOf("Recorded the OFE's issuer"));

    String kid = OfeSigningKey.kid(key);
    assertThat(kid).startsWith("https://ofe.localhost:18443/#key-");
    // PROJ-13 AC-11
    assertThat(Files.readString(folder.resolve(IssuerRecord.FILE)))
        .contains(
            "\n# https://github.com/open-fitness-framework/off-deploy/blob/main/docs/guide/go-live.md\n");
    assertThat(out.toString()).contains("/docs/guide/settings.md");
    IssuerRecord record = java.util.Objects.requireNonNull(IssuerRecord.read(folder));
    assertThat(record.issuer()).isEqualTo("https://ofe.localhost:18443/");
    assertThat(record.kid()).isEqualTo(kid);
    assertThat(owners.owner(key)).isEqualTo(new FileOwners.Owner(10001, 10001));
    assertThat(err.toString())
        .contains("Recorded the OFE's issuer https://ofe.localhost:18443/ and its key " + kid)
        .doesNotContain("\"d\"");
    assertThat(out.toString())
        .contains(
            "Engine         https://ofe.localhost:18443/",
            "Local mode: reports of this stack are for trying OFF out only, because their issuer"
                + " https://ofe.localhost:18443/ cannot be reached from other machines.\n")
        .doesNotContain("job API");
    String first =
        commands
            .environments
            .get(commands.index("up --detach --remove-orphans"))
            .get("OFF_DEPLOY_OFE_REVISION");
    assertThat(first).matches("[0-9a-f]{16}");

    // a second up keeps record and key; a changed configuration of ofe or runner changes the label
    byte[] recorded = Files.readAllBytes(folder.resolve(IssuerRecord.FILE));
    commands.calls.clear();
    commands.environments.clear();
    commands.ofeHash = "abcd";
    assertThat(run("up")).as(err.toString()).isZero();
    assertThat(Files.readAllBytes(folder.resolve(IssuerRecord.FILE))).isEqualTo(recorded);
    assertThat(OfeSigningKey.kid(key)).isEqualTo(kid);
    assertThat(err.toString()).doesNotContain("Recorded");
    String second =
        commands
            .environments
            .get(commands.index("up --detach --remove-orphans"))
            .get("OFF_DEPLOY_OFE_REVISION");
    assertThat(second).matches("[0-9a-f]{16}").isNotEqualTo(first);

    // an issuer that changed after the first start stops up before anything runs
    set(folder, "HTTPS_PORT", "443");
    set(folder, "HTTP_PORT", "80");
    commands.calls.clear();
    assertThat(run("up")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR ISSUER_CHANGED");
    assertThat(commands.calls).isEmpty();

    // without the revision the stack is not started
    set(folder, "HTTPS_PORT", "18443");
    set(folder, "HTTP_PORT", "18080");
    commands.responder =
        line -> line.endsWith("config --hash ofe,runner") ? fail("services.ofe: invalid") : OK;
    assertThat(run("up")).isEqualTo(2);
    assertThat(err.toString()).contains("CONFIG_INVALID", "services.ofe: invalid");
    assertThat(commands.index("up --detach --remove-orphans")).isEqualTo(-1);
  }

  // EC-6: a local trial, then MODE=domain: refused while the record exists; after the operator
  // deletes the record, up moves the key aside, generates one for the new issuer and starts

  @Test
  void afterAModeChangeDeletingTheRecordIsEnoughToStartAgain() throws Exception {
    Path folder = setup();
    allReady();
    commands.responder = line -> line.endsWith("ps --all --format json") ? ok(HEALTHY) : OK;
    assertThat(run("up")).as(err.toString()).isZero();
    Path key = folder.resolve("secrets/ofe-signing-key");
    String localKid = OfeSigningKey.kid(key);
    assertThat(localKid).startsWith("https://ofe.localhost/#key-");
    byte[] localKey = Files.readAllBytes(key);

    set(folder, "MODE", "domain");
    set(folder, "DOMAIN", "example.org");
    set(folder, "OPERATOR_NAME", "Example");
    set(folder, "LEGAL_NOTICE_URL", "https://example.org/legal");
    set(folder, "PRIVACY_URL", "https://example.org/privacy");
    commands.calls.clear();
    assertThat(run("up")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR ISSUER_CHANGED", "https://ofe.example.org/");
    assertThat(commands.calls).isEmpty();
    assertThat(Files.readAllBytes(key)).isEqualTo(localKey);

    Files.delete(folder.resolve(IssuerRecord.FILE));
    err.getBuffer().setLength(0);
    assertThat(run("up")).as(err.toString()).isZero();
    // PROJ-8 AC-9: nothing about local mode in domain mode
    assertThat(out.toString())
        .contains("The stack is ready.")
        .doesNotContain("Local mode", "job API");

    String kid = OfeSigningKey.kid(key);
    assertThat(kid).startsWith("https://ofe.example.org/#key-");
    IssuerRecord record = java.util.Objects.requireNonNull(IssuerRecord.read(folder));
    assertThat(record.issuer()).isEqualTo("https://ofe.example.org/");
    assertThat(record.kid()).isEqualTo(kid);
    assertThat(owners.owner(key)).isEqualTo(new FileOwners.Owner(10001, 10001));
    assertThat(err.toString())
        .contains(
            "named the issuer https://ofe.localhost/, the settings give https://ofe.example.org/")
        .doesNotContain("\"d\"");
    try (var files = Files.list(folder.resolve("secrets"))) {
      Path aside =
          files
              .filter(p -> p.getFileName().toString().startsWith("ofe-signing-key.replaced-"))
              .findFirst()
              .orElseThrow();
      assertThat(Files.readAllBytes(aside)).isEqualTo(localKey);
      assertThat(owners.owner(aside)).isEqualTo(new FileOwners.Owner(10001, 10001));
    }
  }

  // compose.override.yml, AC-16 (s3 file), AC-26 (metrics file), AC-4 (domain), AC-3 (domain)

  @Test
  void theBundleFilesFollowTheSettings() throws Exception {
    Path folder = setup("--domain", "example.org");
    set(folder, "OFC_BLOB_STORE", "s3");
    set(folder, "S3_BUCKET", "ofc-artifacts");
    set(folder, "S3_ACCESS_KEY_ID", "key-id");
    set(folder, "METRICS", "on");
    set(folder, "CONTACT_EMAIL", "ops@example.org");
    set(folder, "OPERATOR_NAME", "It's us");
    Files.writeString(folder.resolve("compose.override.yml"), "services: {}\n");
    commands.responder = line -> line.endsWith(" config") ? ok("name: stack\n") : OK;

    assertThat(run("config")).as(err.toString()).isZero();

    assertThat(out.toString()).isEqualTo("name: stack\n");
    String line = commands.lines().get(0);
    assertThat(line)
        .contains("compose.yml -f ", "compose.s3.yml -f ", "compose.metrics.yml -f ")
        .contains(folder.resolve("compose.override.yml").toString() + " config");
    Map<String, String> variables = commands.environments.get(0);
    assertThat(variables)
        .containsEntry("OFF_DEPLOY_ISSUER", "https://auth.example.org/")
        .containsEntry("OFF_DEPLOY_HTTPS_PORT_SUFFIX", "")
        .containsEntry("OFF_DEPLOY_CADDY_CERTIFICATES", "email ops@example.org")
        .containsEntry("OFF_DEPLOY_CA_FILE", "")
        .containsKey("OFF_DEPLOY_S3_SECRET_REVISION");

    commands.responder = line2 -> fail("services.proxy: invalid");
    assertThat(run("config")).isEqualTo(2);
    assertThat(err.toString()).contains("CONFIG_INVALID", "services.proxy: invalid");

    assertThat(run("ca")).isEqualTo(2);
    assertThat(err.toString()).contains("CA_NOT_USED");
  }

  // EC-1

  @Test
  void aPortInUseStopsBeforeAnythingIsStarted() throws Exception {
    setup();
    commands.responder =
        line ->
            line.contains("--publish 443:443")
                ? fail("Bind for 0.0.0.0:443 failed: port is already allocated")
                : OK;

    assertThat(run("up")).isEqualTo(2);

    assertThat(err.toString()).contains("PORT_IN_USE", "HTTPS_PORT is 443");
    assertThat(commands.index("pull")).isEqualTo(-1);

    // the stack's own proxy holding the ports is fine
    commands.calls.clear();
    commands.responder =
        line -> {
          if (line.contains("label=com.docker.compose.service=proxy")) {
            return ok("0.0.0.0:80->80/tcp, 0.0.0.0:443->443/tcp");
          }
          if (line.contains("--publish")) {
            return fail("port is already allocated");
          }
          return line.contains("pull") ? fail("registry down") : OK;
        };
    assertThat(run("up")).isEqualTo(4);
    assertThat(commands.index("--publish")).isEqualTo(-1);
    assertThat(err.toString()).contains("REGISTRY_UNREACHABLE", "registry down");
  }

  // AC-6, EC-6

  @Test
  void aFailedStepStartsNothing() throws Exception {
    setup();
    commands.responder =
        line -> {
          if (line.contains("ofc-migrate")) {
            return new ProcessRunner.Result(3, "migration V2 failed\n", "");
          }
          return line.endsWith("ps --all --format json") ? ok(HEALTHY) : OK;
        };

    assertThat(run("up")).isEqualTo(1);
    assertThat(err.toString())
        .contains("migration V2 failed", "MIGRATION_FAILED", "ofc-migrate failed with exit code 3");
    assertThat(commands.index("up --detach")).isEqualTo(-1);
    assertThat(commands.index("ova-migrate")).isEqualTo(-1);

    commands.calls.clear();
    commands.responder =
        line -> {
          if (line.contains("ofc-migrate")) {
            return fail("dependency failed to start");
          }
          if (line.contains("logs --no-color --tail 20 postgres")) {
            return ok("database files are incompatible with server");
          }
          return line.endsWith("ps --all --format json")
              ? ok("[{\"Service\":\"postgres\",\"State\":\"exited\",\"ExitCode\":1}]")
              : OK;
        };
    assertThat(run("up")).isEqualTo(1);
    assertThat(err.toString())
        .contains("DATABASE_NOT_READY", "database files are incompatible with server");

    commands.responder = line -> line.contains("ofc-blobs-init") ? fail("chown failed") : OK;
    assertThat(run("up")).isEqualTo(1);
    assertThat(err.toString()).contains("STEP_FAILED", "chown failed");

    commands.responder = line -> line.contains("up --detach") ? fail("conflict") : OK;
    assertThat(run("up")).isEqualTo(1);
    assertThat(err.toString()).contains("STACK_NOT_STARTED", "conflict");
  }

  // AC-7 (--timeout)

  @Test
  void aServiceThatDoesNotBecomeReadyIsNamed() throws Exception {
    setup();
    allReady();
    answers.put("http://ova:8080/readyz", new ServiceProbe.Response(503, "{}"));
    commands.responder = line -> line.contains("ca-export") ? fail("no root certificate") : OK;

    assertThat(run("up", "--timeout", "30s")).isEqualTo(1);
    assertThat(err.toString()).contains("CA_NOT_EXPORTED", "no root certificate");
    assertThat(commands.index("up --detach --remove-orphans")).isEqualTo(-1);

    commands.responder =
        line ->
            line.endsWith("ps --all --format json")
                ? ok(
                    """
                    {"Service":"proxy","State":"running"}
                    {"Service":"postgres","State":"running","Health":"starting"}
                    {"Service":"runner","State":"running","Health":"healthy"}
                    {"Service":"token-refresh","State":"running","Health":"healthy"}
                    """)
                : OK;

    assertThat(run("up", "--timeout", "30s")).isEqualTo(1);

    assertThat(err.toString()).contains("NOT_READY: postgres, ova are not ready after 30 s");
    assertThat(clock.now).isAfterOrEqualTo(Instant.parse("2026-12-12T10:00:30Z"));

    answers.remove("http://ova:8080/readyz");
    commands.responder = line -> line.endsWith("ps --all --format json") ? ok(HEALTHY) : OK;
    assertThat(run("up", "--timeout", "PT2M")).isEqualTo(1);
    assertThat(err.toString()).contains("NOT_READY: ova is not ready after 2 min");

    assertThat(run("up", "--timeout", "soon")).isEqualTo(2);
    assertThat(err.toString()).contains("--timeout is soon");
    assertThat(UpCommand.parse("5m")).isEqualTo(Duration.ofMinutes(5));
    assertThat(UpCommand.parse("PT0S")).isNull();

    hostname = null;
    allReady();
    assertThat(run("up")).isEqualTo(4);
    assertThat(err.toString()).contains("STACK_UNREACHABLE");

    hostname = "cli-container";
    commands.responder = line -> line.contains("network connect") ? fail("no such network") : OK;
    assertThat(run("up")).isEqualTo(4);
    assertThat(err.toString()).contains("STACK_UNREACHABLE", "no such network");
  }

  @Test
  void upRunsCheckFirst() throws Exception {
    Path folder = setup();
    set(folder, "HTTP_PORT", "443");

    assertThat(run("up")).isEqualTo(2);

    assertThat(err.toString()).contains("HTTP_PORT and HTTPS_PORT are both 443");
    assertThat(commands.calls).isEmpty();
  }

  // AC-22

  @Test
  void statusShowsEveryComponentAndSetsTheExitCode() throws Exception {
    Path folder = setup();
    String ofcToken = Files.readString(folder.resolve("secrets/ofc-health-token")).strip();
    String ofeToken = Files.readString(folder.resolve("secrets/ofe-health-token")).strip();
    answers.put(
        "http://ofe:8080/health",
        new ServiceProbe.Response(
            200,
            "{\"status\":\"degraded\",\"version\":\"0.4.0\",\"checks\":{\"runner\":{\"status\":"
                + "\"up\",\"critical\":true},\"ofc\":{\"status\":\"down\",\"critical\":false,"
                + "\"error\":\"artifacts: 401\"}}}"));
    answers.put(
        "http://ofc:8080/health",
        new ServiceProbe.Response(
            200,
            "{\"status\":\"up\",\"version\":\"0.1.1\",\"checks\":{\"database\":{\"status\":\"up\","
                + "\"critical\":true,\"latencyMs\":3}}}"));
    answers.put(
        "http://ova:8080/health",
        new ServiceProbe.Response(
            503,
            "{\"status\":\"down\",\"checks\":{\"ofc\":{\"status\":\"down\",\"critical\":true,"
                + "\"error\":\"timeout\"}}}"));
    answers.put(
        "http://token-server:8080/health",
        new ServiceProbe.Response(200, "{\"status\":\"degraded\",\"checks\":{}}"));

    assertThat(run("status")).isEqualTo(1);

    assertThat(out.toString())
        .contains("SERVICE", "ofc           database         up          yes      3 ms")
        .contains("ova           ofc              down        yes      timeout")
        .contains("version 0.1.1", "degraded")
        .contains("ofe           runner           up          yes")
        .contains("ofe           ofc              down        no       artifacts: 401")
        .doesNotContain(ofcToken)
        .doesNotContain(ofeToken);
    assertThat(bearers).contains(ofcToken, ofeToken);

    assertThat(run("status", "--json")).isEqualTo(1);
    JsonNode json = JsonMapper.builder().build().readTree(out.toString());
    assertThat(json.path("exitCode").asInt()).isEqualTo(1);
    assertThat(
            json.path("services").get(1).path("checks").path("database").path("status").asString())
        .isEqualTo("up");

    answers.put("http://ova:8080/health", new ServiceProbe.Response(200, "{\"status\":\"up\"}"));
    assertThat(run("status")).isZero();

    answers.put("http://ova:8080/health", new ServiceProbe.Response(401, ""));
    answers.put("http://ofc:8080/health", new ServiceProbe.Response(502, "Bad gateway"));
    answers.remove("http://token-server:8080/health");
    assertThat(run("status", "--json")).isEqualTo(4);
    assertThat(out.toString())
        .contains("refuses the health token", "without a health document", "does not answer");

    Files.delete(folder.resolve("secrets/ova-health-token"));
    hostname = null;
    assertThat(run("status")).isEqualTo(4);
    assertThat(out.toString()).contains("unreachable");
  }

  // AC-21 (logs), AC-20 (down), AC-3 (ca)

  @Test
  void logsDownAndCaPassTheRightArguments() throws Exception {
    setup();

    assertThat(run("logs", "ofc", "--follow", "--tail", "5")).isZero();
    assertThat(commands.lines().get(0))
        .endsWith("logs --no-color --follow --tail 5 --no-log-prefix ofc");
    commands.attachCode = 130;
    assertThat(run("logs")).isZero();
    assertThat(commands.lines().get(1)).endsWith("logs --no-color");
    commands.attachCode = 1;
    assertThat(run("logs")).isEqualTo(4);
    assertThat(run("logs", "web")).isEqualTo(2);
    assertThat(err.toString()).contains("web is not a service of the stack");
    assertThat(run("logs", "--tail", "-1")).isEqualTo(2);

    assertThat(run("down")).isEqualTo(4);
    commands.attachCode = 0;
    assertThat(run("down")).isZero();
    assertThat(commands.lines().get(commands.calls.size() - 1)).endsWith("down --remove-orphans");
    assertThat(out.toString()).contains("volumes and this folder are kept");

    commands.responder =
        line ->
            line.endsWith("exec -T proxy cat /data/caddy/pki/authorities/local/root.crt")
                ? ok("-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n")
                : OK;
    assertThat(run("ca")).isZero();
    assertThat(out.toString()).startsWith("-----BEGIN CERTIFICATE-----");
    commands.responder = line -> fail("service proxy is not running");
    assertThat(run("ca")).isEqualTo(1);
    assertThat(err.toString()).contains("STACK_NOT_RUNNING");
  }

  // AC-18, AC-19

  @Test
  void secretSetWritesTheValueFromStdinWithoutShowingIt() throws Exception {
    Path folder = setup();
    String value = "s3-" + Long.toHexString(System.nanoTime()) + "-value";
    in = new ByteArrayInputStream((value + "\r\n").getBytes(StandardCharsets.UTF_8));

    assertThat(run("secret", "set", "s3-secret-key")).as(err.toString()).isZero();

    Path file = folder.resolve("secrets/s3-secret-key");
    assertThat(Files.readString(file)).isEqualTo(value);
    assertThat(
            PosixFilePermissions.toString(
                Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS)))
        .isEqualTo("rw-------");
    assertThat(owners.owner(file)).isEqualTo(new FileOwners.Owner(10001, 10001));
    assertThat(out.toString() + err.toString()).doesNotContain(value);
    assertThat(out.toString()).contains("secrets/s3-secret-key written");

    in = new ByteArrayInputStream("second\n".getBytes(StandardCharsets.UTF_8));
    assertThat(run("secret", "set", "s3-secret-key")).isZero();
    assertThat(Files.readString(file)).isEqualTo("second");
  }

  @Test
  void secretSetRefusesWhatItMustNotWrite() throws Exception {
    Path folder = setup();
    Path file = folder.resolve("secrets/s3-secret-key");

    assertThat(run("secret", "set", "s3-secret-key", "value")).isEqualTo(2);
    assertThat(err.toString()).contains("SECRET_VALUE_AS_ARGUMENT").doesNotContain("value\n");

    assertThat(run("secret", "set", "nope")).isEqualTo(2);
    assertThat(err.toString()).contains("SECRET_UNKNOWN", "s3-secret-key");

    String before = Files.readString(folder.resolve("secrets/ofc-db-password"));
    assertThat(run("secret", "set", "ofc-db-password")).isEqualTo(2);
    assertThat(err.toString()).contains("SECRET_GENERATED");
    assertThat(Files.readString(folder.resolve("secrets/ofc-db-password"))).isEqualTo(before);

    terminal = true;
    assertThat(run("secret", "set", "s3-secret-key")).isEqualTo(2);
    assertThat(err.toString()).contains("SECRET_INPUT_TERMINAL");
    terminal = false;

    in = new ByteArrayInputStream(" \n".getBytes(StandardCharsets.UTF_8));
    assertThat(run("secret", "set", "s3-secret-key")).isEqualTo(2);
    assertThat(err.toString()).contains("SECRET_EMPTY");

    in = new ByteArrayInputStream(new byte[SecretSetCommand.MAX_BYTES + 1]);
    assertThat(run("secret", "set", "s3-secret-key")).isEqualTo(2);
    assertThat(err.toString()).contains("SECRET_INPUT_INVALID");

    in =
        new InputStream() {
          @Override
          public int read() throws IOException {
            throw new IOException("broken pipe");
          }

          @Override
          public int read(byte[] buffer, int offset, int length) throws IOException {
            throw new IOException("broken pipe");
          }
        };
    assertThat(run("secret", "set", "s3-secret-key")).isEqualTo(2);
    assertThat(err.toString()).contains("SECRET_INPUT_INVALID");
    assertThat(Files.exists(file)).isFalse();

    assertThat(run("secret", "set", "s3-secret-key", "--dir", temp.resolve("none").toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("FOLDER_NOT_FOUND");
  }

  private static ProcessRunner.Result ok(String out) {
    return new ProcessRunner.Result(0, out, "");
  }
}
