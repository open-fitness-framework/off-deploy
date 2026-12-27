package org.openfitnessframework.off.deploy.cli.pack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import dev.sigstore.TrustedRootProvider;
import dev.sigstore.trustroot.SigstoreConfigurationException;
import dev.sigstore.trustroot.SigstoreTrustedRoot;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.deploy.cli.pack.TestSigstore.Identity;

/** AC-3, AC-4: who built SHA256SUMS, checked with the real verification and generated keys. */
class AttestationVerifierTest {

  private static final PackName PACK = new PackName("example", "pack");
  private static final byte[] SUMS = "sums".getBytes(StandardCharsets.UTF_8);

  private final TestSigstore sigstore = new TestSigstore();
  private final AttestationVerifier verifier = new AttestationVerifier(trust(sigstore));

  static TrustedRootProvider trust(TestSigstore sigstore) {
    return () ->
        SigstoreTrustedRoot.from(
            new ByteArrayInputStream(sigstore.trustedRoot().getBytes(StandardCharsets.UTF_8)));
  }

  private static byte[] digest(byte[] bytes) {
    return Documents.sha256().digest(bytes);
  }

  private String refusal(String version, byte[] content, String... bundles) {
    PackException refused =
        catchThrowableOfType(
            PackException.class,
            () -> verifier.verify(PACK, version, digest(content), List.of(bundles)));
    assertThat(refused.finding().code()).isEqualTo("PACK_NOT_ATTESTED");
    assertThat(refused.finding().exitCode()).isEqualTo(1);
    return refused.finding().message();
  }

  @Test
  void theReleaseWorkflowOfThePacksRepositoryIsAccepted() {
    String good = sigstore.attest("SHA256SUMS", SUMS, Identity.of("example/pack", "v1.2.3"));
    String other = sigstore.attest("SHA256SUMS", SUMS, Identity.of("example/other", "v1.2.3"));

    assertThatCode(() -> verifier.verify(PACK, "1.2.3", digest(SUMS), List.of(good)))
        .doesNotThrowAnyException();
    assertThatCode(() -> verifier.verify(PACK, "1.2.3", digest(SUMS), List.of(other, good)))
        .as("one valid attestation among several is enough")
        .doesNotThrowAnyException();
    assertThatCode(() ->
            verifier.verify(new PackName("Example", "Pack"), "1.2.3", digest(SUMS), List.of(good)))
        .as("GitHub ignores case")
        .doesNotThrowAnyException();
  }

  @Test
  void anotherIdentityIsRefused() {
    String issuer = AttestationVerifier.ISSUER;
    String tag = "refs/tags/v1.2.3";

    assertThat(refusal("1.2.3", SUMS)).contains("no attestation");
    assertThat(
            refusal(
                "1.2.3",
                SUMS,
                sigstore.attest("S", SUMS, new Identity(issuer, "evil/pack", "evil/pack", tag))))
        .contains("another repository (https://github.com/evil/pack)");
    assertThat(
            refusal(
                "1.2.3",
                SUMS,
                sigstore.attest(
                    "S", SUMS, new Identity(issuer, "example/pack", "example/workflows", tag))))
        .contains("signed by a workflow of another repository");
    assertThat(
            refusal(
                "1.2.3",
                SUMS,
                sigstore.attest(
                    "S", SUMS, new Identity(issuer, "example/pack", "example/pack-evil", tag))))
        .contains("signed by a workflow of another repository");
    assertThat(
            refusal(
                "1.2.3",
                SUMS,
                sigstore.attest(
                    "S",
                    SUMS,
                    new Identity(issuer, "example/pack", "example/pack", "refs/heads/v1.2.3"))))
        .contains("refs/heads/v1.2.3 instead of refs/tags/v1.2.3");
    assertThat(
            refusal(
                "1.2.3",
                SUMS,
                sigstore.attest(
                    "S",
                    SUMS,
                    new Identity("https://issuer.test", "example/pack", "example/pack", tag))))
        .contains("not made by GitHub Actions");
  }

  @Test
  void anInvalidAttestationIsRefused() {
    Identity identity = Identity.of("example/pack", "v1.2.3");
    String good = sigstore.attest("S", SUMS, identity);

    assertThat(refusal("1.2.3", "other".getBytes(StandardCharsets.UTF_8), good))
        .contains("is not valid");
    assertThat(refusal("1.2.3", SUMS, new TestSigstore().attest("S", SUMS, identity)))
        .as("signed by another certificate authority")
        .contains("is not valid");
    assertThat(refusal("1.2.3", SUMS, "{}", "no json")).contains("cannot be read");
    // the same envelope with one other signature
    String other = sigstore.attest("S", SUMS, identity);
    String mixed =
        good.replaceFirst(
            "\"sig\":\"[^\"]+\"", other.replaceFirst("(?s).*(\"sig\":\"[^\"]+\").*", "$1"));
    assertThat(mixed).isNotEqualTo(good);
    assertThat(refusal("1.2.3", SUMS, mixed)).contains("is not valid");
  }

  @Test
  void withoutATrustRootNothingIsVerified() {
    AttestationVerifier offline =
        new AttestationVerifier(() -> {
          throw new SigstoreConfigurationException("offline");
        });

    PackException refused =
        catchThrowableOfType(
            PackException.class, () -> offline.verify(PACK, "1.2.3", digest(SUMS), List.of("{}")));

    assertThat(refused.finding().code()).isEqualTo("GITHUB_UNREACHABLE");
    assertThat(refused.finding().exitCode()).isEqualTo(4);
  }

  @Test
  void onlyWellFormedExtensionValuesAreRead() {
    assertThat(AttestationVerifier.content(new byte[] {0x0c, 1, 'a'}, 0x0c)).containsExactly('a');
    assertThat(AttestationVerifier.content(new byte[] {0x0c, 2, 'a'}, 0x0c)).isNull();
    assertThat(AttestationVerifier.content(new byte[] {0x04, 1, 'a'}, 0x0c)).isNull();
    assertThat(AttestationVerifier.content(new byte[] {0x0c}, 0x0c)).isNull();
    assertThat(AttestationVerifier.content(new byte[] {0x0c, (byte) 0x83, 0, 0, 1}, 0x0c)).isNull();
    byte[] big = new byte[203];
    big[0] = 0x0c;
    big[1] = (byte) 0x81;
    big[2] = (byte) 200;
    assertThat(AttestationVerifier.content(big, 0x0c)).hasSize(200);
  }
}
