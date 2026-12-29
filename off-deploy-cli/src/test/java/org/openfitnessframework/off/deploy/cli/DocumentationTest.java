package org.openfitnessframework.off.deploy.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openfitnessframework.off.deploy.cli.folder.Guide;

/**
 * The README, the operator guide and the page for pack authors name only what the release has, and
 * the guide names all of it (PROJ-13, AC-12 and AC-13); and the check itself finds what it should.
 */
class DocumentationTest {

  private static final Path ROOT = Path.of("..");
  private static final Path GUIDE = Path.of("docs/guide");
  private static final Path README = Path.of("README.md");
  private static final Path PACKS = Path.of("docs/check-packs.md");
  private static final Path EXAMPLE = Path.of("docs/guide/example.md");

  private static ReleaseNames release;

  @BeforeAll
  static void load() throws IOException {
    release = ReleaseNames.load();
  }

  private static Map<Path, String> pages() throws IOException {
    Map<Path, String> pages = new TreeMap<>();
    List<Path> paths = new ArrayList<>(List.of(README, PACKS));
    try (Stream<Path> files = Files.list(ROOT.resolve(GUIDE))) {
      files.map(file -> GUIDE.resolve(file.getFileName())).forEach(paths::add);
    }
    for (Path path : paths) {
      pages.put(path, Files.readString(ROOT.resolve(path)));
    }
    return pages;
  }

  private static boolean exists(Path path) {
    return Files.exists(ROOT.resolve(path));
  }

  // the documentation

  @Test
  void theDocumentationAndTheReleaseAgree() throws Exception {
    assertThat(DocumentationCheck.check(release, pages(), GUIDE, DocumentationTest::exists))
        .isEmpty();
  }

  // AC-8

  @Test
  void theIndexLinksEveryPage() throws Exception {
    Map<Path, String> pages = pages();
    String index = Objects.requireNonNull(pages.get(GUIDE.resolve("README.md")));
    List<String> names =
        pages.keySet().stream()
            .filter(path -> path.startsWith(GUIDE) && !path.endsWith("README.md"))
            .map(path -> path.getFileName().toString())
            .toList();
    assertThat(names).hasSize(10).allSatisfy(name -> assertThat(index).contains("](" + name + ")"));
  }

  // AC-4

  @Test
  void everyStepOfTheQuickStartSaysWhatToSeeAndWhereToLook() throws Exception {
    String readme = Objects.requireNonNull(pages().get(README));
    String steps = readme.substring(readme.indexOf("\n### 1. "), readme.indexOf("\n### Where to"));
    int count = 0;
    for (String step : steps.split("\n### ", -1)) {
      if (!step.isBlank()) {
        count++;
        String after = step.substring(step.indexOf("\n```\n"));
        assertThat(after).as(step.lines().findFirst().orElseThrow()).contains("](docs/guide/");
        assertThat(after).containsPattern("You should see|This stops");
      }
    }
    assertThat(count).isEqualTo(12);
  }

  // AC-7

  @Test
  void theReadmeNamesTheReleaseOnce() throws Exception {
    String readme = Objects.requireNonNull(pages().get(README));
    assertThat(Pattern.compile("(?m)^\\s*release=\\S+$").matcher(readme).results()).hasSize(1);
    // the image, the files of a release and the requests all use the variable
    assertThat(readme).doesNotContainPattern("off-deploy(:|/releases/download/v|/v)\\d");
    assertThat(readme).contains("off-deploy:$release", "download/v$release", "/v$release/examples");
  }

  // AC-11

  @Test
  void everyPageTheCliNamesExists() {
    for (Guide.Page page : Guide.Page.values()) {
      assertThat(exists(Path.of(page.path()))).as(page.path()).isTrue();
    }
  }

  // the check itself

  private static List<String> findings(String text) {
    return DocumentationCheck.check(
            release, Map.of(EXAMPLE, text), GUIDE, DocumentationTest::exists)
        .stream()
        .filter(finding -> !finding.contains("no page mentions"))
        .toList();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "`off-deploy instal`                    | off-deploy has no command instal",
        "`off-deploy pack upgrade x`            | off-deploy pack has no command upgrade",
        "`off-deploy backup-service serve`      | is not a command for operators",
        "`off-deploy up --force`                | off-deploy up has no option --force",
        "`off-deploy down now`                  | off-deploy down takes 0 arguments, not 1",
        "`pack remove a b`                      | off-deploy pack remove takes 1 arguments, not 2",
        "`off-deploy secret set postgres-password` | does not take postgres-password",
        "use `--force`                          | no command has the option --force",
        "OFC_HOSTNAME                           | OFC_HOSTNAME is neither a setting nor an error code",
        "`MODUS=local`                          | MODUS is not a setting",
        "`MODUS`                                | MODUS is not a setting",
        "`PORT_USED`                            | PORT_USED is neither a setting nor an error code",
        "in `secrets/ofe-key`                   | there is no secrets/ofe-key",
        "[a](missing.md)                        | leads to no file",
        "[a](../../docs/none.md)                | leads to no file",
        "[a](#none)                             | leads to no heading",
        "https://github.com/open-fitness-framework/off-deploy/blob/main/none.md | leads to no file",
        "<!-- not-off-deploy: OFC_HOSTNAME -->  | OFC_HOSTNAME is not needed",
        "`MODE` <!-- not-off-deploy: MODE -->   | MODE is not needed"
      })
  void aWrongNameIsFoundWithFileAndLine(String text, String finding) {
    assertThat(findings("# Title\n\n" + text + "\n"))
        .singleElement()
        .asString()
        .startsWith("docs/guide/example.md:3: ")
        .contains(finding);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '~',
      quoteCharacter = '§',
      value = {
        "off-deploy ca > x && off-deploy instal          ~ off-deploy has no command instal",
        "x | off-deploy secret set nothing               ~ does not take nothing",
        "echo $(off-deploy status --yaml)                ~ off-deploy status has no option --yaml",
        "sed -n 's/^HTTPS_PORTS=//p' .env                ~ HTTPS_PORTS is neither"
      })
  void codeBlocksAreCheckedToo(String line, String finding) {
    assertThat(findings("```sh\n" + line + "\n```\n")).singleElement().asString().contains(finding);
  }

  @Test
  void aCommandOverSeveralLinesIsOne() {
    assertThat(findings("```sh\noff-deploy up \\\n  --timeout 5m \\\n  --force\n```\n"))
        .containsExactly("docs/guide/example.md:2: off-deploy up has no option --force");
  }

  @Test
  void whatTheReleaseHasIsFine() {
    assertThat(
            findings(
                """
                # Two words, and `code`!
                ## Again
                ## Again
                `off-deploy up --timeout 5m`, `off-deploy <command> --help`, `restore latest`,
                `off-deploy client add ci --roles a,b --dir x`, `--timeout=5m`, `MODE=domain`,
                `PORT_IN_USE`, `HTTP_PORT`, `secrets/token-keys`, `secrets/.lock`,
                `secrets/ofe-signing-key.replaced-<time>`, [a](#two-words-and-code), [b](#again-1),
                [c](../../README.md), <https://github.com/open-fitness-framework/off-deploy/issues>
                `OFC_HOSTNAME` <!-- not-off-deploy: OFC_HOSTNAME -->
                ```sh
                sudo install -m 0755 off-deploy /usr/local/bin/off-deploy
                x | off-deploy secret set backup-password
                ```
                """))
        .isEmpty();
  }

  // AC-13

  @Test
  void aCommandOrSettingNoPageOfTheGuideMentionsIsFound() {
    List<String> findings =
        DocumentationCheck.check(
            release,
            Map.of(EXAMPLE, "`off-deploy up`, `MODE`\n", README, "`off-deploy down`, `DOMAIN`\n"),
            GUIDE,
            DocumentationTest::exists);

    assertThat(findings)
        .contains(
            "docs/guide: no page mentions the command off-deploy down",
            "docs/guide: no page mentions the command off-deploy backup",
            "docs/guide: no page mentions the command off-deploy backup list",
            "docs/guide: no page mentions the setting DOMAIN")
        .noneMatch(finding -> finding.endsWith("command off-deploy up"))
        .noneMatch(finding -> finding.endsWith("command off-deploy pack"))
        .noneMatch(finding -> finding.contains("backup-service"))
        .noneMatch(finding -> finding.endsWith("setting MODE"));
  }

  @Test
  void theCodesOfTheSourceAreKnown() {
    assertThat(release.codes())
        .contains(
            "PORT_IN_USE",
            "DOCKER_MISSING",
            "RESTORE_INCOMPLETE",
            "MIGRATION_FAILED",
            "USAGE",
            "PACK_ROLLED_BACK",
            "HOST_MEMORY_LOW",
            "SETTING_UNKNOWN",
            "INTERNAL")
        .doesNotContain("STACK_NAME", "APP_VERSION", "UNRESOLVED_DEFINITION");
  }
}
