package org.openfitnessframework.off.deploy.token;

import io.javalin.Javalin;
import io.javalin.http.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The token server's HTTP endpoints.
 *
 * <ul>
 *   <li>{@code GET /livez}: 200 while the process runs;
 *   <li>{@code GET /readyz}: 200 when the signing keys and {@code accounts.yaml} load, otherwise
 *       503; the body never carries details;
 *   <li>{@code GET /.well-known/jwks.json}: the public keys, read from the key file on each request
 *       so that a rotation needs no restart; 503 problem details without a valid key file.
 * </ul>
 */
public final class TokenServer implements AutoCloseable {

  /** Path of the public JWKS. */
  public static final String JWKS_PATH = "/.well-known/jwks.json";

  private static final Logger LOG = LoggerFactory.getLogger(TokenServer.class);
  private static final String TEXT = "text/plain; charset=utf-8";
  private static final String UNAVAILABLE =
      "{\"type\":\"about:blank\",\"title\":\"Service Unavailable\",\"status\":503,"
          + "\"detail\":\"The signing keys are not available.\"}";

  private final TokenServerSettings settings;
  private final Javalin app;

  private TokenServer(TokenServerSettings settings) {
    this.settings = settings;
    this.app =
        Javalin.create(config -> {
          config.startup.showJavalinBanner = false;
          config.startup.showOldJavalinVersionWarning = false;
          config.concurrency.useVirtualThreads = true;
          config.routes.get("/livez", ctx -> ctx.contentType(TEXT).result("ok"));
          config.routes.get("/readyz", this::readyz);
          config.routes.get(JWKS_PATH, this::jwks);
        });
  }

  /**
   * Starts the server on all interfaces.
   *
   * @param settings port and files
   * @return the running server
   */
  public static TokenServer start(TokenServerSettings settings) {
    TokenServer server = new TokenServer(settings);
    server.app.start(settings.port());
    LOG.info(
        "token server listening on port {} (keys {}, accounts {})",
        server.port(),
        settings.keysFile(),
        settings.accountsFile());
    return server;
  }

  /**
   * The port the server listens on.
   *
   * @return the port
   */
  public int port() {
    return app.port();
  }

  /**
   * Whether every critical input loads: the signing keys and the accounts file.
   *
   * @return true when ready
   */
  public boolean ready() {
    try {
      SigningKeys.read(settings.keysFile());
      Accounts.check(settings.accountsFile());
      return true;
    } catch (TokenFileException e) {
      LOG.warn("not ready: {}", e.getMessage());
      return false;
    }
  }

  private void readyz(Context ctx) {
    boolean ready = ready();
    ctx.status(ready ? 200 : 503).contentType(TEXT).result(ready ? "ready" : "not ready");
  }

  private void jwks(Context ctx) {
    try {
      SigningKeys keys = SigningKeys.read(settings.keysFile());
      ctx.contentType("application/json").result(keys.jwks());
    } catch (TokenFileException e) {
      LOG.warn("JWKS not available: {}", e.getMessage());
      ctx.status(503).contentType("application/problem+json").result(UNAVAILABLE);
    }
  }

  /** Stops the server. */
  @Override
  public void close() {
    app.stop();
  }
}
