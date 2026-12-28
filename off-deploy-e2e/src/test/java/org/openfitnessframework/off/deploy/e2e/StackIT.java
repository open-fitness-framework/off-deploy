package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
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
 * The whole stack (PROJ-6) from a deployment folder, run with the host wrapper like an operator
 * does: setup, up, the services through the proxy with real tokens, status, logs, down, S3 and
 * metrics. Needs the built image in {@code IMAGE}, Docker and the test environment's registry on
 * localhost:5000 (deploy/compose.test.yml); skipped without {@code IMAGE}.
 *
 * <p>The tests run in order on one stack; each builds on the state the one before left.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class StackIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String STACK = "offstack";
  private static final String RELEASE = "localhost:5000/off-deploy:e2e";
  private static final int HTTP = 18080;
  private static final int HTTPS = 18443;
  private static final String OFC = "https://ofc.localhost:" + HTTPS;
  private static final String OVA = "https://ova.localhost:" + HTTPS;
  private static final String AUTH = "https://auth.localhost:" + HTTPS;
  private static final String OFE = "https://ofe.localhost:" + HTTPS;

  /** The ids of the definitions the OFE ships and publishes to the OFC at every start. */
  private static final List<String> OFE_DEFINITIONS =
      List.of(
          "https://open-fitness-framework.org/defs/attribute-completeness/1.0",
          "https://open-fitness-framework.org/defs/schema-conformity/1.0");

  /** A recognisable test value for the MinIO of this test, not a secret. */
  private static final String MINIO_PASSWORD = "test-only-minio-password";

  private static final Path ROOT = Path.of("..").toAbsolutePath().normalize();
  private static final Path WRAPPER = ROOT.resolve("scripts/off-deploy");
  private static final Path WORK = Path.of("target", "stack-e2e").toAbsolutePath();
  private static final Path FOLDER = WORK.resolve(STACK);

  /** PROJ-12: a folder of its own for the real pack; its stack is never started. */
  private static final String REAL_PACK_STACK = "offrealpack";

  private static final Path REAL_PACK_FOLDER = WORK.resolve(REAL_PACK_STACK);

  private static String image = "";
  private static String publisherSecret = "";
  private static String evaluatorSecret = "";
  private static String submitterSecret = "";
  private static String policyAdminSecret = "";
  private static String definitionLocation = "";
  private static byte[] definitionBody = new byte[0];

  record Result(int code, String out, String err) {
    @Override
    public String toString() {
      return "exit " + code + "\n--- stdout\n" + out + "\n--- stderr\n" + err;
    }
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

  private static Result offDeploy(String... arguments) throws Exception {
    return offDeployWithInput(null, arguments);
  }

  private static Result offDeployWithInput(byte @Nullable [] input, String... arguments)
      throws Exception {
    return offDeployIn(FOLDER, input, arguments);
  }

  private static Result offDeployIn(Path folder, byte @Nullable [] input, String... arguments)
      throws Exception {
    List<String> command = new ArrayList<>(List.of("/bin/sh", WRAPPER.toString()));
    command.addAll(List.of(arguments));
    command.add("--dir");
    command.add(folder.toString());
    return exec(input, Duration.ofMinutes(10), command);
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

  /** One HTTPS request through the proxy with curl, trusting only the stack's internal CA. */
  @SuppressWarnings("ArrayRecordComponent") // a test value, compared with isEqualTo on its bytes
  record Http(int status, String headers, byte[] body) {
    String text() {
      return new String(body, StandardCharsets.UTF_8);
    }

    @Nullable String header(String name) {
      for (String line : headers.lines().toList()) {
        int colon = line.indexOf(':');
        if (colon > 0 && line.substring(0, colon).equalsIgnoreCase(name)) {
          return line.substring(colon + 1).strip();
        }
      }
      return null;
    }
  }

  private static Http curl(String method, String url, @Nullable Path body, String... headers)
      throws Exception {
    Path out = Files.createTempFile(WORK, "body", ".bin");
    Path head = Files.createTempFile(WORK, "head", ".txt");
    List<String> command =
        new ArrayList<>(
            List.of(
                "curl",
                "--silent",
                "--show-error",
                "--max-time",
                "120",
                "--cacert",
                WORK.resolve("ca.pem").toString(),
                "--output",
                out.toString(),
                "--dump-header",
                head.toString(),
                "--write-out",
                "%{http_code}",
                "--request",
                method));
    for (String host : List.of("ofe", "ofc", "ova", "auth")) {
      for (int port : List.of(HTTP, HTTPS)) {
        command.add("--resolve");
        command.add(host + ".localhost:" + port + ":127.0.0.1");
      }
    }
    for (String header : headers) {
      command.add("--header");
      command.add(header);
    }
    if (body != null) {
      command.add("--data-binary");
      command.add("@" + body);
    }
    command.add(url);
    Result result = exec(null, Duration.ofMinutes(3), command);
    assertThat(result.code()).as(result.toString()).isZero();
    Http http =
        new Http(
            Integer.parseInt(result.out().strip()),
            Files.readString(head, StandardCharsets.ISO_8859_1),
            Files.readAllBytes(out));
    Files.delete(out);
    Files.delete(head);
    return http;
  }

  private static String token(String clientId, String secret, String audience) throws Exception {
    Path form = Files.createTempFile(WORK, "form", ".txt");
    Files.writeString(
        form,
        "grant_type=client_credentials&audience="
            + audience
            + "&client_id="
            + clientId
            + "&client_secret="
            + secret);
    Http response =
        curl("POST", AUTH + "/token", form, "Content-Type: application/x-www-form-urlencoded");
    Files.delete(form);
    assertThat(response.status()).as(response.text()).isEqualTo(200);
    return JSON.readTree(response.body()).path("access_token").asString();
  }

  private static String containerOf(String service) throws Exception {
    Result ps =
        docker(
            "ps",
            "--all",
            "--quiet",
            "--filter",
            "label=com.docker.compose.project=" + STACK,
            "--filter",
            "label=com.docker.compose.service=" + service);
    assertThat(ps.code()).as(ps.toString()).isZero();
    return ps.out().strip().lines().findFirst().orElse("");
  }

  private static String inspect(String service, String format) throws Exception {
    Result result = docker("inspect", "--format", format, containerOf(service));
    assertThat(result.code()).as(result.toString()).isZero();
    return result.out().strip();
  }

  private static void setEnv(String name, String value) throws IOException {
    Path env = FOLDER.resolve(".env");
    String text = Files.readString(env, StandardCharsets.UTF_8);
    String line = name + "=" + value;
    String replaced = text.replaceAll("(?m)^" + name + "=.*$", Matcher.quoteReplacement(line));
    Files.writeString(
        env, replaced.equals(text) && !text.contains(line) ? text + line + "\n" : replaced);
  }

  /** The OFE's entry of {@code status --json}; the command exits 0. */
  private static JsonNode ofeStatus() throws Exception {
    Result status = offDeploy("status", "--json");
    assertThat(status.code()).as(status.toString()).isZero();
    for (JsonNode service : JSON.readTree(status.out()).path("services")) {
      if (service.path("service").asString().equals("ofe")) {
        return service;
      }
    }
    throw new AssertionError("no ofe in " + status.out());
  }

  private static String record() throws IOException {
    return Files.readString(FOLDER.resolve("ofe-issuer.yaml"));
  }

  private static String sha256(byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  // setup

  @BeforeAll
  static void release() throws Exception {
    String built = System.getenv("IMAGE");
    assumeTrue(built != null && !built.isBlank(), "IMAGE names the built image (CI test env)");
    image = built;
    Files.createDirectories(WORK);
    cleanUp();
    assertThat(docker("tag", image, RELEASE).code()).isZero();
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

  /** Removes the stack, its volumes and the folder (secrets/ belongs to 10001, so via Docker). */
  private static void cleanUp() throws Exception {
    if (Files.exists(FOLDER.resolve(".env"))) {
      offDeploy("down");
    }
    Result volumes =
        docker("volume", "ls", "--quiet", "--filter", "label=com.docker.compose.project=" + STACK);
    for (String volume : volumes.out().strip().lines().filter(l -> !l.isBlank()).toList()) {
      docker("volume", "rm", "--force", volume);
    }
    if (Files.exists(FOLDER) || Files.exists(REAL_PACK_FOLDER)) {
      docker(
          "run",
          "--rm",
          "--user",
          "0:0",
          "--entrypoint",
          "rm",
          "--mount",
          "type=bind,source=" + WORK + ",target=/work",
          image,
          "-rf",
          "/work/" + STACK,
          "/work/" + REAL_PACK_STACK);
    }
  }

  // AC-1, AC-23, AC-27, AC-14 (secrets by setup)

  @Test
  @Order(1)
  void setupAndUpStartTheStackWithinFiveMinutes() throws Exception {
    Result setup = offDeploy("setup", "--image", RELEASE);
    assertThat(setup.code()).as(setup.toString()).isZero();
    assertThat(setup.out())
        .contains(
            "secrets/postgres-password", "secrets/ofc-db-password", "secrets/ova-db-password");
    assertThat(setup.out()).doesNotContain("s3-secret-key");
    String env = Files.readString(FOLDER.resolve(".env"));
    assertThat(env).contains("\nHTTP_PORT=80\n", "\nHTTPS_PORT=443\n", "\nOFC_MEMORY=512M\n");
    setEnv("HTTP_PORT", Integer.toString(HTTP));
    setEnv("HTTPS_PORT", Integer.toString(HTTPS));
    setEnv("OPERATOR_NAME", "E2E Operator");

    // PROJ-7 EC-6: the key setup made for port 443 names another issuer; without a record, check
    // only warns, and up moves it aside and generates one for the new port (no manual deletion)
    Result mismatch = offDeploy("check");
    assertThat(mismatch.code()).as(mismatch.toString()).isZero();
    assertThat(mismatch.err()).contains("WARNING ISSUER_KEY_MISMATCH");

    Result publisher =
        offDeploy(
            "client", "add", "publisher", "--roles", "ofc:publish", "--label", "E2E", "--json");
    assertThat(publisher.code()).as(publisher.toString()).isZero();
    publisherSecret = JSON.readTree(publisher.out()).path("clientSecret").asString();
    Result evaluator = offDeploy("client", "add", "evaluator", "--roles", "ova:evaluate", "--json");
    assertThat(evaluator.code()).as(evaluator.toString()).isZero();
    evaluatorSecret = JSON.readTree(evaluator.out()).path("clientSecret").asString();
    Result submitter = offDeploy("client", "add", "submitter", "--roles", "ofe:submit", "--json");
    assertThat(submitter.code()).as(submitter.toString()).isZero();
    submitterSecret = JSON.readTree(submitter.out()).path("clientSecret").asString();
    Result policyAdmin =
        offDeploy("client", "add", "policy-admin", "--roles", "ova:policy-admin", "--json");
    assertThat(policyAdmin.code()).as(policyAdmin.toString()).isZero();
    policyAdminSecret = JSON.readTree(policyAdmin.out()).path("clientSecret").asString();

    // AC-27: the pinned images are on the host first, then up is timed from start to exit
    Result config = offDeploy("config");
    assertThat(config.code()).as(config.toString()).isZero();
    for (String line : config.out().lines().toList()) {
      String trimmed = line.strip();
      if (trimmed.startsWith("image: ") && !trimmed.contains("localhost:5000/")) {
        Result pull = docker("pull", trimmed.substring("image: ".length()));
        assertThat(pull.code()).as(pull.toString()).isZero();
      }
    }

    long start = System.nanoTime();
    Result up = offDeploy("up");
    Duration took = Duration.ofNanos(System.nanoTime() - start);

    assertThat(up.code()).as(up.toString()).isZero();
    assertThat(up.err())
        .contains(
            "Replaced the OFE's signing key",
            "the settings give https://ofe.localhost:" + HTTPS + "/",
            "secrets/ofe-signing-key.replaced-");
    System.out.println("AC-27: off-deploy up took " + took.toMillis() + " ms");
    assertThat(took).isLessThanOrEqualTo(Duration.ofMinutes(5));
    assertThat(up.out())
        .contains(
            "The stack is ready.",
            "https://ofc.localhost:18443/",
            "https://ova.localhost:18443/",
            "https://auth.localhost:18443/token",
            "Engine         https://ofe.localhost:18443/",
            // PROJ-8 AC-9
            "reports of this stack are for trying OFF out only, because their issuer"
                + " https://ofe.localhost:18443/ cannot be reached from other machines")
        .doesNotContain("job API");

    // PROJ-7 AC-9: the issuer and kid are recorded in the folder before the OFE's first start
    assertThat(up.err()).contains("Recorded the OFE's issuer");
    String record = Files.readString(FOLDER.resolve("ofe-issuer.yaml"));
    assertThat(record).contains("issuer: \"" + OFE + "/\"", "kid: \"" + OFE + "/#key-");

    // AC-3
    Result ca = offDeploy("ca");
    assertThat(ca.code()).as(ca.toString()).isZero();
    assertThat(ca.out()).startsWith("-----BEGIN CERTIFICATE-----");
    Files.writeString(WORK.resolve("ca.pem"), ca.out());
  }

  // AC-2, AC-11, AC-13

  @Test
  @Order(2)
  void theServicesAnswerThroughTheProxyOnly() throws Exception {
    Http page = curl("GET", OFC + "/", null);
    assertThat(page.status()).isEqualTo(200);
    assertThat(page.text()).contains("E2E Operator");
    assertThat(curl("GET", OVA + "/livez", null).status()).isEqualTo(200);
    Http jwks = curl("GET", AUTH + "/.well-known/jwks.json", null);
    assertThat(jwks.status()).isEqualTo(200);
    assertThat(JSON.readTree(jwks.body()).path("keys").size()).isEqualTo(1);

    for (String base : List.of(OFE, OFC, OVA, AUTH)) {
      assertThat(curl("GET", base + "/health", null).status()).as(base).isEqualTo(404);
      assertThat(curl("GET", base + "/metrics", null).status()).as(base).isEqualTo(404);
    }

    // PROJ-7 AC-2: the OFE's issuer JWKS holds the public part of secrets/ofe-signing-key
    assertThat(curl("GET", OFE + "/livez", null).status()).isEqualTo(200);
    assertThat(curl("GET", OFE + "/openapi.json", null).status()).isEqualTo(200);
    JsonNode key = JSON.readTree(readAsRoot(FOLDER, "secrets/ofe-signing-key"));
    Http issuerKeys = curl("GET", OFE + "/.well-known/jwks.json", null);
    assertThat(issuerKeys.status()).isEqualTo(200);
    JsonNode published = null;
    for (JsonNode candidate : JSON.readTree(issuerKeys.body()).path("keys")) {
      if (candidate.path("kid").asString().equals(key.path("kid").asString())) {
        published = candidate;
      }
    }
    assertThat(published).as("the signing key's kid in the OFE's JWKS").isNotNull();
    JsonNode found = java.util.Objects.requireNonNull(published);
    assertThat(found.path("x").asString()).isEqualTo(key.path("x").asString());
    assertThat(found.path("y").asString()).isEqualTo(key.path("y").asString());
    assertThat(found.has("d")).isFalse();
    Http redirect = curl("GET", "http://ofc.localhost:" + HTTP + "/x?a=1", null);
    assertThat(redirect.status()).isEqualTo(308);
    assertThat(redirect.header("Location")).isEqualTo(OFC + "/x?a=1");

    // only HTTP_PORT and HTTPS_PORT are published on the host
    Result ports =
        docker(
            "ps",
            "--filter",
            "label=com.docker.compose.project=" + STACK,
            "--format",
            "{{.Names}} {{.Ports}}");
    for (String line : ports.out().strip().lines().toList()) {
      for (String mapping : List.of(line.replace(", ", ",").split(",", -1))) {
        if (mapping.contains("->")) {
          assertThat(mapping).as(line).containsAnyOf(":18080->", ":18443->");
        }
      }
    }

    // AC-13: a valid X-Request-Id is kept, another one replaced
    Http kept = curl("GET", OVA + "/livez", null, "X-Request-Id: e2e-req.1");
    assertThat(kept.header("X-Request-Id")).isEqualTo("e2e-req.1");
    Http replaced = curl("GET", OVA + "/livez", null, "X-Request-Id: not valid!");
    assertThat(replaced.header("X-Request-Id")).isNotBlank().isNotEqualTo("not valid!");
  }

  /** Reads a file of a folder or volume as root (secrets belong to 10001 with mode 0600). */
  private static String readAsRoot(Path folder, String relative) throws Exception {
    Result cat =
        docker(
            "run",
            "--rm",
            "--user",
            "0:0",
            "--entrypoint",
            "cat",
            "--mount",
            "type=bind,source=" + folder + ",target=/f,readonly",
            image,
            "/f/" + relative);
    assertThat(cat.code()).as("cat " + relative + " exit " + cat.code()).isZero();
    return cat.out();
  }

  private static Result inVolume(String volume, String... command) throws Exception {
    List<String> arguments =
        new ArrayList<>(
            List.of(
                "run",
                "--rm",
                "--user",
                "0:0",
                "--entrypoint",
                command[0],
                "--mount",
                "type=volume,source=" + STACK + "_" + volume + ",target=/v,readonly",
                image));
    arguments.addAll(List.of(command).subList(1, command.length));
    return docker(arguments.toArray(String[]::new));
  }

  // AC-8, AC-9, AC-12

  @Test
  @Order(3)
  void theServicesAcceptTheStacksTokens() throws Exception {
    String ofcToken = token("publisher", publisherSecret, "ofc");
    Path definition = WORK.resolve("definition.json");
    try (InputStream in =
        StackIT.class.getResourceAsStream("/stack/attribute-completeness-1.0.json")) {
      assertThat(in).isNotNull();
      Files.write(definition, in.readAllBytes());
    }
    Http published =
        curl(
            "POST",
            OFC + "/v1/definitions",
            definition,
            "Content-Type: application/json",
            "Authorization: Bearer " + ofcToken);
    assertThat(published.status()).as(published.text()).isEqualTo(201);
    definitionLocation = String.valueOf(published.header("Location"));
    assertThat(definitionLocation).startsWith(OFC + "/v1/artifacts/sha256/");
    definitionBody = Files.readAllBytes(definition);
    String digest = sha256(definitionBody);
    Http stored = curl("GET", OFC + "/artifacts/sha256/" + digest, null);
    assertThat(stored.status()).isEqualTo(200);
    assertThat(stored.body()).isEqualTo(definitionBody);

    String ovaToken = token("evaluator", evaluatorSecret, "ova");
    Http caller = curl("GET", OVA + "/v1/caller", null, "Authorization: Bearer " + ovaToken);
    assertThat(caller.status()).as(caller.text()).isNotEqualTo(401).isLessThan(300);
    Http refused =
        curl(
            "POST",
            OFC + "/v1/definitions",
            definition,
            "Content-Type: application/json",
            "Authorization: Bearer " + ovaToken);
    assertThat(refused.status()).isEqualTo(401);

    // AC-9
    assertThat(inspect("ofc", "{{json .Config.Env}}"))
        .contains("OFC_PUBLIC_BASE_URL=" + OFC + "/", "OFC_GATEWAY_ISSUER=" + AUTH + "/");
    assertThat(inspect("ova", "{{json .Config.Env}}"))
        .contains("OVA_EVALUATOR_ID=" + OVA + "/", "OVA_OFC_BASE_URL=http://ofc:8080/");
    assertThat(inspect("token-server", "{{json .Config.Env}}"))
        .contains("OFF_DEPLOY_ISSUER=" + AUTH + "/", "OFF_DEPLOY_AUDIENCE_OVA=" + OVA + "/");

    // AC-12: 64 MiB through the proxy, stored unchanged
    byte[] bundle = new byte[64 * 1024 * 1024];
    new SecureRandom().nextBytes(bundle);
    Path file = WORK.resolve("bundle.tar.gz");
    Files.write(file, bundle);
    Http uploaded =
        curl(
            "POST",
            OFC + "/v1/artifacts?artifactType=schema-bundle&id=urn:off-deploy:e2e:bundle",
            file,
            "Content-Type: application/gzip",
            "Authorization: Bearer " + ofcToken);
    assertThat(uploaded.status()).as(uploaded.text()).isEqualTo(201);
    String bundleDigest = sha256(bundle);
    assertThat(uploaded.header("Location")).endsWith("/v1/artifacts/sha256/" + bundleDigest);
    Http downloaded = curl("GET", OFC + "/artifacts/sha256/" + bundleDigest, null);
    assertThat(downloaded.status()).isEqualTo(200);
    assertThat(sha256(downloaded.body())).isEqualTo(bundleDigest);
    Files.delete(file);
  }

  // AC-10, AC-22, AC-21, AC-14

  @Test
  @Order(4)
  void statusLogsAndTheDatabaseRoles() throws Exception {
    Result status = offDeploy("status", "--json");
    assertThat(status.code()).as(status.toString()).isZero();
    JsonNode document = JSON.readTree(status.out());
    assertThat(document.path("services").size()).isEqualTo(4);
    for (JsonNode service : document.path("services")) {
      assertThat(service.path("reachable").asBoolean()).as(service.toString()).isTrue();
      if (service.path("service").asString().equals("token-server")) {
        assertThat(service.path("checks").path("jwks-published").path("status").asString())
            .as(service.toString())
            .isEqualTo("up");
      }
    }
    Result table = offDeploy("status");
    assertThat(table.code()).isZero();
    assertThat(table.out()).contains("SERVICE", "ofe", "ofc", "ova", "token-server");

    Result logs = offDeploy("logs", "ofc", "--tail", "5");
    assertThat(logs.code()).as(logs.toString()).isZero();
    assertThat(logs.out().strip()).isNotEmpty();

    String postgres = containerOf("postgres");
    Result own =
        docker(
            "exec",
            postgres,
            "sh",
            "-c",
            "PGPASSWORD=\"$(cat /run/secrets/ofc-db-password)\" psql -h 127.0.0.1 -U ofc -d ofc"
                + " -tAc 'select current_user'");
    assertThat(own.code()).as(own.toString()).isZero();
    assertThat(own.out().strip()).isEqualTo("ofc");
    Result foreign =
        docker(
            "exec",
            postgres,
            "sh",
            "-c",
            "PGPASSWORD=\"$(cat /run/secrets/ofc-db-password)\" psql -h 127.0.0.1 -U ofc -d ova"
                + " -tAc 'select 1'");
    assertThat(foreign.code()).as(foreign.toString()).isNotZero();
    assertThat(foreign.err()).contains("permission denied");
    Result other =
        docker(
            "exec",
            postgres,
            "sh",
            "-c",
            "PGPASSWORD=\"$(cat /run/secrets/ova-db-password)\" psql -h 127.0.0.1 -U ova -d ofc"
                + " -tAc 'select 1'");
    assertThat(other.code()).as(other.toString()).isNotZero();
  }

  // PROJ-8 AC-2, AC-3, AC-8, EC-3: the bundle as shipped, without the test's data server

  @Test
  @Order(4)
  void theOfeRefusesForeignTokensAndPrivateAddresses() throws Exception {
    assertThat(variable("ofe", "OFE_GATEWAY_CA_FILE")).isEqualTo("/run/caddy-ca/root.crt");
    assertThat(inspect("ofe", "{{json .Config.Env}}")).doesNotContain("OFE_DOWNLOAD_");

    // the proxy's private address; on another port than 443 the OFE refuses the order at once
    String url = "https://ofc.localhost/data.csv";
    String order = order("{\"url\": \"" + url + "\"}");
    assertThat(submit(order, null).status()).isEqualTo(401);
    assertThat(submit(order, token("publisher", publisherSecret, "ofc")).status()).isEqualTo(401);
    String token = token("submitter", submitterSecret, "ofe");
    Http jobs = curl("GET", OFE + "/v1/jobs", null, "Authorization: Bearer " + token);
    assertThat(jobs.status()).as(jobs.text()).isEqualTo(200);
    // every account here belongs to STACK_ORG, so a job of the publisher would be listed too
    assertThat(JSON.readTree(jobs.body()).path("jobs").size()).as(jobs.text()).isZero();

    Http file = submit(order("{\"path\": \"/etc/hostname\"}"), token);
    assertThat(file.status()).as(file.text()).isBetween(400, 499);
    Http plain = submit(order("{\"url\": \"http://ofc.localhost/data.csv\"}"), token);
    assertThat(plain.status()).as(plain.text()).isBetween(400, 499);

    Http blocked = submit(order, token);
    assertThat(blocked.status()).as(blocked.text()).isEqualTo(202);
    JsonNode job = awaitJob(String.valueOf(blocked.header("Location")), token);
    assertThat(job.path("status").asString()).as(job.toString()).isEqualTo("failed");
    assertThat(job.toString()).contains("DOWNLOAD_BLOCKED");
  }

  // PROJ-7 AC-6: the runner's hardening as Docker runs it

  @Test
  @Order(4)
  void theRunnerIsHardenedAndSharesOnlyTheJobVolume() throws Exception {
    assertThat(inspect("runner", "{{.Image}}")).isEqualTo(inspect("ofe", "{{.Image}}"));
    assertThat(inspect("runner", "{{.Config.User}}")).isEqualTo("10002:10001");
    assertThat(inspect("runner", "{{json .Config.Cmd}}")).isEqualTo("[\"ofe\",\"runner\"]");
    assertThat(inspect("runner", "{{.HostConfig.NetworkMode}}")).isEqualTo("none");
    assertThat(inspect("runner", "{{.HostConfig.ReadonlyRootfs}}")).isEqualTo("true");
    assertThat(inspect("runner", "{{json .HostConfig.CapDrop}}")).isEqualTo("[\"ALL\"]");
    assertThat(inspect("runner", "{{json .HostConfig.SecurityOpt}}"))
        .contains("no-new-privileges:true");
    assertThat(inspect("runner", "{{json .HostConfig.Tmpfs}}")).isIn("null", "{}");
    // the image's own ENV defaults (e.g. OFE_DATA_DIR) are not settings of the bundle;
    // beyond them, the bundle sets only the two settings the OFE permits for the runner
    Result image =
        docker(
            "image",
            "inspect",
            "--format",
            "{{json .Config.Env}}",
            inspect("runner", "{{.Image}}"));
    assertThat(image.code()).as(image.toString()).isZero();
    Set<String> defaults = new HashSet<>();
    for (JsonNode variable : JSON.readTree(image.out().strip())) {
      defaults.add(variable.asString());
    }
    List<String> names = new ArrayList<>();
    List<String> beyondImage = new ArrayList<>();
    for (JsonNode variable : JSON.readTree(inspect("runner", "{{json .Config.Env}}"))) {
      String entry = variable.asString();
      String name = entry.split("=", 2)[0];
      if (name.startsWith("OFE_")) {
        names.add(name);
        if (!defaults.contains(entry)) {
          beyondImage.add(name);
        }
      }
    }
    assertThat(names).contains("OFE_JOB_DIR", "OFE_CHECK_WORKER_MAX_HEAP");
    assertThat(beyondImage).isSubsetOf("OFE_JOB_DIR", "OFE_CHECK_WORKER_MAX_HEAP");
    for (String service : List.of("runner", "ofe")) {
      JsonNode jobs = null;
      for (JsonNode mount : JSON.readTree(inspect(service, "{{json .Mounts}}"))) {
        if (mount.path("Name").asString().equals(STACK + "_ofe-jobs")) {
          jobs = mount;
        }
        if (service.equals("runner")) {
          assertThat(mount.path("Destination").asString()).doesNotStartWith("/run/secrets");
        }
      }
      assertThat(jobs).as(service).isNotNull();
      assertThat(java.util.Objects.requireNonNull(jobs).path("RW").asBoolean())
          .as(service)
          .isTrue();
    }
    assertThat(inspect("runner", "{{len .Mounts}}")).isEqualTo("1");
  }

  // PROJ-7 AC-13, AC-15, AC-18

  @Test
  @Order(4)
  void theOfePublishesToTheOfcWithTheRefreshedToken() throws Exception {
    Result stat = inVolume("ofe-ofc-token", "stat", "-c", "%a %u:%g", "/v/token");
    assertThat(stat.code()).as(stat.toString()).isZero();
    assertThat(stat.out().strip()).isEqualTo("600 10001:10001");
    Result read = inVolume("ofe-ofc-token", "cat", "/v/token");
    assertThat(read.code()).isZero();
    String token = read.out().strip();
    Http publisher = curl("GET", OFC + "/v1/publisher", null, "Authorization: Bearer " + token);
    assertThat(publisher.status()).isEqualTo(200);
    JsonNode identity = JSON.readTree(publisher.body());
    assertThat(identity.path("publisher").asBoolean()).isTrue();
    assertThat(identity.path("sub").asString()).isEqualTo("local");

    // only ofe and token-refresh mount the token
    Result users =
        docker(
            "ps",
            "--all",
            "--filter",
            "label=com.docker.compose.project=" + STACK,
            "--filter",
            "volume=" + STACK + "_ofe-ofc-token",
            "--format",
            "{{.Label \"com.docker.compose.service\"}}");
    assertThat(users.out().strip().lines().sorted().toList())
        .containsExactly("ofe", "token-refresh");

    // the OFE's artifact set reaches the OFC in the background after its start
    JsonNode ofe = ofeStatus();
    for (int attempt = 0;
        attempt < 60
            && !ofe.path("checks")
                .path("ofc")
                .path("artifacts")
                .path("status")
                .asString()
                .equals("published");
        attempt++) {
      Thread.sleep(2000);
      ofe = ofeStatus();
    }
    JsonNode checks = ofe.path("checks");
    assertThat(checks.path("ofc").path("status").asString()).as(ofe.toString()).isEqualTo("up");
    assertThat(checks.path("ofc").path("artifacts").path("status").asString())
        .as(ofe.toString())
        .isEqualTo("published");
    for (String component : List.of("signing-key", "storage", "runner")) {
      assertThat(checks.path(component).path("status").asString())
          .as(component + " " + ofe)
          .isEqualTo("up");
    }
    // PROJ-8 AC-10: the OFE is fully up with the bundle as shipped (ofeStatus checks the exit code)
    assertThat(checks.path("gateway-jwks").path("status").asString())
        .as(ofe.toString())
        .isEqualTo("up");
    assertThat(ofe.path("status").asString()).as(ofe.toString()).isEqualTo("up");
    for (String id : OFE_DEFINITIONS) {
      Http listed =
          curl(
              "GET",
              OFC + "/v1/artifacts?id=" + java.net.URLEncoder.encode(id, StandardCharsets.UTF_8),
              null);
      assertThat(listed.status()).as(id + " " + listed.text()).isEqualTo(200);
      assertThat(listed.text()).as(id).contains("sha256");
    }
    Result table = offDeploy("status");
    assertThat(table.code()).isZero();
    assertThat(table.out()).contains("gateway-jwks", "signing-key", "storage", "runner");

    // no token and no client secret in any log
    String secret = readAsRoot(FOLDER, "secrets/ofe-client-secret").strip();
    Result logs = offDeploy("logs");
    assertThat(logs.code()).isZero();
    assertThat(logs.out() + logs.err())
        .contains("token_refreshed")
        .doesNotContain(token)
        .doesNotContain(secret);
  }

  // The OFC and the OVA fetch the OFE's issuer keys at its issuer URI, i.e. through the proxy at a
  // private address and, in local mode, with a certificate of the internal CA

  @Test
  @Order(4)
  void theOfcAcceptsAReportSignedWithTheOfesIssuerKey() throws Exception {
    ECKey key = ECKey.parse(readAsRoot(FOLDER, "secrets/ofe-signing-key"));
    String id = OFE + "/reports/e2e-issuer-keys";
    String payload;
    try (InputStream in = StackIT.class.getResourceAsStream("/stack/fitness-report.json")) {
      assertThat(in).isNotNull();
      payload =
          new String(in.readAllBytes(), StandardCharsets.UTF_8)
              .replace("$ISSUER", OFE + "/")
              .replace("$ID", id);
    }
    JWSObject jws =
        new JWSObject(
            new JWSHeader.Builder(JWSAlgorithm.ES256)
                .type(new JOSEObjectType("vc+jwt"))
                .contentType("vc")
                .keyID(key.getKeyID())
                .build(),
            new Payload(payload));
    jws.sign(new ECDSASigner(key));
    Path report = WORK.resolve("report.jwt");
    Files.writeString(report, jws.serialize(), StandardCharsets.US_ASCII);

    Http published =
        curl(
            "POST",
            OFC + "/v1/reports",
            report,
            "Content-Type: application/vc+jwt",
            "Authorization: Bearer " + token("publisher", publisherSecret, "ofc"));
    assertThat(published.status()).as(published.text()).isEqualTo(201);
    JsonNode stored = JSON.readTree(published.body()).path("report");
    assertThat(stored.path("id").asString()).isEqualTo(id);
    assertThat(stored.path("issuer").asString()).isEqualTo(OFE + "/");
    assertThat(stored.path("kid").asString()).isEqualTo(key.getKeyID());
  }

  @Test
  @Order(4)
  void theOvaDraftsAPolicyWithTheOfesIssuerKeys() throws Exception {
    String kid = ECKey.parse(readAsRoot(FOLDER, "secrets/ofe-signing-key")).getKeyID();
    Path request = WORK.resolve("draft.json");
    Files.writeString(
        request,
        """
        {"id": "https://policies.example/e2e", "version": "1", "trustedIssuers": [
          {"issuer": "%s/", "keys": {"from": "jwks"}, "allowedDefinitions": [
            {"id": "https://defs.example/e2e", "digest": {"algorithm": "sha-256", "value": "%s"}}
          ]}
        ]}
        """
            .formatted(OFE, sha256(new byte[0])));

    Http draft =
        curl(
            "POST",
            OVA + "/v1/policies/drafts",
            request,
            "Content-Type: application/json",
            "Authorization: Bearer " + token("policy-admin", policyAdminSecret, "ova"));
    assertThat(draft.status()).as(draft.text()).isEqualTo(200);
    JsonNode issuer = JSON.readTree(draft.body()).path("policy").path("trustedIssuers").path(0);
    assertThat(issuer.path("issuer").asString()).isEqualTo(OFE + "/");
    assertThat(issuer.path("keys").path(0).path("id").asString()).isEqualTo(kid);
  }

  // PROJ-8 AC-5, AC-6, AC-7: from the token to the published report

  @Test
  @Order(5)
  void aJobRunsFromTheTokenToTheReportInTheCatalogue() throws Exception {
    Path override = FOLDER.resolve("compose.override.yml");
    Files.writeString(
        override,
        SampleServer.create(WORK.resolve("sample"), inspect("proxy", "{{.Config.Image}}")));
    Result up = offDeploy("up");
    assertThat(up.code()).as(up.toString()).isZero();

    // AC-5: right after up, with a token from the stack
    String token = token("submitter", submitterSecret, "ofe");
    long submittedAt = System.nanoTime();
    Http submitted = submit(order("{\"url\": \"" + SampleServer.URL + "\"}"), token);
    assertThat(submitted.status()).as(submitted.text()).isEqualTo(202);
    String location = String.valueOf(submitted.header("Location"));
    assertThat(location).startsWith(OFE + "/v1/jobs/");

    // AC-6
    JsonNode job = awaitJob(location, token);
    Duration took = Duration.ofNanos(System.nanoTime() - submittedAt);
    System.out.println("PROJ-8 AC-6: the job took " + took.toMillis() + " ms");
    assertThat(job.path("status").asString()).as(job.toString()).isEqualTo("succeeded");
    assertThat(took).isLessThanOrEqualTo(Duration.ofMinutes(2));
    long succeededAt = System.nanoTime();
    Http report = curl("GET", location + "/report", null, "Authorization: Bearer " + token);
    assertThat(report.status()).as(report.text()).isEqualTo(200);
    JWSObject jws = JWSObject.parse(report.text());
    JWKSet keys = JWKSet.parse(curl("GET", OFE + "/.well-known/jwks.json", null).text());
    JWK key = java.util.Objects.requireNonNull(keys.getKeyByKeyId(jws.getHeader().getKeyID()));
    assertThat(jws.verify(new ECDSAVerifier(key.toECKey()))).isTrue();
    JsonNode credential = JSON.readTree(jws.getPayload().toBytes());
    assertThat(credential.path("issuer").asString()).isEqualTo(OFE + "/");
    JsonNode assertion =
        credential.path("credentialSubject").path("offReport").path("assertions").path(0);
    assertThat(assertion.path("details").path("presentRecords").asString())
        .as(credential.toString())
        .isEqualTo("3");

    // AC-7: listed without a token, and byte for byte the same
    String digest = sha256(report.body());
    String search =
        OFC + "/v1/reports?issuer=" + java.net.URLEncoder.encode(OFE + "/", StandardCharsets.UTF_8);
    Http listed = curl("GET", search, null);
    while (!listed.text().contains(digest)
        && System.nanoTime() - succeededAt < Duration.ofMinutes(1).toNanos()) {
      Thread.sleep(1000);
      listed = curl("GET", search, null);
    }
    assertThat(listed.status()).as(listed.text()).isEqualTo(200);
    assertThat(listed.text()).contains(digest);
    System.out.println(
        "PROJ-8 AC-7: the report was listed after "
            + Duration.ofNanos(System.nanoTime() - succeededAt).toMillis()
            + " ms");
    Http stored = curl("GET", OFC + "/artifacts/sha256/" + digest, null);
    assertThat(stored.status()).isEqualTo(200);
    assertThat(stored.body()).isEqualTo(report.body());

    // the next up goes back to the bundle as shipped and removes the data server
    Files.delete(override);
  }

  /** An order for the OFE's built-in completeness check of the attribute {@code name}. */
  private static String order(String location) throws Exception {
    String definition = OFE_DEFINITIONS.get(0);
    Result checks = docker("exec", containerOf("ofe"), "ofe", "checks", "list");
    assertThat(checks.code()).as(checks.toString()).isZero();
    Matcher digest =
        Pattern.compile(Pattern.quote(definition) + "\\s+sha-256\\s+([0-9a-f]{64})")
            .matcher(checks.out());
    assertThat(digest.find()).as(checks.toString()).isTrue();
    return """
    {"format": "https://open-fitness-framework.org/ofe/order/v1",
     "snapshot": {"assetId": "https://data.example/roads",
       "representationId": "https://data.example/roads/csv",
       "snapshotId": "https://data.example/roads/snapshots/1",
       "location": %s},
     "statements": [{"id": "names",
       "definition": {"id": "%s", "digest": {"algorithm": "sha-256", "value": "%s"}},
       "parameters": {"attribute": "name"}}]}
    """
        .formatted(location, definition, digest.group(1));
  }

  private static Http submit(String order, @Nullable String token) throws Exception {
    Path body = Files.createTempFile(WORK, "order", ".json");
    Files.writeString(body, order);
    List<String> headers = new ArrayList<>(List.of("Content-Type: application/json"));
    if (token != null) {
      headers.add("Authorization: Bearer " + token);
    }
    Http answer = curl("POST", OFE + "/v1/jobs", body, headers.toArray(String[]::new));
    Files.delete(body);
    return answer;
  }

  /** The job once it has ended, or as it is after 2 minutes. */
  private static JsonNode awaitJob(String location, String token) throws Exception {
    long start = System.nanoTime();
    while (true) {
      Http answer = curl("GET", location, null, "Authorization: Bearer " + token);
      assertThat(answer.status()).as(answer.text()).isEqualTo(200);
      JsonNode job = JSON.readTree(answer.body());
      if (Set.of("succeeded", "failed").contains(job.path("status").asString())
          || System.nanoTime() - start > Duration.ofMinutes(2).toNanos()) {
        return job;
      }
      Thread.sleep(500);
    }
  }

  // AC-5, AC-15, AC-20

  @Test
  @Order(6)
  void aSecondUpChangesNothingAndDataSurvivesDown() throws Exception {
    String started = inspect("ofc", "{{.State.StartedAt}}");
    Result again = offDeploy("up");
    assertThat(again.code()).as(again.toString()).isZero();
    assertThat(inspect("ofc", "{{.State.StartedAt}}")).isEqualTo(started);

    // PROJ-7 AC-7: a change of the runner recreates the OFE as well, ready before up exits
    String ofeStarted = inspect("ofe", "{{.State.StartedAt}}");
    String runnerStarted = inspect("runner", "{{.State.StartedAt}}");
    assertThat(offDeploy("up").code()).isZero();
    assertThat(inspect("ofe", "{{.State.StartedAt}}")).isEqualTo(ofeStarted);
    setEnv("RUNNER_CPUS", "1.5");
    Result changed = offDeploy("up");
    assertThat(changed.code()).as(changed.toString()).isZero();
    assertThat(inspect("runner", "{{.State.StartedAt}}")).isNotEqualTo(runnerStarted);
    assertThat(inspect("ofe", "{{.State.StartedAt}}")).isNotEqualTo(ofeStarted);
    assertThat(curl("GET", OFE + "/livez", null).status()).isEqualTo(200);
    assertThat(record()).contains("issuer: \"" + OFE + "/\"");

    String issuerKeys = curl("GET", OFE + "/.well-known/jwks.json", null).text();
    Result down = offDeploy("down");
    assertThat(down.code()).as(down.toString()).isZero();
    assertThat(containerOf("ofc")).isEmpty();
    Result volumes =
        docker("volume", "ls", "--quiet", "--filter", "label=com.docker.compose.project=" + STACK);
    assertThat(volumes.out())
        .contains(
            STACK + "_postgres-data",
            STACK + "_ofc-blobs",
            STACK + "_ofe-data",
            STACK + "_ofe-keys");

    // PROJ-8 EC-1: without caddy-data the next up makes a new internal CA, which the OFE trusts
    String oldCa = Files.readString(WORK.resolve("ca.pem"));
    Result removed = docker("volume", "rm", STACK + "_caddy-data");
    assertThat(removed.code()).as(removed.toString()).isZero();

    Result up = offDeploy("up");
    assertThat(up.code()).as(up.toString()).isZero();
    Result ca = offDeploy("ca");
    assertThat(ca.code()).as(ca.toString()).isZero();
    assertThat(ca.out()).isNotEqualTo(oldCa);
    Files.writeString(WORK.resolve("ca.pem"), ca.out());
    assertThat(ofeStatus().path("checks").path("gateway-jwks").path("status").asString())
        .isEqualTo("up");
    Http jobs =
        curl(
            "GET",
            OFE + "/v1/jobs",
            null,
            "Authorization: Bearer " + token("submitter", submitterSecret, "ofe"));
    assertThat(jobs.status()).as(jobs.text()).isEqualTo(200);
    assertThat(curl("GET", OFE + "/.well-known/jwks.json", null).text()).isEqualTo(issuerKeys);
    Http stored = curl("GET", OFC + "/artifacts/sha256/" + sha256(definitionBody), null);
    assertThat(stored.status()).isEqualTo(200);
    assertThat(stored.body()).isEqualTo(definitionBody);
  }

  // PROJ-9: AC-8, AC-9, AC-10, AC-12, AC-14, AC-16, AC-19, AC-22, AC-27, AC-28, EC-4

  @Test
  @Order(7)
  void aCheckPackIsInstalledRolledBackRebuiltAndRemoved() throws Exception {
    Map<String, byte[]> files = CheckPacks.download();
    CheckPacks.Released released = CheckPacks.packs(files);
    String releaseImage = settingOf("OFF_DEPLOY_IMAGE");
    setEnv("OFF_DEPLOY_IMAGE", CheckPacks.image(StackIT::dockerOk, WORK, RELEASE, released));
    // PROJ-11 AC-3: only upgrade applies another release; the tags have no order, so both ways work
    Result before = offDeploy("upgrade", "--no-backup");
    assertThat(before.code()).as(before.toString()).isZero();
    String services = runningServices();

    // AC-28: from the start of the command to its exit
    long start = System.nanoTime();
    Result install = offDeploy("pack", "install", CheckPacks.INSPIRE);
    Duration took = Duration.ofNanos(System.nanoTime() - start);
    assertThat(install.code()).as(install.toString()).isZero();
    System.out.println("PROJ-9 AC-28: off-deploy pack install took " + took.toMillis() + " ms");
    assertThat(took).isLessThanOrEqualTo(Duration.ofMinutes(3));
    assertThat(runningServices()).as("AC-27: no additional service").isEqualTo(services);

    // AC-9: the same directories, read-only, and exactly the pack's JAR
    String allowlist =
        "sha-256:" + sha256(java.util.Objects.requireNonNull(files.get(CheckPacks.JAR)));
    for (String service : List.of("ofe", "runner")) {
      assertThat(variable(service, "OFE_PLUGIN_ALLOWLIST")).as(service).isEqualTo(allowlist);
      int mounts = 0;
      for (JsonNode mount : JSON.readTree(inspect(service, "{{json .Mounts}}"))) {
        if (mount.path("Destination").asString().startsWith("/opt/off-deploy/packs/")) {
          assertThat(mount.path("RW").asBoolean()).as(mount.toString()).isFalse();
          mounts++;
        }
      }
      assertThat(mounts).as(service).isEqualTo(2);
    }
    assertThat(packMounts("runner")).isEqualTo(packMounts("ofe"));
    assertThat(inspect("runner", "{{.HostConfig.NetworkMode}}")).isEqualTo("none");
    assertThat(inspect("runner", "{{.HostConfig.ReadonlyRootfs}}")).isEqualTo("true");
    assertThat(inspect("runner", "{{json .HostConfig.CapDrop}}")).isEqualTo("[\"ALL\"]");
    awaitRunner();
    assertThat(supportedDefinitions()).containsAll(digests(released.definitions()));

    // AC-10: byte for byte what the pack has
    for (byte[] document : released.published()) {
      Http stored = curl("GET", OFC + "/artifacts/sha256/" + sha256(document), null);
      assertThat(stored.status()).isEqualTo(200);
      assertThat(stored.body()).isEqualTo(document);
    }
    Result list = offDeploy("pack", "list", "--json");
    assertThat(list.code()).as(list.toString()).isZero();
    JsonNode listed = JSON.readTree(list.out());
    assertThat(listed.path("waitingForUp").asBoolean()).isFalse();
    assertThat(listed.path("packs").path(0).path("state").asString()).isEqualTo("installed");

    // AC-12
    String ofeStarted = inspect("ofe", "{{.State.StartedAt}}");
    Result again = offDeploy("pack", "install", CheckPacks.INSPIRE);
    assertThat(again.code()).as(again.toString()).isZero();
    Result upAgain = offDeploy("up");
    assertThat(upAgain.code()).as(upAgain.toString()).isZero();
    assertThat(inspect("ofe", "{{.State.StartedAt}}")).isEqualTo(ofeStarted);

    // AC-14, EC-4: a pack whose checks are installed already stops the runner
    String packsYaml = Files.readString(FOLDER.resolve("packs.yaml"));
    Result duplicate = offDeploy("pack", "install", CheckPacks.DUPLICATE);
    assertThat(duplicate.code()).as(duplicate.toString()).isEqualTo(1);
    assertThat(duplicate.err()).contains("PACK_ROLLED_BACK", "runner", "DUPLICATE_CHECK");
    assertThat(Files.readString(FOLDER.resolve("packs.yaml"))).isEqualTo(packsYaml);
    assertThat(variable("ofe", "OFE_PLUGIN_ALLOWLIST")).isEqualTo(allowlist);
    awaitRunner();

    // AC-22: everything in packs/ comes back from packs.yaml alone
    String tree = packTree();
    assertThat(tree).contains(CheckPacks.PROFILE.substring(CheckPacks.PROFILE.indexOf('/') + 1));
    removePackFiles();
    Result rebuilt = offDeploy("up");
    assertThat(rebuilt.code()).as(rebuilt.toString()).isZero();
    assertThat(packTree()).isEqualTo(tree);
    awaitRunner();

    // AC-16, AC-19: removed with the next up; its definitions stay supported
    Result remove = offDeploy("pack", "remove", CheckPacks.INSPIRE_NAME, "--yes", "--no-restart");
    assertThat(remove.code()).as(remove.toString()).isZero();
    assertThat(variable("runner", "OFE_PLUGIN_ALLOWLIST")).isEqualTo(allowlist);
    Result up = offDeploy("up");
    assertThat(up.code()).as(up.toString()).isZero();
    assertThat(variable("runner", "OFE_PLUGIN_ALLOWLIST")).isNull();
    assertThat(packMounts("ofe")).isEmpty();
    assertThat(supportedDefinitions()).containsAll(digests(released.definitions()));

    setEnv("OFF_DEPLOY_IMAGE", releaseImage);
    Result back = offDeploy("upgrade", "--no-backup");
    assertThat(back.code()).as(back.toString()).isZero();
  }

  /** The OFE reports its runner as up; it notices a restarted one with its next look. */
  private static void awaitRunner() throws Exception {
    JsonNode ofe = ofeStatus();
    for (int attempt = 0;
        attempt < 30 && !ofe.path("checks").path("runner").path("status").asString().equals("up");
        attempt++) {
      Thread.sleep(1000);
      ofe = ofeStatus();
    }
    assertThat(ofe.path("checks").path("runner").path("status").asString())
        .as(ofe.toString())
        .isEqualTo("up");
  }

  private static String settingOf(String name) throws IOException {
    for (String line : Files.readAllLines(FOLDER.resolve(".env"))) {
      if (line.startsWith(name + "=")) {
        return line.substring(name.length() + 1);
      }
    }
    throw new AssertionError(name + " is not in .env");
  }

  private static String runningServices() throws Exception {
    Result ps =
        docker(
            "ps",
            "--filter",
            "label=com.docker.compose.project=" + STACK,
            "--format",
            "{{.Label \"com.docker.compose.service\"}}");
    return String.join(" ", ps.out().strip().lines().sorted().toList());
  }

  private static @Nullable String variable(String service, String name) throws Exception {
    for (JsonNode variable : JSON.readTree(inspect(service, "{{json .Config.Env}}"))) {
      if (variable.asString().startsWith(name + "=")) {
        return variable.asString().substring(name.length() + 1);
      }
    }
    return null;
  }

  private static List<String> packMounts(String service) throws Exception {
    List<String> mounts = new ArrayList<>();
    for (JsonNode mount : JSON.readTree(inspect(service, "{{json .Mounts}}"))) {
      if (mount.path("Destination").asString().startsWith("/opt/off-deploy/packs/")) {
        mounts.add(mount.path("Source").asString() + " " + mount.path("Destination").asString());
      }
    }
    return mounts.stream().sorted().toList();
  }

  private static List<String> supportedDefinitions() throws Exception {
    Http answer = curl("GET", OVA + "/v1/definitions/supported", null);
    assertThat(answer.status()).as(answer.text()).isEqualTo(200);
    List<String> digests = new ArrayList<>();
    for (JsonNode definition : JSON.readTree(answer.body()).path("definitions")) {
      digests.add(definition.path("digest").path("value").asString());
    }
    return digests;
  }

  private static List<String> digests(List<byte[]> documents) throws Exception {
    List<String> digests = new ArrayList<>();
    for (byte[] document : documents) {
      digests.add(sha256(document));
    }
    return digests;
  }

  /** Every file the services mount, with its digest. */
  private static String packTree() throws Exception {
    Result tree = inFolder("cd /f/packs/sets && find . -type f -exec sha256sum {} + | sort -k 2");
    assertThat(tree.code()).as(tree.toString()).isZero();
    return tree.out();
  }

  private static void removePackFiles() throws Exception {
    Result removed = inFolder("rm -rf /f/packs");
    assertThat(removed.code()).as(removed.toString()).isZero();
  }

  private static Result inFolder(String script) throws Exception {
    return docker(
        "run",
        "--rm",
        "--user",
        "0:0",
        "--entrypoint",
        "sh",
        "--mount",
        "type=bind,source=" + FOLDER + ",target=/f",
        image,
        "-c",
        script);
  }

  // PROJ-12 AC-9, AC-10, AC-11: the release as built, GitHub's own attestation, no stand-in

  @Test
  @Order(8)
  void theRealCheckPackIsInstalledFromGitHubWithoutAStack() throws Exception {
    Result setup = offDeployIn(REAL_PACK_FOLDER, null, "setup", "--image", RELEASE);
    assertThat(setup.code()).as(setup.toString()).isZero();
    assertThat(Files.readString(REAL_PACK_FOLDER.resolve(".env")))
        .contains("\nSTACK_NAME=" + REAL_PACK_STACK + "\n");

    Result install =
        offDeployIn(
            REAL_PACK_FOLDER,
            null,
            "pack",
            "install",
            "off-checks-inspire-tn@" + CheckPacks.VERSION);

    boolean releaseRun = "true".equals(System.getenv(QuickStart.RELEASE_RUN));
    if (QuickStart.realPackInstalled(
        install.code(), install.err(), releaseRun, System.out::println)) {
      assertThat(Files.readString(REAL_PACK_FOLDER.resolve("packs.yaml")))
          .contains(CheckPacks.INSPIRE_NAME, CheckPacks.VERSION, CheckPacks.SUMS_SHA256);
    }
    String project = "label=com.docker.compose.project=" + REAL_PACK_STACK;
    assertThat(dockerOk("ps", "--all", "--quiet", "--filter", project)).isEmpty();
    assertThat(dockerOk("volume", "ls", "--quiet", "--filter", project)).isEmpty();
  }

  // AC-26

  @Test
  @Order(8)
  void metricsAreServedOnTheInternalNetworkOnly() throws Exception {
    setEnv("METRICS", "on");
    Result up = offDeploy("up");
    assertThat(up.code()).as(up.toString()).isZero();

    for (String service : List.of("ofe", "ofc", "ova", "token-server")) {
      Result metrics =
          docker(
              "run",
              "--rm",
              "--network",
              STACK + "-metrics",
              "--entrypoint",
              "bash",
              image,
              "-c",
              "exec 3<>/dev/tcp/"
                  + service
                  + "/9464 && printf 'GET /metrics HTTP/1.0\\r\\nHost: x\\r\\n\\r\\n' >&3 && head -n"
                  + " 1 <&3");
      assertThat(metrics.code()).as(service + " " + metrics).isZero();
      assertThat(metrics.out()).as(service).contains(" 200");
    }
    String ports = inspect("ofc", "{{json .NetworkSettings.Ports}}");
    assertThat(ports).doesNotContain("HostPort");
    assertThat(inspect("ofe", "{{json .NetworkSettings.Ports}}")).doesNotContain("HostPort");
    assertThat(inspect("runner", "{{.HostConfig.NetworkMode}}")).isEqualTo("none");

    setEnv("METRICS", "off");
    assertThat(offDeploy("up").code()).isZero();
  }

  // AC-16, AC-17, AC-18, AC-19

  @Test
  @Order(9)
  void s3StoresArtifactsInTheBucketWithTheSecretSetByTheOperator() throws Exception {
    Files.writeString(
        FOLDER.resolve("compose.override.yml"),
        """
        # E2E only: a MinIO with object lock as the operator's S3 store
        configs:
          minio-password:
            content: %s
        services:
          s3:
            image: cgr.dev/chainguard/minio:latest-dev@sha256:3ba9d4f45ca08987e5820ce22646090cb238235ad1230d7a0671427472b5a60d
            command: ["server", "/data", "--address", ":9000"]
            environment:
              MINIO_ROOT_USER: e2e-minio
              MINIO_ROOT_PASSWORD: %s
            tmpfs:
              - /data
            healthcheck:
              test: ["CMD", "wget", "-q", "-O", "/dev/null", "http://127.0.0.1:9000/minio/health/live"]
              interval: 2s
              timeout: 3s
              retries: 30
          s3-bucket:
            image: cgr.dev/chainguard/minio:latest-dev@sha256:3ba9d4f45ca08987e5820ce22646090cb238235ad1230d7a0671427472b5a60d
            entrypoint: ["/bin/sh", "-c"]
            command:
              - >-
                mc alias set local http://s3:9000 e2e-minio "$$(cat /run/minio-password)"
                && mc mb --with-lock --ignore-existing local/ofc-e2e
                && mc retention set --default GOVERNANCE 1d local/ofc-e2e
            environment:
              MC_CONFIG_DIR: /tmp/mc
            configs:
              - source: minio-password
                target: /run/minio-password
            depends_on:
              s3:
                condition: service_healthy
          ofc:
            depends_on:
              s3-bucket:
                condition: service_completed_successfully
        """
            .formatted(MINIO_PASSWORD, MINIO_PASSWORD));
    setEnv("OFC_BLOB_STORE", "s3");
    setEnv("S3_ENDPOINT", "http://s3:9000");
    setEnv("S3_REGION", "us-east-1");
    setEnv("S3_BUCKET", "ofc-e2e");
    setEnv("S3_PATH_STYLE", "true");

    // AC-17: a missing setting, then the missing secret with the command to set it
    Result missing = offDeploy("check");
    assertThat(missing.code()).as(missing.toString()).isEqualTo(2);
    assertThat(missing.err()).contains("S3_ACCESS_KEY_ID");
    setEnv("S3_ACCESS_KEY_ID", "e2e-minio");
    Result noSecret = offDeploy("up");
    assertThat(noSecret.code()).as(noSecret.toString()).isEqualTo(2);
    assertThat(noSecret.err()).contains("off-deploy secret set s3-secret-key");

    // AC-19
    assertThat(offDeployWithInput(new byte[0], "secret", "set", "s3-secret-key").code())
        .isEqualTo(2);
    assertThat(offDeploy("secret", "set", "s3-secret-key", MINIO_PASSWORD).code()).isEqualTo(2);
    assertThat(offDeployWithInput(new byte[] {'x'}, "secret", "set", "unknown").code())
        .isEqualTo(2);
    assertThat(offDeployWithInput(new byte[] {'x'}, "secret", "set", "ofc-db-password").code())
        .isEqualTo(2);

    // AC-18
    Result set =
        offDeployWithInput(
            (MINIO_PASSWORD + "\n").getBytes(StandardCharsets.UTF_8),
            "secret",
            "set",
            "s3-secret-key");
    assertThat(set.code()).as(set.toString()).isZero();
    assertThat(set.out() + set.err()).doesNotContain(MINIO_PASSWORD);
    assertThat(inspectFile("secrets/s3-secret-key")).isEqualTo("600 10001:10001");

    Result up = offDeploy("up");
    assertThat(up.code()).as(up.toString()).isZero();

    String token = token("publisher", publisherSecret, "ofc");
    byte[] evidence = ("e2e evidence " + System.nanoTime()).getBytes(StandardCharsets.UTF_8);
    Path file = WORK.resolve("evidence.txt");
    Files.write(file, evidence);
    Http uploaded =
        curl(
            "POST",
            OFC + "/v1/artifacts?artifactType=evidence",
            file,
            "Content-Type: text/plain",
            "Authorization: Bearer " + token);
    assertThat(uploaded.status()).as(uploaded.text()).isEqualTo(201);
    Http downloaded = curl("GET", OFC + "/artifacts/sha256/" + sha256(evidence), null);
    assertThat(downloaded.body()).isEqualTo(evidence);

    Result listed =
        docker(
            "run",
            "--rm",
            "--network",
            STACK + "_default",
            "--entrypoint",
            "/bin/sh",
            "--env",
            "MC_CONFIG_DIR=/tmp/mc",
            "cgr.dev/chainguard/minio:latest-dev@sha256:3ba9d4f45ca08987e5820ce22646090cb238235ad1230d7a0671427472b5a60d",
            "-c",
            "mc alias set local http://s3:9000 e2e-minio "
                + MINIO_PASSWORD
                + " >/dev/null && mc ls --recursive local/ofc-e2e");
    assertThat(listed.code()).as(listed.toString()).isZero();
    assertThat(listed.out().strip()).isNotEmpty();
  }

  private static String inspectFile(String relative) throws Exception {
    Result stat =
        docker(
            "run",
            "--rm",
            "--user",
            "0:0",
            "--entrypoint",
            "stat",
            "--mount",
            "type=bind,source=" + FOLDER + ",target=/f,readonly",
            image,
            "-c",
            "%a %u:%g",
            "/f/" + relative);
    assertThat(stat.code()).as(stat.toString()).isZero();
    return stat.out().strip();
  }

  // AC-6, AC-7

  @Test
  @Order(10)
  void aFailedMigrationOrATimeoutIsNamed() throws Exception {
    Result slow = offDeploy("up", "--timeout", "1s");
    // the stack is already running and ready: a short timeout is enough
    assertThat(slow.code()).as(slow.toString()).isZero();

    String override = Files.readString(FOLDER.resolve("compose.override.yml"));
    Files.writeString(
        FOLDER.resolve("compose.override.yml"),
        override
            + """
              ofc-migrate:
                command: ["ofc", "migrate", "--e2e-no-such-option"]
            """);
    String started = inspect("ofc", "{{.State.StartedAt}}");
    Result failed = offDeploy("up");
    assertThat(failed.code()).as(failed.toString()).isEqualTo(1);
    assertThat(failed.err()).contains("MIGRATION_FAILED", "ofc-migrate failed with exit code");
    assertThat(inspect("ofc", "{{.State.StartedAt}}")).isEqualTo(started);
    Files.writeString(FOLDER.resolve("compose.override.yml"), override);
  }
}
