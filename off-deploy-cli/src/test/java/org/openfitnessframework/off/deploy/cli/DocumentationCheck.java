package org.openfitnessframework.off.deploy.cli;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.Model.PositionalParamSpec;

/**
 * Compares Markdown pages with the names of the release (PROJ-13): commands, options, settings,
 * error codes, files in {@code secrets/} and links into this repository. And the other way round:
 * every command and setting has to be on a page of the guide.
 *
 * <p>A page names what does not belong to off-deploy, such as a setting of a service or an example
 * of a wrong name, in a comment in its source: {@code <!-- not-off-deploy: OFC_LOG_LEVEL -->}. It
 * counts for the whole page; one that is not needed is a finding too.
 */
final class DocumentationCheck {

  private static final String REPOSITORY = "https://github.com/open-fitness-framework/off-deploy/";
  private static final String RAW =
      "https://raw.githubusercontent.com/open-fitness-framework/off-deploy/";

  private static final Pattern MARK = Pattern.compile("<!--\\s*not-off-deploy:(.*?)-->");
  private static final Pattern SPAN = Pattern.compile("(`+)(.+?)\\1");
  private static final Pattern NAME =
      Pattern.compile("(?<![A-Za-z0-9_$])[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+(?![A-Za-z0-9_])");
  private static final Pattern WORD = Pattern.compile("[A-Z][A-Z0-9]{2,}");
  private static final Pattern ASSIGNMENT = Pattern.compile("^(?:export )?([A-Z][A-Z0-9_]*)=.*");
  private static final Pattern SECRET =
      Pattern.compile("(?<![\\w-])secrets/([\\w.-]*\\w(?:-<[^>]*>)?)");
  private static final Pattern LINK = Pattern.compile("\\]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)");
  private static final Pattern ADDRESS = Pattern.compile("https?://[^\\s\"'`)>]+");

  /** {@code off-deploy} where a shell expects a command. */
  private static final Pattern IN_SHELL =
      Pattern.compile("(?:^|[|;&(]|\\b(?:then|do|else|sudo)\\b)\\s*off-deploy(?=\\s|$)(.*)");

  /** One argument: quoted, a placeholder, or a word up to what ends the command. */
  private static final Pattern ARGUMENT =
      Pattern.compile("\\s*((?:\"[^\"]*\"|'[^']*'|<[a-z][^<>]*>|[^\\s|;&()<>\"'`#])+)");

  private final ReleaseNames release;
  private final Predicate<Path> exists;
  private final List<String> findings = new ArrayList<>();
  private final Map<Path, Set<String>> anchors = new HashMap<>();
  private final Set<String> guideCommands = new TreeSet<>();
  private final Set<String> guideSettings = new TreeSet<>();

  // the page being checked
  private Path page = Path.of("");
  private int line;
  private Set<String> marks = Set.of();
  private final Set<String> used = new TreeSet<>();

  private DocumentationCheck(ReleaseNames release, Predicate<Path> exists) {
    this.release = release;
    this.exists = exists;
  }

  /**
   * Checks pages.
   *
   * @param release the names of the release
   * @param pages the pages' texts by their path from the repository's root
   * @param guide the folder of the guide
   * @param exists whether the repository has a file or folder
   * @return the findings, each with file and line; empty when all is well
   */
  static List<String> check(
      ReleaseNames release, Map<Path, String> pages, Path guide, Predicate<Path> exists) {
    DocumentationCheck check = new DocumentationCheck(release, exists);
    Map<Path, String> sorted = new TreeMap<>(pages);
    sorted.forEach((path, text) -> check.anchors.put(path, anchors(text)));
    sorted.forEach((path, text) -> check.page(path, text, path.startsWith(guide)));
    check.missing(guide);
    return check.findings;
  }

  private void report(String message) {
    findings.add(page + ":" + line + ": " + message);
  }

  // one page

  private void page(Path path, String text, boolean inGuide) {
    page = path;
    used.clear();
    Map<String, Integer> marked = new TreeMap<>();
    List<String> lines = text.lines().toList();
    for (int i = 0; i < lines.size(); i++) {
      Matcher mark = MARK.matcher(lines.get(i));
      while (mark.find()) {
        for (String name : mark.group(1).split(",", -1)) {
          marked.put(name.strip(), i + 1);
        }
      }
    }
    marks = marked.keySet();
    Set<String> commands = new TreeSet<>();
    Set<String> settings = new TreeSet<>();
    String fence = null;
    for (int i = 0; i < lines.size(); i++) {
      line = i + 1;
      String current = lines.get(i);
      if (current.strip().startsWith("```")) {
        fence = fence == null ? current.strip().substring(3).strip() : null;
        continue;
      }
      if (fence != null) {
        StringBuilder whole = new StringBuilder(current);
        while (fence.equals("sh") && whole.toString().endsWith("\\") && i + 1 < lines.size()) {
          whole.setLength(whole.length() - 1);
          whole.append(' ').append(lines.get(++i));
        }
        if (fence.equals("sh")) {
          shell(whole.toString().strip(), commands);
        }
        names(whole.toString(), settings);
        Matcher assignment = ASSIGNMENT.matcher(whole.toString().strip());
        if (!fence.equals("sh") && assignment.matches()) {
          setting(assignment.group(1), settings);
        }
        addresses(whole.toString());
      } else {
        String prose = MARK.matcher(current).replaceAll("");
        Matcher span = SPAN.matcher(prose);
        while (span.find()) {
          span(span.group(2).strip(), commands, settings);
        }
        names(prose, settings);
        addresses(prose);
        links(prose);
      }
    }
    marked.forEach((name, where) -> {
      line = where;
      if (!used.contains(name)) {
        report("the mark not-off-deploy: " + name + " is not needed");
      }
    });
    if (inGuide) {
      guideCommands.addAll(commands);
      guideSettings.addAll(settings);
    }
  }

  private boolean marked(String name) {
    if (marks.contains(name)) {
      used.add(name);
      return true;
    }
    return false;
  }

  // commands

  private void shell(String text, Set<String> commands) {
    Matcher start = IN_SHELL.matcher(text);
    int from = 0;
    while (start.find(from)) {
      command(start.group(1), commands);
      from = start.start(1);
    }
  }

  /** Inline code: a command, with or without {@code off-deploy}, an option or a single name. */
  private void span(String text, Set<String> commands, Set<String> settings) {
    if (text.startsWith("off-deploy ")) {
      shell(text, commands);
    } else if (text.startsWith("--")) {
      String option = text.split("[ =]", 2)[0];
      if (!hasOption(release.command(), option) && !marked(option)) {
        report("no command has the option " + option);
      }
    } else if (text.contains(" ")
        && release.command().subcommands().containsKey(text.split(" ", 2)[0])) {
      command(" " + text, commands);
    }
    Matcher assignment = ASSIGNMENT.matcher(text);
    if (assignment.matches()) {
      setting(assignment.group(1), settings);
    } else if (WORD.matcher(text).matches() && !release.codes().contains(text)) {
      setting(text, settings);
    }
  }

  private static boolean hasOption(CommandSpec command, String option) {
    return command.findOption(option) != null
        || command.subcommands().values().stream()
            .anyMatch(sub -> hasOption(sub.getCommandSpec(), option));
  }

  /** Checks the arguments after {@code off-deploy}. */
  private void command(String arguments, Set<String> commands) {
    List<String> words = new ArrayList<>();
    Matcher argument = ARGUMENT.matcher(arguments);
    while (argument.lookingAt()) {
      words.add(argument.group(1));
      argument.region(argument.end(), arguments.length());
    }
    CommandSpec spec = release.command();
    int values = 0;
    boolean known = true;
    for (int i = 0; i < words.size(); i++) {
      String word = words.get(i);
      if (word.startsWith("-") && word.length() > 1) {
        String name = word.split("=", 2)[0];
        OptionSpec option = spec.findOption(name);
        // the wrapper takes --dir away from every command
        if (option == null && !name.equals("--dir")) {
          report(title(spec) + " has no option " + name);
        }
        boolean takesValue = option == null || option.arity().max() > 0;
        if (takesValue && !word.contains("=")) {
          i++;
        }
        continue;
      }
      if (values == 0 && spec.subcommands().containsKey(word)) {
        spec = spec.subcommands().get(word).getCommandSpec();
        if (spec.usageMessage().hidden()) {
          report(title(spec) + " is not a command for operators");
          known = false;
        }
        continue;
      }
      if (positionals(spec) == 0 && !spec.subcommands().isEmpty()) {
        if (!word.startsWith("<")) {
          report(title(spec) + " has no command " + word);
        }
        return;
      }
      values++;
      if (title(spec).equals("off-deploy secret set")
          && !word.startsWith("<")
          && !release.operatorSecrets().contains(word)) {
        report("off-deploy secret set does not take " + word);
      }
    }
    if (values > positionals(spec)) {
      report(title(spec) + " takes " + positionals(spec) + " arguments, not " + values);
    }
    if (known && spec.parent() != null) {
      commands.add(title(spec));
    }
  }

  private static int positionals(CommandSpec spec) {
    int most = 0;
    for (PositionalParamSpec parameter : spec.positionalParameters()) {
      int max = parameter.arity().max();
      // secret set declares a list only to refuse a value on the command line
      most += spec.name().equals("set") ? 1 : Math.max(1, Math.min(max, 1000));
    }
    return most;
  }

  private static String title(CommandSpec spec) {
    CommandSpec parent = spec.parent();
    return parent == null ? spec.name() : title(parent) + " " + spec.name();
  }

  // names

  private void setting(String name, Set<String> settings) {
    if (release.settings().contains(name)) {
      settings.add(name);
    } else if (!marked(name)) {
      report(name + " is not a setting");
    }
  }

  /** Settings, codes and files in secrets anywhere in a line, but not inside an address. */
  private void names(String text, Set<String> settings) {
    String plain = ADDRESS.matcher(text).replaceAll(" ");
    Matcher name = NAME.matcher(plain);
    while (name.find()) {
      String found = name.group();
      if (release.settings().contains(found)) {
        settings.add(found);
      } else if (!release.codes().contains(found) && !marked(found)) {
        report(found + " is neither a setting nor an error code");
      }
    }
    Matcher secret = SECRET.matcher(plain);
    while (secret.find()) {
      if (!release.hasSecret(secret.group(1)) && !marked("secrets/" + secret.group(1))) {
        report("there is no secrets/" + secret.group(1));
      }
    }
  }

  // links

  private void links(String text) {
    Matcher link = LINK.matcher(text);
    while (link.find()) {
      String target = link.group(1);
      if (target.startsWith("https:") || target.startsWith("http:")) {
        continue; // checked with the addresses
      }
      String[] parts = target.split("#", 2);
      Path parent = page.getParent();
      Path path =
          parts[0].isEmpty()
              ? page
              : (parent == null ? Path.of(parts[0]) : parent.resolve(parts[0])).normalize();
      target(target, path, parts.length > 1 ? parts[1] : null);
    }
  }

  /** Addresses of files in this repository, whatever the release they name. */
  private void addresses(String text) {
    Matcher address = ADDRESS.matcher(text);
    while (address.find()) {
      String found = address.group();
      String rest = null;
      if (found.startsWith(RAW)) {
        rest = found.substring(RAW.length());
      } else if (found.startsWith(REPOSITORY)) {
        Matcher file = Pattern.compile("(?:blob|tree|raw)/(.*)").matcher(found);
        if (file.find(REPOSITORY.length())) {
          rest = file.group(1);
        }
      }
      if (rest != null) {
        String[] parts = rest.replaceFirst("^[^/]*/?", "").split("#", 2);
        target(found, Path.of(parts[0]), parts.length > 1 ? parts[1] : null);
      }
    }
  }

  private void target(String link, Path path, @Nullable String anchor) {
    if (!anchors.containsKey(path) && !exists.test(path)) {
      report("the link " + link + " leads to no file of this repository");
    } else if (anchor != null
        && anchors.containsKey(path)
        && !Set.copyOf(anchors.get(path)).contains(anchor)) {
      report("the link " + link + " leads to no heading of " + path);
    }
  }

  /** The anchors GitHub gives the headings of a page. */
  static Set<String> anchors(String text) {
    Set<String> found = new TreeSet<>();
    Map<String, Integer> seen = new HashMap<>();
    boolean code = false;
    for (String current : text.lines().toList()) {
      if (current.strip().startsWith("```")) {
        code = !code;
      } else if (!code && current.matches("#{1,6} .*")) {
        String slug =
            current
                .replaceFirst("^#+ +", "")
                .replaceAll("\\[([^]]*)]\\([^)]*\\)", "$1")
                .strip()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}_ -]", "")
                .replace(' ', '-');
        int before = seen.merge(slug, 1, Integer::sum) - 1;
        found.add(before == 0 ? slug : slug + "-" + before);
      }
    }
    return found;
  }

  // the other direction

  private void missing(Path guide) {
    List<String> commands = new ArrayList<>();
    runnable(release.command(), commands);
    for (String command : commands) {
      if (!guideCommands.contains(command)) {
        findings.add(guide + ": no page mentions the command " + command);
      }
    }
    for (String setting : release.settings()) {
      if (!guideSettings.contains(setting)) {
        findings.add(guide + ": no page mentions the setting " + setting);
      }
    }
  }

  /** The commands an operator can run; one that only groups others is none. */
  private static void runnable(CommandSpec spec, List<String> commands) {
    for (Map.Entry<String, picocli.CommandLine> entry : spec.subcommands().entrySet()) {
      CommandSpec sub = entry.getValue().getCommandSpec();
      if (sub.usageMessage().hidden() || entry.getKey().equals("help")) {
        continue;
      }
      if (sub.userObject() instanceof java.util.concurrent.Callable<?>
          || sub.subcommands().isEmpty()) {
        commands.add(title(sub));
      }
      runnable(sub, commands);
    }
  }
}
