package org.openfitnessframework.off.deploy.cli.pack;

import dev.sigstore.KeylessVerificationException;
import dev.sigstore.KeylessVerifier;
import dev.sigstore.TrustedRootProvider;
import dev.sigstore.VerificationOptions;
import dev.sigstore.bundle.Bundle;
import dev.sigstore.bundle.BundleParseException;
import dev.sigstore.trustroot.SigstoreConfigurationException;
import dev.sigstore.trustroot.SigstoreTrustedRoot;
import dev.sigstore.tuf.SigstoreTufClient;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Checks who built a release: a Sigstore bundle must be valid for the file's digest, and its
 * certificate must name a GitHub Actions workflow of the pack's own repository that ran for the tag
 * of the version. There is no way to switch this off.
 */
final class AttestationVerifier {

  /** The issuer of the certificates' identities: GitHub Actions. */
  static final String ISSUER = "https://token.actions.githubusercontent.com";

  /** Fulcio's certificate extensions, see its docs/oid-info.md. */
  private static final String FULCIO = "1.3.6.1.4.1.57264.1.";

  static final String ISSUER_OID = FULCIO + "8";
  static final String SIGNER_URI_OID = FULCIO + "9";
  static final String SOURCE_REPOSITORY_OID = FULCIO + "12";
  static final String SOURCE_REF_OID = FULCIO + "14";

  private final TrustedRootProvider trust;

  AttestationVerifier(TrustedRootProvider trust) {
    this.trust = trust;
  }

  /** Sigstore's public trust root, fetched and verified with TUF; the cache is a new folder. */
  static TrustedRootProvider publicTrust(Path cache) {
    return TrustedRootProvider.from(
        SigstoreTufClient.builder().usePublicGoodInstance().tufCacheLocation(cache));
  }

  /**
   * Checks that one of the bundles attests the digest for the pack.
   *
   * @throws PackException {@code PACK_NOT_ATTESTED}, or {@code GITHUB_UNREACHABLE} without a trust
   *     root
   */
  void verify(PackName pack, String version, byte[] sha256, List<String> bundles)
      throws PackException {
    if (bundles.isEmpty()) {
      throw notAttested(pack, version, "there is no attestation for its SHA256SUMS");
    }
    SigstoreTrustedRoot root;
    try {
      root = trust.get();
    } catch (SigstoreConfigurationException | RuntimeException e) {
      throw PackException.unreachable(
          "GITHUB_UNREACHABLE",
          "the trust root of the attestations cannot be fetched from Sigstore"
              + " (tuf-repo-cdn.sigstore.dev), so "
              + pack
              + "@"
              + version
              + " cannot be verified and nothing was changed. Check the network and run the command"
              + " again");
    }
    String problem = "";
    for (String bundle : bundles) {
      String found = problem(root, pack, version, sha256, bundle);
      if (found == null) {
        return;
      }
      problem = found;
    }
    throw notAttested(pack, version, problem);
  }

  private static @Nullable String problem(
      SigstoreTrustedRoot root, PackName pack, String version, byte[] sha256, String json) {
    Bundle bundle;
    try {
      bundle = Bundle.from(new StringReader(json));
    } catch (BundleParseException | RuntimeException e) {
      return "its attestation cannot be read";
    }
    if (bundle.getDsseEnvelope().isEmpty()) {
      return "its attestation is not a signed statement";
    }
    try {
      KeylessVerifier.builder()
          .trustedRootProvider(() -> root)
          .build()
          .verify(sha256, bundle, VerificationOptions.empty());
      if (bundle.getCertPath().getCertificates().get(0) instanceof X509Certificate certificate) {
        return identityProblem(certificate, pack, version);
      }
      return "its attestation has no certificate";
    } catch (KeylessVerificationException e) {
      return "its attestation is not valid";
    } catch (Exception e) {
      // the library throws unchecked exceptions for some malformed bundles
      return "its attestation cannot be verified";
    }
  }

  /** Compares the certificate's identity, which Fulcio took from GitHub's token. */
  static @Nullable String identityProblem(
      X509Certificate certificate, PackName pack, String version) {
    String issuer = extension(certificate, ISSUER_OID);
    if (!ISSUER.equals(issuer)) {
      return "its attestation was not made by GitHub Actions";
    }
    String repository = "https://github.com/" + pack;
    String source = extension(certificate, SOURCE_REPOSITORY_OID);
    if (source == null || !source.equalsIgnoreCase(repository)) {
      return "its attestation was made for another repository (" + shown(source) + ")";
    }
    String signer = extension(certificate, SIGNER_URI_OID);
    String workflows = (repository + "/.github/workflows/").toLowerCase(Locale.ROOT);
    if (signer == null || !signer.toLowerCase(Locale.ROOT).startsWith(workflows)) {
      return "its attestation was signed by a workflow of another repository ("
          + shown(signer)
          + ")";
    }
    String tag = "refs/tags/v" + version;
    String ref = extension(certificate, SOURCE_REF_OID);
    if (!tag.equals(ref)) {
      return "its attestation was made for " + shown(ref) + " instead of " + tag;
    }
    return null;
  }

  private static String shown(@Nullable String value) {
    if (value == null) {
      return "unknown";
    }
    String clean = value.replaceAll("[^\\x21-\\x7e]", "?");
    return clean.length() > 200 ? clean.substring(0, 200) + "…" : clean;
  }

  /** The extension's value, a UTF8String inside the extension's OCTET STRING. */
  private static @Nullable String extension(X509Certificate certificate, String oid) {
    byte[] outer = certificate.getExtensionValue(oid);
    byte[] inner = outer == null ? null : content(outer, 0x04);
    byte[] text = inner == null ? null : content(inner, 0x0c);
    return text == null ? null : new String(text, StandardCharsets.UTF_8);
  }

  /** The content of one DER element that fills the array, or null. */
  static byte @Nullable [] content(byte[] der, int tag) {
    if (der.length < 2 || (der[0] & 0xff) != tag) {
      return null;
    }
    int length = der[1] & 0xff;
    int start = 2;
    if (length >= 0x80) {
      int count = length & 0x7f;
      if (count < 1 || count > 2 || der.length < 2 + count) {
        return null;
      }
      length = 0;
      for (int i = 0; i < count; i++) {
        length = (length << 8) | (der[2 + i] & 0xff);
      }
      start += count;
    }
    return der.length == start + length
        ? java.util.Arrays.copyOfRange(der, start, der.length)
        : null;
  }

  private static PackException notAttested(PackName pack, String version, String problem) {
    return PackException.failed(
        "PACK_NOT_ATTESTED",
        pack
            + "@"
            + version
            + " is not installed: "
            + problem
            + ". Only a release whose SHA256SUMS was attested by a workflow of "
            + pack
            + " running for the tag v"
            + version
            + " can be installed; ask the pack's author, and do not use this release");
  }
}
