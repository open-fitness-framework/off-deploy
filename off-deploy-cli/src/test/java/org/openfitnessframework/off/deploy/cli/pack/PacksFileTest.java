package org.openfitnessframework.off.deploy.cli.pack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openfitnessframework.off.deploy.cli.pack.PacksFile.Definition;
import org.openfitnessframework.off.deploy.cli.pack.PacksFile.Kept;
import org.openfitnessframework.off.deploy.cli.pack.PacksFile.Pack;

class PacksFileTest {

  private static final String SUM = "ab".repeat(32);
  private static final Definition ONE = new Definition("https://x/1", "11".repeat(32));
  private static final Definition TWO = new Definition("https://x/\"2\\", "22".repeat(32));

  private static Pack pack(String name, String version) {
    return new Pack(new PackName("owner", name), version, SUM);
  }

  @Test
  void writesWhatItReads() throws Exception {
    PacksFile file =
        new PacksFile(
            "# mine\n",
            List.of(pack("a", "1.0.0"), pack("b", "2.0.0-rc.1")),
            List.of(new Kept(pack("a", "0.9.0"), List.of(ONE, TWO))));
    PacksFile read = PacksFile.parse(file.content());
    assertThat(read).isEqualTo(file);
    assertThat(PacksFile.parse(PacksFile.empty().content())).isEqualTo(PacksFile.empty());
  }

  @Test
  void aReplacedVersionKeepsOnlyWhatTheNewOneLacks() {
    Pack first = pack("a", "1.0.0");
    Pack second = new Pack(new PackName("Owner", "A"), "2.0.0", SUM);
    PacksFile installed = PacksFile.empty().with(pack("z", "1.0.0"), List.of(), List.of());
    installed = installed.with(first, List.of(ONE, TWO), List.of());

    PacksFile replaced = installed.with(second, List.of(TWO), List.of(ONE, TWO));
    assertThat(replaced.packs()).containsExactly(pack("z", "1.0.0"), second);
    assertThat(replaced.kept()).containsExactly(new Kept(first, List.of(ONE)));

    PacksFile removed = replaced.without(second, List.of(TWO));
    assertThat(removed.packs()).containsExactly(pack("z", "1.0.0"));
    assertThat(removed.kept())
        .containsExactly(new Kept(first, List.of(ONE)), new Kept(second, List.of(TWO)));

    // the same release again, and one of another pack that has the same definition
    assertThat(removed.with(second, List.of(TWO), List.of()).kept())
        .containsExactly(new Kept(first, List.of(ONE)));
    assertThat(removed.with(pack("y", "1.0.0"), List.of(ONE), List.of()).kept()).hasSize(2);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '`',
      value = {
        "[]|it must be a mapping",
        "{|it is not valid YAML",
        "{packs: [], packs: []}|it is not valid YAML",
        "{}|\"packs\" is missing",
        "{packs: {}}|\"packs\" must be a list",
        "{packs: [], other: 1}|\"other\" is not a known key",
        "{packs: [x]}|pack 1: it must be a mapping",
        "{packs: [{name: b, version: 1.0.0, sha256sums: SUM}]}|pack 1: \"name\" must be",
        "{packs: [{name: a/b, version: 1.0, sha256sums: SUM}]}|pack 1 (a/b): \"version\" must be",
        "{packs: [{name: a/b, version: 1.0.0}]}|pack 1 (a/b): \"sha256sums\" must be",
        "{packs: [{name: a/b, version: 1.0.0, sha256sums: SUM, x: 1}]}|pack 1 (a/b): \"x\" is not",
        "{packs: [{name: a/b, version: 1.0.0, sha256sums: SUM},"
            + " {name: A/B, version: 2.0.0, sha256sums: SUM}]}|pack 2 (A/B): the pack is listed twice",
        "{packs: [], kept: [{name: a/b, version: 1.0.0, sha256sums: SUM}]}"
            + "|kept entry 1 (a/b@1.0.0): \"definitions\" must list",
        "{packs: [], kept: [{name: a/b, version: 1.0.0, sha256sums: SUM, definitions: [{id: x}]}]}"
            + "|a definition must have exactly",
        "{packs: [{name: a/b, version: 1.0.0, sha256sums: SUM}], kept: [{name: a/b, version: 1.0.0,"
            + " sha256sums: SUM, definitions: [{id: x, sha256: SUM}]}]}|listed twice",
      })
  void everyBrokenRuleNamesTheEntry(String yaml, String problem) {
    PacksFile.InvalidException e =
        catchThrowableOfType(
            PacksFile.InvalidException.class,
            () -> PacksFile.parse(TestPack.bytes(yaml.replace("SUM", "\"" + SUM + "\""))));
    assertThat(e).isNotNull();
    assertThat(String.join("\n", e.problems())).contains(problem);
  }
}
