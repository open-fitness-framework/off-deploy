package org.openfitnessframework.off.deploy.token;

import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps a token file fresh: gets a token from the token server's {@code POST /token} with the
 * client-credentials grant every {@link #INTERVAL}, and writes it through a temporary file renamed
 * into place (mode {@code 0600}). After a failed attempt the last file stays and the next attempt
 * follows after {@link #RETRY}. The token and the client secret are never logged.
 */
public final class TokenRefresh {

  /** The time between two tokens. */
  public static final Duration INTERVAL = Duration.ofMinutes(5);

  /** The time after a failed attempt. */
  public static final Duration RETRY = Duration.ofSeconds(30);

  private static final Logger LOG = LoggerFactory.getLogger(TokenRefresh.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._~+/=-]{1,8192}");
  private static final Set<PosixFilePermission> PRIVATE =
      PosixFilePermissions.fromString("rw-------");
  private static final Duration TIMEOUT = Duration.ofSeconds(10);

  /** Sends the token request. */
  @FunctionalInterface
  public interface Transport {
    /**
     * Sends a form body to the token endpoint.
     *
     * @param settings where to send it
     * @param form the form body, holding the client secret; never logged
     * @return the HTTP status and body
     * @throws IOException if the token server does not answer
     */
    Response post(TokenRefreshSettings settings, String form) throws IOException;
  }

  /**
   * An answer of the token endpoint.
   *
   * @param status the HTTP status
   * @param body the body
   */
  public record Response(int status, String body) {}

  /** Waits. */
  @FunctionalInterface
  public interface Sleeper {
    /**
     * Waits.
     *
     * @param duration how long
     * @throws InterruptedException when the refresh should stop
     */
    void sleep(Duration duration) throws InterruptedException;
  }

  private final TokenRefreshSettings settings;
  private final Transport transport;
  private final Clock clock;
  private final Sleeper sleeper;

  /**
   * Creates the refresh.
   *
   * @param settings what to refresh
   * @param transport sends the request
   * @param clock the clock
   * @param sleeper waits between attempts
   */
  public TokenRefresh(
      TokenRefreshSettings settings, Transport transport, Clock clock, Sleeper sleeper) {
    this.settings = settings;
    this.transport = transport;
    this.clock = clock;
    this.sleeper = sleeper;
  }

  /**
   * Sends the request with the JDK's HTTP client, without redirects.
   *
   * @return the transport
   */
  public static Transport http() {
    return (settings, form) -> {
      try (HttpClient client =
          HttpClient.newBuilder()
              .followRedirects(HttpClient.Redirect.NEVER)
              .connectTimeout(TIMEOUT)
              .build()) {
        HttpRequest request =
            HttpRequest.newBuilder(settings.tokenUrl())
                .timeout(TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response =
            client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Response(response.statusCode(), response.body());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted", e);
      }
    };
  }

  /**
   * Refreshes until the sleeper is interrupted: one attempt at once, then every {@link #INTERVAL}
   * after a token was written, or every {@link #RETRY} after a failure.
   */
  public void run() {
    LOG.info(
        "event=token_refresh_started client={} audience={} intervalSeconds={} retrySeconds={}",
        settings.clientId(),
        settings.audience().id(),
        INTERVAL.toSeconds(),
        RETRY.toSeconds());
    while (true) {
      Instant attempted = clock.instant();
      Duration wait = attempt() ? INTERVAL : RETRY;
      Duration left = Duration.between(clock.instant(), attempted.plus(wait));
      try {
        sleeper.sleep(left.isNegative() ? Duration.ZERO : left);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        LOG.info("event=token_refresh_stopped");
        return;
      }
    }
  }

  /**
   * One attempt: gets a token and writes the file.
   *
   * @return whether a new token was written; on false the file is unchanged
   */
  public boolean attempt() {
    String secret;
    try {
      secret = Files.readString(settings.clientSecretFile(), StandardCharsets.UTF_8).strip();
    } catch (IOException e) {
      return failed("client secret not readable");
    }
    if (secret.isEmpty()) {
      return failed("client secret empty");
    }
    String form =
        "grant_type=client_credentials&audience="
            + settings.audience().id()
            + "&client_id="
            + encode(settings.clientId())
            + "&client_secret="
            + encode(secret);
    Response response;
    try {
      response = transport.post(settings, form);
    } catch (HttpTimeoutException e) {
      return failed("timeout");
    } catch (IOException e) {
      return failed("connection failed");
    }
    if (response.status() != 200) {
      return failed("status " + response.status());
    }
    String token;
    try {
      JsonNode body = JSON.readTree(response.body());
      token = body.path("access_token").asString("");
    } catch (JacksonException e) {
      return failed("not a token response");
    }
    if (!TOKEN.matcher(token).matches()) {
      return failed("not a token response");
    }
    try {
      write(token);
    } catch (IOException e) {
      return failed("token file not writable");
    }
    LOG.info(
        "event=token_refreshed client={} audience={} nextInSeconds={}",
        settings.clientId(),
        settings.audience().id(),
        INTERVAL.toSeconds());
    return true;
  }

  private boolean failed(String reason) {
    LOG.warn(
        "event=token_refresh_failed client={} audience={} reason={} retryInSeconds={}",
        settings.clientId(),
        settings.audience().id(),
        reason,
        RETRY.toSeconds());
    return false;
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private void write(String token) throws IOException {
    Path target = settings.tokenFile().toAbsolutePath();
    Path folder = target.getParent();
    if (folder == null) {
      throw new IOException("no folder");
    }
    Path temp =
        Files.createTempFile(
            folder,
            "." + target.getFileName() + "-",
            ".tmp",
            PosixFilePermissions.asFileAttribute(PRIVATE));
    try {
      Files.writeString(temp, token, StandardCharsets.US_ASCII);
      Files.setPosixFilePermissions(temp, PRIVATE);
      Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temp);
    }
  }
}
