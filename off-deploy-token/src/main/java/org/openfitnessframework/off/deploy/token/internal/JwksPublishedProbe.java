package org.openfitnessframework.off.deploy.token.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;

/**
 * The component {@code jwks-published}: fetches the JWKS through the proxy and compares its keys
 * with the server's own.
 *
 * <p>The fetch uses HTTPS only, follows no redirects, reads at most {@link #MAX_BYTES} and gives up
 * after {@link #FETCH_TIMEOUT}. Extra CA certificates from a PEM file are trusted in addition to
 * the JDK's own. The component is up when the RFC 7638 thumbprints of the fetched keys are exactly
 * those of the server's own keys.
 */
public final class JwksPublishedProbe implements HealthComponent.Probe {

  /** The most bytes read from the published JWKS. */
  public static final int MAX_BYTES = 64 * 1024;

  /** How long the fetch may take, below the 3-second component timeout. */
  public static final Duration FETCH_TIMEOUT = Duration.ofMillis(2500);

  /** The thumbprints of the server's own public keys. */
  @FunctionalInterface
  public interface OwnKeys {
    /**
     * The thumbprints of the own public keys.
     *
     * @return the thumbprints, or null when the key file does not load
     */
    @Nullable Set<String> thumbprints();
  }

  private final @Nullable URI url;
  private final @Nullable Path caFile;
  private final OwnKeys ownKeys;
  private final Duration fetchTimeout;

  /**
   * The probe with {@link #FETCH_TIMEOUT}.
   *
   * @param url the public JWKS URL, or null when not configured
   * @param caFile a PEM file with extra CA certificates, or null
   * @param ownKeys the server's own keys
   */
  public JwksPublishedProbe(@Nullable URI url, @Nullable Path caFile, OwnKeys ownKeys) {
    this(url, caFile, ownKeys, FETCH_TIMEOUT);
  }

  /**
   * The probe with another fetch timeout.
   *
   * @param url the public JWKS URL, or null when not configured
   * @param caFile a PEM file with extra CA certificates, or null
   * @param ownKeys the server's own keys
   * @param fetchTimeout how long the fetch may take
   */
  public JwksPublishedProbe(
      @Nullable URI url, @Nullable Path caFile, OwnKeys ownKeys, Duration fetchTimeout) {
    this.url = url;
    this.caFile = caFile;
    this.ownKeys = ownKeys;
    this.fetchTimeout = fetchTimeout;
  }

  @Override
  public HealthComponent.Outcome check() {
    URI target = url;
    if (target == null) {
      return HealthComponent.Outcome.down("not configured");
    }
    SSLContext tls;
    try {
      tls = sslContext(caFile);
    } catch (IOException | GeneralSecurityException e) {
      return HealthComponent.Outcome.down("ca file not loadable", e.getClass().getSimpleName());
    }
    Set<String> own = ownKeys.thumbprints();
    if (own == null) {
      return HealthComponent.Outcome.down("own keys not loadable");
    }
    byte[] body;
    HttpClient client =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(fetchTimeout)
            .sslContext(tls)
            .build();
    try {
      HttpRequest request =
          HttpRequest.newBuilder(target)
              .timeout(fetchTimeout)
              .header("Accept", "application/json")
              .GET()
              .build();
      CompletableFuture<HttpResponse<byte @Nullable []>> future =
          client.sendAsync(
              request,
              info ->
                  info.statusCode() == 200
                      ? new LimitedBody(MAX_BYTES)
                      : HttpResponse.BodySubscribers.replacing(null));
      HttpResponse<byte @Nullable []> response;
      try {
        response = future.get(fetchTimeout.toNanos(), TimeUnit.NANOSECONDS);
      } catch (TimeoutException e) {
        future.cancel(true);
        return HealthComponent.Outcome.down("timeout");
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        future.cancel(true);
        return HealthComponent.Outcome.down("timeout");
      } catch (ExecutionException e) {
        return failed(e.getCause());
      }
      byte[] received = response.body();
      if (response.statusCode() != 200 || received == null) {
        return HealthComponent.Outcome.down("status " + response.statusCode());
      }
      body = received;
    } finally {
      client.shutdownNow();
    }
    Set<String> published = thumbprints(body);
    if (published == null) {
      return HealthComponent.Outcome.down("not a JWKS");
    }
    return published.equals(own)
        ? HealthComponent.Outcome.UP
        : HealthComponent.Outcome.down("keys differ");
  }

  private static HealthComponent.Outcome failed(@Nullable Throwable cause) {
    String type = cause == null ? "unknown" : cause.getClass().getSimpleName();
    if (cause instanceof TooLargeException) {
      return HealthComponent.Outcome.down("too large");
    }
    if (cause instanceof HttpTimeoutException) {
      return HealthComponent.Outcome.down("timeout", type);
    }
    if (cause instanceof SSLException) {
      return HealthComponent.Outcome.down("tls failed", type);
    }
    return HealthComponent.Outcome.down("connection failed", type);
  }

  /**
   * The thumbprints of the keys of a JWKS.
   *
   * @param body the JWKS text
   * @return the thumbprints, or null when it is not a JWKS
   */
  static @Nullable Set<String> thumbprints(byte[] body) {
    Validation<JsonValue> tree = OffJson.parse(body);
    if (!tree.isValid()
        || !(tree.value() instanceof JsonObject root)
        || !(root.members().get("keys") instanceof JsonArray keys)) {
      return null;
    }
    Set<String> result = new HashSet<>();
    int position = 0;
    for (JsonValue element : keys.elements()) {
      position++;
      if (!(element instanceof JsonObject key)) {
        return null;
      }
      if (key.members().get("kty") instanceof JsonString kty
          && kty.value().equals("EC")
          && key.members().get("crv") instanceof JsonString crv
          && crv.value().equals("P-256")
          && key.members().get("x") instanceof JsonString x
          && key.members().get("y") instanceof JsonString y) {
        result.add(Jwk.thumbprint(x.value(), y.value()));
      } else {
        // a key of another kind can never match one of the server's own keys
        result.add("other key " + position);
      }
    }
    return result;
  }

  private static SSLContext sslContext(@Nullable Path caFile)
      throws IOException, GeneralSecurityException {
    if (caFile == null) {
      return SSLContext.getDefault();
    }
    Collection<? extends Certificate> extra;
    try (InputStream in = Files.newInputStream(caFile)) {
      extra = CertificateFactory.getInstance("X.509").generateCertificates(in);
    }
    if (extra.isEmpty()) {
      throw new GeneralSecurityException("no certificate");
    }
    KeyStore trusted = KeyStore.getInstance(KeyStore.getDefaultType());
    trusted.load(null, null);
    int index = 0;
    for (X509Certificate certificate : defaultIssuers()) {
      trusted.setCertificateEntry("default-" + index++, certificate);
    }
    for (Certificate certificate : extra) {
      trusted.setCertificateEntry("extra-" + index++, certificate);
    }
    TrustManagerFactory factory =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    factory.init(trusted);
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(null, factory.getTrustManagers(), null);
    return context;
  }

  private static List<X509Certificate> defaultIssuers() throws GeneralSecurityException {
    TrustManagerFactory factory =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    factory.init((KeyStore) null);
    for (TrustManager manager : factory.getTrustManagers()) {
      if (manager instanceof X509TrustManager x509) {
        return List.of(x509.getAcceptedIssuers());
      }
    }
    return List.of();
  }

  /** The body was larger than allowed. */
  static final class TooLargeException extends IOException {
    private static final long serialVersionUID = 1L;

    TooLargeException() {
      super("the body is too large");
    }
  }

  /** Collects a body up to a limit and cancels the download beyond it. */
  static final class LimitedBody implements HttpResponse.BodySubscriber<byte @Nullable []> {

    private final int limit;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final CompletableFuture<byte @Nullable []> result = new CompletableFuture<>();
    private Flow.@Nullable Subscription subscription;

    LimitedBody(int limit) {
      this.limit = limit;
    }

    @Override
    public CompletionStage<byte @Nullable []> getBody() {
      return result;
    }

    @Override
    public void onSubscribe(Flow.Subscription newSubscription) {
      subscription = newSubscription;
      newSubscription.request(Long.MAX_VALUE);
    }

    @Override
    public void onNext(List<ByteBuffer> items) {
      if (result.isDone()) {
        return;
      }
      for (ByteBuffer item : items) {
        if (out.size() + item.remaining() > limit) {
          Flow.Subscription current = subscription;
          if (current != null) {
            current.cancel();
          }
          result.completeExceptionally(new TooLargeException());
          return;
        }
        byte[] bytes = new byte[item.remaining()];
        item.get(bytes);
        out.writeBytes(bytes);
      }
    }

    @Override
    public void onError(Throwable throwable) {
      result.completeExceptionally(throwable);
    }

    @Override
    public void onComplete() {
      result.complete(out.toByteArray());
    }
  }
}
