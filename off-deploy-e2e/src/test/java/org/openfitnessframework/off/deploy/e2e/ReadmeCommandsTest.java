package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The quick start of the README as far as it can be checked without a stack (PROJ-13). */
class ReadmeCommandsTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final List<String> NETWORKS = List.of(QuickStart.VALID, QuickStart.DANGLING_NODE);

  @TempDir Path temp;

  // AC-2

  @Test
  void everyStepIsRunOrNamedAsNotRun() throws Exception {
    List<String> steps = new ArrayList<>(ReadmeCommands.NOT_RUN);
    steps.add(ReadmeCommands.INSTALL_PACK);
    steps.addAll(ReadmeCommands.TO_THE_DECISIONS);
    steps.addAll(ReadmeCommands.REMOVAL);

    assertThat(ReadmeCommands.read().headings()).isEqualTo(steps);
  }

  @Test
  void theReadmeInstallsThePackTheStackTestHas() throws Exception {
    assertThat(ReadmeCommands.read().script(List.of(ReadmeCommands.INSTALL_PACK)))
        .isEqualTo("off-deploy pack install off-checks-inspire-tn@" + CheckPacks.VERSION + "\n");
  }

  @Test
  void onlyTheAddressOfTheRequestsIsReplaced() throws Exception {
    String script = ReadmeCommands.read().script(ReadmeCommands.TO_THE_DECISIONS);
    String replaced = ReadmeCommands.withRequestsFrom(script, "file:///requests");

    List<String> before = script.lines().toList();
    List<String> after = replaced.lines().toList();
    assertThat(after).hasSameSizeAs(before).contains("examples=file:///requests");
    assertThat(
            Stream.iterate(0, i -> i < before.size(), i -> i + 1)
                .filter(i -> !before.get(i).equals(after.get(i))))
        .hasSize(1);
    assertThatThrownBy(() -> ReadmeCommands.withRequestsFrom("echo\n", "file:///requests"))
        .hasMessageContaining("one line examples=");
  }

  // AC-3

  @Test
  void theRequestsNameThePackAndTheExampleDataOfItsVersion() throws Exception {
    JsonNode profile = null;
    for (String network : NETWORKS) {
      JsonNode job =
          JSON.readTree(
              Files.readString(ReadmeCommands.REQUESTS.resolve("job-" + network + ".json")));
      JsonNode decision =
          JSON.readTree(
              Files.readString(ReadmeCommands.REQUESTS.resolve("decision-" + network + ".json")));
      JsonNode snapshot = job.path("snapshot");
      assertThat(snapshot.path("location").path("url").asString())
          .isEqualTo(CheckPacks.roadNetworkAddress(network));
      for (String id : List.of("assetId", "representationId", "snapshotId")) {
        assertThat(snapshot.path(id).asString()).isNotEmpty();
        assertThat(decision.path("subject").path(id)).isEqualTo(snapshot.path(id));
      }
      // an asset of its own, so that no other report of the stack test counts for the decision
      assertThat(snapshot.path("assetId").asString()).isNotEqualTo(QuickStart.assetId(network));
      assertThat(decision.path("subject").path("digest").path("value").asString())
          .isEqualTo(CheckPacks.roadNetworkSha256(network));
      assertThat(profile == null || profile.equals(job.path("profile"))).isTrue();
      profile = job.path("profile");
    }
    try (Stream<Path> files = Files.list(ReadmeCommands.REQUESTS)) {
      assertThat(files).hasSize(4);
    }
  }

  @Test
  void theCopiesDifferOnlyInTheAddressOfTheData() throws Exception {
    ReadmeCommands.copyRequests(temp);
    for (String network : NETWORKS) {
      String decision = "decision-" + network + ".json";
      assertThat(temp.resolve(decision))
          .hasSameTextualContentAs(ReadmeCommands.REQUESTS.resolve(decision));
      String job = "job-" + network + ".json";
      assertThat(
              Files.readString(temp.resolve(job))
                  .replace(
                      "https://sample.test/" + network + ".gml",
                      CheckPacks.roadNetworkAddress(network)))
          .isEqualTo(Files.readString(ReadmeCommands.REQUESTS.resolve(job)));
    }
  }

  @Test
  void onlyShellBlocksAreCommands() {
    ReadmeCommands commands =
        ReadmeCommands.parse(
            """
            # Title
            ## Step
            ```sh
            # a comment, no heading
            one
            ```
            ```text
            output
            ```
            ```sh
            two
            ```
            """);

    assertThat(commands.headings()).containsExactly("Step");
    assertThat(commands.script(List.of("Step"))).isEqualTo("# a comment, no heading\none\ntwo\n");
    assertThatThrownBy(() -> commands.script(List.of("Missing"))).hasMessageContaining("Missing");
  }
}
