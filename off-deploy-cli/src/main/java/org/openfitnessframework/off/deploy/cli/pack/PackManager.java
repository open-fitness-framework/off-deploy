package org.openfitnessframework.off.deploy.cli.pack;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.FileOwners;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.FolderAccess;
import org.openfitnessframework.off.deploy.cli.folder.FolderTools;
import org.openfitnessframework.off.deploy.cli.pack.PackStore.PackSet;
import org.openfitnessframework.off.deploy.cli.pack.PackStore.Stored;
import org.openfitnessframework.off.deploy.cli.pack.PacksFile.Definition;
import org.openfitnessframework.off.deploy.cli.pack.PacksFile.Kept;
import org.openfitnessframework.off.deploy.cli.pack.PacksFile.Pack;
import org.openfitnessframework.off.deploy.cli.stack.Stack;
import org.openfitnessframework.off.deploy.cli.stack.StackEnvironment;
import org.openfitnessframework.off.deploy.cli.stack.StackTools;
import org.openfitnessframework.off.deploy.token.Account;
import org.openfitnessframework.off.deploy.token.Audience;
import org.openfitnessframework.off.deploy.token.Role;
import org.openfitnessframework.off.deploy.token.SigningKeys;
import org.openfitnessframework.off.deploy.token.TokenFileException;
import org.openfitnessframework.off.deploy.token.TokenSettings;
import org.openfitnessframework.off.deploy.token.Tokens;
import tools.jackson.databind.json.JsonMapper;

/**
 * Installs, removes and lists packs, and gives {@code up} its part. The caller holds the folder's
 * lock.
 *
 * <p>{@code packs.yaml} is written last: until the services are ready with other packs it describes
 * the ones before. Notes in {@code packs/} complete it:
 *
 * <ul>
 *   <li>{@value #APPLIED} is the {@code packs.yaml} the services were last ready and published
 *       with; what differs waits for {@code up}.
 *   <li>{@value #STARTED} lists every {@code packs.yaml} the services were started with since then.
 *       It exists only until they are ready, so while it exists any of these may be running.
 *   <li>{@value #SWITCHING} is the one a command is switching to right now. Without {@value
 *       #STARTED} the services were ready with it and only the recording is missing.
 * </ul>
 */
public final class PackManager {

  static final String APPLIED = "applied.yaml";
  static final String SWITCHING = "switching.yaml";
  static final String STARTED = "started.yaml";

  /** Between the entries of {@link #STARTED}; the entries have no comments and quote every text. */
  private static final String SEPARATOR = "---\n";

  /** Where the bundle mounts the artifact directories. */
  private static final String ARTIFACTS_MOUNT = "/opt/off-deploy/packs/artifacts/";

  private static final Duration TOKEN_LIFETIME = Duration.ofMinutes(5);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * What the manager works with.
   *
   * @param environment the folder's environment, without packs
   * @param stack the stack
   * @param folderTools owners
   * @param stackTools the services' HTTP access and the sleeper
   * @param packTools GitHub and the trust root
   * @param operator the owner of the operator's files, or null
   * @param tokenSettings for the token that publishes to the OFC
   * @param keysFile the token server's signing keys
   * @param clock the clock
   * @param out results
   * @param err progress and problems
   */
  public record Context(
      StackEnvironment environment,
      Stack stack,
      FolderTools folderTools,
      StackTools stackTools,
      PackTools packTools,
      FileOwners.@Nullable Owner operator,
      @Nullable TokenSettings tokenSettings,
      Path keysFile,
      Clock clock,
      PrintWriter out,
      PrintWriter err) {}

  private final Context context;
  private final Path file;
  private final PackStore store;
  private final Stack stack;

  /**
   * Creates the manager.
   *
   * @param context what it works with
   */
  public PackManager(Context context) {
    this(
        context,
        new PackStore(
            context.environment().folder(),
            context.folderTools().owners(),
            context.operator(),
            context.packTools()));
  }

  PackManager(Context context, PackStore store) {
    this.context = context;
    this.store = store;
    this.stack = context.stack();
    this.file = context.environment().folder().resolve(PacksFile.FILE);
  }

  // output

  private int report(Finding finding) {
    context.err().println(finding.line() + ".");
    context.err().flush();
    return finding.level() == Finding.Level.ERROR ? finding.exitCode() : 0;
  }

  private void say(String line) {
    context.out().println(line);
    context.out().flush();
  }

  private void progress(String line) {
    context.err().println(line);
    context.err().flush();
  }

  /** Work that ends with a finding or an exit code. */
  @FunctionalInterface
  private interface Work {
    int run(PacksFile current) throws PackException;
  }

  /** Reads packs.yaml, repairs an interrupted change, does the work and tidies up. */
  private int work(Duration timeout, Work work) {
    return work(timeout, true, work);
  }

  private int work(Duration timeout, boolean undo, Work work) {
    PacksFile current;
    try {
      current = PacksFile.read(file);
    } catch (PacksFile.InvalidException e) {
      PackRegistration.invalid(e).forEach(this::report);
      return 2;
    }
    try {
      return work.run(undo ? recover(current, timeout) : current);
    } catch (PackException e) {
      return report(e.finding());
    } finally {
      tidy();
    }
  }

  /**
   * Makes every pack of {@code packs.yaml} wait to be published again by the next {@code up},
   * because a restored OFC may not know its definitions (PROJ-10).
   *
   * @param folder the deployment folder
   * @throws IOException if the note cannot be removed
   */
  public static void forgetApplied(Path folder) throws IOException {
    Files.deleteIfExists(folder.resolve(PackStore.FOLDER).resolve(APPLIED));
  }

  // state

  private @Nullable PacksFile note(String name) {
    String text = store.note(name);
    return text == null ? null : parse(text);
  }

  private static @Nullable PacksFile parse(String text) {
    try {
      return PacksFile.parse(text.getBytes(StandardCharsets.UTF_8));
    } catch (PacksFile.InvalidException e) {
      return null;
    }
  }

  /** What the services may run with instead of the applied packs; empty if they were ready. */
  private List<PacksFile> started() {
    String text = store.note(STARTED);
    if (text == null) {
      return List.of();
    }
    List<PacksFile> started = new ArrayList<>();
    for (String entry : text.split("(?m)^" + SEPARATOR, -1)) {
      PacksFile packs = parse(entry);
      // an unreadable entry is one without packs: then no pack counts as installed
      started.add(packs == null ? PacksFile.empty() : packs);
    }
    return started;
  }

  /** Records, before the services are started with other packs, that they may run with them. */
  private void starting(PacksFile packs) throws PackException {
    List<PacksFile> started = new ArrayList<>(started());
    if (started.stream().noneMatch(packs::sameAs)) {
      started.add(packs);
      List<String> entries =
          started.stream()
              .map(p -> new PacksFile("", p.packs(), p.kept()).content())
              .map(content -> new String(content, StandardCharsets.UTF_8))
              .toList();
      store.note(STARTED, String.join(SEPARATOR, entries).getBytes(StandardCharsets.UTF_8));
    }
  }

  /** Whether the services run with a pack for certain, and it is published. */
  private boolean isApplied(Pack pack) {
    PacksFile applied = note(APPLIED);
    return applied != null
        && applied.packs().contains(pack)
        && started().stream().allMatch(packs -> packs.packs().contains(pack));
  }

  /** Whether {@code up} has something to do for these packs. */
  private boolean pending(PacksFile current) {
    PacksFile applied = note(APPLIED);
    return !current.sameAs(applied == null ? PacksFile.empty() : applied)
        || !started().stream().allMatch(current::sameAs);
  }

  private void write(PacksFile packs) throws PackException {
    try {
      List<Finding> findings = new ArrayList<>();
      if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
        if (!new FolderAccess(context.folderTools())
            .writeOperatorFile(file, packs.content(), findings)) {
          throw new PackException(findings.get(0));
        }
        return;
      }
      Path temp = file.resolveSibling("." + PacksFile.FILE + ".tmp");
      Files.write(temp, packs.content());
      if (context.operator() != null) {
        context.folderTools().owners().setOwner(temp, context.operator());
      }
      Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      throw PackStore.notWritable(file);
    }
  }

  private boolean running() throws PackException {
    Boolean running = stack.running();
    if (running == null) {
      throw PackException.unreachable(
          "DOCKER_FAILED",
          "docker compose does not say whether the stack runs, so nothing was changed. Check the"
              + " Docker Engine and run the command again");
    }
    return running;
  }

  /**
   * Packs whose files are there.
   *
   * @param packs what {@code packs.yaml} lists
   * @param installed the installed packs
   * @param definitions the definitions for the OVA: digest and file
   * @param set the directories the services mount, or null without any pack
   * @param downloaded whether files had to be downloaded
   */
  private record PackFiles(
      PacksFile packs,
      List<Stored> installed,
      Map<String, Path> definitions,
      @Nullable PackSet set,
      boolean downloaded) {}

  /** Makes every file {@code packs.yaml} needs available, downloading what is missing. */
  private PackFiles materialize(PacksFile packs) throws PackException {
    List<Stored> installed = new ArrayList<>();
    Map<String, Path> definitions = new HashMap<>();
    boolean downloaded = false;
    for (Pack pack : packs.packs()) {
      Stored stored = store.local(pack);
      if (stored == null) {
        progress("Downloading and verifying " + pack + "…");
        stored = store.fetch(pack.name(), pack.version(), pack.sums());
        downloaded = true;
      }
      installed.add(stored);
      addDefinitions(definitions, stored);
    }
    for (Kept kept : packs.kept()) {
      Stored stored = store.local(kept.pack());
      if (stored == null) {
        progress("Downloading and verifying " + kept.pack() + " for its kept definitions…");
        try {
          stored = store.fetch(kept.pack().name(), kept.pack().version(), kept.pack().sums());
          downloaded = true;
        } catch (PackException e) {
          if (!e.finding().code().equals("PACK_NOT_FOUND")) {
            throw e;
          }
          report(PackStore.keptMissing(kept, e));
          continue;
        }
      }
      addKept(definitions, kept, stored);
    }
    return new PackFiles(
        packs, installed, definitions, store.set(installed, definitions), downloaded);
  }

  private static void addDefinitions(Map<String, Path> definitions, Stored stored) {
    for (int i = 0; i < stored.definitions().size(); i++) {
      // the same definition of two packs is one file: the OVA refuses it twice
      definitions.put(
          stored.definitions().get(i).sha256(),
          stored.dir().resolve(stored.descriptor().definitions().get(i)));
    }
  }

  private static void addKept(Map<String, Path> definitions, Kept kept, Stored stored)
      throws PackException {
    Map<String, Path> all = new HashMap<>();
    addDefinitions(all, stored);
    for (Definition definition : kept.definitions()) {
      Path path = all.get(definition.sha256());
      if (path == null || !stored.definitions().contains(definition)) {
        throw PackException.usage(
            "PACKS_INVALID",
            PacksFile.FILE
                + ": the kept definition "
                + definition.id()
                + " is not in the release "
                + kept.pack()
                + ". Restore the file from git");
      }
      definitions.put(definition.sha256(), path);
    }
  }

  /** The environment with the bundle files and variables of a set of packs. */
  private StackEnvironment environment(@Nullable PackSet set) {
    if (set == null) {
      return context.environment();
    }
    List<String> files = new ArrayList<>(List.of(StackEnvironment.PACKS));
    Map<String, String> variables = new LinkedHashMap<>();
    variables.put("OFF_DEPLOY_PACK_SET", set.id());
    variables.put(
        "OFF_DEPLOY_PACKS_REVISION", set.id() + "-" + StackEnvironment.revision(set.dir()));
    if (!set.allowlist().isEmpty()) {
      files.add(StackEnvironment.PLUGINS);
      variables.put(
          "OFF_DEPLOY_PLUGIN_ALLOWLIST",
          String.join(",", set.allowlist().stream().map(sha256 -> "sha-256:" + sha256).toList()));
    }
    if (!set.artifacts().isEmpty()) {
      files.add(StackEnvironment.ARTIFACTS);
      variables.put(
          "OFF_DEPLOY_ARTIFACT_DIRS",
          String.join(":", set.artifacts().stream().map(ARTIFACTS_MOUNT::concat).toList()));
    }
    if (set.definitions()) {
      files.add(StackEnvironment.DEFINITIONS);
    }
    return context.environment().with(files, variables);
  }

  /** Deletes what neither packs.yaml nor the running services need. */
  private void tidy() {
    try {
      PacksFile current = PacksFile.read(file);
      List<PacksFile> needed = new ArrayList<>(started());
      needed.add(current);
      for (String name : List.of(APPLIED, SWITCHING)) {
        PacksFile packs = note(name);
        if (packs != null) {
          needed.add(packs);
        }
      }
      List<Pack> releases = new ArrayList<>();
      Set<String> sets = new HashSet<>();
      for (PacksFile packs : needed) {
        releases.addAll(packs.releases());
        sets.addAll(ids(packs));
      }
      store.prune(releases, sets);
    } catch (PacksFile.InvalidException | PackException e) {
      // files that are not needed do no harm; the next command tries again
    }
  }

  private List<String> ids(PacksFile packs) {
    PackSet set = local(packs);
    return set == null ? List.of() : List.of(set.id());
  }

  /** The set of packs as far as their files are there, without building anything. */
  private @Nullable PackSet local(PacksFile packs) {
    List<Stored> installed = new ArrayList<>();
    Map<String, Path> definitions = new HashMap<>();
    for (Pack pack : packs.packs()) {
      Stored stored = store.local(pack);
      if (stored != null) {
        installed.add(stored);
        addDefinitions(definitions, stored);
      }
    }
    for (Kept kept : packs.kept()) {
      Stored stored = store.local(kept.pack());
      if (stored != null) {
        try {
          addKept(definitions, kept, stored);
        } catch (PackException e) {
          // reported when the packs are used
        }
      }
    }
    return store.describe(installed, definitions);
  }

  // switching

  private Publisher publisher() {
    return new Publisher(context.stackTools(), context.clock(), this::token, stack::ofeArtifacts);
  }

  /** A short-lived token of the stack's organisation for the OFC; never printed or written. */
  private String token() throws PackException {
    TokenSettings settings = context.tokenSettings();
    try {
      if (settings != null) {
        java.time.Instant now = context.clock().instant();
        return Tokens.mint(
            new Account("off-deploy", null, List.of(Role.OFC_PUBLISH), null, false),
            Audience.OFC,
            settings,
            SigningKeys.read(context.keysFile()).signingKey(now),
            now,
            TOKEN_LIFETIME);
      }
    } catch (TokenFileException e) {
      // reported below
    }
    throw PackException.usage(
        "KEY_FILE_INVALID",
        "no token for the OFC can be made from secrets/token-keys and the settings. Run off-deploy"
            + " check and fix what it reports");
  }

  private static List<Stored> waiting(PackFiles target, @Nullable PacksFile applied) {
    return target.installed().stream()
        .filter(s -> applied == null || !applied.packs().contains(s.pack()))
        .toList();
  }

  /**
   * Finishes a command that was interrupted, or restores the packs from before it (EC-7).
   *
   * @return what {@code packs.yaml} says afterwards
   */
  private PacksFile recover(PacksFile current, Duration timeout) throws PackException {
    if (store.note(SWITCHING) == null) {
      return current;
    }
    PacksFile target = note(SWITCHING);
    if (target != null && store.note(STARTED) == null) {
      record(current, target);
      return target;
    }
    if (running()) {
      progress("An earlier change of the packs was interrupted; restoring the packs before it…");
      PacksFile applied = note(APPLIED);
      PacksFile previous = applied == null ? current : applied;
      PackFiles before = materialize(previous);
      starting(previous);
      stack.use(environment(before.set()));
      Stack.Failure failure = stack.restartForPacks(timeout);
      store.note(SWITCHING, null);
      if (failure != null) {
        throw rollbackFailed("the change that was interrupted", failure);
      }
      store.note(STARTED, null);
    }
    store.note(SWITCHING, null);
    return current;
  }

  /** Records the packs the services became ready with; an interruption is finished later. */
  private void record(PacksFile current, PacksFile next) throws PackException {
    store.note(STARTED, null);
    store.note(APPLIED, next.content());
    if (!next.sameAs(current)) {
      write(next);
    }
    store.note(SWITCHING, null);
  }

  private static PackException rollbackFailed(String what, Stack.Failure failure) {
    return PackException.failed(
        "PACK_ROLLBACK_FAILED",
        what
            + " was undone, but "
            + failure.service()
            + " does not become ready with the previous packs either: "
            + failure.reason()
            + ". "
            + PacksFile.FILE
            + " holds the previous packs. See off-deploy logs "
            + failure.service()
            + ", fix the cause and run off-deploy up");
  }

  /**
   * Applies a change to the running stack, or records it for the next {@code up}.
   *
   * @param what the change, for messages
   */
  private int change(
      PacksFile current,
      PacksFile next,
      boolean restart,
      Duration timeout,
      String what,
      String done)
      throws PackException {
    if (note(APPLIED) == null && current.packs().isEmpty() && current.kept().isEmpty()) {
      store.note(APPLIED, current.content()); // a stack that never had packs
    }
    PacksFile applied = note(APPLIED);
    PackFiles target = materialize(next);
    warnMemory(target);
    if (!restart) {
      write(next);
      say(done + "; nothing was restarted. Run off-deploy up to apply it.");
      return 0;
    }
    PackFiles before = materialize(applied == null ? current : applied);
    say("Queued and running jobs of the OFE end: ofe, runner and ova are restarted.");
    Finding joined = stack.joinNetwork();
    if (joined != null) {
      throw new PackException(joined);
    }
    List<Stored> waiting = waiting(target, applied);
    if (!waiting.isEmpty()) {
      progress("Publishing to the OFC…");
      publisher().publish(store, waiting, timeout);
    }
    starting(next); // before the other note, which alone would mean that they were ready
    store.note(SWITCHING, next.content());
    progress("Restarting ofe, runner and ova…");
    stack.use(environment(target.set()));
    Stack.Failure failure = stack.restartForPacks(timeout);
    if (failure == null) {
      record(current, next);
      say(done + "; ofe, runner and ova are ready.");
      return 0;
    }
    progress(
        failure.service()
            + " did not become ready ("
            + failure.reason()
            + "); restoring the"
            + " previous packs…");
    starting(before.packs());
    stack.use(environment(before.set()));
    Stack.Failure again = stack.restartForPacks(timeout);
    store.note(SWITCHING, null);
    if (again != null) {
      throw rollbackFailed(what, again);
    }
    store.note(STARTED, null);
    throw PackException.failed(
        "PACK_ROLLED_BACK",
        what
            + " was undone, because "
            + failure.service()
            + " did not become ready: "
            + failure.reason()
            + ". The previous packs run again and "
            + PacksFile.FILE
            + " is unchanged");
  }

  private void warnMemory(PackFiles target) {
    long jars = target.installed().stream().filter(s -> s.descriptor().plugin() != null).count();
    Finding memory = PackRegistration.memory(context.environment().values(), Math.toIntExact(jars));
    if (memory != null) {
      report(memory);
    }
  }

  // commands

  /**
   * {@code pack install}.
   *
   * @param name the pack
   * @param version the version
   * @param noRestart whether to leave applying it to the next {@code up}
   * @param timeout how long to wait for the services
   * @return the exit code
   */
  public int install(PackName name, String version, boolean noRestart, Duration timeout) {
    String owners = context.environment().values().getOrDefault(PackRegistration.PACK_OWNERS, "");
    if (!PackRegistration.allowed(owners, name)) {
      return report(PackRegistration.ownerNotAllowed(name, 1));
    }
    return work(timeout, current -> install(current, name, version, noRestart, timeout));
  }

  private int install(
      PacksFile current, PackName name, String version, boolean noRestart, Duration timeout)
      throws PackException {
    Pack old = current.find(name).orElse(null);
    boolean restart = !noRestart && running();
    if (old != null && old.version().equals(version)) {
      if (isApplied(old)) {
        say(old + " is installed already; nothing was changed.");
        return 0;
      }
      if (!restart) {
        say(old + " is installed already and waits for off-deploy up; nothing was changed.");
        return 0;
      }
      return change(current, current, true, timeout, "installing " + old, "Installed " + old);
    }
    progress("Downloading and verifying " + name + "@" + version + "…");
    Stored stored =
        store.fetch(name, version, current.release(name, version).map(Pack::sums).orElse(null));
    Finding tooNew = PackRegistration.needsNewerOfe(stored, 1);
    if (tooNew != null) {
      throw new PackException(tooNew);
    }
    Pack pack = stored.pack();
    say(
        "Source: https://github.com/"
            + name
            + "/releases/tag/v"
            + version
            + " (SHA256SUMS sha-256:"
            + pack.sums()
            + "), attested by a workflow of that repository for the tag v"
            + version
            + ".");
    if (stored.descriptor().plugin() != null) {
      say(
          "Its plug-in JAR "
              + stored.descriptor().plugin()
              + " runs in your stack and is as trusted as the OFE's signing key.");
    } else {
      say("It has no plug-in JAR; one would be as trusted as the OFE's signing key.");
    }
    List<Definition> replaced = old == null ? List.of() : definitions(old);
    PacksFile next = current.with(pack, stored.definitions(), replaced);
    return change(
        current,
        next,
        restart,
        timeout,
        "installing " + pack,
        "Installed " + pack + (old == null ? "" : ", replacing " + old.version()));
  }

  /** The definitions of an installed pack; downloads it if its files are missing. */
  private List<Definition> definitions(Pack pack) throws PackException {
    Stored stored = store.local(pack);
    return (stored == null ? store.fetch(pack.name(), pack.version(), pack.sums()) : stored)
        .definitions();
  }

  /**
   * {@code pack remove}.
   *
   * @param name the pack
   * @param confirmed whether {@code --yes} was given
   * @param noRestart whether to leave applying it to the next {@code up}
   * @param timeout how long to wait for the services
   * @return the exit code
   */
  public int remove(PackName name, boolean confirmed, boolean noRestart, Duration timeout) {
    if (!confirmed) {
      try {
        Pack pack = installed(PacksFile.read(file), name);
        return report(
            Finding.error(
                "CONFIRMATION_REQUIRED",
                "pack remove would take the plug-in JAR and the artifacts of "
                    + pack
                    + " away from the OFE and its runner"
                    + (noRestart
                        ? " at the next off-deploy up"
                        : " and restart ofe, runner and ova, which ends queued and running jobs")
                    + "; its definitions and profiles stay in the OFC, and the OVA keeps"
                    + " supporting its definitions. Run it again with --yes"));
      } catch (PacksFile.InvalidException e) {
        PackRegistration.invalid(e).forEach(this::report);
        return 2;
      } catch (PackException e) {
        return report(e.finding());
      }
    }
    return work(
        timeout,
        current -> {
          Pack pack = installed(current, name);
          boolean restart = !noRestart && running();
          return change(
              current,
              current.without(pack, definitions(pack)),
              restart,
              timeout,
              "removing " + pack,
              "Removed " + pack + " (its definitions stay supported)");
        });
  }

  private static Pack installed(PacksFile current, PackName name) throws PackException {
    return current
        .find(name)
        .orElseThrow(() ->
            PackException.usage(
                "PACK_UNKNOWN",
                "the pack " + name + " is not installed. See off-deploy pack list"));
  }

  /**
   * {@code pack list}.
   *
   * @param json whether to print one JSON document
   * @param timeout how long to wait for the services if an interrupted change has to be undone
   * @param undo whether to undo it; not while {@code .env} names another release than the services
   *     run with, because undoing restarts them
   * @return the exit code
   */
  public int list(boolean json, Duration timeout, boolean undo) {
    return work(
        timeout,
        undo,
        current -> {
          List<Map<String, Object>> packs = new ArrayList<>();
          for (Pack pack : current.packs()) {
            Stored stored = store.local(pack);
            packs.add(
                entry(
                    pack,
                    isApplied(pack) ? "installed" : "waiting",
                    stored == null
                        ? null
                        : stored.definitions().stream().map(Definition::id).toList()));
          }
          for (Kept kept : current.kept()) {
            packs.add(
                entry(
                    kept.pack(),
                    "removed",
                    kept.definitions().stream().map(Definition::id).toList()));
          }
          boolean pending = pending(current);
          if (json) {
            Map<String, Object> document = new LinkedHashMap<>();
            document.put("packs", packs);
            document.put("waitingForUp", pending);
            say(JSON.writeValueAsString(document));
            return 0;
          }
          if (packs.isEmpty()) {
            say("No check pack is installed.");
          } else {
            print(packs);
          }
          if (pending) {
            say("Changes wait for off-deploy up.");
          }
          return 0;
        });
  }

  private static Map<String, Object> entry(
      Pack pack, String state, @Nullable List<String> definitions) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("name", pack.name().toString());
    entry.put("version", pack.version());
    entry.put("state", state);
    entry.put("definitions", definitions);
    return entry;
  }

  private void print(List<Map<String, Object>> packs) {
    for (Map<String, Object> pack : packs) {
      String state =
          switch (String.valueOf(pack.get("state"))) {
            case "waiting" -> "waiting for up";
            case "removed" -> "removed, definitions kept";
            default -> "installed";
          };
      say(pack.get("name") + "  " + pack.get("version") + "  " + state);
      if (pack.get("definitions") instanceof List<?> definitions) {
        definitions.forEach(id -> say("  " + id));
      } else {
        say("  (its files are missing; off-deploy up downloads them)");
      }
    }
  }

  /**
   * {@code up} with the packs {@code packs.yaml} lists: rebuilds missing files before anything is
   * started, and publishes the packs that wait once every service is ready.
   *
   * @param timeout how long to wait for the services
   * @param beforeStart runs right before the services start
   * @return the exit code
   */
  public int up(Duration timeout, Stack.BeforeStart beforeStart) {
    PacksFile current;
    try {
      current = PacksFile.read(file);
    } catch (PacksFile.InvalidException e) {
      PackRegistration.invalid(e).forEach(this::report);
      return 2;
    }
    try {
      PacksFile applied = note(APPLIED);
      PackFiles target = materialize(current);
      if (target.downloaded()) {
        // check could not see these files before
        for (Stored stored : target.installed()) {
          Finding tooNew = PackRegistration.needsNewerOfe(stored, 2);
          if (tooNew != null) {
            return report(stack.described(tooNew));
          }
        }
        warnMemory(target);
      }
      stack.use(environment(target.set()));
      List<Stored> waiting = waiting(target, applied);
      String names = String.join(", ", waiting.stream().map(s -> s.pack().toString()).toList());
      int code =
          stack.up(
              timeout,
              environment -> {
                Finding refused = beforeStart.run(environment);
                return refused == null ? startingAll(current) : refused;
              },
              () -> {
                try {
                  publisher().publish(store, waiting, timeout);
                  return null;
                } catch (PackException e) {
                  return e.finding();
                }
              },
              waiting.isEmpty()
                  ? ""
                  : "This start applies the check pack"
                      + (waiting.size() == 1 ? " " : "s ")
                      + names
                      + "; if it is the cause, remove it with off-deploy pack remove");
      if (code == 0 && pending(current)) {
        store.note(APPLIED, current.content());
        waiting.forEach(s -> say("Check pack " + s.pack() + " is applied."));
      }
      if (code == 0) {
        store.note(STARTED, null);
      }
      return code;
    } catch (PackException e) {
      return report(stack.described(e.finding()));
    } finally {
      tidy();
    }
  }

  /**
   * Whether this release can use the packs {@code packs.yaml} lists; downloads missing files first.
   * Changes neither the stack nor {@code packs.yaml}.
   *
   * @return the errors, one per pack this release cannot use
   */
  public List<Finding> prepare() {
    List<Finding> refused = new ArrayList<>();
    try {
      PacksFile current = PacksFile.read(file);
      for (Stored stored : materialize(current).installed()) {
        Finding tooNew = PackRegistration.needsNewerOfe(stored, 2);
        if (tooNew != null) {
          refused.add(tooNew);
        }
      }
    } catch (PacksFile.InvalidException e) {
      refused.addAll(PackRegistration.invalid(e));
    } catch (PackException e) {
      refused.add(e.finding());
    }
    return refused;
  }

  /** Notes that {@code up} starts the services with packs.yaml, whatever was interrupted before. */
  private @Nullable Finding startingAll(PacksFile current) {
    try {
      PacksFile interrupted = note(SWITCHING);
      if (interrupted != null) {
        starting(interrupted);
      }
      if (pending(current)) {
        starting(current);
      }
      store.note(SWITCHING, null);
      return null;
    } catch (PackException e) {
      return e.finding();
    }
  }

  /**
   * The environment as {@code up} would use it, for {@code config}; downloads and builds nothing.
   *
   * @return the environment; with a warning if files of a pack are missing
   */
  public StackEnvironment view() {
    try {
      PacksFile current = PacksFile.read(file);
      for (Pack pack : current.packs()) {
        if (store.local(pack) == null) {
          report(
              Finding.warning(
                  "PACK_FILES_MISSING",
                  "the files of "
                      + pack
                      + " are missing, so the configuration is shown without them. Run off-deploy"
                      + " up to download them"));
        }
      }
      return environment(local(current));
    } catch (PacksFile.InvalidException e) {
      PackRegistration.invalid(e).forEach(this::report);
      return context.environment();
    }
  }
}
