package org.openfitnessframework.off.deploy.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.deploy.cli.folder.FakeDocker;
import org.openfitnessframework.off.deploy.cli.folder.FakeOwners;
import org.openfitnessframework.off.deploy.cli.folder.FileOwners;
import org.openfitnessframework.off.deploy.cli.folder.Registry;
import org.openfitnessframework.off.deploy.cli.folder.TestTools;
import org.openfitnessframework.off.deploy.token.Accounts;
import org.openfitnessframework.off.deploy.token.ClientSecrets;
import org.openfitnessframework.off.deploy.token.SigningKeys;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** client add|secret|remove|list, token mint and token rotate in a deployment folder. */
class ClientCommandsTest {

  /** A minute ahead of the real clock, which setup uses for the first key. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final FileOwners.Owner SERVICE = new FileOwners.Owner(10001, 10001);

  @TempDir Path temp;

  private final FakeDocker docker = new FakeDocker();
  private final FakeOwners owners = new FakeOwners();
  private final Map<String, String> environment = new HashMap<>();
  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();
  private final Instant start =
      Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).plusSeconds(60);
  private Instant now = start;
  private int runs;
  private Path folder;

  private int run(String... args) {
    out.getBuffer().setLength(0);
    err.getBuffer().setLength(0);
    CliContext context =
        new CliContext(
            environment,
            new PrintWriter(out, true),
            new PrintWriter(err, true),
            TestTools.random("clients-" + runs++),
            0,
            server -> {
              throw new AssertionError("not expected to serve");
            },
            TestTools.of(Registry.load(), docker, owners, () -> OptionalInt.of(1)),
            java.time.Clock.fixed(now, java.time.ZoneOffset.UTC));
    return Main.run(context, args);
  }

  @BeforeEach
  void setup() {
    folder = temp.resolve("stack");
    environment.put("OFF_DEPLOY_DIR", folder.toString());
    assertThat(run("setup", "--image", FakeDocker.REPOSITORY + ":1.0.0"))
        .as(err::toString)
        .isZero();
  }

  private Path accountsFile() {
    return folder.resolve("accounts.yaml");
  }

  private Path secretsFile() {
    return folder.resolve("secrets/client-secrets");
  }

  private ClientSecrets secrets() throws Exception {
    return ClientSecrets.read(secretsFile());
  }

  private String secretFromOutput() {
    List<String> lines = out.toString().strip().lines().toList();
    return lines.get(lines.size() - 1);
  }

  // AC-3

  @Test
  void addStoresTheAccountAndOnlyTheHashOfASecretPrintedOnce() throws Exception {
    int code =
        run("client", "add", "ci-acme", "--roles", "ofe:submit,ova:evaluate", "--org", "acme");

    assertThat(code).as(err::toString).isZero();
    String secret = secretFromOutput();
    assertThat(secret).hasSize(43);
    assertThat(out.toString())
        .contains("Added client ci-acme (org acme; roles ofe:submit, ova:evaluate).")
        .contains("cannot be shown again");
    assertThat(err.toString()).doesNotContain(secret);
    Accounts accounts = Accounts.read(accountsFile());
    assertThat(accounts.find("ci-acme").orElseThrow().org()).isEqualTo("acme");
    assertThat(Files.readString(accountsFile()))
        .startsWith("# Accounts of the token server")
        .doesNotContain(secret);
    assertThat(Files.readString(secretsFile())).doesNotContain(secret);
    assertThat(secrets().matches("ci-acme", secret)).isTrue();
    assertThat(owners.owner(secretsFile())).isEqualTo(SERVICE);
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(secretsFile())))
        .isEqualTo("rw-------");
    assertThat(run("check")).as(err::toString).isZero();
  }

  @Test
  void addWithJsonAndTheStackOrganisation() throws Exception {
    int code =
        run(
            "client",
            "add",
            "publisher",
            "--roles",
            "ofc:publish",
            "--label",
            "Acme Data",
            "--json");

    assertThat(code).as(err::toString).isZero();
    JsonNode document = JSON.readTree(out.toString());
    assertThat(document.get("org").asString()).isEqualTo("local");
    assertThat(document.get("label").asString()).isEqualTo("Acme Data");
    assertThat(secrets().matches("publisher", document.get("clientSecret").asString())).isTrue();
    assertThat(Accounts.read(accountsFile()).find("publisher").orElseThrow().org()).isNull();
  }

  // AC-4

  @Test
  void existingAndRetiredIdsAreRefusedWithoutChanges() throws Exception {
    assertThat(run("client", "add", "ci", "--roles", "ofe:submit")).isZero();
    byte[] accounts = Files.readAllBytes(accountsFile());
    byte[] hashes = Files.readAllBytes(secretsFile());

    assertThat(run("client", "add", "ci", "--roles", "ova:evaluate")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR CLIENT_ID_EXISTS:");
    assertThat(Files.readAllBytes(accountsFile())).isEqualTo(accounts);
    assertThat(Files.readAllBytes(secretsFile())).isEqualTo(hashes);

    assertThat(run("client", "remove", "ci", "--yes")).isZero();
    accounts = Files.readAllBytes(accountsFile());
    hashes = Files.readAllBytes(secretsFile());
    assertThat(run("client", "add", "ci", "--roles", "ofe:submit")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR CLIENT_ID_RETIRED:");
    assertThat(out.toString()).isEmpty();
    assertThat(Files.readAllBytes(accountsFile())).isEqualTo(accounts);
    assertThat(Files.readAllBytes(secretsFile())).isEqualTo(hashes);
  }

  // AC-5

  @Test
  void secretReplacesTheHash() throws Exception {
    assertThat(run("client", "add", "ci", "--roles", "ofe:submit")).isZero();
    String old = secretFromOutput();

    assertThat(run("client", "secret", "ci")).as(err::toString).isZero();
    String fresh = secretFromOutput();

    assertThat(fresh).isNotEqualTo(old).hasSize(43);
    assertThat(out.toString()).contains("the old secret no longer works");
    assertThat(secrets().matches("ci", fresh)).isTrue();
    assertThat(secrets().matches("ci", old)).isFalse();
    assertThat(run("client", "secret", "nobody")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR CLIENT_UNKNOWN:");
    assertThat(run("client", "remove", "ci", "--yes")).isZero();
    assertThat(run("client", "secret", "ci")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR CLIENT_REMOVED:");
  }

  // AC-6

  @Test
  void removeNeedsYesAndLeavesATombstone() throws Exception {
    assertThat(run("client", "add", "ci", "--roles", "ofe:submit")).isZero();
    byte[] accounts = Files.readAllBytes(accountsFile());

    assertThat(run("client", "remove", "ci")).isEqualTo(2);
    assertThat(err.toString())
        .startsWith("ERROR CONFIRMATION_REQUIRED: client remove would mark ci as removed")
        .contains("--yes");
    assertThat(Files.readAllBytes(accountsFile())).isEqualTo(accounts);
    assertThat(secrets().contains("ci")).isTrue();

    assertThat(run("client", "remove", "ci", "--yes")).isZero();
    assertThat(Accounts.read(accountsFile()).find("ci").orElseThrow().removed()).isTrue();
    assertThat(Files.readString(accountsFile())).contains("removed: true");
    assertThat(secrets().contains("ci")).isFalse();
    assertThat(run("client", "remove", "ci", "--yes")).isZero();
    assertThat(out.toString()).contains("already removed");
    assertThat(run("client", "remove", "nobody", "--yes")).isEqualTo(2);
    assertThat(run("check")).as(err::toString).isZero();
  }

  // PROJ-4 AC-8 in the stack: the running token server has accounts.yaml mounted as a single file,
  // so
  // it sees a change only if the file itself stays

  @Test
  void aRunningTokenServerSeesAddedAndRemovedClients() throws Exception {
    Files.writeString(
        accountsFile(), Files.readString(accountsFile()) + "# a long comment ".repeat(40) + "\n");
    // a hard link names the same file, as the container's mount does
    Path mounted = Files.createLink(temp.resolve("mounted.yaml"), accountsFile());

    assertThat(run("client", "add", "ci", "--roles", "ofe:submit")).as(err::toString).isZero();
    assertThat(Accounts.read(mounted).find("ci")).isPresent();
    assertThat(Files.readString(mounted)).doesNotContain("a long comment");

    assertThat(run("client", "remove", "ci", "--yes")).as(err::toString).isZero();
    assertThat(Accounts.read(mounted).find("ci").orElseThrow().removed()).isTrue();
  }

  // PROJ-7 AC-17: the OFE's account is not the operator's to change

  @Test
  void theReservedAccountCannotBeAddedRotatedOrRemoved() throws Exception {
    byte[] accounts = Files.readAllBytes(accountsFile());
    byte[] hashes = Files.readAllBytes(secretsFile());
    byte[] secret = Files.readAllBytes(folder.resolve("secrets/ofe-client-secret"));

    for (String[] call :
        List.of(
            new String[] {"client", "add", "ofe", "--roles", "ofc:publish"},
            new String[] {"client", "secret", "ofe"},
            new String[] {"client", "remove", "ofe", "--yes"})) {
      assertThat(run(call)).as(String.join(" ", call)).isEqualTo(2);
      assertThat(err.toString()).startsWith("ERROR CLIENT_RESERVED:").contains("ofe");
      assertThat(out.toString()).isEmpty();
    }
    assertThat(Files.readAllBytes(accountsFile())).isEqualTo(accounts);
    assertThat(Files.readAllBytes(secretsFile())).isEqualTo(hashes);
    assertThat(Files.readAllBytes(folder.resolve("secrets/ofe-client-secret"))).isEqualTo(secret);
  }

  // AC-7, AC-23

  @Test
  void listShowsNoSecretOrHash() throws Exception {
    assertThat(run("client", "list")).isZero();
    assertThat(out.toString()).contains("ofe", "ofc:publish").doesNotContain("No clients yet");
    assertThat(
            run("client", "add", "ci-acme", "--roles", "ofe:submit,ova:evaluate", "--org", "acme"))
        .isZero();
    String secret = secretFromOutput();
    assertThat(run("client", "add", "pub", "--roles", "ofc:publish", "--label", "Acme")).isZero();
    assertThat(run("client", "remove", "pub", "--yes")).isZero();
    String hashes = Files.readString(secretsFile());
    String hash = hashes.replaceFirst("(?s).*\"sha256\":\"([0-9a-f]{64})\".*", "$1");

    assertThat(run("client", "list")).isZero();
    assertThat(out.toString().lines().toList())
        .hasSize(4)
        .anySatisfy(
            l -> assertThat(l).startsWith("ID").contains("ORG", "ROLES", "LABEL", "REMOVED"))
        .anySatisfy(l -> assertThat(l).startsWith("ofe ").contains("local", "ofc:publish", "no"))
        .anySatisfy(l -> assertThat(l).contains("ci-acme", "acme", "ofe:submit,ova:evaluate", "no"))
        .anySatisfy(l -> assertThat(l).contains("pub", "local", "ofc:publish", "Acme", "yes"));
    assertThat(out.toString()).doesNotContain(secret).doesNotContain(hash);

    assertThat(run("client", "list", "--json")).isZero();
    JsonNode clients = JSON.readTree(out.toString()).get("clients");
    assertThat(clients.size()).isEqualTo(3);
    assertThat(clients.get(0).propertyNames())
        .containsExactly("id", "org", "roles", "label", "removed");
    assertThat(clients.get(2).get("removed").asBoolean()).isTrue();
    assertThat(out.toString()).doesNotContain(secret).doesNotContain(hash);
  }

  @Test
  void invalidArgumentsChangeNothing() throws Exception {
    byte[] accounts = Files.readAllBytes(accountsFile());
    List<String[]> calls =
        List.of(
            new String[] {"client", "add", "Bad_Id", "--roles", "ofe:submit"},
            new String[] {"client", "add", "ci", "--roles", "ofe:admin"},
            new String[] {"client", "add", "ci", "--roles", ","},
            new String[] {"client", "add", "ci", "--roles", "ofe:submit", "--org", "Acme Inc"},
            new String[] {"client", "add", "ci", "--roles", "ofe:submit", "--label", "Acme"});
    for (String[] call : calls) {
      assertThat(run(call)).as(String.join(" ", call)).isEqualTo(2);
      assertThat(err.toString()).startsWith("ERROR ARGUMENT_INVALID:");
    }
    assertThat(run("client", "add", "ci", "--roles", "ofe:submit,ofe:submit")).isZero();
    assertThat(Accounts.read(accountsFile()).find("ci").orElseThrow().roles()).hasSize(1);
    assertThat(accounts).isNotEqualTo(Files.readAllBytes(accountsFile()));
  }

  @Test
  void brokenFilesStopTheClientCommands() throws Exception {
    Files.writeString(accountsFile(), "accounts:\n  - id: X\n    roles: []\n");
    assertThat(run("client", "list")).isEqualTo(2);
    assertThat(err.toString().lines().toList())
        .hasSize(2)
        .allSatisfy(l -> assertThat(l).startsWith("ERROR ACCOUNTS_INVALID:"));

    Files.writeString(accountsFile(), "accounts: []\n");
    Files.writeString(secretsFile(), "{}");
    assertThat(run("client", "add", "ci", "--roles", "ofe:submit")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR CLIENT_SECRETS_INVALID:");
    Files.delete(secretsFile());
    assertThat(run("client", "add", "ci", "--roles", "ofe:submit")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR SECRET_MISSING:");
    Files.delete(accountsFile());
    assertThat(run("client", "list")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR ACCOUNTS_MISSING:");
  }

  @Test
  void aMissingStackOrganisationIsReported() throws Exception {
    Path env = folder.resolve(".env");
    Files.writeString(env, Files.readString(env).replaceAll("(?m)^STACK_ORG=.*$", "STACK_ORG="));
    assertThat(run("client", "add", "ci", "--roles", "ofe:submit")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR SETTING_MISSING: STACK_ORG");
    Files.writeString(
        env, Files.readString(env).replaceAll("(?m)^STACK_ORG=.*$", "STACK_ORG=Big Org"));
    assertThat(run("client", "list")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR SETTING_INVALID: STACK_ORG");
  }

  // the PROJ-5 record: commands refuse another release

  @Test
  void commandsRefuseAnotherReleaseAndAFolderWithoutRelease() throws Exception {
    docker.self =
        new org.openfitnessframework.off.deploy.cli.folder.DockerHost.SelfImage(
            "sha256:other", List.of());
    for (String[] call :
        List.of(
            new String[] {"client", "list"},
            new String[] {"token", "rotate", "--yes"},
            new String[] {"token", "mint", "--account", "x", "--audience", "ofe"})) {
      assertThat(run(call)).isEqualTo(2);
      assertThat(err.toString()).startsWith("ERROR RELEASE_MISMATCH:");
    }
    environment.put("OFF_DEPLOY_DIR", temp.resolve("empty").toString());
    Files.createDirectories(temp.resolve("empty"));
    assertThat(run("client", "list")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR RELEASE_UNKNOWN:");
    environment.put("OFF_DEPLOY_DIR", temp.resolve("missing").toString());
    assertThat(run("client", "list")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR FOLDER_NOT_FOUND:");
  }

  @Test
  void aFolderWithoutAValidReleaseIsRefused() throws Exception {
    Path env = folder.resolve(".env");
    Files.writeString(
        env, Files.readString(env).replaceAll("(?m)^OFF_DEPLOY_IMAGE=.*$", "OFF_DEPLOY_IMAGE=x"));
    assertThat(run("client", "list")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR RELEASE_UNKNOWN:");
  }

  // EC-2

  @Test
  void concurrentAddsBothLand() throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      List<Future<Integer>> results = new ArrayList<>();
      for (String id : List.of("one", "two")) {
        results.add(
            executor.submit(() ->
                Main.run(
                    new CliContext(
                        environment,
                        new PrintWriter(new StringWriter(), true),
                        new PrintWriter(new StringWriter(), true),
                        TestTools.random(id),
                        0,
                        server -> {},
                        TestTools.of(Registry.load(), docker, owners, () -> OptionalInt.of(1)),
                        java.time.Clock.systemUTC()),
                    "client",
                    "add",
                    id,
                    "--roles",
                    "ofe:submit")));
      }
      for (Future<Integer> result : results) {
        assertThat(result.get()).isZero();
      }
    } finally {
      executor.shutdown();
    }
    assertThat(Accounts.read(accountsFile()).activeIds())
        .containsExactlyInAnyOrder("ofe", "one", "two");
    assertThat(secrets().ids()).containsExactlyInAnyOrder("ofe", "one", "two");
  }

  @Test
  void anOwnerThatCannotBeSetChangesNothing() throws Exception {
    byte[] accounts = Files.readAllBytes(accountsFile());
    owners.failing = true;

    assertThat(run("client", "add", "ci", "--roles", "ofe:submit")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR OWNER_NOT_SETTABLE:");
    assertThat(Files.readAllBytes(accountsFile())).isEqualTo(accounts);
    assertThat(secrets().ids()).containsExactly("ofe");
    assertThat(out.toString()).isEmpty();
  }

  @Test
  void anOwnerThatStaysAsItWasIsAWarning() throws Exception {
    owners.setOwner(secretsFile(), FakeOwners.DEFAULT);
    owners.failing = true;

    assertThat(run("client", "add", "ci", "--roles", "ofe:submit")).isZero();
    assertThat(err.toString())
        .startsWith("WARNING SECRET_OWNER_WRONG:")
        .contains("sudo chown 10001:10001");
    assertThat(secrets().ids()).containsExactly("ofe", "ci");
  }

  // AC-15

  @Test
  void mintPrintsOneTokenWithTheClaimsOfTheContract() throws Exception {
    assertThat(
            run("client", "add", "ci-acme", "--roles", "ofe:submit,ova:evaluate", "--org", "acme"))
        .isZero();

    assertThat(run("token", "mint", "--account", "ci-acme", "--audience", "ova"))
        .as(err::toString)
        .isZero();
    String token = out.toString().strip();
    assertThat(out.toString().lines()).hasSize(1);
    assertThat(err.toString()).isEmpty();
    JWTClaimsSet claims = verify(token);
    assertThat(claims.getIssuer()).isEqualTo("https://auth.localhost/");
    assertThat(claims.getAudience()).containsExactly("https://ova.localhost/");
    assertThat(claims.getSubject()).isEqualTo("ci-acme");
    assertThat(claims.getStringClaim("org")).isEqualTo("acme");
    assertThat(claims.getStringListClaim("roles")).containsExactly("ova:evaluate");
    assertThat(claims.getIssueTime().toInstant()).isEqualTo(start);
    assertThat(claims.getExpirationTime().toInstant()).isEqualTo(start.plus(Duration.ofHours(1)));

    assertThat(
            run(
                "token",
                "mint",
                "--account",
                "ci-acme",
                "--audience",
                "ofe",
                "--lifetime",
                "PT24H"))
        .isZero();
    JWTClaimsSet day = verify(out.toString().strip());
    assertThat(day.getExpirationTime().toInstant()).isEqualTo(start.plus(Duration.ofHours(24)));
    assertThat(day.getSubject()).isEqualTo("acme");
  }

  @Test
  void mintRefusesWithoutPrintingAToken() throws Exception {
    assertThat(run("client", "add", "ci", "--roles", "ofe:submit")).isZero();
    assertThat(run("client", "add", "gone", "--roles", "ofe:submit")).isZero();
    assertThat(run("client", "remove", "gone", "--yes")).isZero();
    Map<List<String>, String> calls = new java.util.LinkedHashMap<>();
    calls.put(
        List.of("--account", "ci", "--audience", "ofe", "--lifetime", "PT24H1S"),
        "LIFETIME_INVALID");
    calls.put(
        List.of("--account", "ci", "--audience", "ofe", "--lifetime", "P2D"), "LIFETIME_INVALID");
    calls.put(
        List.of("--account", "ci", "--audience", "ofe", "--lifetime", "PT0S"), "LIFETIME_INVALID");
    calls.put(
        List.of("--account", "ci", "--audience", "ofe", "--lifetime", "PT0.5S"),
        "LIFETIME_INVALID");
    calls.put(
        List.of("--account", "ci", "--audience", "ofe", "--lifetime", "-PT1H"), "LIFETIME_INVALID");
    calls.put(
        List.of("--account", "ci", "--audience", "ofe", "--lifetime", "soon"), "LIFETIME_INVALID");
    calls.put(List.of("--account", "gone", "--audience", "ofe"), "ACCOUNT_REMOVED");
    calls.put(List.of("--account", "nobody", "--audience", "ofe"), "ACCOUNT_UNKNOWN");
    calls.put(List.of("--account", "ci", "--audience", "ova"), "ROLE_MISSING");
    calls.put(List.of("--account", "ci", "--audience", "xyz"), "ARGUMENT_INVALID");
    for (Map.Entry<List<String>, String> call : calls.entrySet()) {
      List<String> args = new ArrayList<>(List.of("token", "mint"));
      args.addAll(call.getKey());
      assertThat(run(args.toArray(String[]::new))).as(String.join(" ", args)).isEqualTo(2);
      assertThat(err.toString()).startsWith("ERROR " + call.getValue() + ":");
      assertThat(out.toString()).isEmpty();
    }
    Files.writeString(accountsFile(), "accounts: [");
    assertThat(run("token", "mint", "--account", "ci", "--audience", "ofe")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR ACCOUNTS_INVALID:");
    Files.writeString(accountsFile(), "accounts: []\n");
    Files.writeString(folder.resolve("secrets/token-keys"), "garbage");
    assertThat(run("token", "mint", "--account", "ci", "--audience", "ofe")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR KEY_FILE_INVALID:");
    Path env = folder.resolve(".env");
    Files.writeString(env, Files.readString(env).replaceAll("(?m)^MODE=.*$", "MODE=domain"));
    assertThat(run("token", "mint", "--account", "ci", "--audience", "ofe")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR SETTING_INVALID: the host names");
  }

  // AC-16, AC-18, AC-20 in a deployment folder

  @Test
  void rotateInADeploymentFolder() throws Exception {
    Path keys = folder.resolve("secrets/token-keys");
    String first = SigningKeys.read(keys).signingKey(start).kid();

    assertThat(run("token", "rotate", "--yes")).as(err::toString).isZero();
    String next = out.toString().replaceFirst("(?s).*Added next key (\\S+):.*", "$1");
    assertThat(out.toString())
        .contains("signs from " + start.plus(Duration.ofMinutes(10)))
        .contains("Key " + first + " signs until then.");
    assertThat(owners.owner(keys)).isEqualTo(SERVICE);
    assertThat(SigningKeys.read(keys).size()).isEqualTo(2);

    now = start.plus(Duration.ofMinutes(10)).plus(Duration.ofHours(24));
    assertThat(run("token", "rotate", "--yes")).isZero();
    assertThat(out.toString())
        .contains("Kept previous key " + first + " until " + now.plusSeconds(60));
    now = now.plusSeconds(61);
    assertThat(run("token", "rotate", "--yes")).isZero();
    assertThat(out.toString()).contains("Removed previous key " + first);
    assertThat(SigningKeys.read(keys).key(first)).isEmpty();
    assertThat(SigningKeys.read(keys).key(next)).isPresent();

    assertThat(run("token", "rotate", "--emergency")).isEqualTo(2);
    assertThat(err.toString())
        .startsWith("ERROR CONFIRMATION_REQUIRED: token rotate --emergency")
        .contains("every outstanding token will stop working");
    assertThat(SigningKeys.read(keys).size()).isEqualTo(2);
    assertThat(run("token", "rotate", "--emergency", "--yes")).isZero();
    assertThat(out.toString()).contains("every other key was removed");
    SigningKeys after = SigningKeys.read(keys);
    assertThat(after.size()).isEqualTo(1);
    assertThat(after.key(next)).isEmpty();
    assertThat(out.toString() + err.toString()).doesNotContain("\"d\"");

    Files.writeString(keys, "garbage");
    assertThat(run("token", "rotate", "--yes")).isEqualTo(2);
    assertThat(err.toString()).startsWith("ERROR KEY_FILE_INVALID:");
  }

  // AC-2, AC-21 through check

  @Test
  void checkNamesBrokenAccountsAndAccountsWithoutSecrets() throws Exception {
    assertThat(run("client", "add", "ci", "--roles", "ofe:submit")).isZero();
    String valid = Files.readString(accountsFile());

    Files.writeString(
        accountsFile(),
        valid + "  - id: ci\n    roles: [ofe:submit]\n  - id: other\n    roles: [ofe:boss]\n");
    assertThat(run("check")).isEqualTo(2);
    assertThat(err.toString())
        .contains("ERROR ACCOUNTS_INVALID:")
        .contains("account 4 (other): ofe:boss is not a role")
        .contains("account 3 (ci): the id is used by an earlier account");

    Files.writeString(accountsFile(), valid + "  - id: by-hand\n    roles: [ofe:submit]\n");
    assertThat(run("check")).isEqualTo(2);
    assertThat(err.toString())
        .contains("ERROR ACCOUNTS_SECRETS_DIFFER: accounts and secrets differ for by-hand");

    Files.writeString(accountsFile(), valid);
    Files.writeString(secretsFile(), "nonsense");
    assertThat(run("check")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR CLIENT_SECRETS_INVALID:");
  }

  // AC-22

  @Test
  void setupRegistersTheStackOrganisationAndTheHashesFile() throws Exception {
    assertThat(Files.readString(folder.resolve(".env"))).contains("\nSTACK_ORG=local\n");
    assertThat(secrets().ids()).containsExactly("ofe");
    assertThat(owners.owner(secretsFile())).isEqualTo(SERVICE);

    Path domain = temp.resolve("domain");
    environment.put("OFF_DEPLOY_DIR", domain.toString());
    assertThat(run("setup", "--image", FakeDocker.REPOSITORY + ":1.0.0", "--domain", "Example.ORG"))
        .as(err::toString)
        .isZero();
    assertThat(Files.readString(domain.resolve(".env"))).contains("\nSTACK_ORG=example.org\n");

    Path env = domain.resolve(".env");
    Files.writeString(env, Files.readString(env).replaceAll("(?m)^STACK_ORG=.*\\n", ""));
    Files.delete(domain.resolve("secrets/client-secrets"));
    assertThat(run("setup")).as(err::toString).isZero();
    assertThat(out.toString())
        .contains("created secrets/client-secrets")
        .contains("added setting STACK_ORG to .env");
    assertThat(Files.readString(env)).contains("STACK_ORG=example.org\n");
  }

  private JWTClaimsSet verify(String token) throws Exception {
    DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
    processor.setJWSKeySelector(
        new JWSVerificationKeySelector<>(
            JWSAlgorithm.ES256,
            new ImmutableJWKSet<>(
                JWKSet.parse(
                    new String(
                        SigningKeys.read(folder.resolve("secrets/token-keys")).jwks(),
                        StandardCharsets.UTF_8)))));
    processor.setJWTClaimsSetVerifier((claims, context) -> {});
    return processor.process(token, null);
  }
}
