package org.openfitnessframework.off.deploy.cli.pack;

import dev.sigstore.TrustedRootProvider;
import dev.sigstore.trustroot.SigstoreTrustedRoot;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.DEROctetString;
import org.bouncycastle.asn1.DERUTF8String;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * A Sigstore of its own for tests: a certificate authority like Fulcio, a certificate transparency
 * log and a transparency log like Rekor, with keys made when the test runs. Its attestations have
 * the form of GitHub's artifact attestations and pass the real verification with {@link
 * #trustedRoot()}.
 */
public final class TestSigstore {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Base64.Encoder BASE64 = Base64.getEncoder();
  private static final String REKOR_HOST = "rekor.test";
  private static final ASN1ObjectIdentifier SCT_LIST =
      new ASN1ObjectIdentifier("1.3.6.1.4.1.11129.2.4.2");

  private final KeyPair ca = keys();
  private final KeyPair ctLog = keys();
  private final KeyPair rekor = keys();
  private final Instant now = Instant.now().minus(Duration.ofMinutes(5));
  private final X509Certificate caCertificate;
  private long serial = 1;

  /** Makes the keys. */
  public TestSigstore() {
    try {
      X500Name name = new X500Name("CN=test-fulcio,O=test");
      X509v3CertificateBuilder builder =
          new JcaX509v3CertificateBuilder(
              name,
              BigInteger.ONE,
              Date.from(now.minus(Duration.ofDays(1))),
              Date.from(now.plus(Duration.ofDays(1))),
              name,
              ca.getPublic());
      builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(0));
      builder.addExtension(
          Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
      this.caCertificate = certificate(builder);
    } catch (IOException | GeneralSecurityException | OperatorCreationException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Who signs, as GitHub's token says it.
   *
   * @param issuer the token's issuer
   * @param repository {@code owner/name} of the repository the workflow ran in
   * @param signerRepository {@code owner/name} of the repository that holds the signing workflow
   * @param ref the git ref it ran for
   */
  public record Identity(String issuer, String repository, String signerRepository, String ref) {
    /**
     * A repository's own workflow running for a tag.
     *
     * @param repository {@code owner/name}
     * @param tag the tag
     * @return the identity
     */
    public static Identity of(String repository, String tag) {
      return new Identity(AttestationVerifier.ISSUER, repository, repository, "refs/tags/" + tag);
    }
  }

  private static KeyPair keys() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec("secp256r1"));
      return generator.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte[] sha256(byte[] bytes) throws GeneralSecurityException {
    return MessageDigest.getInstance("SHA-256").digest(bytes);
  }

  private static byte[] sign(PrivateKey key, byte[] bytes) throws GeneralSecurityException {
    Signature signature = Signature.getInstance("SHA256withECDSA");
    signature.initSign(key);
    signature.update(bytes);
    return signature.sign();
  }

  private X509Certificate certificate(X509v3CertificateBuilder builder)
      throws OperatorCreationException, GeneralSecurityException {
    return new JcaX509CertificateConverter().getCertificate(holder(builder));
  }

  private X509CertificateHolder holder(X509v3CertificateBuilder builder)
      throws OperatorCreationException {
    ContentSigner signer = new JcaContentSignerBuilder("SHA256withECDSA").build(ca.getPrivate());
    return builder.build(signer);
  }

  private X509Certificate leaf(KeyPair keys, Identity identity) throws Exception {
    String signer =
        "https://github.com/"
            + identity.signerRepository()
            + "/.github/workflows/release.yml@"
            + identity.ref();
    X509v3CertificateBuilder builder =
        new JcaX509v3CertificateBuilder(
            caCertificate,
            BigInteger.valueOf(++serial),
            Date.from(now),
            Date.from(now.plus(Duration.ofMinutes(10))),
            new X500Name(new org.bouncycastle.asn1.x500.RDN[0]),
            keys.getPublic());
    builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature));
    builder.addExtension(
        Extension.extendedKeyUsage, false, new ExtendedKeyUsage(KeyPurposeId.id_kp_codeSigning));
    builder.addExtension(
        Extension.subjectAlternativeName,
        true,
        new GeneralNames(new GeneralName(GeneralName.uniformResourceIdentifier, signer)));
    for (Map.Entry<String, String> entry :
        Map.of(
                AttestationVerifier.ISSUER_OID,
                identity.issuer(),
                AttestationVerifier.SIGNER_URI_OID,
                signer,
                AttestationVerifier.SOURCE_REPOSITORY_OID,
                "https://github.com/" + identity.repository(),
                AttestationVerifier.SOURCE_REF_OID,
                identity.ref())
            .entrySet()) {
      builder.addExtension(
          new ASN1ObjectIdentifier(entry.getKey()), false, new DERUTF8String(entry.getValue()));
    }
    // the log signs the certificate without the list of its own signatures
    byte[] unlogged = holder(builder).toASN1Structure().getTBSCertificate().getEncoded("DER");
    builder.addExtension(SCT_LIST, false, new DEROctetString(sctList(unlogged)));
    return certificate(builder);
  }

  /** RFC 6962, section 3.2 and 3.3, for a precertificate entry. */
  private byte[] sctList(byte[] tbs) throws Exception {
    long timestamp = now.toEpochMilli();
    ByteArrayOutputStream signed = new ByteArrayOutputStream();
    DataOutputStream data = new DataOutputStream(signed);
    data.writeByte(0);
    data.writeByte(0);
    data.writeLong(timestamp);
    data.writeShort(1);
    data.write(sha256(ca.getPublic().getEncoded()));
    data.writeByte(tbs.length >> 16);
    data.writeShort(tbs.length & 0xffff);
    data.write(tbs);
    data.writeShort(0);
    byte[] signature = sign(ctLog.getPrivate(), signed.toByteArray());
    ByteArrayOutputStream sct = new ByteArrayOutputStream();
    data = new DataOutputStream(sct);
    data.writeByte(0);
    data.write(sha256(ctLog.getPublic().getEncoded()));
    data.writeLong(timestamp);
    data.writeShort(0);
    data.writeByte(4);
    data.writeByte(3);
    data.writeShort(signature.length);
    data.write(signature);
    return ByteBuffer.allocate(sct.size() + 4)
        .putShort((short) (sct.size() + 2))
        .putShort((short) sct.size())
        .put(sct.toByteArray())
        .array();
  }

  /**
   * An attestation of a file, as a Sigstore bundle.
   *
   * @param name the file's name
   * @param content the file's content
   * @param identity who signs
   * @return the bundle's JSON
   */
  public String attest(String name, byte[] content, Identity identity) {
    try {
      KeyPair keys = keys();
      X509Certificate certificate = leaf(keys, identity);
      byte[] payload =
          JSON.writeValueAsBytes(
              Map.of(
                  "_type",
                  "https://in-toto.io/Statement/v1",
                  "subject",
                  List.of(
                      Map.of(
                          "name",
                          name,
                          "digest",
                          Map.of("sha256", HexFormat.of().formatHex(sha256(content))))),
                  "predicateType",
                  "https://slsa.dev/provenance/v1",
                  "predicate",
                  Map.of()));
      String type = "application/vnd.in-toto+json";
      ByteArrayOutputStream pae = new ByteArrayOutputStream();
      pae.write(
          ("DSSEv1 " + type.length() + " " + type + " " + payload.length + " ")
              .getBytes(StandardCharsets.UTF_8));
      pae.write(payload);
      byte[] signature = sign(keys.getPrivate(), pae.toByteArray());
      return JSON.writeValueAsString(
          Map.of(
              "mediaType",
              "application/vnd.dev.sigstore.bundle.v0.3+json",
              "verificationMaterial",
              Map.of(
                  "certificate",
                  Map.of("rawBytes", BASE64.encodeToString(certificate.getEncoded())),
                  "tlogEntries",
                  List.of(logEntry(payload, signature, certificate))),
              "dsseEnvelope",
              Map.of(
                  "payload",
                  BASE64.encodeToString(payload),
                  "payloadType",
                  type,
                  "signatures",
                  List.of(Map.of("sig", BASE64.encodeToString(signature))))));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** The entry of a log that holds nothing else, so its root is the entry's hash. */
  private Map<String, Object> logEntry(
      byte[] payload, byte[] signature, X509Certificate certificate) throws Exception {
    String pem =
        "-----BEGIN CERTIFICATE-----\n"
            + BASE64.encodeToString(certificate.getEncoded())
            + "\n-----END CERTIFICATE-----\n";
    byte[] body =
        JSON.writeValueAsBytes(
            Map.of(
                "apiVersion",
                "0.0.1",
                "kind",
                "dsse",
                "spec",
                Map.of(
                    "envelopeHash",
                    Map.of("algorithm", "sha256", "value", "0".repeat(64)),
                    "payloadHash",
                    Map.of(
                        "algorithm", "sha256", "value", HexFormat.of().formatHex(sha256(payload))),
                    "signatures",
                    List.of(
                        Map.of(
                            "signature",
                            BASE64.encodeToString(signature),
                            "verifier",
                            BASE64.encodeToString(pem.getBytes(StandardCharsets.UTF_8)))))));
    byte[] logId = sha256(rekor.getPublic().getEncoded());
    long time = now.plusSeconds(5).getEpochSecond();
    String promise =
        "{\"body\":\""
            + BASE64.encodeToString(body)
            + "\",\"integratedTime\":"
            + time
            + ",\"logID\":\""
            + HexFormat.of().formatHex(logId)
            + "\",\"logIndex\":0}";
    byte[] leaf = sha256(ByteBuffer.allocate(body.length + 1).put((byte) 0).put(body).array());
    String note = REKOR_HOST + " - 1\n1\n" + BASE64.encodeToString(leaf) + "\n";
    byte[] noteSignature = sign(rekor.getPrivate(), note.getBytes(StandardCharsets.UTF_8));
    String hinted =
        BASE64.encodeToString(
            ByteBuffer.allocate(4 + noteSignature.length)
                .put(logId, 0, 4)
                .put(noteSignature)
                .array());
    return Map.of(
        "logIndex",
        "0",
        "logId",
        Map.of("keyId", BASE64.encodeToString(logId)),
        "kindVersion",
        Map.of("kind", "dsse", "version", "0.0.1"),
        "integratedTime",
        Long.toString(time),
        "inclusionPromise",
        Map.of(
            "signedEntryTimestamp",
            BASE64.encodeToString(
                sign(rekor.getPrivate(), promise.getBytes(StandardCharsets.UTF_8)))),
        "inclusionProof",
        Map.of(
            "logIndex",
            "0",
            "rootHash",
            BASE64.encodeToString(leaf),
            "treeSize",
            "1",
            "hashes",
            List.of(),
            "checkpoint",
            Map.of("envelope", note + "\n\u2014 " + REKOR_HOST + " " + hinted + "\n")),
        "canonicalizedBody",
        BASE64.encodeToString(body));
  }

  private Map<String, Object> log(String url, KeyPair keys) throws GeneralSecurityException {
    return Map.of(
        "baseUrl",
        url,
        "hashAlgorithm",
        "SHA2_256",
        "publicKey",
        Map.of(
            "rawBytes",
            BASE64.encodeToString(keys.getPublic().getEncoded()),
            "keyDetails",
            "PKIX_ECDSA_P256_SHA_256",
            "validFor",
            Map.of("start", now.minus(Duration.ofDays(1)).toString())),
        "logId",
        Map.of("keyId", BASE64.encodeToString(sha256(keys.getPublic().getEncoded()))));
  }

  /**
   * The trust root of this Sigstore, in Sigstore's {@code trusted_root.json} format.
   *
   * @return the JSON
   */
  public String trustedRoot() {
    try {
      return JSON.writeValueAsString(
          Map.of(
              "mediaType",
              "application/vnd.dev.sigstore.trustedroot+json;version=0.1",
              "tlogs",
              List.of(log("https://" + REKOR_HOST, rekor)),
              "ctlogs",
              List.of(log("https://ct.test", ctLog)),
              "certificateAuthorities",
              List.of(
                  Map.of(
                      "subject",
                      Map.of("organization", "test", "commonName", "test-fulcio"),
                      "uri",
                      "https://fulcio.test",
                      "certChain",
                      Map.of(
                          "certificates",
                          List.of(
                              Map.of(
                                  "rawBytes", BASE64.encodeToString(caCertificate.getEncoded())))),
                      "validFor",
                      Map.of("start", now.minus(Duration.ofDays(1)).toString())))));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  TrustedRootProvider trust() {
    return trust(trustedRoot());
  }

  static TrustedRootProvider trust(String trustedRoot) {
    return () ->
        SigstoreTrustedRoot.from(
            new ByteArrayInputStream(trustedRoot.getBytes(StandardCharsets.UTF_8)));
  }
}
