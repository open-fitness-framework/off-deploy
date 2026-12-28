package org.openfitnessframework.off.deploy.cli.folder;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The stack's settings, secrets and rules as setup and check see them (PROJ-6). */
class StackRegistrationTest {

  private static final FileOwners.Owner OPERATOR = new FileOwners.Owner(1000, 1001);
  private static final FileOwners.Owner SERVICE = new FileOwners.Owner(10001, 10001);
  private static final String TAG = FakeDocker.REPOSITORY + ":1.0.0";

  @TempDir Path temp;

  private final FakeDocker docker = new FakeDocker();
  private final FakeOwners owners = new FakeOwners();

  private DeploymentFolder folder() {
    return new DeploymentFolder(
        TestTools.of(Registry.load(), docker, owners, () -> OptionalInt.of(1)),
        TestTools.random("stack-registration"));
  }

  private Path setup(@Nullable String domain) {
    Path dir = temp.resolve("stack");
    String image = Files.exists(dir) ? null : TAG;
    Report report =
        folder().setup(new DeploymentFolder.Options(dir, image, domain, false, OPERATOR));
    assertThat(report.exitCode()).as(report.all().toString()).isZero();
    return dir;
  }

  private Report check(Path dir) {
    return folder().check(dir, false);
  }

  private static void set(Path dir, String... pairs) throws IOException {
    Path env = dir.resolve(".env");
    String text = Files.readString(env, StandardCharsets.UTF_8);
    for (int i = 0; i < pairs.length; i += 2) {
      String name = pairs[i];
      String value = pairs[i + 1];
      String replaced = text.replaceAll("(?m)^" + name + "=.*$", name + "=" + value);
      text =
          replaced.equals(text) && !text.contains("\n" + name + "=")
              ? text + name + "=" + value + "\n"
              : replaced;
    }
    Files.writeString(env, text, StandardCharsets.UTF_8);
  }

  private static List<String> codes(Report report) {
    return report.all().stream().map(Finding::code).toList();
  }

  private static String messages(Report report) {
    return String.join("\n", report.all().stream().map(Finding::line).toList());
  }

  // AC-14 (setup generates the stack's secrets), AC-18 (setup never creates s3-secret-key), AC-23

  @Test
  void setupGeneratesTheStacksSecretsButNotTheOperatorsOne() throws Exception {
    Path dir = setup(null);

    Path secrets = dir.resolve("secrets");
    try (Stream<Path> listing = Files.list(secrets)) {
      assertThat(listing.map(p -> p.getFileName().toString()).toList())
          .containsExactlyInAnyOrder(
              "token-keys",
              "token-server-health-token",
              "client-secrets",
              "postgres-password",
              "ofc-db-password",
              "ova-db-password",
              "ofc-health-token",
              "ova-health-token",
              "ofe-signing-key",
              "ofe-health-token",
              "ofe-client-secret",
              ".lock");
    }
    List<String> values = new ArrayList<>();
    for (String name :
        List.of(
            "postgres-password",
            "ofc-db-password",
            "ova-db-password",
            "ofc-health-token",
            "ova-health-token")) {
      Path file = secrets.resolve(name);
      assertThat(
              PosixFilePermissions.toString(
                  Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS)))
          .isEqualTo("rw-------");
      assertThat(owners.owner(file)).isEqualTo(SERVICE);
      String value = Files.readString(file, StandardCharsets.UTF_8);
      assertThat(value).matches("[A-Za-z0-9_-]{43}");
      values.add(value);
    }
    assertThat(values).doesNotHaveDuplicates();

    String env = Files.readString(dir.resolve(".env"), StandardCharsets.UTF_8);
    assertThat(env)
        .contains(
            "\nHTTP_PORT=80\n",
            "\nHTTPS_PORT=443\n",
            "\nOFC_BLOB_STORE=file\n",
            "\nOVA_MEMORY=1G\n",
            "\nMETRICS=off\n",
            "# ==== Artifact storage ====");
    assertThat(check(dir).exitCode()).isZero();

    // a second setup keeps every secret as it is
    Map<String, String> before = new HashMap<>();
    for (String name : List.of("postgres-password", "ofc-db-password")) {
      before.put(name, Files.readString(secrets.resolve(name), StandardCharsets.UTF_8));
    }
    setup(null);
    for (Map.Entry<String, String> entry : before.entrySet()) {
      assertThat(Files.readString(secrets.resolve(entry.getKey()), StandardCharsets.UTF_8))
          .isEqualTo(entry.getValue());
    }
  }

  // AC-17 (check names the missing setting and the command for the secret)

  @Test
  void s3NeedsItsSettingsAndTheSecretSetByTheOperator() throws Exception {
    Path dir = setup(null);
    set(dir, "OFC_BLOB_STORE", "s3", "S3_REGION", "");

    Report report = check(dir);

    assertThat(report.exitCode()).isEqualTo(2);
    assertThat(codes(report)).contains("SETTING_MISSING", "SECRET_MISSING");
    assertThat(messages(report))
        .contains(
            "OFC_BLOB_STORE=s3 needs S3_REGION, S3_BUCKET, S3_ACCESS_KEY_ID",
            "off-deploy secret set s3-secret-key");
    assertThat(Files.exists(dir.resolve("secrets/s3-secret-key"))).isFalse();

    set(dir, "S3_REGION", "eu-central-1", "S3_BUCKET", "ofc-artifacts");
    set(dir, "S3_ACCESS_KEY_ID", "minio");
    report = check(dir);
    assertThat(codes(report)).containsExactly("SECRET_MISSING");
    assertThat(report.all().get(0).message()).contains("OFC_BLOB_STORE=s3");

    // setup does not create it either
    setup(null);
    assertThat(Files.exists(dir.resolve("secrets/s3-secret-key"))).isFalse();

    Path secret = dir.resolve("secrets/s3-secret-key");
    Files.writeString(secret, "", StandardCharsets.UTF_8);
    Files.setPosixFilePermissions(secret, PosixFilePermissions.fromString("rw-------"));
    owners.setOwner(secret, SERVICE);
    report = check(dir);
    assertThat(codes(report)).containsExactly("SECRET_EMPTY");
    assertThat(messages(report)).contains("off-deploy secret set s3-secret-key");

    Files.writeString(secret, "value", StandardCharsets.UTF_8);
    assertThat(check(dir).exitCode()).isZero();

    // without s3 the secret is not needed
    Files.delete(secret);
    set(dir, "OFC_BLOB_STORE", "file");
    assertThat(check(dir).exitCode()).isZero();
  }

  // AC-23, AC-24 (ports), invalid values

  @Test
  void invalidStackSettingsAreNamed() throws Exception {
    Path dir = setup(null);
    set(
        dir,
        "HTTP_PORT",
        "70000",
        "OPERATOR_NAME",
        "a\u0007b",
        "OPERATOR_URL",
        "ftp://example.org/",
        "CONTACT_EMAIL",
        "not an address",
        "OFC_MEMORY",
        "32M",
        "OVA_MEMORY",
        "lots",
        "METRICS",
        "yes",
        "OFC_BLOB_STORE",
        "disk",
        "S3_PATH_STYLE",
        "maybe",
        "S3_BUCKET",
        "A",
        "S3_REGION",
        "eu west",
        "S3_ACCESS_KEY_ID",
        "has space",
        "S3_ENDPOINT",
        "s3.example.net");

    Report report = check(dir);

    assertThat(report.exitCode()).isEqualTo(2);
    assertThat(messages(report))
        .contains(
            "HTTP_PORT",
            "be a port number from 1 to 65535",
            "have no control characters",
            "be an absolute http or https URL",
            "be a plain e-mail address",
            "be at least 64M",
            "be a size in bytes or with M or G",
            "be on or off",
            "be file or s3",
            "be true or false",
            "be an S3 bucket name",
            "be a region name",
            "be 1 to 128 printable characters");

    set(
        dir,
        "HTTP_PORT",
        "8443",
        "HTTPS_PORT",
        "8443",
        "OPERATOR_NAME",
        "x".repeat(201),
        "OPERATOR_URL",
        "",
        "CONTACT_EMAIL",
        "",
        "OFC_MEMORY",
        "1234567890123M",
        "OVA_MEMORY",
        "2G",
        "METRICS",
        "on",
        "OFC_BLOB_STORE",
        "file",
        "S3_PATH_STYLE",
        "true",
        "S3_BUCKET",
        "",
        "S3_REGION",
        "us-east-1",
        "S3_ACCESS_KEY_ID",
        "",
        "S3_ENDPOINT",
        "");
    report = check(dir);
    assertThat(messages(report))
        .contains(
            "HTTP_PORT and HTTPS_PORT are both 8443", "be at most 200 characters", "OFC_MEMORY");
    assertThat(StackRegistration.memoryBytes("2G")).isEqualTo(2L * 1024 * 1024 * 1024);
    assertThat(StackRegistration.memoryBytes("100")).isEqualTo(100);
    assertThat(StackRegistration.memoryBytes("x")).isZero();
  }

  // AC-24 (domain mode needs 80/443), AC-25 (operator details in domain mode)

  @Test
  void domainModeNeedsTheStandardPortsAndWarnsAboutMissingOperatorDetails() throws Exception {
    Path dir = setup("example.org");

    Report report = check(dir);
    assertThat(report.exitCode()).isZero();
    assertThat(codes(report)).containsExactly("OPERATOR_DETAILS_MISSING", "BACKUP_OFF");
    assertThat(messages(report)).contains("OPERATOR_NAME, LEGAL_NOTICE_URL, PRIVACY_URL are empty");

    set(dir, "HTTPS_PORT", "8443", "OPERATOR_NAME", "Example", "PRIVACY_URL", "https://e.org/p");
    report = check(dir);
    assertThat(report.exitCode()).isEqualTo(2);
    assertThat(messages(report))
        .contains("MODE=domain needs HTTP_PORT=80 and HTTPS_PORT=443", "LEGAL_NOTICE_URL is empty");

    set(dir, "HTTPS_PORT", "443", "LEGAL_NOTICE_URL", "https://e.org/l");
    assertThat(codes(check(dir))).containsExactly("BACKUP_OFF");
  }

  // AC-9 (URLs carry HTTPS_PORT), EC-4

  @Test
  void publicUrlsCarryTheHttpsPortAndAChangedUrlIsWarnedAbout() throws Exception {
    Path dir = setup(null);
    set(dir, "HTTPS_PORT", "8443", "HTTP_PORT", "8080");
    assertThat(codes(check(dir))).containsExactly("ISSUER_KEY_MISMATCH");
    setup(null); // moves the key of the issuer on port 443 aside

    Map<String, String> values = new HashMap<>(Map.of("MODE", "local", "HTTPS_PORT", "8443"));
    HostNames hosts = java.util.Objects.requireNonNull(StackRegistration.hosts(values));
    assertThat(StackRegistration.publicUrl(hosts, "ofc", values))
        .isEqualTo("https://ofc.localhost:8443/");
    values.put("HTTPS_PORT", "443");
    assertThat(StackRegistration.publicUrl(hosts, "auth", values))
        .isEqualTo("https://auth.localhost/");

    assertThat(check(dir).all()).isEmpty();
    docker.serviceEnvironments.put(
        "stack/ofc", Map.of("OFC_PUBLIC_BASE_URL", "https://ofc.localhost/"));
    Report report = check(dir);
    assertThat(report.exitCode()).isZero();
    assertThat(codes(report)).containsExactly("PUBLIC_URL_CHANGED");
    assertThat(messages(report))
        .contains("https://ofc.localhost/", "https://ofc.localhost:8443/", "Location");

    docker.serviceEnvironments.put(
        "stack/ofc", Map.of("OFC_PUBLIC_BASE_URL", "https://ofc.localhost:8443/"));
    assertThat(check(dir).all()).isEmpty();
  }

  @Test
  void anOperatorSecretHasNoGenerator() {
    Secret secret =
        Secret.fromOperator("x", "a test secret", new Secret.Requirement("OFC_BLOB_STORE", "s3"));
    assertThat(secret.generated()).isFalse();
    assertThat(secret.setCommand()).isEqualTo("off-deploy secret set x");
    assertThat(secret.requiredBy(Map.of("OFC_BLOB_STORE", "s3"))).isTrue();
    assertThat(secret.requiredBy(Map.of("OFC_BLOB_STORE", "file"))).isFalse();
    assertThat(secret.requiredBy(Map.of())).isFalse();
  }
}
