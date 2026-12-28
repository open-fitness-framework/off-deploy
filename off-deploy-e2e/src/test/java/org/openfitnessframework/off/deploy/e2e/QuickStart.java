package org.openfitnessframework.off.deploy.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the stack tests expect of the quick start (PROJ-12), without Docker: the orders and
 * questions, what a job, a report and a decision must say, and the messages when they do not. The
 * messages are made of chosen fields, so that they never show a token or a secret.
 */
final class QuickStart {

  /** A road network that is fit for the example profile's purpose. */
  static final String VALID = "valid";

  /** The same road network, in which one link ends at a node that does not exist. */
  static final String DANGLING_NODE = "dangling-node";

  /** The reference of {@link #DANGLING_NODE} that does not resolve. */
  static final String DANGLING_REFERENCE = "RoadNode_99";

  /** The requirement {@link #DANGLING_NODE} does not meet. */
  static final String REFERENCES = "references";

  static final Duration JOB_LIMIT = Duration.ofMinutes(2);
  static final Duration LISTING_LIMIT = Duration.ofMinutes(1);
  static final Duration DECISION_LIMIT = Duration.ofSeconds(30);
  static final Duration TOTAL_LIMIT = Duration.ofMinutes(10);

  /** Set to {@code true} by a release run, in which an unreachable GitHub is a failure (AC-10). */
  static final String RELEASE_RUN = "OFF_DEPLOY_E2E_RELEASE_RUN";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private QuickStart() {}

  static String sha256(byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  // steps

  /** Something that may fail. */
  @FunctionalInterface
  interface Work<T> {
    T run() throws Exception;
  }

  /** Runs the steps one after the other, measures them and names the one that fails. */
  static final class Steps {
    private final Map<String, Duration> durations = new LinkedHashMap<>();
    private final Consumer<String> out;

    Steps(Consumer<String> out) {
      this.out = out;
    }

    /** Runs a step whose duration counts for the quick start. */
    <T> T timed(String name, Work<T> work) {
      long start = System.nanoTime();
      T result = named(name, work);
      Duration took = Duration.ofNanos(System.nanoTime() - start);
      durations.put(name, took);
      out.accept("PROJ-12 AC-7: " + name + " took " + took.toMillis() + " ms");
      return result;
    }

    /** Runs a step that is not part of an operator's quick start. */
    <T> T named(String name, Work<T> work) {
      try {
        return work.run();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError("step \"" + name + "\" was interrupted", e);
      } catch (Exception | AssertionError e) {
        throw new AssertionError("step \"" + name + "\" failed: " + e.getMessage(), e);
      }
    }

    void within(String name, Duration limit) {
      assertThat(durations.get(name)).as("step \"" + name + "\"").isLessThanOrEqualTo(limit);
    }

    /** Prints the sum of the timed steps and returns it. */
    Duration total() {
      Duration total = durations.values().stream().reduce(Duration.ZERO, Duration::plus);
      out.accept("PROJ-12 AC-7: all steps took " + total.toMillis() + " ms");
      return total;
    }
  }

  // the job

  /** Every road network is an asset of its own, so a decision uses only its own report. */
  static String assetId(String network) {
    return "https://data.example/road-network/" + network;
  }

  /** The file name of a road network at the test's data server. */
  static String file(String network) {
    return network + ".gml";
  }

  /** An order for the example profile. */
  static String order(String network, byte[] profile) throws Exception {
    String asset = assetId(network);
    ObjectNode order = JSON.createObjectNode();
    order.put("format", "https://open-fitness-framework.org/ofe/order/v1");
    ObjectNode snapshot = order.putObject("snapshot");
    snapshot.put("assetId", asset);
    snapshot.put("representationId", asset + "/gml");
    snapshot.put("snapshotId", asset + "/snapshots/1");
    snapshot.putObject("location").put("url", "https://" + SampleServer.HOST + "/" + file(network));
    ObjectNode reference = order.putObject("profile");
    reference.put("id", JSON.readTree(profile).path("id").asString());
    reference.putObject("digest").put("algorithm", "sha-256").put("value", sha256(profile));
    return order.toString();
  }

  static void assertSucceeded(JsonNode job) {
    String status = job.path("status").asString("");
    if (!status.equals("succeeded")) {
      throw new AssertionError(
          "the job has the status \"" + status + "\"; error: " + orNone(job.path("problem")));
    }
  }

  private static String orNone(JsonNode node) {
    return node.isMissingNode() || node.isNull() ? "none" : node.toString();
  }

  // the report

  /** The {@code offReport} of a report's payload. */
  static JsonNode offReport(JsonNode credential) {
    return credential.path("credentialSubject").path("offReport");
  }

  /** The one result for a requirement: same definition, digest and parameters, as the OVA does. */
  private static JsonNode result(JsonNode offReport, JsonNode requirement) {
    JsonNode statement = requirement.path("statement");
    List<JsonNode> results = new ArrayList<>();
    for (JsonNode assertion : offReport.path("assertions")) {
      if (assertion.path("definition").equals(statement.path("definition"))
          && assertion.path("parameters").equals(statement.path("parameters"))) {
        results.add(assertion);
      }
    }
    assertThat(results)
        .as("results for the requirement " + requirement.path("id").asString())
        .hasSize(1);
    return results.getFirst();
  }

  /** The report has one result for each of the profile's five requirements and no other. */
  static void assertResults(JsonNode offReport, byte[] profile) {
    JsonNode requirements = JSON.readTree(profile).path("requirements");
    assertThat(requirements.size()).as("requirements of the profile").isEqualTo(5);
    for (JsonNode requirement : requirements) {
      result(offReport, requirement);
    }
    assertThat(offReport.path("assertions").size()).as("results of the report").isEqualTo(5);
  }

  /**
   * An evidence file a report names.
   *
   * @param id its id in the report
   * @param url where it can be fetched
   * @param sha256 its digest
   */
  record Evidence(String id, String url, String sha256) {}

  static List<Evidence> evidence(JsonNode offReport) {
    List<Evidence> files = new ArrayList<>();
    for (JsonNode file : offReport.path("evidence")) {
      JsonNode digest = file.path("resource").path("digest");
      assertThat(digest.path("algorithm").asString()).isEqualTo("sha-256");
      files.add(
          new Evidence(
              file.path("id").asString(),
              file.path("href").asString(),
              digest.path("value").asString()));
    }
    return files;
  }

  /** The ids of the evidence files for a requirement of the profile. */
  static List<String> evidenceFor(JsonNode offReport, byte[] profile, String requirement) {
    List<String> ids = new ArrayList<>();
    for (JsonNode candidate : JSON.readTree(profile).path("requirements")) {
      if (candidate.path("id").asString().equals(requirement)) {
        result(offReport, candidate).path("evidence").forEach(id -> ids.add(id.asString()));
      }
    }
    return ids;
  }

  // the decision

  /** The question to the OVA: is this snapshot fit for the profile's purpose, with open trust? */
  static String question(JsonNode offReport, byte[] profile) {
    ObjectNode question = JSON.createObjectNode();
    question.set("subject", offReport.path("subject"));
    question.put("purpose", JSON.readTree(profile).path("purpose").path("id").asString());
    question.put("trust", "open");
    return question.toString();
  }

  /**
   * Checks an answer of the OVA.
   *
   * @param status the HTTP status
   * @param body the answer
   * @param result the expected result
   * @param notMet the requirements that must not be met; all others must be
   * @param reportSha256 the only report the decision may use
   * @return the parts of the decision that must be the same after a restore
   */
  static JsonNode assertDecision(
      int status, String body, String result, List<String> notMet, String reportSha256) {
    if (status != 200) {
      throw new AssertionError("the OVA answers " + status + " without a decision: " + body);
    }
    JsonNode answer = JSON.readTree(body);
    JsonNode decision = answer.path("decision");
    List<String> unmet = new ArrayList<>();
    for (JsonNode requirement : decision.path("requirementResults")) {
      if (!requirement.path("outcome").asString("").equals("PASS")) {
        unmet.add(requirement.path("id").asString());
      }
    }
    String found =
        "expected "
            + result
            + " with the unmet requirements "
            + notMet
            + ", but the decision is "
            + decision.path("result").asString("without a result")
            + ", evaluation "
            + decision.path("evaluationStatus").asString("without a status")
            + ", errors "
            + decision.path("errors")
            + ", unmet requirements "
            + unmet
            + ", in detail "
            + decision.path("requirementResults");
    assertThat(decision.path("result").asString("")).as(found).isEqualTo(result);
    assertThat(decision.path("evaluationStatus").asString("")).as(found).isEqualTo("completed");
    assertThat(decision.path("errors").size()).as(found).isZero();
    assertThat(unmet).as(found).isEqualTo(notMet);
    assertThat(decision.path("requirementResults").size()).as(found).isEqualTo(5);
    JsonNode reports = answer.path("request").path("reportResources");
    assertThat(reports.size()).as("reports of the decision: " + reports).isEqualTo(1);
    assertThat(reports.path(0).path("digest").path("value").asString()).isEqualTo(reportSha256);

    ObjectNode same = JSON.createObjectNode();
    same.set("result", decision.path("result"));
    same.set("requirementResults", decision.path("requirementResults"));
    return same;
  }

  // the real pack

  /**
   * Judges the install of the real pack from GitHub (AC-9 to AC-11).
   *
   * @param exitCode the exit code of {@code pack install}
   * @param errors its stderr
   * @param releaseRun whether this is a release run
   * @param out gets the warning, as a workflow command GitHub shows in the run
   * @return whether the pack was installed; false only if GitHub cannot be reached
   */
  static boolean realPackInstalled(
      int exitCode, String errors, boolean releaseRun, Consumer<String> out) {
    if (exitCode == 0) {
      return true;
    }
    boolean unreachable =
        exitCode == 4
            && errors.lines().anyMatch(line -> line.startsWith("ERROR GITHUB_UNREACHABLE:"));
    if (unreachable && !releaseRun) {
      out.accept(
          "::warning title=Check pack not verified::GitHub cannot be reached (GITHUB_UNREACHABLE),"
              + " so the origin of the real check pack "
              + CheckPacks.INSPIRE
              + " was not checked in this run.");
      return false;
    }
    throw new AssertionError(
        "installing the real check pack "
            + CheckPacks.INSPIRE
            + " from GitHub failed with exit code "
            + exitCode
            + (unreachable ? "; a release run needs this check" : "")
            + ":\n"
            + errors);
  }
}
