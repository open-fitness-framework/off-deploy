package org.openfitnessframework.off.deploy.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jwt.SignedJWT;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.deploy.cli.folder.FakeDocker;
import org.openfitnessframework.off.deploy.cli.folder.FakeOwners;
import org.openfitnessframework.off.deploy.cli.folder.FileOwners;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
import org.openfitnessframework.off.deploy.cli.folder.ProcessRunner;
import org.openfitnessframework.off.deploy.cli.folder.Registry;
import org.openfitnessframework.off.deploy.cli.folder.TestTools;
import org.openfitnessframework.off.deploy.cli.pack.TestGitHub;
import org.openfitnessframework.off.deploy.cli.pack.TestPack;
import org.openfitnessframework.off.deploy.cli.pack.TestSigstore;
import org.openfitnessframework.off.deploy.cli.stack.Commands;
import org.openfitnessframework.off.deploy.cli.stack.ServiceProbe;
import org.openfitnessframework.off.deploy.cli.stack.StackTools;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The pack commands and up, with a stack that behaves like Compose's (what it recreates, what runs)
 * and the real download and verification against a local GitHub.
 */
class PackCommandsTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TestSigstore SIGSTORE = new TestSigstore();
  private static final String DEMO = "open-fitness-framework/demo";
  private static final String DEFINITION = "https://example.org/defs/one/1.0";
  private static final String SECOND = "https://example.org/defs/two/1.0";
  private static final String PROFILE = "https://example.org/profiles/roads";

  @TempDir Path temp;

  private final FakeDocker docker = new FakeDocker();
  private final FakeOwners owners = new FakeOwners();
  private final Map<String, String> environment = new HashMap<>();
  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();
  private final FakeStack stack = new FakeStack();
  private final StackCommandsTest.MutableClock clock = new StackCommandsTest.MutableClock();
  private TestGitHub github;
  private Path folder;

  PackCommandsTest() throws IOException {
    github = new TestGitHub();
    folder = Path.of("unset");
  }

  /** Compose, the services and the OFC. */
  static final class FakeStack implements Commands, ServiceProbe {
    /** The pack variables each running service was created with. */
    final Map<String, String> running = new TreeMap<>();

    /** Every (re)creation of a service, in order. */
    final List<String> created = new ArrayList<>();

    /** Services that restart in a loop, with their log, when a variable has a text. */
    @Nullable String badText;

    String badService = "runner";
    boolean slow;
    boolean broken;
    final Map<String, byte[]> published = new LinkedHashMap<>();
    final Map<String, Response> refusals = new HashMap<>();
    final List<String> tokens = new ArrayList<>();
    final List<String> unresolvedUntilOfeIsDone = new ArrayList<>();
    int ofePublishesAfter;
    boolean ofcSilent;
    boolean psFails;
    final List<String> lines = new ArrayList<>();
    @Nullable Runnable onStop;

    private static final List<String> ALL =
        List.of(
            "proxy", "postgres", "runner", "token-refresh", "ofe", "ofc", "ova", "token-server");

    private String packs(Map<String, String> variables) {
      return String.join(
          "|",
          variables.getOrDefault("OFF_DEPLOY_PACKS_REVISION", ""),
          variables.getOrDefault("OFF_DEPLOY_PLUGIN_ALLOWLIST", ""),
          variables.getOrDefault("OFF_DEPLOY_ARTIFACT_DIRS", ""));
    }

    private boolean bad(String service) {
      String text = badText;
      return broken
          || (text != null
              && service.equals(badService)
              && running.getOrDefault(service, "").contains(text));
    }

    private void start(String service, String packs) {
      if (!packs.equals(running.get(service))) {
        created.add(service);
        running.put(service, packs);
      }
    }

    @Override
    public ProcessRunner.Result run(
        List<String> command, Map<String, String> variables, Duration timeout) {
      String line = String.join(" ", command);
      lines.add(line);
      String packs = packs(variables);
      List<String> pack = List.of("runner", "ofe", "ova");
      if (line.contains(" up --detach --no-deps ")) {
        String services = line.substring(line.indexOf("--no-deps ") + 10);
        for (String service : services.split(" ", -1)) {
          start(service, packs);
        }
      } else if (line.endsWith(" up --detach --remove-orphans")) {
        ALL.forEach(service -> start(service, pack.contains(service) ? packs : ""));
      } else if (line.endsWith(" stop ofe")) {
        if (onStop != null) {
          Runnable action = onStop;
          onStop = null;
          action.run();
        }
        running.remove("ofe");
      } else if (line.endsWith(" config --hash ofe,runner")) {
        return new ProcessRunner.Result(
            0, "ofe " + packs.hashCode() + "\nrunner " + packs.hashCode() + "\n", "");
      } else if (line.endsWith(" ps --all --format json")) {
        if (psFails) {
          return new ProcessRunner.Result(1, "", "Cannot connect");
        }
        StringBuilder text = new StringBuilder();
        for (String service : running.keySet()) {
          boolean loops = bad(service) && !slow;
          text.append(
              "{\"Service\":\""
                  + service
                  + "\",\"State\":\""
                  + (loops ? "restarting" : "running")
                  + "\",\"Health\":\""
                  + (bad(service) ? "starting" : "healthy")
                  + "\",\"ExitCode\":"
                  + (loops ? 2 : 0)
                  + "}\n");
        }
        return new ProcessRunner.Result(0, text.toString(), "");
      } else if (line.contains(" logs ")) {
        return new ProcessRunner.Result(
            0,
            """
            ofe: DUPLICATE_CHECK [check https://x/c 0.1.0 (plug-in b.jar)]: do-not-show
            OFE_PLUGIN_DIR is read
            """,
            "");
      }
      return new ProcessRunner.Result(0, "", "");
    }

    @Override
    public int attach(List<String> command, Map<String, String> variables) {
      return 0;
    }

    @Override
    public Response get(URI uri, @Nullable String bearer, Duration timeout) throws IOException {
      String service = uri.getHost();
      if (!running.containsKey(service) || bad(service)) {
        throw new IOException("no answer");
      }
      if (uri.getPath().equals("/health")) {
        boolean done = ofePublishesAfter-- <= 0;
        if (done) {
          unresolvedUntilOfeIsDone.clear();
        }
        return new Response(
            200,
            "{\"status\":\"up\",\"checks\":{\"ofc\":{\"artifacts\":{\"status\":\""
                + (done ? "published" : "pending")
                + "\"}}}}");
      }
      return new Response(200, "");
    }

    @Override
    public Response post(URI uri, String bearer, byte[] body, Duration timeout) throws IOException {
      if (ofcSilent || !running.containsKey("ofc")) {
        throw new IOException("no answer");
      }
      tokens.add(bearer);
      String id = JSON.readTree(body).path("id").asString();
      if (unresolvedUntilOfeIsDone.contains(id)) {
        return new Response(422, "{\"code\":\"UNRESOLVED_DEFINITION\"}");
      }
      Response refusal = refusals.get(id);
      if (refusal != null) {
        return refusal;
      }
      boolean known = published.containsKey(uri.getPath() + " " + id);
      published.put(uri.getPath() + " " + id, body);
      return new Response(known ? 200 : 201, "{}");
    }
  }

  private int run(String... args) {
    out.getBuffer().setLength(0);
    err.getBuffer().setLength(0);
    StackTools tools =
        new StackTools(
            stack,
            stack,
            new ByteArrayInputStream(new byte[0]),
            false,
            "cli-container",
            millis -> clock.now = clock.now.plusMillis(millis));
    CliContext context =
        new CliContext(
            environment,
            new PrintWriter(out, true),
            new PrintWriter(err, true),
            TestTools.random("pack-commands"),
            0,
            server -> {
              throw new AssertionError("not expected to serve");
            },
            TestTools.of(Registry.load(), docker, owners, () -> OptionalInt.of(1)),
            clock,
            tools,
            github.tools(SIGSTORE));
    return Main.run(context, args);
  }

  private void ok(String... args) {
    assertThat(run(args)).as(() -> out + "\n" + err).isZero();
  }

  @BeforeEach
  void setup() throws IOException {
    folder = temp.resolve("stack");
    ok("setup", "--image", FakeDocker.REPOSITORY + ":1.0.0", "--dir", folder.toString());
    environment.put("OFF_DEPLOY_DIR", folder.toString());
    environment.put("OFF_DEPLOY_HOST_UID", "1000");
    environment.put("OFF_DEPLOY_HOST_GID", "1000");
  }

  @AfterEach
  void stop() {
    github.close();
  }

  private void up() {
    ok("up");
    stack.created.clear();
    stack.lines.clear();
  }

  private String packsYaml() throws IOException {
    return Files.readString(folder.resolve("packs.yaml"));
  }

  private void set(String name, String value) throws IOException {
    Path env = folder.resolve(".env");
    Files.writeString(
        env, Files.readString(env).replaceAll("(?m)^" + name + "=.*$", name + "=" + value));
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] document(String id) {
    return bytes("{ \"id\":\"" + id + "\",  \"odd\" : [1 ,2] }\n");
  }

  /** A pack with a JAR, an archive with a profile and one definition. */
  private static TestPack demo(String version) {
    return new TestPack(DEMO, version)
        .plugin("demo.jar", bytes("jar " + version))
        .artifacts(
            "demo.tar.gz",
            TestPack.artifacts(
                "demo-" + version,
                files -> {
                  files.put("profiles/roads.json", document(PROFILE));
                  files.put("data/list.json", bytes("{}"));
                }))
        .definition("one.json", document(DEFINITION))
        .profiles("demo-" + version + "/profiles/roads.json");
  }

  /** Every file and directory below packs/sets and packs/store with content and mode. */
  private Map<String, String> tree(String part) throws IOException {
    Map<String, String> tree = new TreeMap<>();
    Path root = folder.resolve("packs").resolve(part);
    if (!Files.exists(root)) {
      return tree;
    }
    try (Stream<Path> paths = Files.walk(root)) {
      for (Path path : paths.toList()) {
        tree.put(
            root.relativize(path).toString(),
            PosixFilePermissions.toString(Files.getPosixFilePermissions(path))
                + (Files.isRegularFile(path)
                    ? " " + Files.readString(path, StandardCharsets.ISO_8859_1)
                    : ""));
      }
    }
    return tree;
  }

  private JsonNode list() {
    ok("pack", "list", "--json");
    return JSON.readTree(out.toString());
  }

  private Path onlySet() throws IOException {
    try (Stream<Path> sets = Files.list(folder.resolve("packs/sets"))) {
      List<Path> all = sets.toList();
      assertThat(all).hasSize(1);
      return all.get(0);
    }
  }

  // AC-8, AC-9, AC-10, AC-12, AC-20, AC-21, AC-27

  @Test
  void installPublishesRestartsAndRecords() throws Exception {
    assertThat(packsYaml()).startsWith("# The check packs").endsWith("packs: []\n");
    assertThat(Files.readString(folder.resolve(".gitignore"))).contains("secrets/", "packs/");
    up();
    String sums = github.publish(demo("1.0.0"), SIGSTORE).sums();

    ok("pack", "install", "demo@1.0.0");

    assertThat(out.toString())
        .contains(
            "https://github.com/" + DEMO + "/releases/tag/v1.0.0",
            sums,
            "as trusted as the OFE's signing key",
            "Queued and running jobs",
            "Installed " + DEMO + "@1.0.0");
    assertThat(stack.created).containsExactly("runner", "ova", "ofe");
    assertThat(stack.published.keySet())
        .containsExactly("/v1/definitions " + DEFINITION, "/v1/profiles " + PROFILE);
    assertThat(stack.published.get("/v1/definitions " + DEFINITION))
        .isEqualTo(document(DEFINITION));
    assertThat(stack.published.get("/v1/profiles " + PROFILE)).isEqualTo(document(PROFILE));
    assertThat(packsYaml())
        .contains("name: \"" + DEMO + "\"", "version: \"1.0.0\"", "sha256sums: \"" + sums + "\"");
    Path set = onlySet();
    assertThat(set.resolve("plugins/open-fitness-framework.demo@1.0.0.jar"))
        .hasBinaryContent(bytes("jar 1.0.0"));
    assertThat(set.resolve("artifacts/open-fitness-framework.demo@1.0.0/profiles/roads.json"))
        .hasBinaryContent(document(PROFILE));
    assertThat(owners.owner(set)).isEqualTo(new FileOwners.Owner(1000, 1000));
    try (Stream<Path> definitions = Files.list(set.resolve("definitions"))) {
      assertThat(definitions.toList()).hasSize(1).allMatch(p -> p.toString().endsWith(".json"));
    }
    assertThat(stack.running.get("ofe"))
        .isEqualTo(stack.running.get("runner"))
        .contains("sha-256:");
    String up = String.join("\n", stack.lines);
    assertThat(up)
        .contains("compose.packs.yml", "compose.plugins.yml", "compose.artifacts.yml")
        .contains("compose.definitions.yml");

    SignedJWT token = SignedJWT.parse(stack.tokens.get(0));
    assertThat(token.getJWTClaimsSet().getSubject()).isEqualTo("local");
    assertThat(token.getJWTClaimsSet().getStringListClaim("roles")).containsExactly("ofc:publish");
    assertThat(token.getJWTClaimsSet().getAudience()).containsExactly("https://ofc.localhost/");
    for (String secret : stack.tokens) {
      assertThat(out + err.toString() + packsYaml() + String.join("", stack.lines))
          .doesNotContain(secret);
    }

    JsonNode listed = list();
    assertThat(listed.path("waitingForUp").asBoolean()).isFalse();
    assertThat(listed.path("packs").get(0).toString())
        .isEqualTo(
            "{\"name\":\""
                + DEMO
                + "\",\"version\":\"1.0.0\",\"state\":\"installed\",\"definitions\":[\""
                + DEFINITION
                + "\"]}");
    ok("pack", "list");
    assertThat(out.toString()).contains(DEMO + "  1.0.0  installed\n  " + DEFINITION);

    stack.created.clear();
    github.requests.clear();
    String before = packsYaml();
    ok("pack", "install", DEMO + "@1.0.0");
    assertThat(out.toString()).contains("installed already");
    ok("up");
    assertThat(stack.created).isEmpty();
    assertThat(github.requests).as("AC-24").isEmpty();
    assertThat(packsYaml()).isEqualTo(before);
  }

  // AC-2 to AC-7, EC-1, EC-2

  @Test
  void aRefusedPackChangesNothing() throws Exception {
    up();
    github.publish(demo("1.0.0"), SIGSTORE);
    ok("pack", "install", "demo@1.0.0");
    stack.created.clear();
    stack.published.clear();
    String yaml = packsYaml();
    Map<String, String> store = tree("store");
    Map<String, String> sets = tree("sets");

    String issuer = "https://token.actions.githubusercontent.com";
    record Case(String code, int exit, String text, Runnable release) {}
    TestPack next = demo("2.0.0");
    for (Case refused :
        List.of(
            new Case("PACK_NOT_FOUND", 1, "private repositories are not supported", () -> {}),
            new Case(
                "PACK_INVALID",
                1,
                "no descriptor",
                () -> publish(demo("2.0.0"), "off-deploy-pack.json")),
            new Case(
                "PACK_NOT_ATTESTED",
                1,
                "has no SHA256SUMS",
                () -> publish(demo("2.0.0"), "SHA256SUMS")),
            new Case(
                "PACK_INVALID",
                1,
                "demo.jar, which is not in the release",
                () -> publish(demo("2.0.0"), "demo.jar")),
            new Case(
                "PACK_INVALID",
                1,
                "\"formatVersion\" must be 1",
                () -> publish(demo("2.0.0").describe("formatVersion", 2))),
            new Case(
                "PACK_INVALID",
                1,
                "\"extra\" is not a known member",
                () -> publish(demo("2.0.0").describe("extra", true))),
            new Case(
                "PACK_INVALID",
                1,
                "names " + DEMO + "@9.9.9",
                () -> publish(demo("2.0.0").describe("version", "9.9.9"))),
            new Case(
                "PACK_INVALID",
                1,
                "names open-fitness-framework/other@2.0.0",
                () -> publish(demo("2.0.0").describe("name", "open-fitness-framework/other"))),
            new Case(
                "PACK_INVALID",
                1,
                "profile nowhere.json is not in",
                () -> publish(demo("2.0.0").profiles("nowhere.json"))),
            new Case(
                "PACK_NOT_ATTESTED",
                1,
                "another repository",
                () ->
                    publish(
                        demo("2.0.0")
                            .signedBy(
                                new TestSigstore.Identity(
                                    issuer, "evil/demo", "evil/demo", "refs/tags/v2.0.0")))),
            new Case(
                "PACK_NOT_ATTESTED",
                1,
                "no attestation",
                () -> {
                  publish(demo("2.0.0"));
                  github.withdrawAttestations();
                }),
            new Case(
                "PACK_CHECKSUM_MISMATCH",
                1,
                "demo.jar is not listed",
                () -> publish(demo("2.0.0").unlisted("demo.jar"))),
            new Case(
                "PACK_CHECKSUM_MISMATCH",
                1,
                "off-deploy-pack.json is not listed",
                () -> publish(demo("2.0.0").unlisted("off-deploy-pack.json"))),
            new Case(
                "PACK_CHECKSUM_MISMATCH",
                1,
                "one.json differs",
                () -> github.tamper(next, SIGSTORE, "one.json")),
            new Case(
                "PACK_NEEDS_NEWER_OFE",
                1,
                "needs the OFE 0.10.0 or later, but this off-deploy release has the OFE 0.4.0",
                () -> publish(demo("2.0.0").describe("minimumOfeVersion", "0.10.0"))),
            new Case("GITHUB_UNREACHABLE", 4, "HTTP 403", () -> github.failure = 403),
            new Case("GITHUB_UNREACHABLE", 4, "HTTP 502", () -> github.failure = 502))) {
      refused.release().run();
      assertThat(run("pack", "install", "demo@2.0.0"))
          .as(() -> refused + "\n" + err)
          .isEqualTo(refused.exit());
      assertThat(err.toString()).contains("ERROR " + refused.code() + ": ", refused.text());
      assertThat(packsYaml()).as(refused.toString()).isEqualTo(yaml);
      assertThat(tree("store")).as(refused.toString()).isEqualTo(store);
      assertThat(tree("sets")).as(refused.toString()).isEqualTo(sets);
      assertThat(stack.created).as(refused.toString()).isEmpty();
      assertThat(stack.published).as(refused.toString()).isEmpty();
    }
    try (Stream<Path> left = Files.list(folder.resolve("packs"))) {
      assertThat(left.map(p -> p.getFileName().toString()))
          .containsExactlyInAnyOrder("store", "sets", "applied.yaml");
    }
  }

  private void publish(TestPack pack, String... missing) {
    github.publish(pack.missing(missing), SIGSTORE);
  }

  @Test
  void onlyAllowedOwnersAreAskedFor() throws Exception {
    up();

    assertThat(run("pack", "install", "someone/demo@1.0.0")).isEqualTo(1);
    assertThat(err.toString())
        .contains("ERROR PACK_OWNER_NOT_ALLOWED: the owner someone", "PACK_OWNERS");
    assertThat(github.requests).isEmpty();

    set("PACK_OWNERS", "open-fitness-framework, Someone");
    github.publish(
        new TestPack("someone/own", "1.0.0")
            .artifacts("a.tar.gz", TestPack.artifacts("a", files -> {})),
        SIGSTORE);
    ok("pack", "install", "someone/own@1.0.0", "--no-restart");
    set("PACK_OWNERS", "open-fitness-framework");
    for (String command : List.of("check", "up")) {
      assertThat(run(command)).as(command).isEqualTo(2);
      assertThat(out + err.toString()).contains("PACK_OWNER_NOT_ALLOWED", "someone/own");
    }
    set("PACK_OWNERS", "not an owner");
    assertThat(run("check")).isEqualTo(2);
  }

  @Test
  void argumentsAreChecked() {
    for (String pack : List.of("demo", "demo@", "demo@latest", "demo@1.0", "demo@1.0.0..1")) {
      assertThat(run("pack", "install", pack)).as(pack).isEqualTo(2);
      assertThat(err.toString()).contains("PACK_VERSION_INVALID");
    }
    for (String pack : List.of("a/b/c@1.0.0", "../x@1.0.0", "@1.0.0", "a-/b@1.0.0")) {
      assertThat(run("pack", "install", pack)).as(pack).isEqualTo(2);
      assertThat(err.toString()).contains("PACK_NAME_INVALID");
    }
    assertThat(run("pack", "install", "demo@1.0.0", "--timeout", "soon")).isEqualTo(2);
    assertThat(err.toString()).contains("--timeout");
    assertThat(run("pack")).isEqualTo(2);
    ok("pack", "schema");
    assertThat(JSON.readTree(out.toString()).path("properties").has("minimumOfeVersion")).isTrue();
    ok("pack", "list");
    assertThat(out.toString()).isEqualTo("No check pack is installed.\n");
  }

  // AC-11, EC-3, EC-9

  @Test
  void aRefusedPublicationRestartsNothing() throws Exception {
    up();
    String yaml = packsYaml();
    github.publish(demo("1.0.0"), SIGSTORE);
    stack.refusals.put(
        PROFILE, new ServiceProbe.Response(403, "{\"code\":\"ID_OWNED_BY_ANOTHER_PUBLISHER\"}"));

    assertThat(run("pack", "install", "demo@1.0.0")).isEqualTo(1);
    assertThat(err.toString())
        .contains("ERROR PACK_PUBLISH_REFUSED", PROFILE, "ID_OWNED_BY_ANOTHER_PUBLISHER");
    assertThat(stack.created).isEmpty();
    assertThat(packsYaml()).isEqualTo(yaml);
    assertThat(tree("store")).hasSize(1);

    stack.refusals.put(PROFILE, new ServiceProbe.Response(400, "no json"));
    assertThat(run("pack", "install", "demo@1.0.0")).isEqualTo(1);
    assertThat(err.toString()).contains("HTTP 400");

    stack.refusals.clear();
    stack.ofcSilent = true;
    assertThat(run("pack", "install", "demo@1.0.0")).isEqualTo(4);
    assertThat(err.toString()).contains("ERROR OFC_UNREACHABLE");
    assertThat(stack.created).isEmpty();
    assertThat(packsYaml()).isEqualTo(yaml);
    ok("pack", "install", "demo@1.0.0", "--no-restart");

    stack.psFails = true;
    assertThat(run("pack", "remove", "demo", "--yes")).isEqualTo(4);
    assertThat(err.toString()).contains("DOCKER_FAILED");
  }

  // AC-13, AC-18, AC-19, EC-13

  @Test
  void replacingAndRemovingKeepsDefinitions() throws Exception {
    up();
    github.publish(demo("1.0.0").definition("two.json", document(SECOND)), SIGSTORE);
    github.publish(demo("2.0.0"), SIGSTORE);
    ok("pack", "install", "demo@1.0.0");

    ok("pack", "install", "demo@2.0.0");

    assertThat(out.toString()).contains("Installed " + DEMO + "@2.0.0, replacing 1.0.0");
    assertThat(packsYaml())
        .contains("version: \"2.0.0\"", "kept:", "version: \"1.0.0\"", SECOND)
        .doesNotContain(DEFINITION);
    assertThat(stack.running.get("ofe")).contains("demo@2.0.0").doesNotContain("demo@1.0.0");
    try (Stream<Path> definitions = Files.list(onlySet().resolve("definitions"))) {
      assertThat(definitions).hasSize(2);
    }

    stack.created.clear();
    String yaml = packsYaml();
    assertThat(run("pack", "remove", "demo")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR CONFIRMATION_REQUIRED", DEMO + "@2.0.0", "--yes");
    assertThat(run("pack", "remove", "demo", "--no-restart")).isEqualTo(2);
    assertThat(err.toString()).contains("at the next off-deploy up");
    assertThat(run("pack", "remove", "other", "--yes")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR PACK_UNKNOWN");
    assertThat(run("pack", "remove", "other")).isEqualTo(2);
    assertThat(err.toString()).contains("ERROR PACK_UNKNOWN");
    assertThat(packsYaml()).isEqualTo(yaml);
    assertThat(stack.created).isEmpty();

    ok("pack", "remove", "demo", "--yes");

    assertThat(stack.created).containsExactly("runner", "ova", "ofe");
    assertThat(stack.running.get("ofe")).endsWith("||").as("no JAR, no artifacts: EC-6");
    assertThat(stack.lines.get(stack.lines.size() - 1)).doesNotContain("compose.plugins.yml");
    assertThat(packsYaml()).contains("packs: []", "kept:", DEFINITION, SECOND);
    try (Stream<Path> definitions = Files.list(onlySet().resolve("definitions"))) {
      assertThat(definitions).hasSize(2);
    }
    JsonNode packs = list().path("packs");
    assertThat(packs.size()).isEqualTo(2);
    assertThat(packs.get(0).path("state").asString()).isEqualTo("removed");
    ok("pack", "list");
    assertThat(out.toString()).contains("removed, definitions kept");

    ok("pack", "install", "demo@1.0.0");
    assertThat(packsYaml()).contains("version: \"1.0.0\"").doesNotContain("kept:");

    ok("pack", "install", "demo@2.0.0");
    ok("pack", "install", "demo@1.0.0");
    assertThat(out.toString()).contains("Installed " + DEMO + "@1.0.0, replacing 2.0.0");
    assertThat(list().path("packs").size()).isEqualTo(1);
  }

  // AC-14, AC-15

  @Test
  void aPackThatDoesNotWorkIsUndone() throws Exception {
    up();
    github.publish(demo("1.0.0"), SIGSTORE);
    github.publish(demo("2.0.0"), SIGSTORE);
    ok("pack", "install", "demo@1.0.0");
    String yaml = packsYaml();
    String working = stack.running.get("ofe");
    Map<String, String> sets = tree("sets");
    for (String service : List.of("runner", "ofe")) {
      for (boolean slow : List.of(false, true)) {
        stack.badService = service;
        stack.badText = "demo@2.0.0";
        stack.slow = slow;

        assertThat(run("pack", "install", "demo@2.0.0", "--timeout", "30s")).isEqualTo(1);

        assertThat(err.toString())
            .contains(
                "ERROR PACK_ROLLED_BACK",
                service + " did not become ready",
                slow ? "not ready after 30 s" : "exit code 2",
                "last error code DUPLICATE_CHECK")
            .doesNotContain("do-not-show");
        assertThat(packsYaml()).isEqualTo(yaml);
        assertThat(stack.running.get("ofe")).isEqualTo(working);
        assertThat(stack.running.get("runner")).isEqualTo(working);
        assertThat(tree("sets")).isEqualTo(sets);
      }
    }
    stack.badText = null;
    // removing is undone the same way: here nothing becomes ready any more
    stack.broken = true;
    stack.lines.clear();
    assertThat(run("pack", "remove", "demo", "--yes")).isEqualTo(1);
    assertThat(err.toString())
        .contains("ERROR PACK_ROLLBACK_FAILED", "off-deploy logs runner")
        .doesNotContain("PACK_ROLLED_BACK:");
    assertThat(stack.lines.stream().filter(l -> l.endsWith(" stop ofe"))).hasSize(2);
    assertThat(packsYaml()).isEqualTo(yaml);
  }

  // AC-16, AC-12, EC-5

  @Test
  void upAppliesAllWaitingChangesOnce() throws Exception {
    up();
    github.publish(demo("1.0.0"), SIGSTORE);
    github.publish(
        new TestPack("open-fitness-framework/data", "1.0.0")
            .artifacts(
                "data.tar.gz",
                TestPack.artifacts("d", files -> files.put("p.json", document(SECOND))))
            .profiles("d/p.json"),
        SIGSTORE);
    ok("pack", "install", "demo@1.0.0", "--no-restart");
    assertThat(out.toString()).contains("Run off-deploy up to apply it");
    ok("pack", "install", "demo@1.0.0", "--no-restart");
    assertThat(out.toString()).contains("waits for off-deploy up");
    ok("pack", "install", "data@1.0.0", "--no-restart");
    assertThat(stack.created).isEmpty();
    assertThat(stack.published).isEmpty();
    assertThat(list().path("waitingForUp").asBoolean()).isTrue();
    assertThat(list().path("packs").get(1).path("state").asString()).isEqualTo("waiting");
    ok("pack", "list");
    assertThat(out.toString()).contains("waiting for up", "Changes wait for off-deploy up.");

    stack.unresolvedUntilOfeIsDone.add(SECOND);
    stack.ofePublishesAfter = 3;
    ok("up");

    assertThat(stack.created).containsExactly("runner", "ofe", "ova");
    assertThat(stack.published.keySet())
        .containsExactly(
            "/v1/definitions " + DEFINITION, "/v1/profiles " + PROFILE, "/v1/profiles " + SECOND);
    assertThat(list().path("waitingForUp").asBoolean()).isFalse();
    assertThat(stack.running.getOrDefault("ofe", "").split("sha-256:", -1)).hasSize(2);

    stack.created.clear();
    ok("pack", "remove", "demo", "--yes", "--no-restart");
    assertThat(stack.created).isEmpty();
    assertThat(list().path("waitingForUp").asBoolean()).isTrue();
    ok("up");
    assertThat(stack.created).containsExactly("runner", "ofe", "ova");
    assertThat(stack.running.get("ofe")).doesNotContain("sha-256:");
  }

  @Test
  void installAppliesAWaitingPackAndAStoppedStackWaits() throws Exception {
    github.publish(demo("1.0.0"), SIGSTORE);
    ok("pack", "install", "demo@1.0.0");
    assertThat(out.toString()).contains("Run off-deploy up");
    assertThat(stack.created).isEmpty();
    ok("up");
    assertThat(stack.published).hasSize(2);

    ok("pack", "remove", "demo", "--yes", "--no-restart");
    ok("up");
    ok("pack", "install", "demo@1.0.0", "--no-restart");
    stack.created.clear();
    ok("pack", "install", "demo@1.0.0");
    assertThat(out.toString()).contains("ofe, runner and ova are ready");
    assertThat(stack.created).containsExactly("runner", "ova", "ofe");
    assertThat(list().path("waitingForUp").asBoolean()).isFalse();
  }

  // AC-17

  @Test
  void upNamesThePackThatCannotBeApplied() throws Exception {
    up();
    github.publish(demo("1.0.0"), SIGSTORE);
    ok("pack", "install", "demo@1.0.0", "--no-restart");
    String yaml = packsYaml();
    stack.refusals.put(DEFINITION, new ServiceProbe.Response(409, "{\"code\":\"VERSION_TAKEN\"}"));

    assertThat(run("up")).isEqualTo(1);
    assertThat(err.toString()).contains("PACK_PUBLISH_REFUSED", DEMO + "@1.0.0", "VERSION_TAKEN");
    assertThat(packsYaml()).isEqualTo(yaml);
    assertThat(list().path("packs").get(0).path("state").asString()).isEqualTo("waiting");

    stack.refusals.clear();
    stack.badText = "demo@1.0.0";
    stack.slow = true;
    assertThat(run("up", "--timeout", "10s")).isEqualTo(1);
    assertThat(err.toString())
        .contains("ERROR NOT_READY", DEMO + "@1.0.0", "runner: DUPLICATE_CHECK", "pack remove");
    assertThat(packsYaml()).isEqualTo(yaml);
    assertThat(stack.running.get("runner")).contains("demo@1.0.0");
  }

  // AC-22, AC-23, AC-24, EC-10, EC-1, EC-12

  @Test
  void upRebuildsMissingFilesFromPacksYaml() throws Exception {
    up();
    TestPack first = demo("1.0.0").definition("two.json", document(SECOND));
    github.publish(first, SIGSTORE);
    github.publish(demo("2.0.0"), SIGSTORE);
    ok("pack", "install", "demo@1.0.0");
    ok("pack", "install", "demo@2.0.0");
    Map<String, String> sets = tree("sets");
    Path packs = folder.resolve("packs");
    Path elsewhere = temp.resolve("elsewhere");

    Files.move(packs, elsewhere);
    assertThat(list().path("packs").get(0).path("definitions").isNull()).isTrue();
    ok("pack", "list");
    assertThat(out.toString()).contains("its files are missing");
    ok("config");
    assertThat(err.toString()).contains("PACK_FILES_MISSING");
    ok("up");
    assertThat(tree("sets")).isEqualTo(sets);

    // a changed file is noticed and rebuilt from the store, without GitHub
    github.requests.clear();
    Path jar = onlySet().resolve("plugins/open-fitness-framework.demo@2.0.0.jar");
    Files.writeString(jar, "changed");
    Files.writeString(onlySet().resolve("definitions/extra.json"), "{}");
    stack.created.clear();
    ok("up");
    assertThat(tree("sets")).isEqualTo(sets);
    assertThat(stack.created).as("recreated for the new files").contains("ofe", "runner", "ova");
    assertThat(github.requests).isEmpty();

    // EC-1: nothing is started without GitHub
    Files.move(packs, temp.resolve("second"));
    github.failure = 503;
    stack.created.clear();
    stack.lines.clear();
    assertThat(run("up")).isEqualTo(4);
    assertThat(err.toString()).contains("GITHUB_UNREACHABLE");
    assertThat(stack.lines).noneMatch(l -> l.contains(" up "));
    github.failure = 0;

    // EC-10: the release of the kept definitions is gone, then that of the installed pack
    github.withdraw(first);
    ok("up");
    assertThat(err.toString()).contains("WARNING PACK_DEFINITIONS_MISSING", SECOND);
    Files.move(packs, temp.resolve("third"));
    github.withdraw(demo("2.0.0"));
    assertThat(run("up")).isEqualTo(1);
    assertThat(err.toString()).contains("ERROR PACK_NOT_FOUND", DEMO);

    // AC-23: attested, but not what was installed
    github.publish(demo("2.0.0").definition("new.json", document(SECOND)), SIGSTORE);
    stack.lines.clear();
    assertThat(run("up")).isEqualTo(1);
    assertThat(err.toString()).contains("ERROR PACK_CHANGED", DEMO + "@2.0.0");
    assertThat(stack.lines).noneMatch(l -> l.contains(" up "));
  }

  @Test
  void aPackForALaterOfeStopsCheckAndUp() throws Exception {
    // as after going back to an earlier off-deploy release: the folder has the pack already
    TestPack pack = demo("1.0.0");
    pack.describe("minimumOfeVersion", "0.10.0");
    String sums = github.publish(pack, SIGSTORE).sums();
    Files.writeString(
        folder.resolve("packs.yaml"),
        "packs:\n  - name: " + DEMO + "\n    version: 1.0.0\n    sha256sums: \"" + sums + "\"\n");
    assertThat(run("up")).isEqualTo(2);
    assertThat(err.toString()).contains("PACK_NEEDS_NEWER_OFE", "0.10.0", "0.4.0");
    assertThat(run("check")).isEqualTo(2);
    assertThat(out + err.toString()).contains("PACK_NEEDS_NEWER_OFE");
  }

  // AC-21

  @Test
  void anInvalidPacksFileIsNamedByEveryCommand() throws Exception {
    Path file = folder.resolve("packs.yaml");
    String entry = "  - {name: a/b, version: 1.0.0, sha256sums: \"" + "0".repeat(64) + "\"}\n";
    Files.writeString(file, "packs:\n" + entry + entry);
    for (String[] command :
        List.of(
            new String[] {"check"},
            new String[] {"up"},
            new String[] {"pack", "list"},
            new String[] {"pack", "install", "demo@1.0.0"},
            new String[] {"pack", "remove", "demo"},
            new String[] {"pack", "remove", "demo", "--yes"})) {
      assertThat(run(command)).as(String.join(" ", command)).isEqualTo(2);
      assertThat(out + err.toString())
          .contains("PACKS_INVALID: packs.yaml: pack 2 (a/b): the pack is listed twice");
    }
    Files.delete(file);
    ok("setup");
    assertThat(out.toString()).contains("created packs.yaml");
  }

  // AC-26, EC-6

  @Test
  void tooLittleRunnerMemoryIsAWarning() throws Exception {
    up();
    github.publish(demo("1.0.0"), SIGSTORE);
    github.publish(
        new TestPack("open-fitness-framework/second", "1.0.0")
            .plugin("second.jar", bytes("second")),
        SIGSTORE);
    ok("pack", "install", "demo@1.0.0");
    assertThat(err.toString()).doesNotContain("RUNNER_MEMORY_LOW");

    ok("pack", "install", "second@1.0.0");
    assertThat(err.toString()).contains("WARNING RUNNER_MEMORY_LOW", "3416M");
    for (String command : List.of("check", "up")) {
      ok(command);
      assertThat(out + err.toString()).containsOnlyOnce("RUNNER_MEMORY_LOW").contains("3416M");
    }
    set("RUNNER_MEMORY", "3416M");
    ok("check");
    assertThat(out + err.toString()).doesNotContain("RUNNER_MEMORY_LOW");
  }

  // EC-7

  @Test
  void anInterruptedChangeIsUndoneOrFinished() throws Exception {
    up();
    github.publish(demo("1.0.0"), SIGSTORE);
    github.publish(demo("2.0.0"), SIGSTORE);
    ok("pack", "install", "demo@1.0.0");
    String working = stack.running.get("ofe");
    Path applied = folder.resolve("packs/applied.yaml");
    Path switching = folder.resolve("packs/switching.yaml");
    Path started = folder.resolve("packs/started.yaml");
    String old = packsYaml();

    stack.onStop =
        () -> {
          throw new IllegalStateException("killed");
        };
    assertThat(run("pack", "install", "demo@2.0.0")).isEqualTo(3);
    assertThat(switching).exists();
    stack.running.put("runner", "half-switched");
    ok("pack", "list");
    assertThat(err.toString()).contains("interrupted; restoring");
    assertThat(stack.running.get("ofe")).isEqualTo(working);
    assertThat(stack.running.get("runner")).isEqualTo(working);
    assertThat(switching).doesNotExist();
    assertThat(packsYaml()).isEqualTo(old);

    // killed once the services were ready, before packs.yaml was written: finished
    ok("pack", "install", "demo@2.0.0");
    String next = packsYaml();
    Files.writeString(switching, next);
    Files.writeString(applied, old);
    Files.writeString(folder.resolve("packs.yaml"), old);
    stack.created.clear();
    assertThat(list().path("waitingForUp").asBoolean()).isFalse();
    assertThat(list().path("packs").get(0).path("version").asString()).isEqualTo("2.0.0");
    assertThat(packsYaml()).isEqualTo(next);
    assertThat(stack.created).isEmpty();
    assertThat(switching).doesNotExist();

    // up brings what packs.yaml says
    Files.writeString(switching, old);
    ok("up");
    assertThat(switching).doesNotExist();
    assertThat(stack.running.get("ofe")).contains("demo@2.0.0");

    // and if the restored packs do not work either, it says so and does not try again
    Files.writeString(started, old);
    Files.writeString(switching, old);
    stack.broken = true;
    assertThat(run("pack", "list")).isEqualTo(1);
    assertThat(err.toString()).contains("PACK_ROLLBACK_FAILED");
    stack.broken = false;
    assertThat(list().path("waitingForUp").asBoolean()).isTrue();
    Files.writeString(switching, old);
    stack.running.clear();
    ok("pack", "list");
    assertThat(switching).doesNotExist();
  }

  // EC-7, AC-12, AC-20: packs.yaml lists a waiting pack before the services have it

  @Test
  void anInterruptedInstallOfAWaitingPackIsUndone() throws Exception {
    up();
    String without = stack.running.get("ofe");
    github.publish(demo("1.0.0"), SIGSTORE);
    ok("pack", "install", "demo@1.0.0", "--no-restart");
    String yaml = packsYaml();
    stack.onStop =
        () -> {
          throw new IllegalStateException("killed");
        };
    assertThat(run("pack", "install", "demo@1.0.0")).isEqualTo(3);
    stack.running.put("runner", "half-switched");

    JsonNode listed = list();

    assertThat(err.toString()).contains("interrupted; restoring");
    assertThat(listed.path("packs").get(0).path("state").asString()).isEqualTo("waiting");
    assertThat(listed.path("waitingForUp").asBoolean()).isTrue();
    assertThat(stack.running.get("ofe")).isEqualTo(without);
    assertThat(stack.running.get("runner")).isEqualTo(without);
    assertThat(packsYaml()).isEqualTo(yaml);

    ok("pack", "install", "demo@1.0.0");
    assertThat(out.toString()).contains("ofe, runner and ova are ready");
    assertThat(stack.running.get("ofe")).contains("sha-256:");
    assertThat(list().path("packs").get(0).path("state").asString()).isEqualTo("installed");
  }

  // AC-16, AC-17: until the next up, the services keep the files they were started with

  @Test
  void aFailedUpKeepsTheFilesOfTheRunningServices() throws Exception {
    up();
    github.publish(
        new TestPack("open-fitness-framework/second", "1.0.0")
            .plugin("second.jar", bytes("second"))
            .definition("two.json", document(SECOND)),
        SIGSTORE);
    github.publish(demo("1.0.0"), SIGSTORE);
    github.publish(demo("2.0.0"), SIGSTORE);
    ok("pack", "install", "second@1.0.0");
    ok("pack", "install", "demo@1.0.0");
    ok("pack", "install", "demo@2.0.0", "--no-restart");
    stack.badText = "demo@2.0.0";
    assertThat(run("up", "--timeout", "10s")).isEqualTo(1);
    Path mounted = mountedSet();
    Map<String, String> files = tree("sets/" + mounted.getFileName());
    assertThat(files).isNotEmpty();
    stack.created.clear();

    // back to the version applied before, which the services do not run with any more
    ok("pack", "install", "demo@1.0.0", "--no-restart");
    assertThat(tree("sets/" + mounted.getFileName())).isEqualTo(files);
    JsonNode packs = list().path("packs");
    assertThat(packs.get(0).path("state").asString()).isEqualTo("installed");
    assertThat(packs.get(1).path("version").asString()).isEqualTo("1.0.0");
    assertThat(packs.get(1).path("state").asString()).isEqualTo("waiting");

    ok("pack", "remove", "demo", "--yes", "--no-restart");
    assertThat(run("pack", "list")).isZero();
    assertThat(out.toString()).contains("Changes wait for off-deploy up.");
    assertThat(stack.created).isEmpty();
    assertThat(mountedSet()).isEqualTo(mounted);
    assertThat(tree("sets/" + mounted.getFileName())).isEqualTo(files);

    // the next up that succeeds removes them
    stack.badText = null;
    ok("up");
    assertThat(onlySet()).isEqualTo(mountedSet()).isNotEqualTo(mounted);
    assertThat(folder.resolve("packs/started.yaml")).doesNotExist();
    assertThat(list().path("waitingForUp").asBoolean()).isFalse();
  }

  /** The directory the runner was started with. */
  private Path mountedSet() {
    String revision = stack.running.getOrDefault("runner", "").split("-", 2)[0];
    return folder.resolve("packs/sets").resolve(revision);
  }

  // EC-8

  @Test
  @SuppressWarnings("try") // the lock is held by the try block
  void aSecondCommandWaitsForTheLock() throws Exception {
    CompletableFuture<Integer> second;
    try (java.io.Closeable lock = FolderAccess.lock(folder.resolve("secrets"));
        java.io.Closeable again = FolderAccess.lock(folder.resolve("secrets"))) {
      second = CompletableFuture.supplyAsync(() -> run("pack", "list"));
      Thread.sleep(300);
      assertThat(second).isNotDone();
      again.close();
      Thread.sleep(100);
      assertThat(second).as("the inner lock does not release the outer").isNotDone();
    }
    assertThat(second.get()).isZero();
    // up takes the lock again itself when it replaces the OFE's key of another issuer
    set("HTTPS_PORT", "8443");
    ok("up");
    assertThat(err.toString()).contains("Replaced the OFE's signing key");
  }
}
