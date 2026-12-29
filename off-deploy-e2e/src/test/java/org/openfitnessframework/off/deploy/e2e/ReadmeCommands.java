package org.openfitnessframework.off.deploy.e2e;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The quick start as it stands in {@code README.md} (PROJ-13): the shell blocks under each heading,
 * for the stack test to run. Only what differs between an operator's stack and the test's is
 * replaced: the address of the example data. The release is a variable the test sets; the ports are
 * read from the folder's settings.
 */
final class ReadmeCommands {

  /** The repository's root. */
  static final Path ROOT = Path.of("..").toAbsolutePath().normalize();

  static final Path REQUESTS = ROOT.resolve("examples/quick-start");

  static final String INSTALL_PACK = "4. Install the check pack";

  /** The steps after the check pack, in their order, up to the decisions. */
  static final List<String> TO_THE_DECISIONS =
      List.of(
          "5. Get the requests",
          "6. Add a client and get tokens",
          "7. Submit the two jobs",
          "8. Wait for the reports",
          "9. See a report in the catalogue",
          "10. Ask for the decisions");

  /** The last steps, in their order. */
  static final List<String> REMOVAL = List.of("Stop the stack", "Remove the stack");

  /** The steps no test runs; the documentation check knows their names and options. */
  static final List<String> NOT_RUN =
      List.of(
          "What you need",
          "1. Install the command",
          "2. Create the deployment folder",
          "3. Start the stack");

  private static final String EXAMPLES = "examples=";
  private static final String EXAMPLES_ADDRESS =
      "https://raw.githubusercontent.com/open-fitness-framework/off-deploy/v$release/examples/quick-start";

  private final Map<String, String> blocks;

  private ReadmeCommands(Map<String, String> blocks) {
    this.blocks = blocks;
  }

  static ReadmeCommands read() throws IOException {
    return parse(Files.readString(ROOT.resolve("README.md")));
  }

  /** The {@code sh} blocks by the heading above them; several under one heading are joined. */
  static ReadmeCommands parse(String markdown) {
    Map<String, String> blocks = new LinkedHashMap<>();
    String heading = "";
    String language = null;
    for (String line : markdown.lines().toList()) {
      if (language == null && line.startsWith("#")) {
        heading = line.replaceFirst("^#+ *", "").strip();
      } else if (line.startsWith("```")) {
        language = language == null ? line.substring(3).strip() : null;
      } else if ("sh".equals(language)) {
        blocks.merge(heading, line + "\n", String::concat);
      }
    }
    return new ReadmeCommands(blocks);
  }

  /** The headings that have shell blocks, in their order. */
  List<String> headings() {
    return new ArrayList<>(blocks.keySet());
  }

  /**
   * The commands under these headings as one script.
   *
   * @param headings the headings, in the order they are run
   * @return the script
   */
  String script(List<String> headings) {
    StringBuilder script = new StringBuilder();
    for (String heading : headings) {
      String block = blocks.get(heading);
      if (block == null) {
        throw new AssertionError("README.md has no commands under \"" + heading + "\"");
      }
      script.append(block);
    }
    return script.toString();
  }

  /**
   * A script that gets the requests from another place than the release's tag, which does not exist
   * before the release.
   *
   * @param script the script
   * @param address the address of the folder with the requests
   * @return the script with this address
   */
  static String withRequestsFrom(String script, String address) {
    String line = EXAMPLES + EXAMPLES_ADDRESS + "\n";
    if (script.split(java.util.regex.Pattern.quote(line), -1).length != 2) {
      throw new AssertionError("README.md has to download the requests with one line " + line);
    }
    return script.replace(line, EXAMPLES + address + "\n");
  }

  /**
   * Copies the request files, with the road networks at the test's data server instead of the check
   * pack's repository.
   *
   * @param target the folder to write to
   */
  static void copyRequests(Path target) throws IOException {
    Files.createDirectories(target);
    for (String network : List.of(QuickStart.VALID, QuickStart.DANGLING_NODE)) {
      String decision = "decision-" + network + ".json";
      Files.writeString(target.resolve(decision), Files.readString(REQUESTS.resolve(decision)));
      String job = "job-" + network + ".json";
      String text = Files.readString(REQUESTS.resolve(job));
      String address = CheckPacks.roadNetworkAddress(network);
      if (!text.contains('"' + address + '"')) {
        throw new AssertionError(job + " has to name the example data at " + address);
      }
      Files.writeString(
          target.resolve(job),
          text.replace(address, "https://" + SampleServer.HOST + "/" + QuickStart.file(network)));
    }
  }
}
