package org.openfitnessframework.off.deploy.token;

import io.javalin.Javalin;
import io.javalin.http.Context;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.token.internal.HealthChecks;
import org.openfitnessframework.off.deploy.token.internal.HealthComponent;
import org.openfitnessframework.off.deploy.token.internal.HealthToken;
import org.openfitnessframework.off.deploy.token.internal.JwksPublishedProbe;
import org.openfitnessframework.off.deploy.token.internal.TokenMetrics;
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
 *       so that a rotation needs no restart; 503 problem details without a valid key file;
 *   <li>{@code POST /token}: the OAuth 2.0 client-credentials grant (RFC 6749) for one audience;
 *       every other method on {@code /token} answers 405.
 * </ul>
 *
 * <p>Every response carries {@code X-Request-Id}: the request's own if it is 1 to 128 characters of
 * {@code [A-Za-z0-9._-]}, otherwise a new one.
 */
public final class TokenServer implements AutoCloseable {

  /** Path of the public JWKS. */
  public static final String JWKS_PATH = "/.well-known/jwks.json";

  /** Path of the token endpoint. */
  public static final String TOKEN_PATH = "/token";

  /** The largest request body {@code POST /token} reads. */
  public static final int MAX_TOKEN_BODY = 8 * 1024;

  /** The error of the {@code accounts} component when accounts and hashes differ. */
  public static final String ACCOUNTS_DIFFER = "accounts and secrets differ";

  private static final String REQUEST_ID_HEADER = "X-Request-Id";
  private static final String REQUEST_ID = "requestId";
  private static final Pattern REQUEST_ID_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,128}");
  private static final String FORM = "application/x-www-form-urlencoded";
  // Platform threads for Jetty's selector, acceptor and housekeeping; requests run on virtual
  // threads
  private static final int MAX_PLATFORM_THREADS = 16;
  private static final int MIN_PLATFORM_THREADS = 2;
  // Tokens minted per audience and requests sent at start (warmUp, warmUpHttp)
  private static final int WARM_UP_ROUNDS = 200;
  private static final Duration WARM_UP_TIMEOUT = Duration.ofSeconds(10);
  private static final String INVALID_CLIENT =
      "{\"error\":\"invalid_client\",\"error_description\":\"Client authentication failed.\"}";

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
  private static final String TOKEN_UNAVAILABLE =
      "{\"type\":\"about:blank\",\"title\":\"Service Unavailable\",\"status\":503,"
          + "\"detail\":\"The accounts, client secrets or signing keys cannot be loaded.\"}";
  private static final String METHOD_NOT_ALLOWED =
      "{\"type\":\"about:blank\",\"title\":\"Method Not Allowed\",\"status\":405,"
          + "\"detail\":\"Use POST.\"}";

  private final TokenSettings tokens;
  private final HealthSettings health;
  private final HealthToken token;
  private final Clock clock;
  private final TokenFiles.Cached<SigningKeys> keys;
  private final TokenFiles.Cached<Accounts> accounts;
  private final TokenFiles.Cached<ClientSecrets> secrets;
  private final AtomicReference<SigningKeys.@Nullable Key> lastKey = new AtomicReference<>();
  private final HealthChecks checks;
  private final Javalin app;
  private final TokenMetrics metrics;

  private TokenServer(
      TokenServerSettings settings,
      TokenSettings tokens,
      HealthSettings health,
      HealthToken token,
      @Nullable List<HealthComponent> components,
      Clock clock) {
    this.tokens = tokens;
    this.health = health;
    this.token = token;
    this.clock = clock;
    this.keys = new TokenFiles.Cached<>(settings.keysFile(), "signing-key", SigningKeys::parse);
    this.accounts = new TokenFiles.Cached<>(settings.accountsFile(), "accounts", Accounts::parse);
    this.secrets =
        new TokenFiles.Cached<>(
            settings.clientSecretsFile(), "client-secrets", ClientSecrets::parse);
    this.checks = new HealthChecks(components == null ? components() : components);
    this.metrics = new TokenMetrics(health.version(), health.commit());
    this.app =
        Javalin.create(config -> {
          config.startup.showJavalinBanner = false;
          config.startup.showOldJavalinVersionWarning = false;
          config.concurrency.useVirtualThreads = true;
          config.jetty.threadPool = threadPool();
          config.routes.before(TokenServer::requestId);
          config.routes.after(ctx -> {
            // the start-up warm-up (warmUpHttp) is not a client's request
            if (!"warm-up".equals(ctx.header(REQUEST_ID_HEADER))) {
              metrics.request(ctx.path(), ctx.method().name(), ctx.statusCode());
            }
          });
          config.routes.get("/livez", ctx -> ctx.contentType(TEXT).result("ok"));
          config.routes.get("/readyz", this::readyz);
          config.routes.get("/health", this::health);
          config.routes.get(JWKS_PATH, this::jwks);
          config.routes.post(TOKEN_PATH, this::token);
          config.routes.get(TOKEN_PATH, TokenServer::methodNotAllowed);
          config.routes.put(TOKEN_PATH, TokenServer::methodNotAllowed);
          config.routes.patch(TOKEN_PATH, TokenServer::methodNotAllowed);
          config.routes.delete(TOKEN_PATH, TokenServer::methodNotAllowed);
        });
  }

  /**
   * Starts the server on all interfaces.
   *
   * @param settings port and files
   * @param tokens issuer, audiences and the stack's organisation
   * @param health the health settings
   * @return the running server
   * @throws SettingsException if the health token file is named but cannot be read or is empty
   */
  public static TokenServer start(
      TokenServerSettings settings, TokenSettings tokens, HealthSettings health)
      throws SettingsException {
    return start(settings, tokens, health, MetricsSettings.off());
  }

  /**
   * Starts the server on all interfaces, and its management port when metrics are on.
   *
   * @param settings port and files
   * @param tokens issuer, audiences and the stack's organisation
   * @param health the health settings
   * @param metricsSettings whether and where {@code /metrics} is served
   * @return the running server
   * @throws SettingsException if the health token file is named but cannot be read or is empty, or
   *     the management port cannot be opened
   */
  public static TokenServer start(
      TokenServerSettings settings,
      TokenSettings tokens,
      HealthSettings health,
      MetricsSettings metricsSettings)
      throws SettingsException {
    TokenServer server = start(settings, tokens, health, null, Clock.systemUTC(), WARM_UP_ROUNDS);
    server.serveMetrics(metricsSettings);
    server.warmUpHttp(WARM_UP_ROUNDS);
    return server;
  }

  /**
   * Opens the management port when metrics are on.
   *
   * @param metricsSettings the settings
   * @throws SettingsException if the port cannot be opened; the server is stopped then
   */
  void serveMetrics(MetricsSettings metricsSettings) throws SettingsException {
    if (!metricsSettings.enabled()) {
      return;
    }
    try {
      metrics.serve(metricsSettings.port());
    } catch (IOException e) {
      close();
      throw new SettingsException(
          "METRICS_PORT_IN_USE",
          "the management port "
              + metricsSettings.port()
              + " cannot be opened ("
              + e.getClass().getSimpleName()
              + "). Set another "
              + MetricsSettings.PORT_VARIABLE);
    }
    LOG.info("metrics on management port {}", metrics.port());
  }

  /**
   * The management port.
   *
   * @return the port, or -1 when metrics are off
   */
  public int metricsPort() {
    return metrics.port();
  }

  /**
   * Sends requests to the server's own {@code POST /token} over the loopback interface, so that
   * Jetty's and Javalin's request path is compiled before the first clients arrive. The requests
   * name an unsupported grant type: they pass the whole HTTP path up to the grant check and leave
   * no log line and no token. A failure only costs the warm-up, so it is logged and ignored.
   *
   * @param rounds how many requests to send
   */
  void warmUpHttp(int rounds) {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port() + TOKEN_PATH))
            .version(HttpClient.Version.HTTP_1_1)
            .timeout(WARM_UP_TIMEOUT)
            .header("Content-Type", FORM)
            .header(REQUEST_ID_HEADER, "warm-up")
            .POST(HttpRequest.BodyPublishers.ofString("grant_type=warm-up&audience=ofe"))
            .build();
    try (HttpClient client = HttpClient.newHttpClient()) {
      for (int i = 0; i < rounds; i++) {
        client.send(request, HttpResponse.BodyHandlers.discarding());
      }
    } catch (IOException e) {
      LOG.warn("warm-up of the token endpoint failed: {}", e.toString());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * Runs the work of {@code POST /token} (form parsing, secret hashing, minting and signing) a
   * number of times with a throw-away key and account, so that the JIT compiler has compiled it
   * before the first clients arrive. Under the CPU limit of docs/operations.md (0.5 vCPU) compiling
   * during a burst of first requests otherwise costs more CPU time than answering them (PROJ-4,
   * AC-24). The tokens are thrown away; the key exists only in memory and is never published.
   *
   * @param tokens issuer, audiences and the stack's organisation
   * @param rounds how many tokens to mint per audience
   */
  static void warmUp(TokenSettings tokens, int rounds) {
    Instant now = Instant.now();
    SigningKeys.Key key = SigningKeys.first(now, new SecureRandom()).signingKey(now);
    Account account = new Account("warm-up", null, List.of(Role.values()), "Warm-up", false);
    ClientSecrets none;
    try {
      none = ClientSecrets.parse(ClientSecrets.EMPTY.getBytes(StandardCharsets.UTF_8), "warm-up");
    } catch (TokenFileException e) {
      throw new IllegalStateException(e);
    }
    byte[] body =
        "grant_type=client_credentials&client_id=warm-up&client_secret=x&audience=ofe"
            .getBytes(StandardCharsets.UTF_8);
    for (int i = 0; i < rounds; i++) {
      form(body);
      none.matches(account.id(), "warm-up-secret-" + i);
      for (Audience audience : Audience.values()) {
        Tokens.mint(account, audience, tokens, key, now, Tokens.CLIENT_TOKEN_LIFETIME);
      }
    }
  }

  /**
   * Starts the server with other health components or another clock, for tests.
   *
   * @param settings port and files
   * @param tokens issuer, audiences and the stack's organisation
   * @param health the health settings
   * @param components the health components, or null for the real ones
   * @param clock the clock
   * @return the running server
   * @throws SettingsException if the health token file is named but cannot be read or is empty
   */
  static TokenServer start(
      TokenServerSettings settings,
      TokenSettings tokens,
      HealthSettings health,
      @Nullable List<HealthComponent> components,
      Clock clock)
      throws SettingsException {
    return start(settings, tokens, health, components, clock, 0);
  }

  private static TokenServer start(
      TokenServerSettings settings,
      TokenSettings tokens,
      HealthSettings health,
      @Nullable List<HealthComponent> components,
      Clock clock,
      int warmUpRounds)
      throws SettingsException {
    HealthToken token = readToken(health.tokenFile());
    // Before the server listens: the first clients meet compiled minting and signing code
    warmUp(tokens, warmUpRounds);
    TokenServer server = new TokenServer(settings, tokens, health, token, components, clock);
    server.app.start(settings.port());
    LOG.info(
        "token server {} ({}) listening on port {} (keys {}, accounts {}, client secrets {},"
            + " issuer {})",
        health.version(),
        health.commit(),
        server.port(),
        settings.keysFile(),
        settings.accountsFile(),
        settings.clientSecretsFile(),
        tokens.issuer());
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

  private List<HealthComponent> components() {
    return List.of(
        new HealthComponent(
            "signing-key",
            true,
            () -> {
              try {
                keys.get();
                return HealthComponent.Outcome.UP;
              } catch (TokenFileException e) {
                return HealthComponent.Outcome.down("key not loadable", e.getMessage());
              }
            }),
        new HealthComponent("accounts", true, this::accountsOutcome),
        new HealthComponent(
            "jwks-published",
            false,
            new JwksPublishedProbe(
                health.publicJwksUrl(),
                health.caFile(),
                () -> {
                  try {
                    return keys.get().thumbprints();
                  } catch (TokenFileException e) {
                    return null;
                  }
                })));
  }

  private HealthComponent.Outcome accountsOutcome() {
    List<String> differ;
    try {
      differ = secrets.get().differences(accounts.get());
    } catch (TokenFileException e) {
      return HealthComponent.Outcome.down("accounts not loadable", e.getMessage());
    }
    if (!differ.isEmpty()) {
      return HealthComponent.Outcome.down(
          ACCOUNTS_DIFFER,
          "active accounts and client-secret hashes differ for: " + String.join(", ", differ));
    }
    return HealthComponent.Outcome.UP;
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
      ctx.contentType("application/json").result(keys.get().jwks());
    } catch (TokenFileException e) {
      LOG.warn("JWKS not available: {}", e.getMessage());
      ctx.status(503).contentType(PROBLEM).result(UNAVAILABLE);
    }
  }

  /**
   * Jetty's selector and acceptor run on platform threads, the requests on virtual threads. With an
   * all-virtual pool the selector blocks in epoll on a virtual thread, which pins its carrier; with
   * one CPU (the limit of 0.5 vCPU gives the JVM one) the server then stops answering.
   */
  private static QueuedThreadPool threadPool() {
    QueuedThreadPool pool = new QueuedThreadPool(MAX_PLATFORM_THREADS, MIN_PLATFORM_THREADS);
    pool.setName("token-server");
    pool.setVirtualThreadsExecutor(Executors.newVirtualThreadPerTaskExecutor());
    return pool;
  }

  private static void requestId(Context ctx) {
    String given = ctx.header(REQUEST_ID_HEADER);
    String id =
        given != null && REQUEST_ID_PATTERN.matcher(given).matches()
            ? given
            : UUID.randomUUID().toString();
    ctx.attribute(REQUEST_ID, id);
    ctx.header(REQUEST_ID_HEADER, id);
  }

  private static String requestIdOf(Context ctx) {
    String id = ctx.attribute(REQUEST_ID);
    return id == null ? "-" : id;
  }

  private static void methodNotAllowed(Context ctx) {
    ctx.header("Allow", "POST");
    ctx.status(405).contentType(PROBLEM).result(METHOD_NOT_ALLOWED);
  }

  private static void oauthError(Context ctx, int status, String error, String description) {
    ctx.status(status)
        .contentType("application/json")
        .result(JSON.writeValueAsString(Map.of("error", error, "error_description", description)));
  }

  private static void invalidClient(Context ctx) {
    ctx.header("WWW-Authenticate", "Basic");
    ctx.status(401).contentType("application/json").result(INVALID_CLIENT);
  }

  /** Client id and secret from HTTP Basic (RFC 6749, section 2.3.1). */
  private record Credentials(String id, String secret) {}

  private static Optional<Credentials> basic(String header) {
    if (!header.regionMatches(true, 0, "Basic ", 0, 6)) {
      return Optional.empty();
    }
    try {
      String decoded =
          new String(
              Base64.getDecoder().decode(header.substring(6).strip()), StandardCharsets.UTF_8);
      int colon = decoded.indexOf(':');
      if (colon < 0) {
        return Optional.empty();
      }
      return Optional.of(
          new Credentials(
              URLDecoder.decode(decoded.substring(0, colon), StandardCharsets.UTF_8),
              URLDecoder.decode(decoded.substring(colon + 1), StandardCharsets.UTF_8)));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  /** The parameters of a form body; null if one is repeated or not decodable. */
  private static @Nullable Map<String, String> form(byte[] body) {
    Map<String, String> params = new LinkedHashMap<>();
    String text = new String(body, StandardCharsets.UTF_8);
    for (String pair : text.split("&", -1)) {
      if (pair.isEmpty()) {
        continue;
      }
      int equals = pair.indexOf('=');
      try {
        String name =
            URLDecoder.decode(
                equals < 0 ? pair : pair.substring(0, equals), StandardCharsets.UTF_8);
        String value =
            equals < 0 ? "" : URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8);
        if (params.put(name, value) != null) {
          return null;
        }
      } catch (IllegalArgumentException e) {
        return null;
      }
    }
    return params;
  }

  /** A client id as it may appear in the log: only text of the form of an id. */
  private static String loggable(String clientId) {
    return Account.validId(clientId) ? clientId : "(not a valid client id)";
  }

  private void token(Context ctx) throws IOException {
    ctx.header("Cache-Control", "no-store");
    ctx.header("Pragma", "no-cache");
    String requestId = requestIdOf(ctx);
    if (ctx.req().getContentLengthLong() > MAX_TOKEN_BODY) {
      oauthError(ctx, 413, "invalid_request", "The request body is larger than 8 KiB.");
      return;
    }
    String type = ctx.req().getContentType();
    String mediaType = type == null ? "" : type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
    if (!mediaType.equals(FORM)) {
      oauthError(ctx, 400, "invalid_request", "The body must be " + FORM + ".");
      return;
    }
    byte[] body = ctx.req().getInputStream().readNBytes(MAX_TOKEN_BODY + 1);
    if (body.length > MAX_TOKEN_BODY) {
      oauthError(ctx, 413, "invalid_request", "The request body is larger than 8 KiB.");
      return;
    }
    Map<String, String> params = form(body);
    if (params == null) {
      oauthError(ctx, 400, "invalid_request", "A parameter is repeated or not form-urlencoded.");
      return;
    }
    String authorization = ctx.header("Authorization");
    Credentials credentials = null;
    if (authorization != null) {
      Optional<Credentials> fromHeader = basic(authorization);
      if (fromHeader.isEmpty()) {
        LOG.info(
            "event=client_refused client_id=- request_id={} reason=authorization_header",
            requestId);
        metrics.refused("authorization_header");
        invalidClient(ctx);
        return;
      }
      credentials = fromHeader.get();
      String bodyId = params.get("client_id");
      if (bodyId != null && !bodyId.equals(credentials.id())) {
        oauthError(ctx, 400, "invalid_request", "client_id differs from the client of HTTP Basic.");
        return;
      }
      if (params.containsKey("client_secret")) {
        oauthError(
            ctx,
            400,
            "invalid_request",
            "Send the client secret either with HTTP Basic or in the body, not both.");
        return;
      }
    }
    String grantType = params.get("grant_type");
    if (!"client_credentials".equals(grantType)) {
      oauthError(ctx, 400, "unsupported_grant_type", "grant_type must be client_credentials.");
      return;
    }
    String audienceName = params.get("audience");
    Optional<Audience> audience =
        audienceName == null ? Optional.empty() : Audience.fromId(audienceName);
    if (audience.isEmpty()) {
      oauthError(ctx, 400, "invalid_request", "audience must be one of ofe, ofc, ova.");
      return;
    }
    if (credentials == null) {
      String id = params.get("client_id");
      String secret = params.get("client_secret");
      if (id == null || secret == null) {
        LOG.info(
            "event=client_refused client_id={} request_id={} reason=no_credentials",
            id == null ? "-" : loggable(id),
            requestId);
        metrics.refused("no_credentials");
        invalidClient(ctx);
        return;
      }
      credentials = new Credentials(id, secret);
    }
    Accounts accountsNow;
    ClientSecrets secretsNow;
    SigningKeys keysNow;
    try {
      accountsNow = accounts.get();
      secretsNow = secrets.get();
      keysNow = keys.get();
    } catch (TokenFileException e) {
      LOG.warn("event=token_unavailable request_id={} problem={}", requestId, e.getMessage());
      ctx.status(503).contentType(PROBLEM).result(TOKEN_UNAVAILABLE);
      return;
    }
    boolean secretMatches = secretsNow.matches(credentials.id(), credentials.secret());
    Optional<Account> account = accountsNow.find(credentials.id());
    String refusal =
        account.isEmpty()
            ? "unknown_client"
            : account.get().removed() ? "removed_client" : secretMatches ? null : "wrong_secret";
    if (refusal != null) {
      LOG.info(
          "event=client_refused client_id={} request_id={} reason={}",
          loggable(credentials.id()),
          requestId,
          refusal);
      metrics.refused(refusal);
      invalidClient(ctx);
      return;
    }
    Account client = account.get();
    if (client.rolesFor(audience.get()).isEmpty()) {
      oauthError(
          ctx,
          400,
          "invalid_scope",
          "The client has no role for the audience " + audience.get().id() + ".");
      return;
    }
    Instant now = clock.instant();
    SigningKeys.Key key = signingKey(keysNow, now);
    String jwt =
        Tokens.mint(client, audience.get(), tokens, key, now, Tokens.CLIENT_TOKEN_LIFETIME);
    LOG.info(
        "event=token_issued client_id={} audience={} kid={} request_id={}",
        client.id(),
        audience.get().id(),
        key.kid(),
        requestId);
    metrics.issued(audience.get().id());
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("access_token", jwt);
    response.put("token_type", "Bearer");
    response.put("expires_in", Tokens.CLIENT_TOKEN_LIFETIME.toSeconds());
    ctx.status(200).contentType("application/json").result(JSON.writeValueAsString(response));
  }

  /**
   * The key to sign with: the one the clock picks, unless the key used last signs from a later time
   * and is still in the file (the clock went back): then that one, so the server never falls back
   * to an older key.
   */
  SigningKeys.Key signingKey(SigningKeys keysNow, Instant now) {
    SigningKeys.Key pick = keysNow.signingKey(now);
    SigningKeys.Key last = lastKey.get();
    if (last != null) {
      Optional<SigningKeys.Key> still = keysNow.key(last.kid());
      if (still.isPresent() && still.get().signsFrom().isAfter(pick.signsFrom())) {
        pick = still.get();
      }
    }
    lastKey.set(pick);
    return pick;
  }

  /** Stops the server. */
  @Override
  public void close() {
    app.stop();
    checks.close();
    metrics.close();
  }
}
