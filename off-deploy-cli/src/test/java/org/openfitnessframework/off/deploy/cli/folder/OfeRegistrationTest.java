package org.openfitnessframework.off.deploy.cli.folder;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyFactory;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.deploy.token.Account;
import org.openfitnessframework.off.deploy.token.Accounts;
import org.openfitnessframework.off.deploy.token.ClientSecrets;
import org.openfitnessframework.off.deploy.token.Role;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The OFE's settings, secrets, issuer record and reserved account as setup and check see them. */
class OfeRegistrationTest {

  private static final FileOwners.Owner OPERATOR = new FileOwners.Owner(1000, 1001);
  private static final FileOwners.Owner SERVICE = new FileOwners.Owner(10001, 10001);
  private static final String TAG = FakeDocker.REPOSITORY + ":1.0.0";
  private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");

  @TempDir Path temp;

  private final FakeDocker docker = new FakeDocker();
  private final FakeOwners owners = new FakeOwners();

  private DeploymentFolder folder() {
    return new DeploymentFolder(
        TestTools.of(Registry.load(), docker, owners, () -> OptionalInt.of(1)),
        TestTools.random("ofe-registration"),
        Clock.fixed(NOW, ZoneOffset.UTC));
  }

  private Path dir() {
    return temp.resolve("stack");
  }

  private Report setup() {
    String image = Files.exists(dir()) ? null : TAG;
    return folder().setup(new DeploymentFolder.Options(dir(), image, null, false, OPERATOR));
  }

  private @Nullable Report lastSetup;

  private Path setupOk() {
    Report report = setup();
    lastSetup = report;
    assertThat(report.exitCode()).as(report.all().toString()).isZero();
    return dir();
  }

  private Report check() {
    return folder().check(dir(), false);
  }

  private static List<String> codes(Report report) {
    return report.all().stream().map(Finding::code).toList();
  }

  private static String messages(Report report) {
    return String.join("\n", report.all().stream().map(Finding::line).toList());
  }

  private static void set(Path dir, String name, String value) throws IOException {
    Path env = dir.resolve(".env");
    String text = Files.readString(env, StandardCharsets.UTF_8);
    String replaced = text.replaceAll("(?m)^" + name + "=.*$", name + "=" + value);
    Files.writeString(
        env,
        replaced.equals(text) && !text.contains("\n" + name + "=")
            ? text + name + "=" + value + "\n"
            : replaced,
        StandardCharsets.UTF_8);
  }

  private static String mode(Path file) throws IOException {
    return PosixFilePermissions.toString(
        Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS));
  }

  private static Path key(Path dir) {
    return dir.resolve("secrets/" + OfeRegistration.SIGNING_KEY);
  }

  private void record(Path dir) throws IOException {
    String kid = Objects.requireNonNull(OfeSigningKey.kid(key(dir)));
    IssuerRecord.write(dir, "https://ofe.localhost/", kid, NOW, owners, OPERATOR, new Guide(""));
  }

  private static String withoutOfeAccount(String accounts) {
    String without = accounts.replaceAll("(?m)^  - id: \"?ofe\"?\\n(?:    .*\\n)*", "");
    return without.endsWith("accounts:\n")
        ? without.substring(0, without.length() - 1) + " []\n"
        : without;
  }

  // AC-8

  @Test
  void setupGeneratesTheIssuerKeyAndHealthTokenAndKeepsThem() throws Exception {
    Path dir = setupOk();

    Path key = key(dir);
    assertThat(mode(key)).isEqualTo("rw-------");
    assertThat(owners.owner(key)).isEqualTo(SERVICE);
    JsonNode jwk = JsonMapper.builder().build().readTree(Files.readString(key));
    assertThat(jwk.propertyNames())
        .containsExactlyInAnyOrder("kty", "crv", "x", "y", "d", "kid", "alg");
    assertThat(jwk.path("kty").asString()).isEqualTo("EC");
    assertThat(jwk.path("crv").asString()).isEqualTo("P-256");
    assertThat(jwk.path("alg").asString()).isEqualTo("ES256");
    assertThat(jwk.path("kid").asString())
        .matches("https://ofe\\.localhost/#key-20261212-[0-9a-f]{4}");
    ECPrivateKey privateKey = privateKey(jwk);
    assertThat(privateKey.getParams().getCurve().getField().getFieldSize()).isEqualTo(256);
    Path health = dir.resolve("secrets/" + OfeRegistration.HEALTH_TOKEN);
    assertThat(mode(health)).isEqualTo("rw-------");
    assertThat(Files.readString(health)).matches("[A-Za-z0-9_-]{43}");

    byte[] before = Files.readAllBytes(key);
    setupOk();
    assertThat(Files.readAllBytes(key)).isEqualTo(before);
    assertThat(check().all()).isEmpty();
  }

  private static ECPrivateKey privateKey(JsonNode jwk) throws Exception {
    java.security.AlgorithmParameters parameters =
        java.security.AlgorithmParameters.getInstance("EC");
    parameters.init(new java.security.spec.ECGenParameterSpec("secp256r1"));
    ECParameterSpec spec = parameters.getParameterSpec(ECParameterSpec.class);
    byte[] d = java.util.Base64.getUrlDecoder().decode(jwk.path("d").asString());
    return (ECPrivateKey)
        KeyFactory.getInstance("EC")
            .generatePrivate(
                new java.security.spec.ECPrivateKeySpec(new java.math.BigInteger(1, d), spec));
  }

  // AC-10, EC-9

  @Test
  void aRecordedIssuerProtectsItsKey() throws Exception {
    Path dir = setupOk();
    byte[] original = Files.readAllBytes(key(dir));
    record(dir);
    assertThat(check().all()).isEmpty();

    Files.delete(key(dir));
    Report setup = setup();
    assertThat(setup.exitCode()).isEqualTo(2);
    assertThat(codes(setup)).contains("ISSUER_KEY_MISSING");
    assertThat(messages(setup)).contains("Restore secrets/", "backup", "unverifiable");
    assertThat(Files.exists(key(dir))).isFalse();
    Report check = check();
    assertThat(check.exitCode()).isEqualTo(2);
    assertThat(codes(check)).contains("ISSUER_KEY_MISSING");

    Files.write(
        key(dir), OfeSigningKey.generate("https://ofe.localhost/", TestTools.random("other"), NOW));
    Files.setPosixFilePermissions(key(dir), PosixFilePermissions.fromString("rw-------"));
    owners.setOwner(key(dir), SERVICE);
    check = check();
    assertThat(check.exitCode()).isEqualTo(2);
    assertThat(codes(check)).containsExactly("ISSUER_KEY_CHANGED");

    Files.writeString(key(dir), "{\"kty\":\"EC\"}");
    assertThat(codes(check())).containsExactly("ISSUER_KEY_INVALID");

    Files.write(key(dir), original);
    assertThat(check().all()).isEmpty();

    // without the record nothing is protected: setup generates a missing key
    Files.delete(dir.resolve(IssuerRecord.FILE));
    Files.delete(key(dir));
    setupOk();
    assertThat(OfeSigningKey.kid(key(dir))).startsWith("https://ofe.localhost/#key-");
  }

  // AC-11, EC-6, EC-8

  @Test
  void anotherIssuerThanTheRecordedOneIsRefused() throws Exception {
    Path dir = setupOk();
    record(dir);

    set(dir, "HTTPS_PORT", "8443");
    set(dir, "HTTP_PORT", "8080");
    Report report = check();
    assertThat(report.exitCode()).isEqualTo(2);
    assertThat(codes(report)).containsExactly("ISSUER_CHANGED");
    assertThat(messages(report))
        .contains("https://ofe.localhost/", "https://ofe.localhost:8443/")
        .contains("only if no report was issued under https://ofe.localhost/");

    set(dir, "HTTPS_PORT", "443");
    set(dir, "HTTP_PORT", "80");
    assertThat(check().all()).isEmpty();

    Files.writeString(dir.resolve(IssuerRecord.FILE), "issuer: [\n");
    assertThat(codes(check())).containsExactly("ISSUER_RECORD_INVALID");
  }

  // EC-8: the issuer follows OFE_HOST

  @Test
  void theIssuerIsTheOfesPublicUrl() {
    assertThat(OfeRegistration.issuer(Map.of("MODE", "local"))).isEqualTo("https://ofe.localhost/");
    assertThat(OfeRegistration.issuer(Map.of("MODE", "local", "HTTPS_PORT", "18443")))
        .isEqualTo("https://ofe.localhost:18443/");
    assertThat(
            OfeRegistration.issuer(
                Map.of(
                    "MODE", "domain", "DOMAIN", "example.org", "OFE_HOST", "issuer.example.net")))
        .isEqualTo("https://issuer.example.net/");
    assertThat(OfeRegistration.issuer(Map.of("MODE", "domain"))).isNull();
  }

  // EC-6: a key of another issuer while there is no record (the OFE never started with these
  // settings): check warns, setup moves the old key aside (same mode and owner) and generates one

  @Test
  void setupMovesAKeyOfAnotherIssuerAsideWhileThereIsNoRecord() throws Exception {
    Path dir = setupOk();
    byte[] old = Files.readAllBytes(key(dir));
    String oldKid = Objects.requireNonNull(OfeSigningKey.kid(key(dir)));
    set(dir, "HTTPS_PORT", "8443");
    set(dir, "HTTP_PORT", "8080");

    Report check = check();
    assertThat(check.exitCode()).isZero();
    assertThat(codes(check)).containsExactly("ISSUER_KEY_MISMATCH");
    assertThat(check.all().get(0).level()).isEqualTo(Finding.Level.WARNING);
    assertThat(messages(check))
        .contains("https://ofe.localhost/", "https://ofe.localhost:8443/")
        .contains("move the key to secrets/ofe-signing-key.replaced-<time>");
    assertThat(Files.readAllBytes(key(dir))).isEqualTo(old);

    setupOk();
    Report setup = Objects.requireNonNull(lastSetup);
    assertThat(setup.replaced())
        .singleElement()
        .asString()
        .contains("named the issuer https://ofe.localhost/")
        .contains("the settings give https://ofe.localhost:8443/")
        .contains("secrets/ofe-signing-key.replaced-20261212T100000Z")
        .doesNotContain("\"d\"");
    Path aside = dir.resolve("secrets/ofe-signing-key.replaced-20261212T100000Z");
    assertThat(Files.readAllBytes(aside)).isEqualTo(old);
    assertThat(mode(aside)).isEqualTo("rw-------");
    assertThat(owners.owner(aside)).isEqualTo(SERVICE);
    assertThat(OfeSigningKey.kid(key(dir))).startsWith("https://ofe.localhost:8443/#key-");
    assertThat(OfeSigningKey.kid(key(dir))).isNotEqualTo(oldKid);
    assertThat(mode(key(dir))).isEqualTo("rw-------");
    assertThat(owners.owner(key(dir))).isEqualTo(SERVICE);
    assertThat(check().all()).isEmpty();

    // a matching key is kept by a later setup
    byte[] now = Files.readAllBytes(key(dir));
    setupOk();
    assertThat(Objects.requireNonNull(lastSetup).replaced()).isEmpty();
    assertThat(Files.readAllBytes(key(dir))).isEqualTo(now);
  }

  // with a record the key is never replaced, even when it names another issuer

  @Test
  void setupNeverReplacesTheKeyWhileThereIsARecord() throws Exception {
    Path dir = setupOk();
    record(dir);
    byte[] old = Files.readAllBytes(key(dir));
    set(dir, "HTTPS_PORT", "8443");
    set(dir, "HTTP_PORT", "8080");

    Report setup = setup();
    assertThat(setup.replaced()).isEmpty();
    assertThat(Files.readAllBytes(key(dir))).isEqualTo(old);
    try (var files = Files.list(dir.resolve("secrets"))) {
      assertThat(files.map(p -> p.getFileName().toString()))
          .noneMatch(name -> name.startsWith(OfeKeyReplacement.REPLACED_PREFIX));
    }
    assertThat(codes(check())).containsExactly("ISSUER_CHANGED");
  }

  // AC-19, AC-20

  @Test
  void resourceSettingsHaveDefaultsAndTheRunnersMinimum() throws Exception {
    Path dir = setupOk();
    String env = Files.readString(dir.resolve(".env"));
    assertThat(env).contains("\nOFE_MEMORY=1G\n", "\nRUNNER_MEMORY=2.5G\n", "\nRUNNER_CPUS=2\n");

    // an existing folder from before PROJ-7 gets them
    Files.writeString(
        dir.resolve(".env"),
        env.replaceAll("(?m)^(OFE_MEMORY|RUNNER_MEMORY|RUNNER_CPUS)=.*\\n", ""));
    Report again = setup();
    assertThat(again.exitCode()).isZero();
    assertThat(Files.readString(dir.resolve(".env")))
        .contains("\nOFE_MEMORY=1G\n", "\nRUNNER_MEMORY=2.5G\n", "\nRUNNER_CPUS=2\n");

    set(dir, "RUNNER_MEMORY", "2497M");
    Report report = check();
    assertThat(report.exitCode()).isEqualTo(2);
    assertThat(messages(report)).contains("RUNNER_MEMORY", "2498M");
    set(dir, "RUNNER_MEMORY", "2498M");
    assertThat(check().all()).isEmpty();
    set(dir, "RUNNER_MEMORY", "2.4G");
    assertThat(check().exitCode()).isEqualTo(2);
    set(dir, "RUNNER_MEMORY", "3G");
    assertThat(check().all()).isEmpty();

    set(dir, "OFE_MEMORY", "256M");
    assertThat(messages(check())).contains("OFE_MEMORY");
    set(dir, "OFE_MEMORY", "1G");

    for (String cpus : List.of("0", "-1", "two", "1.234")) {
      set(dir, "RUNNER_CPUS", cpus);
      assertThat(check().exitCode()).as(cpus).isEqualTo(2);
      assertThat(messages(check())).contains("RUNNER_CPUS");
    }
    set(dir, "RUNNER_CPUS", "1.5");
    assertThat(check().all()).isEmpty();
  }

  // AC-12, EC-2

  @Test
  void setupAddsTheReservedAccountAndItsSecret() throws Exception {
    Path dir = setupOk();

    Account account = Accounts.read(dir.resolve("accounts.yaml")).find("ofe").orElseThrow();
    assertThat(account.roles()).containsExactly(Role.OFC_PUBLISH);
    assertThat(account.organisation("local")).isEqualTo("local");
    assertThat(account.removed()).isFalse();
    Path secret = dir.resolve("secrets/" + OfeRegistration.CLIENT_SECRET);
    assertThat(mode(secret)).isEqualTo("rw-------");
    assertThat(owners.owner(secret)).isEqualTo(SERVICE);
    String value = Files.readString(secret).strip();
    ClientSecrets hashes = ClientSecrets.read(dir.resolve("secrets/client-secrets"));
    assertThat(hashes.matches("ofe", value)).isTrue();
    setupOk();
    assertThat(check().all()).isEmpty();

    // an existing folder from before PROJ-7
    Path accounts = dir.resolve("accounts.yaml");
    Files.writeString(accounts, withoutOfeAccount(Files.readString(accounts)));
    assertThat(Accounts.read(accounts).find("ofe")).isEmpty();
    assertThat(codes(check())).contains("RESERVED_ACCOUNT_MISSING");
    setupOk();
    assertThat(Accounts.read(accounts).find("ofe")).isPresent();
    assertThat(check().all()).isEmpty();

    // EC-2: a deleted secret is generated again and its hash replaced
    Files.delete(secret);
    Report report = setup();
    assertThat(report.exitCode()).as(report.all().toString()).isZero();
    String fresh = Files.readString(secret).strip();
    assertThat(fresh).isNotEqualTo(value);
    hashes = ClientSecrets.read(dir.resolve("secrets/client-secrets"));
    assertThat(hashes.matches("ofe", fresh)).isTrue();
    assertThat(hashes.matches("ofe", value)).isFalse();
    assertThat(check().all()).isEmpty();
  }

  // AC-17, EC-1

  @Test
  void aChangedOrForeignAccountOfeIsRefused() throws Exception {
    Path dir = setupOk();
    Path accounts = dir.resolve("accounts.yaml");
    String original = Files.readString(accounts);
    String without = withoutOfeAccount(original).replace("accounts: []\n", "accounts:\n");

    for (String entry :
        List.of(
            "  - id: ofe\n    roles: [ofe:submit]\n",
            "  - id: ofe\n    org: acme\n    roles: [ofc:publish]\n",
            "  - id: ofe\n    roles: [ofc:publish]\n    removed: true\n")) {
      Files.writeString(accounts, without + entry);
      Report check = check();
      assertThat(check.exitCode()).as(entry).isEqualTo(2);
      assertThat(codes(check)).as(entry).contains("ACCOUNT_RESERVED");
      assertThat(messages(check)).contains("accounts.yaml has the account ofe");
      Report setup = setup();
      assertThat(setup.exitCode()).as(entry).isEqualTo(2);
      assertThat(codes(setup)).contains("ACCOUNT_RESERVED");
    }

    Files.writeString(accounts, original);
    assertThat(check().all()).isEmpty();
  }

  // AC-20: the minimum is the OFE's sizing rule

  @Test
  void theRunnerMinimumFollowsTheSizingRule() {
    assertThat(StackRegistration.memoryBytes("2498M"))
        .isEqualTo((512L + 150 + 2 * (768 + 150)) * 1024 * 1024);
    assertThat(StackRegistration.memoryBytes("2.5G")).isEqualTo(2560L * 1024 * 1024);
  }
}
