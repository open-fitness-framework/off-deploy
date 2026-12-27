package org.openfitnessframework.off.deploy.cli.pack;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.openfitnessframework.off.deploy.cli.pack.PackStore.Document;
import org.openfitnessframework.off.deploy.cli.pack.PackStore.Stored;
import org.openfitnessframework.off.deploy.cli.pack.PacksFile.Pack;
import org.openfitnessframework.off.deploy.cli.stack.ServiceProbe;
import org.openfitnessframework.off.deploy.cli.stack.StackTools;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes the definitions and then the listed profiles of packs to the stack's OFC, over its
 * private network. The OFC takes the same bytes again without a change, so publishing twice is
 * harmless.
 */
final class Publisher {

  private static final URI OFC = URI.create("http://ofc:8080/");
  private static final Duration REQUEST = Duration.ofSeconds(30);

  /** How long an OFC that does not answer is asked again. */
  private static final Duration PATIENCE = Duration.ofSeconds(30);

  private static final long RETRY_MILLIS = 2000;
  private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{1,80}");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Makes a token for the OFC. */
  @FunctionalInterface
  interface TokenSource {
    String token() throws PackException;
  }

  private final StackTools tools;
  private final Clock clock;
  private final TokenSource tokens;
  private final Supplier<String> ofeArtifacts;

  /**
   * Creates the publisher.
   *
   * @param ofeArtifacts the state of the OFE's own definitions at the OFC, see {@code
   *     Stack.ofeArtifacts}
   */
  Publisher(StackTools tools, Clock clock, TokenSource tokens, Supplier<String> ofeArtifacts) {
    this.tools = tools;
    this.clock = clock;
    this.tokens = tokens;
    this.ofeArtifacts = ofeArtifacts;
  }

  private record Item(Pack pack, String path, String kind, Document document) {}

  /**
   * Publishes the packs' documents: every definition first, because a profile may use one.
   *
   * @param timeout how long a profile waits for the OFE's own definitions
   */
  void publish(PackStore store, List<Stored> packs, Duration timeout) throws PackException {
    List<Item> items = new ArrayList<>();
    for (Stored stored : packs) {
      for (Document document : store.definitions(stored)) {
        items.add(new Item(stored.pack(), "v1/definitions", "definition", document));
      }
    }
    for (Stored stored : packs) {
      for (Document document : store.profiles(stored)) {
        items.add(new Item(stored.pack(), "v1/profiles", "profile", document));
      }
    }
    if (items.isEmpty()) {
      return;
    }
    Instant deadline = clock.instant().plus(timeout);
    for (Item item : items) {
      publish(item, deadline);
    }
  }

  private void publish(Item item, Instant deadline) throws PackException {
    Instant patience = clock.instant().plus(PATIENCE);
    boolean lastTry = false;
    while (true) {
      int status = 0;
      String code = "";
      try {
        // a token per request: a wait may be longer than its lifetime
        ServiceProbe.Response response =
            tools
                .probe()
                .post(OFC.resolve(item.path()), tokens.token(), item.document().bytes(), REQUEST);
        status = response.status();
        code = code(response);
      } catch (IOException e) {
        // asked again below
      }
      if (status == 200 || status == 201) {
        return;
      }
      if (status == 0 || status == 429 || status >= 500) {
        if (!clock.instant().isBefore(patience)) {
          throw PackException.unreachable(
              "OFC_UNREACHABLE",
              "the stack's OFC does not take the "
                  + item.kind()
                  + "s of "
                  + item.pack()
                  + (status == 0 ? " (it does not answer)" : " (HTTP " + status + ")")
                  + ". See off-deploy logs ofc and run the command again; pack install"
                  + " --no-restart leaves publishing to the next off-deploy up");
        }
      } else if (code.equals("UNRESOLVED_DEFINITION") && !lastTry) {
        // The profile may use a definition the OFE itself publishes after its start (EC-5). If that
        // is done, one more try: it may have been done since the answer.
        String state = ofeArtifacts.get();
        lastTry = !state.equals("pending") || !clock.instant().isBefore(deadline);
      } else {
        throw PackException.failed(
            "PACK_PUBLISH_REFUSED",
            "the stack's OFC refuses the "
                + item.kind()
                + " "
                + item.document().id()
                + " of "
                + item.pack()
                + ": "
                + code
                + ". What was published before stays in the OFC. Remove the pack or ask its"
                + " author");
      }
      sleep();
    }
  }

  private void sleep() throws PackException {
    try {
      tools.sleeper().sleep(RETRY_MILLIS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw PackException.failed("INTERRUPTED", "the command was interrupted while publishing");
    }
  }

  /** The problem's code, or the HTTP status. */
  private static String code(ServiceProbe.Response response) {
    try {
      String code = JSON.readTree(response.body()).path("code").asString("");
      if (CODE.matcher(code).matches()) {
        return code;
      }
    } catch (JacksonException e) {
      // not a problem document
    }
    return "HTTP " + response.status();
  }
}
