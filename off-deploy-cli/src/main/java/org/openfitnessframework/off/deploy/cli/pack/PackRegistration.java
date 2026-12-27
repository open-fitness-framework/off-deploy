package org.openfitnessframework.off.deploy.cli.pack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.deploy.cli.folder.Finding;
import org.openfitnessframework.off.deploy.cli.folder.FolderCheck;
import org.openfitnessframework.off.deploy.cli.folder.FolderRegistration;
import org.openfitnessframework.off.deploy.cli.folder.FolderState;
import org.openfitnessframework.off.deploy.cli.folder.OfeRegistration;
import org.openfitnessframework.off.deploy.cli.folder.Setting;
import org.openfitnessframework.off.deploy.cli.folder.SettingsGroup;
import org.openfitnessframework.off.deploy.cli.folder.StackRegistration;
import org.openfitnessframework.off.deploy.cli.pack.PackStore.Stored;
import org.openfitnessframework.off.deploy.cli.pack.PacksFile.Pack;

/** PROJ-9's setting, file and checks: the allowed owners of packs and {@code packs.yaml}. */
public final class PackRegistration implements FolderRegistration {

  /** The GitHub owners whose packs may be installed. */
  public static final String PACK_OWNERS = "PACK_OWNERS";

  private static final SettingsGroup PACKS = new SettingsGroup("Check packs", 45);
  private static final long MIB = 1024L * 1024;
  private static final Pattern OFE_IMAGE =
      Pattern.compile("/off-engine:([0-9]+\\.[0-9]+\\.[0-9]+)@");

  /** Creates the registration (for the ServiceLoader). */
  public PackRegistration() {}

  @Override
  public List<Setting> settings() {
    return List.of(
        new Setting(
            PACK_OWNERS,
            PACKS,
            "The GitHub owners whose check packs may be installed, separated by commas; a pack's"
                + " plug-in JAR is as trusted as the OFE's signing key",
            PackName.DEFAULT_OWNER,
            PackName.DEFAULT_OWNER,
            PackName.DEFAULT_OWNER + ",example-agency",
            PackRegistration::owners,
            true));
  }

  private static @Nullable String owners(String value) {
    for (String owner : value.split(",", -1)) {
      if (!PackName.validOwner(owner.strip())) {
        return "be GitHub owners separated by commas";
      }
    }
    return null;
  }

  @Override
  public Map<String, String> files() {
    return Map.of(PacksFile.FILE, new String(PacksFile.empty().content(), StandardCharsets.UTF_8));
  }

  @Override
  public List<String> ignored() {
    return List.of(PackStore.FOLDER + "/");
  }

  @Override
  public List<FolderCheck> folderChecks() {
    return List.of(PackRegistration::check);
  }

  private static void check(FolderState state, List<Finding> findings) {
    if (state.setup()) {
      return; // setup only creates a missing packs.yaml
    }
    PacksFile file;
    try {
      file = PacksFile.read(state.folder().resolve(PacksFile.FILE));
    } catch (PacksFile.InvalidException e) {
      findings.addAll(invalid(e));
      return;
    }
    String owners = state.values().getOrDefault(PACK_OWNERS, "");
    PackStore store =
        new PackStore(state.folder(), state.tools().owners(), null, PackTools.system());
    int jars = 0;
    for (Pack pack : file.packs()) {
      if (!owners.isEmpty() && !allowed(owners, pack.name())) {
        findings.add(ownerNotAllowed(pack.name(), 2));
      }
      Stored stored = store.local(pack); // missing files are rebuilt, and checked again, by up
      if (stored != null) {
        Finding tooNew = needsNewerOfe(stored, 2);
        if (tooNew != null) {
          findings.add(tooNew);
        }
        jars += stored.descriptor().plugin() == null ? 0 : 1;
      }
    }
    Finding memory = memory(state.values(), jars);
    if (memory != null) {
      findings.add(memory);
    }
  }

  static List<Finding> invalid(PacksFile.InvalidException e) {
    return e.problems().stream()
        .map(problem ->
            Finding.error(
                "PACKS_INVALID",
                PacksFile.FILE + ": " + problem + ". Fix the entry, or restore the file from git"))
        .toList();
  }

  static boolean allowed(String owners, PackName pack) {
    for (String owner : owners.split(",", -1)) {
      if (owner.strip().toLowerCase(Locale.ROOT).equals(pack.owner().toLowerCase(Locale.ROOT))) {
        return true;
      }
    }
    return false;
  }

  static Finding ownerNotAllowed(PackName pack, int exitCode) {
    return new Finding(
        Finding.Level.ERROR,
        "PACK_OWNER_NOT_ALLOWED",
        "the owner "
            + pack.owner()
            + " of the pack "
            + pack
            + " is not in "
            + PACK_OWNERS
            + ". Add the owner to "
            + PACK_OWNERS
            + " in .env only if you trust it like the OFE's signing key"
            + (exitCode == 2 ? ", or remove the pack with off-deploy pack remove" : ""),
        exitCode,
        false);
  }

  /** The OFE the bundle pins. */
  static String ofeVersion() {
    try (InputStream in = PackRegistration.class.getResourceAsStream("/bundle/compose.yml")) {
      if (in != null) {
        Matcher matcher = OFE_IMAGE.matcher(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        if (matcher.find()) {
          return matcher.group(1);
        }
      }
    } catch (IOException e) {
      // the bundle is part of the release, as below
    }
    throw new IllegalStateException("the bundle names no released OFE");
  }

  static @Nullable Finding needsNewerOfe(Stored stored, int exitCode) {
    String minimum = stored.descriptor().minimumOfeVersion();
    String ofe = ofeVersion();
    if (compare(minimum, ofe) <= 0) {
      return null;
    }
    return new Finding(
        Finding.Level.ERROR,
        "PACK_NEEDS_NEWER_OFE",
        stored.pack()
            + " needs the OFE "
            + minimum
            + " or later, but this off-deploy release has the OFE "
            + ofe
            + ". Use a later off-deploy release or an earlier version of the pack",
        exitCode,
        false);
  }

  /** Compares versions of three numbers. */
  static int compare(String left, String right) {
    String[] a = left.split("\\.", -1);
    String[] b = right.split("\\.", -1);
    for (int i = 0; i < 3; i++) {
      int order = Integer.compare(Integer.parseInt(a[i]), Integer.parseInt(b[i]));
      if (order != 0) {
        return order;
      }
    }
    return 0;
  }

  /** The OFE's sizing rule: the runner itself, the built-in checks and one worker per JAR. */
  static @Nullable Finding memory(Map<String, String> values, int jars) {
    String value = values.getOrDefault(OfeRegistration.RUNNER_MEMORY, "");
    if (jars == 0 || value.isEmpty() || StackRegistration.memoryLimit(value) != null) {
      return null;
    }
    long needed = 662 + (1L + jars) * 918;
    if (StackRegistration.memoryBytes(value) >= needed * MIB) {
      return null;
    }
    return Finding.warning(
        "RUNNER_MEMORY_LOW",
        OfeRegistration.RUNNER_MEMORY
            + " is "
            + value
            + ", but a job that uses the checks of all "
            + jars
            + " packs with a plug-in needs "
            + needed
            + "M; the runner may end such a job for lack of memory. Set "
            + OfeRegistration.RUNNER_MEMORY
            + "="
            + needed
            + "M in .env if the host has the memory, and run off-deploy up");
  }
}
