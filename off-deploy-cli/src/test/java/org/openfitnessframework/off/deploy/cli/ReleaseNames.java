package org.openfitnessframework.off.deploy.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openfitnessframework.off.deploy.cli.folder.Registry;
import org.openfitnessframework.off.deploy.cli.folder.Secret;
import org.openfitnessframework.off.deploy.cli.folder.Setting;
import picocli.CommandLine.Model.CommandSpec;

/**
 * Every name of the release the documentation may use, taken from the code itself (PROJ-13).
 *
 * @param command the command {@code off-deploy} with its subcommands and options
 * @param settings the settings
 * @param secrets the files in {@code secrets/}; one that ends in {@code -} has a time after it
 * @param operatorSecrets the secrets {@code secret set} takes
 * @param codes the error codes
 */
record ReleaseNames(
    CommandSpec command,
    Set<String> settings,
    Set<String> secrets,
    Set<String> operatorSecrets,
    Set<String> codes) {

  /** What the CLI writes into {@code secrets/} besides the registered secrets. */
  private static final List<String> NOTES =
      List.of(".release.json", ".lock", ".restore-incomplete", ".restore");

  /** The end of the name of a signing key that was moved aside; a time follows. */
  private static final String REPLACED = ".replaced-";

  /** The code of an error, where one is made; there is no register of them. */
  private static final Pattern CODE =
      Pattern.compile(
          "(?:\\b(?:Finding\\.\\w+|PackException\\.\\w+|\\w*[eE]rror|failed|failure|notReady|usage"
              + "|\\w*Exception)\\(\\s*|Level\\.\\w+,\\s*|_INCOMPLETE = |[?:]\\s*)"
              + "\"([A-Z][A-Z0-9]*(?:_[A-Z0-9]+)*)\"");

  private static final Pattern WRAPPER_CODE = Pattern.compile("\"ERROR ([A-Z][A-Z0-9_]*):");

  static ReleaseNames load() throws IOException {
    Path root = Path.of("..");
    Registry registry = Registry.load();
    StringBuilder source = new StringBuilder();
    for (String module : List.of("off-deploy-cli", "off-deploy-token")) {
      try (Stream<Path> files = Files.walk(root.resolve(module).resolve("src/main/java"))) {
        for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
          source.append(Files.readString(file));
        }
      }
    }
    Set<String> codes = found(CODE, source);
    codes.addAll(found(WRAPPER_CODE, Files.readString(root.resolve("scripts/off-deploy"))));

    Set<String> secrets = names(registry.secrets().stream().map(Secret::fileName).toList());
    for (String note : NOTES) {
      if (source.indexOf('"' + note + '"') < 0) {
        throw new AssertionError("the CLI no longer writes secrets/" + note);
      }
      secrets.add(note);
    }
    if (source.indexOf('"' + REPLACED + '"') < 0) {
      throw new AssertionError("the CLI no longer moves a signing key aside as " + REPLACED);
    }
    secrets.add("ofe-signing-key" + REPLACED);
    return new ReleaseNames(
        CommandSpec.forAnnotatedObject(new OffDeployCommand(), new Factory()),
        names(registry.settings().stream().map(Setting::name).toList()),
        secrets,
        names(
            registry.secrets().stream()
                .filter(secret -> !secret.generated())
                .map(Secret::fileName)
                .toList()),
        codes);
  }

  private static Set<String> names(Collection<String> names) {
    return new TreeSet<>(names);
  }

  private static Set<String> found(Pattern pattern, CharSequence text) {
    return pattern
        .matcher(text)
        .results()
        .map(result -> result.group(1))
        .collect(Collectors.toCollection(TreeSet::new));
  }

  /** Whether there is such a file in {@code secrets/}; {@code <time>} stands for any time. */
  boolean hasSecret(String name) {
    Matcher timed = Pattern.compile("(.*-)<[^>]*>").matcher(name);
    return secrets.contains(timed.matches() ? timed.group(1) : name);
  }

  /** Makes the commands without running anything. */
  private static final class Factory implements picocli.CommandLine.IFactory {
    @Override
    public <K> K create(Class<K> type) throws Exception {
      try {
        return type.cast(
            type.getDeclaredConstructor(CliContext.class).newInstance((CliContext) null));
      } catch (NoSuchMethodException e) {
        // commands without surroundings, and picocli's own classes
      }
      return picocli.CommandLine.defaultFactory().create(type);
    }
  }
}
