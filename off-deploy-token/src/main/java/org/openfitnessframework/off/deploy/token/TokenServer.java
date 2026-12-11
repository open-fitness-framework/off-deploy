package org.openfitnessframework.off.deploy.token;

import io.javalin.Javalin;
import io.javalin.http.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.token.internal.HealthChecks;
import org.openfitnessframework.off.deploy.token.internal.HealthComponent;
import org.openfitnessframework.off.deploy.token.internal.HealthToken;
import org.openfitnessframework.off.deploy.token.internal.JwksPublishedProbe;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * The token server's HTTP endpoints.
 *
 * <ul>
 *   <li>{@code GET /livez}: 200 while the process runs;
 *   <li>{@code GET /readyz}: 200 when the critical components ({@code signing-key}, {@code
 *       accounts}) are up, otherwise 503; the body never carries details;
 *   <li>{@code GET /health}: with {@code Authorization: Bearer <token from HEALTH_TOKEN_FILE>} the
 *       state of every component as JSON, 503 when a critical one is down; otherwise 401 without
 *       details;
 *   <li>{@code GET /.well-known/jwks.json}: the public keys, read from the key file on each request
 *       so that a rotation needs no restart; 503 problem details without a valid key file.
 * </ul>
 */
public final class TokenServer implements AutoCloseable {

  /** Path of the public JWKS. */
  public static final String JWKS_PATH = "/.well-known/jwks.json";

  /** The components of {@code /health}, in the order of {@code health.components}. */
  public static final List<String> COMPONENTS =
      List.of("signing-key", "accounts", "jwks-published");

  private static final Logger LOG = LoggerFactory.getLogger(TokenServer.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TEXT = "text/plain; charset=utf-8";
  private static final String PROBLEM = "application/problem+json";
  private static final String UNAVAILABLE =
      "{\"type\":\"about:blank\",\"title\":\"Service Unavailable\",\"status\":503,"
          + "\"detail\":\"The signing keys are not available.\"}";
  private static final String UNAUTHORIZED =
      "{\"type\":\"about:blank\",\"title\":\"Unauthorized\",\"status\":401}";

  private final TokenServerSettings settings;
  private final HealthSettings health;
  private final HealthToken token;
  private final HealthChecks checks;
  private final Javalin app;

  private TokenServer(
      TokenServerSettings settings,
      HealthSettings health,
      HealthToken token,
      List<HealthComponent> components) {
    this.settings = settings;
    this.health = health;
    this.token = token;
    this.checks = new HealthChecks(components);
    this.app =
        Javalin.create(config -> {
          config.startup.showJavalinBanner = false;
          config.startup.showOldJavalinVersionWarning = false;
          config.concurrency.useVirtualThreads = true;
          config.routes.get("/livez", ctx -> ctx.contentType(TEXT).result("ok"));
          config.routes.get("/readyz", this::readyz);
          config.routes.get("/health", this::health);
          config.routes.get(JWKS_PATH, this::jwks);
        });
  }

  /**
   * Starts the server on all interfaces.
   *
   * @param settings port and files
   * @param health the health settings
   * @return the running server
   * @throws SettingsException if the health token file is named but cannot be read or is empty
   */
  public static TokenServer start(TokenServerSettings settings, HealthSettings health)
      throws SettingsException {
    return start(settings, health, components(settings, health));
  }

  /**
   * Starts the server with other health components, for tests.
   *
   * @param settings port and files
   * @param health the health settings
   * @param components the health components
   * @return the running server
   * @throws SettingsException if the health token file is named but cannot be read or is empty
   */
  static TokenServer start(
      TokenServerSettings settings, HealthSettings health, List<HealthComponent> components)
      throws SettingsException {
    HealthToken token = readToken(health.tokenFile());
    TokenServer server = new TokenServer(settings, health, token, components);
    server.app.start(settings.port());
    LOG.info(
        "token server {} ({}) listening on port {} (keys {}, accounts {})",
        health.version(),
        health.commit(),
        server.port(),
        settings.keysFile(),
        settings.accountsFile());
    if (health.tokenFile() == null) {
      LOG.warn(
          "{} is not set: /health answers 401 to every request",
          HealthSettings.TOKEN_FILE_VARIABLE);
    }
    if (health.publicJwksUrl() == null) {
      LOG.warn(
          "{} is not set: the health component jwks-published is down",
          HealthSettings.PUBLIC_JWKS_URL_VARIABLE);
    }
    return server;
  }

  static List<HealthComponent> components(TokenServerSettings settings, HealthSettings health) {
    return List.of(
        new HealthComponent(
            "signing-key",
            true,
            () -> {
              try {
                SigningKeys.read(settings.keysFile());
                return HealthComponent.Outcome.UP;
              } catch (TokenFileException e) {
                return HealthComponent.Outcome.down("key not loadable", e.getMessage());
              }
            }),
        new HealthComponent(
            "accounts",
            true,
            () -> {
              try {
                Accounts.check(settings.accountsFile());
                return HealthComponent.Outcome.UP;
              } catch (TokenFileException e) {
                return HealthComponent.Outcome.down("accounts not loadable", e.getMessage());
              }
            }),
        new HealthComponent(
            "jwks-published",
            false,
            new JwksPublishedProbe(
                health.publicJwksUrl(),
                health.caFile(),
                () -> {
                  try {
                    return SigningKeys.read(settings.keysFile()).thumbprints();
                  } catch (TokenFileException e) {
                    return null;
                  }
                })));
  }

  private static HealthToken readToken(@Nullable Path file) throws SettingsException {
    if (file == null) {
      return HealthToken.none();
    }
    String text;
    try {
      text = Files.readString(file, StandardCharsets.UTF_8).strip();
    } catch (IOException | RuntimeException e) {
      throw new SettingsException(
          "HEALTH_TOKEN_FILE_INVALID",
          "the health token file "
              + file
              + " named by "
              + HealthSettings.TOKEN_FILE_VARIABLE
              + " cannot be read. Check the path and its access rights, or remove the setting");
    }
    if (text.isEmpty()) {
      throw new SettingsException(
          "HEALTH_TOKEN_FILE_INVALID",
          "the health token file "
              + file
              + " named by "
              + HealthSettings.TOKEN_FILE_VARIABLE
              + " is empty. Put the token into it, or remove the setting");
    }
    return HealthToken.of(text);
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
   * Whether every critical component is up: the signing keys and the accounts file.
   *
   * @return true when ready
   */
  public boolean ready() {
    return !checks.run(true).status().equals("down");
  }

  private void readyz(Context ctx) {
    boolean ready = ready();
    ctx.header("Cache-Control", "no-store");
    ctx.status(ready ? 200 : 503).contentType(TEXT).result(ready ? "ready" : "not ready");
  }

  private void health(Context ctx) throws Exception {
    ctx.header("Cache-Control", "no-store");
    if (!token.accepts(ctx.header("Authorization"))) {
      ctx.header("WWW-Authenticate", "Bearer");
      ctx.status(401).contentType(PROBLEM).result(UNAUTHORIZED);
      return;
    }
    HealthChecks.Report report = checks.run(false);
    Map<String, Object> checksJson = new LinkedHashMap<>();
    report
        .checks()
        .forEach((name, check) -> {
          Map<String, Object> entry = new LinkedHashMap<>();
          entry.put("status", check.up() ? "up" : "down");
          entry.put("critical", check.critical());
          String error = check.error();
          if (check.up() || error == null) {
            entry.put("latencyMs", check.latencyMs());
          } else {
            entry.put("error", error);
          }
          checksJson.put(name, entry);
        });
    Map<String, Object> body = new LinkedHashMap<>();
    String status = report.status();
    body.put("status", status);
    body.put("version", health.version());
    body.put("commit", health.commit());
    body.put("checks", checksJson);
    ctx.status(status.equals("down") ? 503 : 200)
        .contentType("application/json")
        .result(JSON.writeValueAsString(body));
  }

  private void jwks(Context ctx) {
    try {
      SigningKeys keys = SigningKeys.read(settings.keysFile());
      ctx.contentType("application/json").result(keys.jwks());
    } catch (TokenFileException e) {
      LOG.warn("JWKS not available: {}", e.getMessage());
      ctx.status(503).contentType(PROBLEM).result(UNAVAILABLE);
    }
  }

  /** Stops the server. */
  @Override
  public void close() {
    app.stop();
    checks.close();
  }
}
