package org.openfitnessframework.off.deploy.token.internal;

import io.prometheus.metrics.core.metrics.Counter;
import io.prometheus.metrics.core.metrics.Info;
import io.prometheus.metrics.exporter.httpserver.HTTPServer;
import io.prometheus.metrics.instrumentation.jvm.JvmMetrics;
import io.prometheus.metrics.model.registry.PrometheusRegistry;
import java.io.IOException;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The token server's metrics. Every label value comes from a fixed set: no client id, {@code sub},
 * organisation or path is a label.
 */
public final class TokenMetrics implements AutoCloseable {

  /** The routes counted by name; every other path is {@code unmatched}. */
  public static final Set<String> ROUTES =
      Set.of("/livez", "/readyz", "/health", "/.well-known/jwks.json", "/token");

  private static final Set<String> METHODS =
      Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");

  private final PrometheusRegistry registry = new PrometheusRegistry();
  private final Counter issued;
  private final Counter refused;
  private final Counter requests;
  private @Nullable HTTPServer server;

  /**
   * Creates the metrics.
   *
   * @param version the build's version
   * @param commit the build's commit
   */
  public TokenMetrics(String version, String commit) {
    issued =
        Counter.builder()
            .name("off_deploy_tokens_issued_total")
            .help("Tokens issued by POST /token")
            .labelNames("audience")
            .register(registry);
    refused =
        Counter.builder()
            .name("off_deploy_clients_refused_total")
            .help("Token requests refused as invalid_client")
            .labelNames("reason")
            .register(registry);
    requests =
        Counter.builder()
            .name("off_deploy_http_requests_total")
            .help("Requests answered on the API port")
            .labelNames("route", "method", "status")
            .register(registry);
    Info build =
        Info.builder()
            .name("off_deploy_build_info")
            .help("The running build")
            .labelNames("version", "commit")
            .register(registry);
    build.setLabelValues(version, commit);
    JvmMetrics.builder().register(registry);
  }

  /**
   * Opens the management port.
   *
   * @param port the port, 0 for a free one
   * @throws IOException if it cannot be opened
   */
  public void serve(int port) throws IOException {
    server = HTTPServer.builder().port(port).registry(registry).buildAndStart();
  }

  /**
   * The management port.
   *
   * @return the port, or -1 when closed
   */
  public int port() {
    HTTPServer running = server;
    return running == null ? -1 : running.getPort();
  }

  /**
   * Counts an issued token.
   *
   * @param audience the audience's id
   */
  public void issued(String audience) {
    issued.labelValues(audience).inc();
  }

  /**
   * Counts a refused client.
   *
   * @param reason a reason from the server's fixed set
   */
  public void refused(String reason) {
    refused.labelValues(reason).inc();
  }

  /**
   * Counts an answered request.
   *
   * @param path the request's path
   * @param method the request's method
   * @param status the answer's status
   */
  public void request(String path, String method, int status) {
    requests
        .labelValues(
            ROUTES.contains(path) ? path : "unmatched",
            METHODS.contains(method) ? method : "OTHER",
            Integer.toString(status))
        .inc();
  }

  @Override
  public void close() {
    HTTPServer running = server;
    if (running != null) {
      running.close();
      server = null;
    }
  }
}
