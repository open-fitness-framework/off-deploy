package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The quick start from an empty folder to a fitness decision (PROJ-12), also with the README's own
 * commands (PROJ-13), then backup and restore of that stack (PROJ-10), and upgrade and rollback of
 * a second stack from the published release (PROJ-11, PROJ-19), run with the host wrapper like an
 * operator does: into the same stack, onto a new host, where the decisions are repeated, with a
 * folder and with an S3 store over TLS as targets, and with 10,000 files. The release comes from
 * {@link CheckPacks#image}, so that packs are installed from the test's stand-in for GitHub. Needs
 * the same environment as {@link StackIT}; skipped without {@code IMAGE}.
 *
 * <p>The tests run in order on one stack; each builds on the state the one before left.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BackupIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String STACK = "offbackup";
  private static final String REPOSITORY = "localhost:5000/off-deploy";
  private static final String RELEASE = REPOSITORY + ":e2e-backup";
  private static final String OLDER = "0.0.1";
  private static final String NEWER = "0.0.2";
  private static final int HTTP = 28080;
  private static final int HTTPS = 28443;
  private static final String OFC = "https://ofc.localhost:" + HTTPS;
  private static final String OVA = "https://ova.localhost:" + HTTPS;
  private static final String AUTH = "https://auth.localhost:" + HTTPS;
  private static final String OFE = "https://ofe.localhost:" + HTTPS;
  private static final String DEFINITION =
      "https://open-fitness-framework.org/defs/attribute-completeness/1.0";

  private static final String S3_HOST = "backup-store.test";
  private static final int S3_PORT = 29000;
  private static final String S3_CONTAINER = "offbackup-e2e-store";
  private static final String S3_IMAGE =
      "cgr.dev/chainguard/minio:latest-dev@sha256:3ba9d4f45ca08987e5820ce22646090cb238235ad1230d7a0671427472b5a60d";

  /** AC-23. */
  private static final Duration LIMIT = Duration.ofMinutes(10);

  private static final int FILES = 10_000;
  private static final int FILE_BYTES = 107_375;

  private static final Path WRAPPER =
      Path.of("..").toAbsolutePath().normalize().resolve("scripts/off-deploy");
  private static final Path WORK = Path.of("target", "backup-e2e").toAbsolutePath();
  private static final Path TARGET = WORK.resolve("disk");

  /** What the shell executed when it ran commands of the README. */
  private static final Path README_TRACE = WORK.resolve("readme-trace.txt");

  /** Made for this run; neither may appear anywhere but in its secret file. */
  private static final String BACKUP_PASSWORD = "e2e-" + UUID.randomUUID();

  private static final String S3_PASSWORD = "e2e-" + UUID.randomUUID();

  /**
   * The folder on the first host; the test of the new host moves on to one there, the upgrade test
   * to the one of its own stack.
   */
  private static Path folder = WORK.resolve("first");

  /** Where the current stack's backups go. */
  private static Path target = TARGET;

  /** The releases of the upgrade test, older first. */
  private static String older = "";

  private static String newer = "";

  /**
   * E2E only: a second script of PostgreSQL's first start, which looks for the passwords in the
   * environment and the command line of every process of the container (AC-13). A restore runs the
   * same first start.
   */
  private static final String PROBE =
      """
      configs:
        secrets-probe:
          content: |
            for name in postgres-password ofc-db-password ova-db-password; do
              if { cat /proc/[0-9]*/environ /proc/[0-9]*/cmdline 2>/dev/null || true; } \\
                | tr '\\0' '\\n' | grep -F -f "/run/secrets/$$name" >/dev/null; then
                echo "probe: $$name is visible"
              fi
            done
            echo "probe: done"
      """;

  private static final String PROBE_SERVICE =
      """
        postgres:
          configs:
            - source: secrets-probe
              target: /docker-entrypoint-initdb.d/20-secrets-probe.sh
      """;

  private static String image = "";

  /** The release of the folder: the built image with the stand-in for GitHub. */
  private static String release = "";

  private static byte[] profile = new byte[0];

  /** The reports of the quick start and the decisions on them, by road network. */
  private static final Map<String, String> REPORTS = new LinkedHashMap<>();

  private static final Map<String, JsonNode> DECISIONS = new LinkedHashMap<>();
  private static String overrideText = "";
  private static final Map<String, String> SECRETS = new LinkedHashMap<>();
  private static Data before = Data.NONE;
  private static String issuerKeys = "";

  record Result(int code, String out, String err) {
    @Override
    public String toString() {
      return "exit " + code + "\n--- stdout\n" + out + "\n--- stderr\n" + err;
    }
  }

  /**
   * What one round of work leaves in the stack.
   *
   * @param report the report as the OFE gives it
   * @param artifact evidence in the OFC
   * @param policy the policy's bytes in the OVA
   */
  record Data(String report, String artifact, String policy) {
    static final Data NONE = new Data("", "", "");
  }

  // helpers

  private static Result exec(byte @Nullable [] input, Duration timeout, List<String> command)
      throws Exception {
    ProcessBuilder builder = new ProcessBuilder(command).directory(WORK.toFile());
    builder.environment().remove("DOCKER_HOST");
    Process process = builder.start();
    try (OutputStream stdin = process.getOutputStream()) {
      if (input != null) {
        stdin.write(input);
      }
    }
    CompletableFuture<String> out = read(process.getInputStream());
    CompletableFuture<String> err = read(process.getErrorStream());
    if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
      process.destroyForcibly();
      // without headers, which may hold a token
      throw new AssertionError(
          command.stream().filter(argument -> !argument.startsWith("Authorization:")).toList()
              + " did not finish in "
              + timeout);
    }
    return new Result(process.exitValue(), out.get(), err.get());
  }

  private static CompletableFuture<String> read(InputStream stream) {
    return CompletableFuture.supplyAsync(() -> {
      try (InputStream in = stream) {
        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
      } catch (IOException e) {
        return "";
      }
    });
  }

  /** Runs off-deploy; no output may show a secret (AC-13). */
  private static Result offDeploy(byte @Nullable [] input, String... arguments) throws Exception {
    List<String> command = new ArrayList<>(List.of("/bin/sh", WRAPPER.toString()));
    command.addAll(List.of(arguments));
    command.add("--dir");
    command.add(folder.toString());
    Result result = exec(input, LIMIT.plusMinutes(2), command);
    assertThat(result.out() + result.err()).doesNotContain(BACKUP_PASSWORD, S3_PASSWORD);
    return result;
  }

  private static Result ok(String... arguments) throws Exception {
    Result result = offDeploy(null, arguments);
    assertThat(result.code()).as(String.join(" ", arguments) + ": " + result).isZero();
    return result;
  }

  private static Result refused(int code, String finding, String... arguments) throws Exception {
    Result result = offDeploy(null, arguments);
    assertThat(result.code()).as(result.toString()).isEqualTo(code);
    assertThat(result.err()).contains("ERROR " + finding + ":");
    return result;
  }

  private static void secret(String name, String value) throws Exception {
    Result set = offDeploy(value.getBytes(StandardCharsets.UTF_8), "secret", "set", name);
    assertThat(set.code()).as(set.toString()).isZero();
  }

  private static Result docker(String... arguments) throws Exception {
    List<String> command = new ArrayList<>(List.of("docker"));
    command.addAll(List.of(arguments));
    return exec(null, Duration.ofMinutes(5), command);
  }

  private static String dockerOk(String... arguments) throws Exception {
    Result result = docker(arguments);
    assertThat(result.code()).as(result.toString()).isZero();
    return result.out().strip();
  }

  /** Runs a shell script as root with the test's folder as /work and the OFC's files as /blobs. */
  private static String asRoot(String script) throws Exception {
    return dockerOk(
        "run",
        "--rm",
        "--user",
        "0:0",
        "--entrypoint",
        "bash",
        "--mount",
        "type=bind,source=" + WORK + ",target=/work",
        "--mount",
        "type=volume,source=" + STACK + "_ofc-blobs,target=/blobs",
        image,
        "-euc",
        script);
  }

  record Http(int status, String location, String body) {}

  private static Http curl(String method, String url, @Nullable String body, String... headers)
      throws Exception {
    Path in = Files.createTempFile(WORK, "in", ".bin");
    Path out = Files.createTempFile(WORK, "out", ".bin");
    List<String> command =
        new ArrayList<>(
            List.of(
                "curl",
                "--silent",
                "--show-error",
                "--max-time",
                "60",
                "--cacert",
                WORK.resolve("ca.pem").toString(),
                "--output",
                out.toString(),
                "--write-out",
                "%{http_code} %header{location}",
                "--request",
                method));
    for (String host : List.of("ofe", "ofc", "ova", "auth")) {
      command.add("--resolve");
      command.add(host + ".localhost:" + HTTPS + ":127.0.0.1");
    }
    for (String header : headers) {
      command.add("--header");
      command.add(header);
    }
    if (body != null) {
      Files.writeString(in, body);
      command.add("--data-binary");
      command.add("@" + in);
    }
    command.add(url);
    Result result = exec(null, Duration.ofMinutes(2), command);
    assertThat(result.code()).as(result.toString()).isZero();
    String[] parts = result.out().strip().split(" ", 2);
    Http http =
        new Http(
            Integer.parseInt(parts[0]), parts.length > 1 ? parts[1] : "", Files.readString(out));
    Files.delete(in);
    Files.delete(out);
    return http;
  }

  private static String token(String client, String audience) throws Exception {
    Http answer =
        curl(
            "POST",
            AUTH + "/token",
            "grant_type=client_credentials&audience="
                + audience
                + "&client_id="
                + client
                + "&client_secret="
                + SECRETS.get(client),
            "Content-Type: application/x-www-form-urlencoded");
    assertThat(answer.status()).as("a token for " + client).isEqualTo(200);
    return "Authorization: Bearer " + JSON.readTree(answer.body()).path("access_token").asString();
  }

  private static String sha256(String text) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
  }

  private static void setEnv(String name, String value) throws IOException {
    Path env = folder.resolve(".env");
    String text = Files.readString(env);
    assertThat(text).containsPattern("(?m)^" + name + "=");
    Files.writeString(
        env,
        text.replaceAll("(?m)^" + name + "=.*$", Matcher.quoteReplacement(name + "=" + value)));
  }

  private static String valueOf(String name) throws IOException {
    Matcher line =
        Pattern.compile("(?m)^" + name + "=(.*)$")
            .matcher(Files.readString(folder.resolve(".env")));
    return line.find() ? line.group(1) : "";
  }

  private static String containerOf(String service) throws Exception {
    return dockerOk(
        "ps",
        "--all",
        "--quiet",
        "--filter",
        "label=com.docker.compose.project=" + STACK,
        "--filter",
        "label=com.docker.compose.oneoff=False",
        "--filter",
        "label=com.docker.compose.service=" + service);
  }

  /** The containers of the stack with the time each was started. */
  private static String started() throws Exception {
    List<String> command =
        new ArrayList<>(List.of("inspect", "--format", "{{.Name}} {{.State.StartedAt}}"));
    command.addAll(
        dockerOk("ps", "--quiet", "--filter", "label=com.docker.compose.project=" + STACK)
            .lines()
            .toList());
    return dockerOk(command.toArray(String[]::new));
  }

  // work in the stack

  private static String order() throws Exception {
    Matcher digest =
        Pattern.compile(Pattern.quote(DEFINITION) + "\\s+sha-256\\s+([0-9a-f]{64})")
            .matcher(dockerOk("exec", containerOf("ofe"), "ofe", "checks", "list"));
    assertThat(digest.find()).isTrue();
    return """
    {"format": "https://open-fitness-framework.org/ofe/order/v1",
     "snapshot": {"assetId": "https://data.example/roads",
       "representationId": "https://data.example/roads/csv",
       "snapshotId": "https://data.example/roads/snapshots/1",
       "location": {"url": "%s"}},
     "statements": [{"id": "names",
       "definition": {"id": "%s", "digest": {"algorithm": "sha-256", "value": "%s"}},
       "parameters": {"attribute": "name"}}]}
    """
        .formatted(SampleServer.URL, DEFINITION, digest.group(1));
  }

  /** Runs a job, waits for its published report, stores evidence and publishes a policy. */
  private static Data work(String name) throws Exception {
    String submitter = token("submitter", "ofe");
    Http submitted =
        curl("POST", OFE + "/v1/jobs", order(), "Content-Type: application/json", submitter);
    assertThat(submitted.status()).as(submitted.body()).isEqualTo(202);
    String job = submitted.location();
    long start = System.nanoTime();
    String status = "";
    while (!status.equals("succeeded")
        && System.nanoTime() - start < Duration.ofMinutes(2).toNanos()) {
      Thread.sleep(500);
      status = JSON.readTree(curl("GET", job, null, submitter).body()).path("status").asString();
      assertThat(status).isNotEqualTo("failed");
    }
    assertThat(status).isEqualTo("succeeded");
    Http report = curl("GET", job + "/report", null, submitter);
    assertThat(report.status()).isEqualTo(200);
    awaitPublished(report.body());

    String artifact = "evidence " + name + " " + UUID.randomUUID();
    publishEvidence(artifact, token("publisher", "ofc"));

    String policyAdmin = token("policy-admin", "ova");
    Http draft =
        curl(
            "POST",
            OVA + "/v1/policies/drafts",
            """
            {"id": "https://policies.example/%s", "version": "1", "trustedIssuers": [
              {"issuer": "%s/", "keys": {"from": "jwks"}, "allowedDefinitions": [
                {"id": "%s", "digest": {"algorithm": "sha-256", "value": "%s"}}]}]}
            """
                .formatted(name, OFE, DEFINITION, sha256("")),
            "Content-Type: application/json",
            policyAdmin);
    assertThat(draft.status()).as(draft.body()).isEqualTo(200);
    String policy = JSON.readTree(draft.body()).path("policy").toString();
    Http published =
        curl("POST", OVA + "/v1/policies", policy, "Content-Type: application/json", policyAdmin);
    assertThat(published.status()).as(published.body()).isEqualTo(201);
    return new Data(report.body(), artifact, policy);
  }

  private static void publishEvidence(String text, String publisher) throws Exception {
    Http stored =
        curl(
            "POST",
            OFC + "/v1/artifacts?artifactType=evidence",
            text,
            "Content-Type: text/plain",
            publisher);
    assertThat(stored.status()).as(stored.body()).isEqualTo(201);
  }

  private static Http artifact(String text) throws Exception {
    return curl("GET", OFC + "/artifacts/sha256/" + sha256(text), null);
  }

  private static void awaitPublished(String report) throws Exception {
    long start = System.nanoTime();
    while (!listedReports().contains(sha256(report))) {
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMinutes(1));
      Thread.sleep(1000);
    }
  }

  private static String listedReports() throws Exception {
    return curl(
            "GET",
            OFC + "/v1/reports?issuer=" + URLEncoder.encode(OFE + "/", StandardCharsets.UTF_8),
            null)
        .body();
  }

  /**
   * The reports in the OFE's data volume, one line of {@code sha256sum} each. The job API cannot
   * show them after a restore: the OFE keeps jobs in memory, so every restart forgets them, while
   * their reports stay as {@code reports/<sha256>.jws}.
   */
  private static List<String> storedReports() throws Exception {
    return dockerOk(
            "run",
            "--rm",
            "--user",
            "0:0",
            "--entrypoint",
            "bash",
            "--mount",
            "type=volume,source=" + STACK + "_ofe-data,target=/ofe-data,readonly",
            image,
            "-euc",
            "cd /ofe-data/reports && sha256sum -- *.jws")
        .lines()
        .toList();
  }

  /** The line of {@link #storedReports} for a report stored with exactly these bytes. */
  private static String stored(String report) throws Exception {
    return sha256(report) + "  " + sha256(report) + ".jws";
  }

  /** The data of the backup is there with the same bytes, and the report verifies. */
  private static void assertHolds(Data data) throws Exception {
    assertThat(storedReports()).contains(stored(data.report()));
    String keys = curl("GET", OFE + "/.well-known/jwks.json", null).body();
    assertThat(JSON.readTree(keys)).isEqualTo(JSON.readTree(issuerKeys));
    JWSObject jws = JWSObject.parse(data.report());
    JWK key = Objects.requireNonNull(JWKSet.parse(keys).getKeyByKeyId(jws.getHeader().getKeyID()));
    assertThat(jws.verify(new ECDSAVerifier(key.toECKey()))).isTrue();

    assertThat(listedReports()).contains(sha256(data.report()));
    assertThat(artifact(data.report()).body()).isEqualTo(data.report());
    assertThat(artifact(data.artifact()).body()).isEqualTo(data.artifact());
    Http policy = policy(data);
    assertThat(policy.status()).as(policy.body()).isEqualTo(200);
    assertThat(policy.body()).isEqualTo(data.policy());
  }

  private static void assertGone(Data data) throws Exception {
    assertThat(storedReports()).doesNotContain(stored(data.report()));
    assertThat(listedReports()).doesNotContain(sha256(data.report()));
    assertThat(artifact(data.report()).status()).isEqualTo(404);
    assertThat(artifact(data.artifact()).status()).isEqualTo(404);
    assertThat(policy(data).status()).isEqualTo(404);
  }

  private static Http policy(Data data) throws Exception {
    return curl(
        "GET",
        OVA + "/v1/policies/sha256/" + sha256(data.policy()) + "/content",
        null,
        token("policy-admin", "ova"));
  }

  // backups

  /** Waits for the backup the service makes by itself when there is none at the target (AC-8). */
  private static void awaitFirstBackup() throws Exception {
    long start = System.nanoTime();
    JsonNode backup = status();
    while (backup.path("lastBackup").asString("").isEmpty()) {
      assertThat(backup.path("status").asString()).as(backup.toString()).isEqualTo("up");
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMinutes(3));
      Thread.sleep(2000);
      backup = status();
    }
    assertThat(backup.path("nextBackup").asString()).isNotEmpty();
  }

  private static JsonNode status() throws Exception {
    return JSON.readTree(ok("status", "--json").out()).path("backup");
  }

  /** Runs {@code off-deploy backup} and returns the backup's id. */
  private static String backup() throws Exception {
    String started = started();
    Result backup = ok("backup");
    Matcher line =
        Pattern.compile("Backup ([0-9a-f]+) of (\\S+): .+, secrets included\\.")
            .matcher(backup.out());
    assertThat(line.find()).as(backup.toString()).isTrue();
    // AC-5: no service was stopped or restarted
    assertThat(started()).isEqualTo(started);
    return line.group(1);
  }

  private static List<String> listed() throws Exception {
    List<String> ids = new ArrayList<>();
    for (JsonNode entry : JSON.readTree(ok("backup", "list", "--json").out()).path("backups")) {
      ids.add(entry.path("id").asString());
      assertThat(entry.path("secretsIncluded").asBoolean()).isTrue();
      assertThat(entry.path("sizeBytes").asLong()).isPositive();
      assertThat(entry.path("release").asString()).isNotEmpty();
    }
    return ids;
  }

  private static void up() throws Exception {
    ok("up");
    Files.writeString(WORK.resolve("ca.pem"), ok("ca").out());
  }

  // setup

  @BeforeAll
  static void pushRelease() throws Exception {
    String built = System.getenv("IMAGE");
    assumeTrue(built != null && !built.isBlank(), "IMAGE names the built image (CI test env)");
    image = built;
    Files.createDirectories(WORK);
    cleanUp();
    Files.createDirectories(TARGET);
    dockerOk("tag", image, RELEASE);
    Result pushed = docker("push", RELEASE);
    for (int attempt = 0; attempt < 20 && pushed.code() != 0; attempt++) {
      Thread.sleep(1000);
      pushed = docker("push", RELEASE);
    }
    assertThat(pushed.code()).as(pushed.toString()).isZero();
    CheckPacks.Released packs = CheckPacks.packs(CheckPacks.download());
    profile = packs.profile();
    String withPacks = CheckPacks.image(BackupIT::dockerOk, WORK, RELEASE, packs).split("@", 2)[0];
    // only the tag, as an operator names a release; setup pins its digest
    release = releaseOf(withPacks, OLDER);
    String version = Objects.requireNonNull(System.getProperty("off-deploy.version"));
    Optional<String> published = new PublishedRelease().before(version);
    if (published.isPresent()) {
      older = published.get();
      newer = PublishedRelease.base(version);
      String reference = "ghcr.io/" + PublishedRelease.NAME + ":" + older;
      dockerOk("pull", reference);
      dockerOk("tag", reference, REPOSITORY + ":" + older);
      dockerOk("push", REPOSITORY + ":" + older);
      releaseOf(RELEASE, newer);
    } else {
      older = OLDER;
      newer = NEWER;
      releaseOf(withPacks, newer);
    }
    System.out.println(
        "PROJ-19 AC-22: the upgrade goes from "
            + (published.isPresent() ? "the published release " : "this build as ")
            + older
            + " to "
            + newer);
  }

  /** The build as the release of this version; unchanged if it already is that release. */
  private static String releaseOf(String build, String version) throws Exception {
    String reference = REPOSITORY + ":" + version;
    if (dockerOk("inspect", "--format", "{{range .Config.Env}}{{println .}}{{end}}", build)
        .lines()
        .anyMatch(("APP_VERSION=" + version)::equals)) {
      dockerOk("tag", build, reference);
      dockerOk("push", reference);
      return reference;
    }
    String container = dockerOk("create", build);
    try {
      dockerOk("commit", "--change", "ENV APP_VERSION=" + version, container, reference);
    } finally {
      docker("rm", container);
    }
    dockerOk("push", reference);
    return reference;
  }

  @AfterAll
  static void tearDown() throws Exception {
    if (!image.isEmpty()) {
      cleanUp();
    }
  }

  /** Removes what this test made: its stack, volumes, store and files (some belong to root). */
  private static void cleanUp() throws Exception {
    if (Files.exists(folder.resolve(".env"))) {
      offDeploy(null, "down");
    }
    docker("rm", "--force", "--volumes", S3_CONTAINER);
    removeVolumes();
    asRoot(
        "rm -rf /work/first /work/new-host /work/my-stack /work/quick-start /work/disk"
            + " /work/upgrade-disk /work/sample /work/store");
    docker("volume", "rm", "--force", STACK + "_ofc-blobs");
  }

  private static void removeVolumes() throws Exception {
    for (String volume :
        dockerOk("volume", "ls", "--quiet", "--filter", "label=com.docker.compose.project=" + STACK)
            .lines()
            .filter(line -> !line.isBlank())
            .toList()) {
      dockerOk("volume", "rm", "--force", volume);
    }
  }

  // PROJ-12 AC-1 to AC-7, AC-12

  @Test
  @Order(1)
  void theQuickStartGoesFromAnEmptyFolderToADecision() throws Exception {
    QuickStart.Steps steps = new QuickStart.Steps(System.out::println);
    steps.timed("setup", () -> ok("setup", "--image", release));
    setStack();
    steps.timed(
        "adding the clients",
        () -> {
          addClient("submitter", "ofe:submit");
          addClient("evaluator", "ova:evaluate");
          return true;
        });
    addClient("publisher", "ofc:publish");
    addClient("policy-admin", "ova:policy-admin");

    // the time for downloading images is the operator's, not a step's
    String proxy = "";
    for (String line : ok("config").out().lines().map(String::strip).toList()) {
      if (line.startsWith("image: ") && !line.contains("localhost:5000/")) {
        String reference = line.substring("image: ".length());
        dockerOk("pull", reference);
        if (reference.contains("caddy")) {
          proxy = reference;
        }
      }
    }
    Map<String, byte[]> networks = new LinkedHashMap<>();
    CheckPacks.roadNetworks()
        .forEach((network, content) -> networks.put(QuickStart.file(network), content));
    overrideText =
        PROBE + SampleServer.create(WORK.resolve("sample"), proxy, networks) + PROBE_SERVICE;
    Files.writeString(folder.resolve("compose.override.yml"), overrideText);

    steps.timed("up", () -> ok("up"));
    Files.writeString(WORK.resolve("ca.pem"), ok("ca").out());
    // PROJ-10 AC-13
    assertThat(docker("logs", containerOf("postgres")).toString())
        .contains("probe: done")
        .doesNotContain("is visible");

    // PROJ-13 AC-2: as the README has it
    steps.timed("pack install", () -> readme(List.of(ReadmeCommands.INSTALL_PACK)));
    // AC-1
    Http published = artifact(new String(profile, StandardCharsets.UTF_8));
    assertThat(published.status()).as(published.body()).isEqualTo(200);
    assertThat(published.body()).isEqualTo(new String(profile, StandardCharsets.UTF_8));

    String submitter = steps.timed("token for the job", () -> token("submitter", "ofe"));
    String evaluator = steps.timed("token for the decision", () -> token("evaluator", "ova"));
    assess(steps, QuickStart.VALID, submitter, evaluator, "FIT", List.of());
    // AC-7: the quick start ends with the first decision
    assertThat(steps.total()).isLessThanOrEqualTo(QuickStart.TOTAL_LIMIT);

    assess(
        new QuickStart.Steps(System.out::println),
        QuickStart.DANGLING_NODE,
        submitter,
        evaluator,
        "NOT_FIT",
        List.of(QuickStart.REFERENCES));
  }

  private static void setStack() throws IOException {
    setEnv("STACK_NAME", STACK);
    setEnv("HTTP_PORT", Integer.toString(HTTP));
    setEnv("HTTPS_PORT", Integer.toString(HTTPS));
  }

  private static void addClient(String id, String role) throws Exception {
    Result added = ok("client", "add", id, "--roles", role, "--json");
    SECRETS.put(id, JSON.readTree(added.out()).path("clientSecret").asString());
  }

  /** From the order to the decision for one road network (AC-2 to AC-6). */
  private static void assess(
      QuickStart.Steps steps,
      String network,
      String submitter,
      String evaluator,
      String result,
      List<String> notMet)
      throws Exception {
    String jobStep = "job for " + network;
    String report = steps.timed(jobStep, () -> runJob(network, submitter));
    steps.within(jobStep, QuickStart.JOB_LIMIT);
    REPORTS.put(network, report);
    String listingStep = "listing of the report on " + network;
    steps.timed(
        listingStep,
        () -> {
          awaitListed(network, report);
          return true;
        });
    steps.within(listingStep, QuickStart.LISTING_LIMIT);

    steps.named(
        "report on " + network,
        () -> {
          assertReport(network, report);
          return true;
        });

    String decisionStep = "decision on " + network;
    DECISIONS.put(
        network, steps.timed(decisionStep, () -> decide(network, evaluator, result, notMet)));
    steps.within(decisionStep, QuickStart.DECISION_LIMIT);
  }

  /** Submits the order, waits for the end of the job and returns its report. */
  private static String runJob(String network, String submitter) throws Exception {
    long start = System.nanoTime();
    Http submitted =
        curl(
            "POST",
            OFE + "/v1/jobs",
            QuickStart.order(network, profile),
            "Content-Type: application/json",
            submitter);
    assertThat(submitted.status()).as(submitted.body()).isEqualTo(202);
    JsonNode job = JSON.readTree(submitted.body());
    while (Set.of("queued", "running").contains(job.path("status").asString())
        && System.nanoTime() - start < QuickStart.JOB_LIMIT.toNanos()) {
      Thread.sleep(500);
      Http answer = curl("GET", submitted.location(), null, submitter);
      assertThat(answer.status()).as(answer.body()).isEqualTo(200);
      job = JSON.readTree(answer.body());
    }
    QuickStart.assertSucceeded(job);
    Http report = curl("GET", submitted.location() + "/report", null, submitter);
    assertThat(report.status()).as(report.body()).isEqualTo(200);
    return report.body();
  }

  /** Waits until the OFC lists the report for its asset, asked without a token. */
  private static void awaitListed(String network, String report) throws Exception {
    long start = System.nanoTime();
    String search =
        OFC
            + "/v1/reports?assetId="
            + URLEncoder.encode(QuickStart.assetId(network), StandardCharsets.UTF_8);
    Http listed = curl("GET", search, null);
    while (!listed.body().contains(sha256(report))
        && System.nanoTime() - start < QuickStart.LISTING_LIMIT.toNanos()) {
      Thread.sleep(1000);
      listed = curl("GET", search, null);
    }
    assertThat(listed.status()).as(listed.body()).isEqualTo(200);
    assertThat(listed.body()).contains(sha256(report));
  }

  /** The report verifies, has every result, and its evidence is in the OFC (AC-3, AC-4). */
  private static void assertReport(String network, String report) throws Exception {
    JWSObject jws = JWSObject.parse(report);
    JWKSet keys = JWKSet.parse(curl("GET", OFE + "/.well-known/jwks.json", null).body());
    JWK key = Objects.requireNonNull(keys.getKeyByKeyId(jws.getHeader().getKeyID()));
    assertThat(jws.verify(new ECDSAVerifier(key.toECKey()))).as("the signature").isTrue();
    JsonNode offReport = offReport(report);
    QuickStart.assertResults(offReport, profile);

    List<QuickStart.Evidence> evidence = QuickStart.evidence(offReport);
    assertThat(evidence).isNotEmpty();
    Map<String, String> contents = new LinkedHashMap<>();
    for (QuickStart.Evidence file : evidence) {
      assertThat(file.url()).startsWith(OFC + "/");
      Http stored = curl("GET", file.url(), null);
      assertThat(stored.status()).as(file + " " + stored.body()).isEqualTo(200);
      assertThat(sha256(stored.body())).as(file.toString()).isEqualTo(file.sha256());
      contents.put(file.id(), stored.body());
    }
    if (network.equals(QuickStart.DANGLING_NODE)) {
      List<String> ids = QuickStart.evidenceFor(offReport, profile, QuickStart.REFERENCES);
      assertThat(ids).isNotEmpty();
      assertThat(ids.stream().map(contents::get).toList().toString())
          .contains(QuickStart.DANGLING_REFERENCE);
    }
  }

  private static JsonNode offReport(String report) throws Exception {
    return QuickStart.offReport(JSON.readTree(JWSObject.parse(report).getPayload().toBytes()));
  }

  /** Asks the OVA with open trust and returns what must be the same after a restore. */
  private static JsonNode decide(
      String network, String evaluator, String result, List<String> notMet) throws Exception {
    String report = Objects.requireNonNull(REPORTS.get(network));
    Http answer =
        curl(
            "POST",
            OVA + "/v1/evaluations:build",
            QuickStart.question(offReport(report), profile),
            "Content-Type: application/json",
            evaluator);
    return QuickStart.assertDecision(
        answer.status(), answer.body(), result, notMet, sha256(report));
  }

  // PROJ-13

  /**
   * Runs commands of the README in the deployment folder as an operator does, in one shell that
   * stops at the first failure. What the shell executes goes to a file of its own, so that the test
   * can prove that no secret is in a command line.
   */
  private static Result readme(List<String> headings) throws Exception {
    Path bin = Files.createDirectories(WORK.resolve("bin"));
    Files.copy(WRAPPER, bin.resolve("off-deploy"), StandardCopyOption.REPLACE_EXISTING);
    assertThat(bin.resolve("off-deploy").toFile().setExecutable(true)).isTrue();
    String script = ReadmeCommands.read().script(headings);
    if (headings.equals(ReadmeCommands.TO_THE_DECISIONS)) {
      Path requests = WORK.resolve("requests");
      ReadmeCommands.copyRequests(requests);
      script = ReadmeCommands.withRequestsFrom(script, "file://" + requests);
    }
    Path file = WORK.resolve("readme.sh");
    Files.writeString(file, script);
    Result result =
        exec(
            null,
            LIMIT,
            List.of(
                "bash",
                "-c",
                "cd \"$1\" && exec 9>\"$5\" && export PATH=\"$2:$PATH\" release=\"$3\" BASH_XTRACEFD=9"
                    + " && exec bash -e -x -o pipefail \"$4\"",
                "readme",
                folder.toString(),
                bin.toString(),
                OLDER,
                file.toString(),
                README_TRACE.toString()));
    assertThat(result.code()).as(headings + ": " + result).isZero();
    return result;
  }

  // PROJ-13 AC-2, AC-3, AC-5

  @Test
  @Order(2)
  void theReadmeLeadsToBothDecisions() throws Exception {
    Result result = readme(ReadmeCommands.TO_THE_DECISIONS);

    assertThat(result.out())
        .contains(
            "valid: report published\n",
            "dangling-node: report published\n",
            "https://example.org/quick-start/valid")
        .endsWith("valid: \"result\":\"FIT\"\ndangling-node: \"result\":\"NOT_FIT\"\n");
    String shown = Files.readString(README_TRACE) + result.out() + result.err();
    assertThat(shown).contains("grant_type=client_credentials");
    Path files = folder.resolveSibling("quick-start");
    for (String name : List.of("client-secret", "ofe.token", "ova.token")) {
      String value = Files.readString(files.resolve(name)).strip().replaceFirst("^.*[= ]", "");
      assertThat(value).as(name).hasSizeGreaterThan(20);
      assertThat(shown.contains(value)).as(name + " is visible").isFalse();
    }
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(files)))
        .isEqualTo("rwx------");
    try (Stream<Path> made = Files.list(files)) {
      for (Path file : made.toList()) {
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
            .as(file.toString())
            .isEqualTo("rw-------");
      }
    }
  }

  // AC-5, AC-6, AC-8, AC-11, AC-12, AC-13

  @Test
  @Order(3)
  void aRunningStackIsBackedUpToAFolderOnTheHost() throws Exception {
    setEnv("BACKUP_TARGET", TARGET.toString());
    setEnv("BACKUP_SECRETS", "on");

    // AC-3
    assertThat(refused(2, "SECRET_MISSING", "check").err())
        .contains("off-deploy secret set backup-password");
    secret("backup-password", BACKUP_PASSWORD);

    up();
    awaitFirstBackup();
    issuerKeys = curl("GET", OFE + "/.well-known/jwks.json", null).body();
    String service = dockerOk("inspect", containerOf("backup"));
    assertThat(service).doesNotContain(BACKUP_PASSWORD, "docker.sock");
    assertThat(dockerOk("inspect", "--format", "{{.HostConfig.Memory}}", containerOf("backup")))
        .isEqualTo(Long.toString(512L * 1024 * 1024));

    before = work("before");
    String id = backup();
    assertThat(listed()).contains(id).first().isEqualTo(id);
    assertThat(docker("logs", containerOf("backup")).toString()).doesNotContain(BACKUP_PASSWORD);
    // AC-5: the target holds no readable name or content
    assertThat(asRoot("grep -rlaF -e evidence -e ofe-issuer /work/disk || true")).isEmpty();
  }

  // AC-7, AC-12, AC-14, AC-15, AC-16

  @Test
  @Order(4)
  void aRestoreIntoTheSameStackBringsBackExactlyTheBackup() throws Exception {
    // AC-7: evidence is published all the time while the backup runs
    String publisher = token("publisher", "ofc");
    AtomicBoolean stop = new AtomicBoolean();
    CompletableFuture<List<String>> publishing =
        CompletableFuture.supplyAsync(() -> {
          List<String> texts = new ArrayList<>();
          while (!stop.get()) {
            String text = "during the backup " + UUID.randomUUID();
            try {
              publishEvidence(text, publisher);
            } catch (Exception e) {
              throw new IllegalStateException(e);
            }
            texts.add(text);
          }
          return texts;
        });
    String id;
    try {
      id = backup();
    } finally {
      stop.set(true);
    }
    List<String> during = publishing.get();
    assertThat(during).isNotEmpty();
    Data after = work("after");
    assertHolds(after);

    assertThat(refused(2, "STACK_RUNNING", "restore", id, "--yes").err())
        .contains("off-deploy down");
    ok("down");
    assertThat(listed()).contains(id);
    Result unconfirmed = refused(2, "CONFIRMATION_REQUIRED", "restore", "latest");
    assertThat(unconfirmed.out()).contains(id, "will be lost");

    ok("restore", id, "--yes");
    up();

    assertHolds(before);
    assertGone(after);
    int kept = 0;
    for (String text : during) {
      Http stored = artifact(text);
      // never an entry without its file
      assertThat(stored.status()).as(stored.body()).isIn(Set.of(200, 404));
      if (stored.status() == 200) {
        assertThat(stored.body()).isEqualTo(text);
        kept++;
      }
    }
    System.out.println("PROJ-10 AC-7: " + kept + " of " + during.size() + " were in the backup");
  }

  // AC-17, AC-18; PROJ-12 AC-8, EC-6

  @Test
  @Order(5)
  void aRestoreOntoANewHostGivesTheSameStack() throws Exception {
    String issuer = Files.readString(folder.resolve("ofe-issuer.yaml"));
    String release = valueOf("OFF_DEPLOY_IMAGE");
    String tokenKeys = curl("GET", AUTH + "/.well-known/jwks.json", null).body();
    ok("down");
    removeVolumes();

    folder = WORK.resolve("new-host");
    Files.createDirectories(folder);
    Files.writeString(
        folder.resolve(".env"),
        """
        OFF_DEPLOY_IMAGE=%s
        STACK_NAME=%s
        BACKUP_TARGET=%s
        BACKUP_SECRETS=on
        """
            .formatted(release, STACK, TARGET));
    secret("backup-password", BACKUP_PASSWORD);

    ok("restore", "latest", "--yes");
    assertThat(valueOf("HTTPS_PORT")).isEqualTo(Integer.toString(HTTPS));
    assertThat(valueOf("HTTP_PORT")).isEqualTo(Integer.toString(HTTP));
    ok("setup");
    // PROJ-12 EC-6: only packs.yaml came back; up gets the pack's files
    assertThat(folder.resolve("packs/store")).doesNotExist();
    up();

    assertThat(Files.readString(folder.resolve("ofe-issuer.yaml"))).isEqualTo(issuer);
    assertThat(JSON.readTree(curl("GET", AUTH + "/.well-known/jwks.json", null).body()))
        .isEqualTo(JSON.readTree(tokenKeys));
    assertHolds(before);

    // PROJ-12 AC-8: no new job, the same reports, the same decisions
    QuickStart.Steps steps = new QuickStart.Steps(System.out::println);
    String evaluator = token("evaluator", "ova");
    for (Map.Entry<String, JsonNode> decision : DECISIONS.entrySet()) {
      String network = decision.getKey();
      boolean fit = network.equals(QuickStart.VALID);
      JsonNode again =
          steps.named(
              "decision on " + network + " after the restore",
              () ->
                  decide(
                      network,
                      evaluator,
                      fit ? "FIT" : "NOT_FIT",
                      fit ? List.of() : List.of(QuickStart.REFERENCES)));
      assertThat(again).as("decision on " + network).isEqualTo(decision.getValue());
    }
    assertThat(DECISIONS).hasSize(2);
  }

  // PROJ-11 AC-1, AC-6 to AC-8, AC-14 to AC-16

  /** The files of the folder that belong into git. */
  private static Map<String, String> committed() throws IOException {
    Map<String, String> files = new LinkedHashMap<>();
    for (String name :
        List.of(".env", "accounts.yaml", "packs.yaml", "compose.override.yml", "ofe-issuer.yaml")) {
      files.put(name, Files.readString(folder.resolve(name)));
    }
    return files;
  }

  /** The version of the release a service of this repository's image runs. */
  private static String running() throws Exception {
    Matcher version =
        Pattern.compile("(?m)^APP_VERSION=(.*)$")
            .matcher(
                dockerOk(
                    "inspect",
                    "--format",
                    "{{range .Config.Env}}{{println .}}{{end}}",
                    containerOf("token-server")));
    assertThat(version.find()).isTrue();
    return version.group(1);
  }

  /** Everything an upgrade and a rollback must leave as it was. */
  private static void assertKept(Data data, Map<String, String> files, String tokenKeys)
      throws Exception {
    assertHolds(before);
    assertHolds(data);
    assertThat(JSON.readTree(curl("GET", AUTH + "/.well-known/jwks.json", null).body()))
        .isEqualTo(JSON.readTree(tokenKeys));
    // the override still applies: its own service runs
    assertThat(containerOf("sample")).isNotEmpty();
    // the check pack still works, with a client's earlier secret
    JsonNode decision = DECISIONS.get(QuickStart.VALID);
    if (decision != null) {
      assertThat(decide(QuickStart.VALID, token("evaluator", "ova"), "FIT", List.of()))
          .isEqualTo(decision);
    }
    Map<String, String> now = committed();
    now.replaceAll((name, text) -> text.replaceAll("(?m)^OFF_DEPLOY_IMAGE=.*$", ""));
    Map<String, String> then = new LinkedHashMap<>(files);
    then.replaceAll((name, text) -> text.replaceAll("(?m)^OFF_DEPLOY_IMAGE=.*$", ""));
    assertThat(now).isEqualTo(then);
  }

  /**
   * A new stack on the older release, with a pack, a decision and data, as an operator has it
   * before an upgrade (PROJ-19, AC-22).
   */
  private static void startOnTheOlderRelease() throws Exception {
    ok("down");
    removeVolumes();
    folder = WORK.resolve("my-stack"); // the name in the README, whose last commands remove it
    target = Files.createDirectories(WORK.resolve("upgrade-disk"));
    ok("setup", "--image", REPOSITORY + ":" + older);
    setStack();
    setEnv("BACKUP_TARGET", target.toString());
    setEnv("BACKUP_SECRETS", "on");
    secret("backup-password", BACKUP_PASSWORD);
    addClient("submitter", "ofe:submit");
    addClient("evaluator", "ova:evaluate");
    addClient("publisher", "ofc:publish");
    addClient("policy-admin", "ova:policy-admin");
    Files.writeString(folder.resolve("compose.override.yml"), overrideText);
    up();
    awaitFirstBackup();
    issuerKeys = curl("GET", OFE + "/.well-known/jwks.json", null).body();

    REPORTS.clear();
    DECISIONS.clear();
    // a published release gets the pack from GitHub, a build of this run from the stand-in
    Result install = offDeploy(null, "pack", "install", CheckPacks.INSPIRE);
    if (QuickStart.realPackInstalled(
        install.code(),
        install.err(),
        "true".equals(System.getenv(QuickStart.RELEASE_RUN)),
        System.out::println)) {
      assess(
          new QuickStart.Steps(System.out::println),
          QuickStart.VALID,
          token("submitter", "ofe"),
          token("evaluator", "ova"),
          "FIT",
          List.of());
    }
    before = work("upgrade-base");
  }

  @Test
  @Order(6)
  void anUpgradeKeepsEverythingAndARollbackGoesBackToItsBackup() throws Exception {
    startOnTheOlderRelease();
    assertThat(running()).isEqualTo(older);
    Data early = work("before-upgrade");
    Map<String, String> files = committed();
    String reference = valueOf("OFF_DEPLOY_IMAGE");
    String tokenKeys = curl("GET", AUTH + "/.well-known/jwks.json", null).body();
    List<String> reports = storedReports();

    // AC-7: how the stack answers while the upgrade runs, by the time each answer was there
    AtomicBoolean stop = new AtomicBoolean();
    CompletableFuture<Map<Long, Boolean>> asking =
        CompletableFuture.supplyAsync(() -> {
          Map<Long, Boolean> answers = new LinkedHashMap<>();
          while (!stop.get()) {
            boolean answered;
            try {
              answered = artifact(early.artifact()).status() == 200;
            } catch (Exception | AssertionError e) {
              answered = false;
            }
            answers.put(System.currentTimeMillis(), answered);
          }
          return answers;
        });
    Result upgrade;
    try {
      upgrade = ok("upgrade", newer);
    } finally {
      stop.set(true);
    }
    assertThat(upgrade.out())
        .containsPattern("Current release +" + Pattern.quote(older) + " \\(OFE ")
        .containsPattern("New release +" + Pattern.quote(newer) + " \\(OFE ")
        .contains("releases/tag/v" + newer, "Backup ", "The stack is ready.");
    assertThat(valueOf("OFF_DEPLOY_IMAGE")).startsWith(REPOSITORY + ":" + newer + "@sha256:");
    // .env changes right after the backup
    long switched = Files.getLastModifiedTime(folder.resolve(".env")).toMillis();
    List<Boolean> untilBackup =
        asking.get().entrySet().stream()
            .filter(answer -> answer.getKey() < switched)
            .map(Map.Entry::getValue)
            .toList();
    assertThat(untilBackup).isNotEmpty().doesNotContain(false);
    assertThat(running()).isEqualTo(newer);
    assertKept(early, files, tokenKeys);
    ok("check");
    assertThat(ok("upgrade", newer).out()).contains("nothing was changed");

    Data late = work("after-upgrade");
    assertThat(refused(2, "CONFIRMATION_REQUIRED", "rollback").out())
        .contains("Previous release " + older, "will be lost");
    assertHolds(late);

    ok("rollback", "--yes");

    assertThat(valueOf("OFF_DEPLOY_IMAGE")).isEqualTo(reference);
    assertThat(running()).isEqualTo(older);
    assertKept(early, files, tokenKeys);
    assertGone(late);
    assertThat(storedReports()).isEqualTo(reports);
    refused(2, "ROLLBACK_NOT_POSSIBLE", "rollback", "--yes");

    // AC-2, AC-3, EC-1, EC-2: the release is changed by hand while the stack is down
    ok("down");
    setEnv(
        "OFF_DEPLOY_IMAGE",
        dockerOk(
                "inspect",
                "--format",
                "{{range .RepoDigests}}{{println .}}{{end}}",
                REPOSITORY + ":" + newer)
            .lines()
            .filter(line -> line.startsWith(REPOSITORY + "@"))
            .findFirst()
            .orElseThrow()
            .replace("@", ":" + newer + "@"));
    assertThat(refused(2, "RELEASE_CHANGED", "up").err()).contains(older, newer);
    ok("upgrade");
    assertThat(running()).isEqualTo(newer);
    assertKept(early, files, tokenKeys);
    assertThat(
            JSON.readTree(ok("backup", "list", "--json").out())
                .path("backups")
                .get(0)
                .path("release")
                .asString())
        .isEqualTo(older);
  }

  private static void awaitStore(Path certificate) throws Exception {
    String address = S3_HOST + ":" + S3_PORT;
    Result health = new Result(0, "", "");
    for (int attempt = 0; attempt < 60; attempt++) {
      health =
          exec(
              null,
              Duration.ofSeconds(30),
              List.of(
                  "curl",
                  "--silent",
                  "--show-error",
                  "--fail",
                  "--max-time",
                  "10",
                  "--cacert",
                  certificate.toString(),
                  "--resolve",
                  address + ":127.0.0.1",
                  "https://" + address + "/minio/health/live"));
      if (health.code() == 0) {
        return;
      }
      Thread.sleep(1000);
    }
    throw new AssertionError(health + "\n" + docker("logs", S3_CONTAINER));
  }

  // AC-22 (S3 over TLS), EC-6

  @Test
  @Order(7)
  void anS3StoreIsATargetToo() throws Exception {
    awaitFirstBackup();
    Path store = Files.createDirectories(WORK.resolve("store"));
    SampleServer.certificate(store, S3_HOST);
    Files.copy(store.resolve("cert.pem"), store.resolve("public.crt"));
    Files.copy(store.resolve("key.pem"), store.resolve("private.key"));
    // the store wants to create this folder, and the mount is read-only
    Files.createDirectories(store.resolve("CAs"));
    Path environment = store.resolve("env");
    Files.writeString(
        environment, "MINIO_ROOT_USER=e2e-backup\nMINIO_ROOT_PASSWORD=" + S3_PASSWORD + "\n");
    // not part of the stack, because it has to run while the stack is down
    dockerOk(
        "run",
        "--detach",
        "--name",
        S3_CONTAINER,
        "--env-file",
        environment.toString(),
        "--publish",
        S3_PORT + ":9000",
        "--tmpfs",
        "/data:mode=1777",
        "--mount",
        "type=bind,source=" + store + ",target=/certs,readonly",
        S3_IMAGE,
        "server",
        "/data",
        "--address",
        ":9000",
        "--certs-dir",
        "/certs");
    awaitStore(store.resolve("cert.pem"));
    // the store's certificate is private; an operator's store has a public one
    Files.writeString(
        folder.resolve("compose.override.yml"),
        overrideText
            + """
              backup:
                environment:
                  RESTIC_CACERT: /run/store-ca.pem
                extra_hosts:
                  - "%s:host-gateway"
                volumes:
                  - %s:/run/store-ca.pem:ro
            """
                .formatted(S3_HOST, store.resolve("cert.pem")));
    setEnv("BACKUP_TARGET", "s3:https://" + S3_HOST + ":" + S3_PORT + "/off-backups/stack");
    setEnv("BACKUP_S3_ACCESS_KEY_ID", "e2e-backup");
    assertThat(refused(2, "SECRET_MISSING", "check").err())
        .contains("off-deploy secret set backup-s3-secret-key");
    secret("backup-s3-secret-key", S3_PASSWORD);

    up();
    awaitFirstBackup();
    String id = backup();
    assertThat(dockerOk("inspect", containerOf("backup")))
        .doesNotContain(BACKUP_PASSWORD, S3_PASSWORD);
    Data after = work("after-s3");
    ok("down");
    assertThat(listed()).contains(id);
    ok("restore", id, "--yes");
    up();
    assertHolds(before);
    assertGone(after);
  }

  // AC-23

  @Test
  @Order(8)
  void tenThousandFilesAreBackedUpAndRestoredWithinTenMinutes() throws Exception {
    setEnv("BACKUP_TARGET", target.toString());
    up();
    awaitFirstBackup();
    assertThat(valueOf("BACKUP_MEMORY")).isEqualTo("512M");
    asRoot(
        "mkdir /blobs/load; cd /blobs/load; for i in $(seq "
            + FILES
            + "); do mkdir -p $((i % 100)); head -c "
            + FILE_BYTES
            + " /dev/urandom > $((i % 100))/$i; done; chown -R --reference=/blobs /blobs/load");
    String sums = "cd /blobs/load && find . -type f | sort | xargs sha256sum | sha256sum";
    String checksum = asRoot(sums);

    long start = System.nanoTime();
    String id = backup();
    Duration backup = Duration.ofNanos(System.nanoTime() - start);
    ok("down");
    asRoot("rm -rf /blobs/load");
    start = System.nanoTime();
    ok("restore", id, "--yes");
    Duration restore = Duration.ofNanos(System.nanoTime() - start);

    System.out.println(
        "PROJ-10 AC-23: backup "
            + backup.toMillis()
            + " ms, restore "
            + restore.toMillis()
            + " ms");
    assertThat(asRoot("find /blobs/load -type f | wc -l")).isEqualTo(Integer.toString(FILES));
    assertThat(asRoot(sums)).isEqualTo(checksum);
    assertThat(backup).isLessThanOrEqualTo(LIMIT);
    assertThat(restore).isLessThanOrEqualTo(LIMIT);
  }

  // PROJ-13 AC-6

  @Test
  @Order(9)
  void theReadmeRemovesTheStackWithoutATrace() throws Exception {
    up();
    assertThat(leftOfTheStack()).isNotEmpty();

    readme(ReadmeCommands.REMOVAL);

    assertThat(leftOfTheStack()).isEmpty();
    assertThat(folder).doesNotExist();
    assertThat(folder.resolveSibling("quick-start")).doesNotExist();
  }

  /** The containers, volumes and networks of the stack, by label and by name. */
  private static List<String> leftOfTheStack() throws Exception {
    List<String> left = new ArrayList<>();
    for (String filter :
        List.of("label=com.docker.compose.project=" + STACK, "name=^/?" + STACK + "[_-]")) {
      for (List<String> list :
          List.of(
              List.of("ps", "--all", "--format", "container {{.Names}}"),
              List.of("volume", "ls", "--format", "volume {{.Name}}"),
              List.of("network", "ls", "--format", "network {{.Name}}"))) {
        List<String> command = new ArrayList<>(list);
        command.add("--filter");
        command.add(filter);
        dockerOk(command.toArray(String[]::new))
            .lines()
            .filter(line -> !line.isBlank() && !line.endsWith(" " + S3_CONTAINER))
            .forEach(left::add);
      }
    }
    return left;
  }
}
