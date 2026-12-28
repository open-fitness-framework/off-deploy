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
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * Backup and restore of a whole stack (PROJ-10), run with the host wrapper like an operator does:
 * into the same stack, onto a new host, with a folder and with an S3 store over TLS as targets, and
 * with 10,000 files. Needs the same environment as {@link StackIT}; skipped without {@code IMAGE}.
 *
 * <p>The tests run in order on one stack; each builds on the state the one before left.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BackupIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String STACK = "offbackup";
  private static final String RELEASE = "localhost:5000/off-deploy:e2e-backup";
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

  /** Made for this run; neither may appear anywhere but in its secret file. */
  private static final String BACKUP_PASSWORD = "e2e-" + UUID.randomUUID();

  private static final String S3_PASSWORD = "e2e-" + UUID.randomUUID();

  /** The folder on the first host; the third test moves on to the one on the new host. */
  private static Path folder = WORK.resolve("first");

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
      throw new AssertionError(command + " did not finish in " + timeout);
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
  static void release() throws Exception {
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
    asRoot("rm -rf /work/first /work/new-host /work/disk /work/sample /work/store");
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

  // AC-5, AC-6, AC-8, AC-11, AC-12, AC-13

  @Test
  @Order(1)
  void aRunningStackIsBackedUpToAFolderOnTheHost() throws Exception {
    ok("setup", "--image", RELEASE);
    setEnv("STACK_NAME", STACK);
    setEnv("HTTP_PORT", Integer.toString(HTTP));
    setEnv("HTTPS_PORT", Integer.toString(HTTPS));
    setEnv("BACKUP_TARGET", TARGET.toString());
    setEnv("BACKUP_SECRETS", "on");
    for (Map.Entry<String, String> client :
        Map.of(
                "publisher", "ofc:publish",
                "submitter", "ofe:submit",
                "policy-admin", "ova:policy-admin")
            .entrySet()) {
      Result added = ok("client", "add", client.getKey(), "--roles", client.getValue(), "--json");
      SECRETS.put(client.getKey(), JSON.readTree(added.out()).path("clientSecret").asString());
    }
    String proxy =
        ok("config")
            .out()
            .lines()
            .map(String::strip)
            .filter(line -> line.startsWith("image: ") && line.contains("caddy"))
            .findFirst()
            .orElseThrow()
            .substring("image: ".length());
    overrideText = PROBE + SampleServer.create(WORK.resolve("sample"), proxy) + PROBE_SERVICE;
    Files.writeString(folder.resolve("compose.override.yml"), overrideText);

    // AC-3
    assertThat(refused(2, "SECRET_MISSING", "check").err())
        .contains("off-deploy secret set backup-password");
    secret("backup-password", BACKUP_PASSWORD);

    up();
    // AC-13
    assertThat(docker("logs", containerOf("postgres")).toString())
        .contains("probe: done")
        .doesNotContain("is visible");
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
  @Order(2)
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

  // AC-17, AC-18

  @Test
  @Order(3)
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
    up();

    assertThat(Files.readString(folder.resolve("ofe-issuer.yaml"))).isEqualTo(issuer);
    assertThat(JSON.readTree(curl("GET", AUTH + "/.well-known/jwks.json", null).body()))
        .isEqualTo(JSON.readTree(tokenKeys));
    assertHolds(before);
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
  @Order(4)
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
  @Order(5)
  void tenThousandFilesAreBackedUpAndRestoredWithinTenMinutes() throws Exception {
    setEnv("BACKUP_TARGET", TARGET.toString());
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
}
