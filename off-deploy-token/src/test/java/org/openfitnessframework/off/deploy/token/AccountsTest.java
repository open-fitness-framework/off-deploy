package org.openfitnessframework.off.deploy.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AccountsTest {

  @TempDir Path folder;

  private Path write(String content) throws Exception {
    Path file = folder.resolve("accounts.yaml");
    Files.writeString(file, content);
    return file;
  }

  @Test
  void emptyListIsValid() throws Exception {
    assertThat(Accounts.check(write("accounts: []\n"))).isZero();
  }

  // AC-1

  @Test
  void accountsWithEveryFieldAreRead() throws Exception {
    Path file =
        write(
            """
            # our accounts
            accounts:
              - id: ci-acme
                org: acme
                roles: [ofe:submit, ova:evaluate]
              - id: publisher
                roles: [ofc:publish]
                label: "Acme \\"GmbH\\""
              - id: old.client_1
                roles: [ova:policy-admin]
                removed: true
            """);

    Accounts accounts = Accounts.read(file);

    assertThat(Accounts.check(file)).isEqualTo(3);
    assertThat(accounts.activeIds()).containsExactly("ci-acme", "publisher");
    Account acme = accounts.find("ci-acme").orElseThrow();
    assertThat(acme.organisation("local")).isEqualTo("acme");
    assertThat(acme.rolesFor(Audience.OVA)).containsExactly(Role.OVA_EVALUATE);
    Account publisher = accounts.find("publisher").orElseThrow();
    assertThat(publisher.organisation("local")).isEqualTo("local");
    assertThat(publisher.label()).isEqualTo("Acme \"GmbH\"");
    assertThat(accounts.find("old.client_1").orElseThrow().removed()).isTrue();
    assertThat(accounts.find("nobody")).isEmpty();
  }

  @Test
  void contentKeepsTheHeaderAndReadsBackTheSame() throws Exception {
    Path file = write("# our accounts\n# second line\naccounts: []\n");
    Accounts accounts =
        Accounts.read(file)
            .with(new Account("a", "org-a", List.of(Role.OFC_PUBLISH), "Label \\ \"x\"", false))
            .with(new Account("007", null, List.of(Role.OFE_SUBMIT), null, false))
            .withRemoved("007");

    String text = new String(accounts.content(), java.nio.charset.StandardCharsets.UTF_8);
    assertThat(text).startsWith("# our accounts\n# second line\naccounts:\n");
    Accounts again = Accounts.parse(accounts.content(), "again");
    assertThat(again.all()).isEqualTo(accounts.all());
    assertThat(again.find("007").orElseThrow().removed()).isTrue();
    assertThat(new String(Accounts.empty().content(), java.nio.charset.StandardCharsets.UTF_8))
        .isEqualTo(Accounts.DEFAULT_HEADER + "accounts: []\n");
    assertThat(
            Accounts.of(List.of(new Account("b", null, List.of(Role.OVA_EVALUATE), null, false)))
                .all())
        .hasSize(1);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> accounts.with(new Account("a", null, List.of(Role.OFE_SUBMIT), null, false)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  // AC-2

  @Test
  void everyBrokenRuleIsNamedWithItsAccount() throws Exception {
    Path file =
        write(
            """
            accounts:
              - id: ok
                roles: [ofe:submit]
              - id: ok
                roles: [ofe:submit]
              - id: Bad_ID
                roles: [ofe:submit]
              - id: unknown-role
                roles: [ofe:admin]
              - id: no-roles
                roles: []
              - id: extra
                roles: [ofe:submit]
                colour: blue
              - id: bad-org
                org: "Acme Inc"
                roles: [ofe:submit]
              - id: label-without-publish
                roles: [ofe:submit]
                label: Acme
              - id: twice
                roles: [ofe:submit, ofe:submit]
              - id: 123
                roles: [ofe:submit]
              - id: removed-text
                roles: [ofe:submit]
                removed: "yes"
              - id: long-label
                roles: [ofc:publish]
                label: "%s"
              - id: control
                roles: [ofc:publish]
                label: "a\\tb"
              - id: label-number
                roles: [ofc:publish]
                label: 5
              - just text
              - id: roles-text
                roles: ofe:submit
              - id: org-number
                org: 5
                roles: [ofe:submit]
              - id: role-number
                roles: [5]
            """
                .formatted("x".repeat(129)));

    assertThatThrownBy(() -> Accounts.read(file))
        .isInstanceOfSatisfying(
            TokenFileException.class,
            e ->
                assertThat(e.problems())
                    .hasSize(17)
                    .anySatisfy(p -> assertThat(p).startsWith("account 2 (ok): the id is used"))
                    .anySatisfy(p -> assertThat(p).startsWith("account 3: \"id\" must be"))
                    .anySatisfy(
                        p -> assertThat(p).contains("(unknown-role): ofe:admin is not a role"))
                    .anySatisfy(p -> assertThat(p).contains("(no-roles): \"roles\" must be"))
                    .anySatisfy(
                        p -> assertThat(p).contains("(extra): \"colour\" is not a known key"))
                    .anySatisfy(p -> assertThat(p).contains("(bad-org): \"org\" must be"))
                    .anySatisfy(p ->
                        assertThat(p)
                            .contains("(label-without-publish): \"label\" must only be given"))
                    .anySatisfy(
                        p -> assertThat(p).contains("(twice): the role ofe:submit is listed twice"))
                    .anySatisfy(p -> assertThat(p).startsWith("account 10: \"id\" must be"))
                    .anySatisfy(p -> assertThat(p).contains("(removed-text): \"removed\" must be"))
                    .anySatisfy(
                        p -> assertThat(p).contains("(long-label): \"label\" must be 1 to 128"))
                    .anySatisfy(
                        p -> assertThat(p).contains("(control): \"label\" must not contain"))
                    .anySatisfy(
                        p -> assertThat(p).contains("(label-number): \"label\" must be text"))
                    .anySatisfy(p -> assertThat(p).startsWith("account 15: it must be a mapping"))
                    .anySatisfy(p -> assertThat(p).contains("(roles-text): \"roles\" must be"))
                    .anySatisfy(p -> assertThat(p).contains("(org-number): \"org\" must be"))
                    .anySatisfy(
                        p -> assertThat(p).contains("(role-number): an entry is not a role")))
        .hasMessageContaining("is not valid");
  }

  @Test
  void missingFileIsReported() {
    assertThatThrownBy(() -> Accounts.check(folder.resolve("accounts.yaml")))
        .isInstanceOf(TokenFileException.class)
        .hasMessageContaining("is missing");
  }

  @Test
  void unreadableFileIsReported() throws Exception {
    assumeFalse(TestFiles.runsAsRoot(), "root reads every file");
    Path file = write("accounts: []\n");
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"));

    assertThatThrownBy(() -> Accounts.check(file))
        .isInstanceOf(TokenFileException.class)
        .hasMessageContaining("cannot be read");
  }

  @Test
  void folderInsteadOfFileIsReported() throws Exception {
    Path file = Files.createDirectory(folder.resolve("accounts.yaml"));

    assertThatThrownBy(() -> Accounts.check(file))
        .isInstanceOf(TokenFileException.class)
        .hasMessageContaining("cannot be read");
  }

  @Test
  void malformedFilesAreReported() throws Exception {
    List<String> contents =
        List.of(
            "",
            "accounts: [",
            "just text",
            "- a\n- b\n",
            "accounts: []\nclients: []\n",
            "accounts: {}\n",
            "other: 1\n",
            "accounts:\n  - text\n",
            "accounts:\n  - client: a\n",
            "accounts: []\naccounts: []\n");
    for (String content : contents) {
      Path file = write(content);
      assertThatThrownBy(() -> Accounts.check(file), content)
          .isInstanceOf(TokenFileException.class)
          .hasMessageContaining("is not valid");
    }
  }

  @Test
  void unknownKeyIsNamed() throws Exception {
    Path file = write("accounts: []\nclients: []\n");

    assertThatThrownBy(() -> Accounts.check(file)).hasMessageContaining("\"clients\"");
  }
}
