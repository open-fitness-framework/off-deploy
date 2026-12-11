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

  @Test
  void accountsAreCounted() throws Exception {
    assertThat(Accounts.check(write("accounts:\n  - client: a\n  - client: b\n"))).isEqualTo(2);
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
