package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** What {@link QuickStart} accepts and says, above all in the cases a green run never shows. */
class QuickStartTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final List<String> REQUIREMENTS =
      List.of(
          "schema-valid", "routing-codes", "descriptive-codes", "references", "link-node-geometry");
  private static final String REPORT = "ab".repeat(32);

  private final List<String> printed = new ArrayList<>();

  /** Two requirements share a definition and differ in their parameters, as in the real profile. */
  private static ObjectNode statement(String requirement) {
    ObjectNode statement = JSON.createObjectNode();
    String definition = requirement.endsWith("-codes") ? "codes" : requirement;
    statement.putObject("definition").put("id", "https://defs.example/" + definition);
    statement.putObject("parameters").put("of", requirement);
    return statement;
  }

  private static byte[] profile() {
    ObjectNode profile = JSON.createObjectNode();
    profile.put("id", "https://profiles.example/1");
    profile.putObject("purpose").put("id", "https://purposes.example/routing");
    ArrayNode requirements = profile.putArray("requirements");
    for (String id : REQUIREMENTS) {
      requirements.addObject().put("id", id).set("statement", statement(id));
    }
    return profile.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static ObjectNode report(List<String> results) {
    ObjectNode report = JSON.createObjectNode();
    report.putObject("subject").put("assetId", "https://data.example/a");
    ArrayNode assertions = report.putArray("assertions");
    ArrayNode evidence = report.putArray("evidence");
    for (String id : results) {
      ObjectNode assertion = assertions.addObject();
      assertion.setAll(statement(id));
      assertion.putArray("evidence").add("e-" + id);
      ObjectNode file = evidence.addObject();
      file.put("id", "e-" + id).put("href", "https://ofc.example/" + id);
      file.putObject("resource")
          .putObject("digest")
          .put("algorithm", "sha-256")
          .put("value", "cd".repeat(32));
    }
    return report;
  }

  private static ObjectNode answer(String result, List<String> notMet) {
    ObjectNode answer = JSON.createObjectNode();
    ObjectNode decision = answer.putObject("decision");
    decision.put("evaluationStatus", "completed").put("result", result);
    ArrayNode results = decision.putArray("requirementResults");
    for (String id : REQUIREMENTS) {
      results.addObject().put("id", id).put("outcome", notMet.contains(id) ? "FAIL" : "PASS");
    }
    decision.putArray("errors");
    answer
        .putObject("request")
        .putArray("reportResources")
        .addObject()
        .putObject("digest")
        .put("value", REPORT);
    return answer;
  }

  private static JsonNode decide(ObjectNode answer, String result, List<String> notMet) {
    return QuickStart.assertDecision(200, answer.toString(), result, notMet, REPORT);
  }

  @Test
  void theOrderNamesTheProfileByDigestAndAnAssetOfItsOwn() throws Exception {
    JsonNode valid = JSON.readTree(QuickStart.order(QuickStart.VALID, profile()));
    JsonNode dangling = JSON.readTree(QuickStart.order(QuickStart.DANGLING_NODE, profile()));

    assertThat(valid.path("profile").path("id").asString()).isEqualTo("https://profiles.example/1");
    assertThat(valid.path("profile").path("digest").path("value").asString())
        .isEqualTo(QuickStart.sha256(profile()));
    assertThat(valid.path("snapshot").path("location").path("url").asString())
        .isEqualTo("https://sample.test/valid.gml");
    assertThat(valid.path("snapshot").path("assetId"))
        .isNotEqualTo(dangling.path("snapshot").path("assetId"));
  }

  @Test
  void theQuestionAsksForThePurposeWithOpenTrust() {
    JsonNode question = JSON.readTree(QuickStart.question(report(REQUIREMENTS), profile()));

    assertThat(question)
        .isEqualTo(
            JSON.readTree(
                """
                {"subject": {"assetId": "https://data.example/a"},
                 "purpose": "https://purposes.example/routing", "trust": "open"}
                """));
  }

  @Test
  void aJobThatDoesNotSucceedIsShownWithItsError() {
    JsonNode job =
        JSON.readTree(
            """
            {"id": "1", "status": "failed", "problem": {"code": "ASSESSMENT_REJECTED",
             "detail": "the order was rejected", "violations": [{"code": "DOWNLOAD_BLOCKED"}]}}
            """);

    assertThatThrownBy(() -> QuickStart.assertSucceeded(job))
        .hasMessageContainingAll("\"failed\"", "ASSESSMENT_REJECTED", "DOWNLOAD_BLOCKED");
    assertThatThrownBy(() -> QuickStart.assertSucceeded(JSON.readTree("{\"status\": \"running\"}")))
        .hasMessageContainingAll("\"running\"", "error: none");
    QuickStart.assertSucceeded(JSON.readTree("{\"status\": \"succeeded\"}"));
  }

  @Test
  void aReportNeedsOneResultForEachRequirement() {
    QuickStart.assertResults(report(REQUIREMENTS), profile());

    assertThatThrownBy(
            () -> QuickStart.assertResults(report(REQUIREMENTS.subList(0, 4)), profile()))
        .hasMessageContaining("link-node-geometry");
    List<String> twice = new ArrayList<>(REQUIREMENTS);
    twice.add("references");
    assertThatThrownBy(() -> QuickStart.assertResults(report(twice), profile()))
        .hasMessageContaining("requirement references");
    List<String> more = new ArrayList<>(REQUIREMENTS);
    more.add("other");
    assertThatThrownBy(() -> QuickStart.assertResults(report(more), profile()))
        .hasMessageContaining("results of the report");
  }

  @Test
  void evidenceIsFoundByRequirement() {
    ObjectNode report = report(REQUIREMENTS);

    assertThat(QuickStart.evidence(report)).hasSize(5);
    assertThat(QuickStart.evidence(report).get(3))
        .isEqualTo(
            new QuickStart.Evidence(
                "e-references", "https://ofc.example/references", "cd".repeat(32)));
    assertThat(QuickStart.evidenceFor(report, profile(), QuickStart.REFERENCES))
        .containsExactly("e-references");
  }

  @Test
  void theExpectedDecisionsAreAccepted() {
    JsonNode fit = decide(answer("FIT", List.of()), "FIT", List.of());
    List<String> references = List.of(QuickStart.REFERENCES);
    JsonNode notFit = decide(answer("NOT_FIT", references), "NOT_FIT", references);

    assertThat(fit.path("result").asString()).isEqualTo("FIT");
    assertThat(notFit.path("requirementResults").size()).isEqualTo(5);
    assertThat(fit).isNotEqualTo(notFit);
  }

  @Test
  void anotherDecisionIsShownWithItsErrorsAndUnmetRequirements() {
    List<String> geometry = List.of("link-node-geometry");
    assertThatThrownBy(() -> decide(answer("NOT_FIT", geometry), "FIT", List.of()))
        .hasMessageContainingAll("expected FIT", "is NOT_FIT", "[link-node-geometry]");
    // the right result for the wrong reason
    assertThatThrownBy(() ->
            decide(
                answer("NOT_FIT", List.of("references", "link-node-geometry")),
                "NOT_FIT",
                List.of("references")))
        .hasMessageContaining("unmet requirements [references, link-node-geometry]");

    ObjectNode error = answer("FIT", List.of());
    ObjectNode decision = (ObjectNode) error.path("decision");
    decision.putNull("result").put("evaluationStatus", "error");
    decision.putArray("errors").addObject().put("code", "RESOURCE_LIMIT").put("message", "m");
    assertThatThrownBy(() -> decide(error, "FIT", List.of()))
        .hasMessageContainingAll("without a result", "evaluation error", "RESOURCE_LIMIT");

    assertThatThrownBy(() ->
            QuickStart.assertDecision(
                422, "{\"code\":\"OPEN_TRUST_NO_ISSUER\"}", "FIT", List.of(), REPORT))
        .hasMessageContainingAll("422", "OPEN_TRUST_NO_ISSUER");
  }

  @Test
  void aDecisionOnOtherReportsIsRefused() {
    ObjectNode other = answer("FIT", List.of());
    assertThatThrownBy(() ->
            QuickStart.assertDecision(200, other.toString(), "FIT", List.of(), "00".repeat(32)))
        .isInstanceOf(AssertionError.class);

    ((ArrayNode) other.path("request").path("reportResources")).addObject();
    assertThatThrownBy(() -> decide(other, "FIT", List.of()))
        .hasMessageContaining("reports of the decision");
  }

  @Test
  void stepsArePrintedWithTheirSumAndNamedWhenTheyFail() {
    QuickStart.Steps steps = new QuickStart.Steps(printed::add);

    assertThat(steps.timed("up", () -> "ready")).isEqualTo("ready");
    steps.timed("pack install", () -> "installed");
    steps.within("up", Duration.ofMinutes(1));
    assertThatThrownBy(() -> steps.within("up", Duration.ofNanos(-1))).hasMessageContaining("up");
    assertThat(steps.total()).isGreaterThanOrEqualTo(Duration.ZERO);

    assertThat(printed).hasSize(3);
    assertThat(printed.get(0)).matches("PROJ-12 AC-7: up took \\d+ ms");
    assertThat(printed.get(2)).matches("PROJ-12 AC-7: all steps took \\d+ ms");
    assertThatThrownBy(() ->
            steps.timed(
                "job for valid",
                () -> {
                  throw new AssertionError("the job has the status \"failed\"");
                }))
        .hasMessage("step \"job for valid\" failed: the job has the status \"failed\"");
  }

  @Test
  void onlyAnUnreachableGitHubIsAWarningAndOnlyOutsideAReleaseRun() {
    String unreachable = "Downloading…\nERROR GITHUB_UNREACHABLE: GitHub cannot be asked.\n";

    assertThat(QuickStart.realPackInstalled(0, "", true, printed::add)).isTrue();
    assertThat(printed).isEmpty();
    assertThat(QuickStart.realPackInstalled(4, unreachable, false, printed::add)).isFalse();
    assertThat(printed).hasSize(1);
    assertThat(printed.getFirst())
        .startsWith("::warning title=")
        .contains("was not checked")
        .doesNotContain("\n");

    assertThatThrownBy(() -> QuickStart.realPackInstalled(4, unreachable, true, printed::add))
        .hasMessageContainingAll("release run", "GITHUB_UNREACHABLE");
    for (boolean releaseRun : List.of(true, false)) {
      for (String code : List.of("PACK_NOT_ATTESTED", "PACK_CHECKSUM_MISMATCH", "PACK_NOT_FOUND")) {
        assertThatThrownBy(() ->
                QuickStart.realPackInstalled(1, "ERROR " + code + ": m", releaseRun, printed::add))
            .hasMessageContainingAll("exit code 1", code);
      }
      assertThatThrownBy(() ->
              QuickStart.realPackInstalled(4, "ERROR DOCKER_FAILED: m", releaseRun, printed::add))
          .hasMessageContaining("DOCKER_FAILED");
    }
    assertThat(printed).hasSize(1);
  }
}
