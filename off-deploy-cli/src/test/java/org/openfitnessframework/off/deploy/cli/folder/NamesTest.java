package org.openfitnessframework.off.deploy.cli.folder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Test;

class NamesTest {

  @Test
  void dnsNames() {
    assertThat(Names.dnsName("example.org")).isNull();
    assertThat(Names.dnsName("a-b.c1.example")).isNull();
    for (String bad :
        List.of(
            "-a.org",
            "a-.org",
            "a..org",
            "a.org.",
            "a_b.org",
            "https://a.org",
            "a".repeat(64) + ".org",
            "a.org:443")) {
      assertThat(Names.dnsName(bad)).as(bad).isNotNull();
    }
  }

  @Test
  void projectNames() {
    assertThat(Names.projectName("off-prod_1")).isNull();
    assertThat(Names.projectName("Off")).isNotNull();
    assertThat(Names.projectName("-off")).isNotNull();
    assertThat(Names.normaliseProjectName("My Stack")).isEqualTo("my-stack");
    assertThat(Names.normaliseProjectName("__x")).isEqualTo("x");
    assertThat(Names.normaliseProjectName("ü")).isEqualTo("off");
    assertThat(Names.normaliseProjectName("off_deploy-2")).isEqualTo("off_deploy-2");
  }

  @Test
  void imageReferences() {
    ImageReference full =
        java.util.Objects.requireNonNull(
            ImageReference.parse(
                "registry.example.org:5000/team/off-deploy:1.2.3@sha256:" + "a".repeat(64)));
    assertThat(full).isNotNull();
    assertThat(full.repository()).isEqualTo("registry.example.org:5000/team/off-deploy");
    assertThat(full.tag()).isEqualTo("1.2.3");
    assertThat(full.repoDigest())
        .isEqualTo("registry.example.org:5000/team/off-deploy@sha256:" + "a".repeat(64));
    ImageReference bare = java.util.Objects.requireNonNull(ImageReference.parse("off-deploy"));
    assertThat(bare).isNotNull();
    assertThat(bare.repoDigest()).isNull();
    assertThat(bare.toString()).isEqualTo("off-deploy");
    assertThat(ImageReference.parse("Off Deploy")).isNull();
    assertThat(Names.releaseImage("off-deploy:1@sha256:" + "a".repeat(64))).isNull();
    assertThat(Names.releaseImage("off-deploy:1")).contains("digest");
    assertThat(Names.releaseImage("off-deploy@sha256:" + "a".repeat(64)))
        .contains("tag and digest");
  }

  @Test
  void versionsAndSizes() {
    assertThat(HostChecks.compareVersions("1.44", "1.44")).isZero();
    assertThat(HostChecks.compareVersions("1.43", "1.44")).isNegative();
    assertThat(HostChecks.compareVersions("1.100", "1.44")).isPositive();
    assertThat(HostChecks.compareVersions("2", "1.44")).isPositive();
    assertThat(HostChecks.compareVersions("", "1.44")).isNegative();
    assertThat(HostChecks.gigabytes(7_500_000_000L)).isEqualTo("7.5 GB");
    assertThat(Modes.octal(PosixFilePermissions.fromString("rwxr-x-wx"))).isEqualTo("0753");
  }

  @Test
  void distancesAndSuggestions() {
    assertThat(SettingsCheck.distance("OFC_HOST", "OFC_HOTS")).isEqualTo(1);
    assertThat(SettingsCheck.distance("MODE", "MOD")).isEqualTo(1);
    assertThat(SettingsCheck.distance("OFC_HOSTNAME", "OFC_HOST")).isEqualTo(4);
    Registry registry = TestTools.registry();
    assertThat(SettingsCheck.suggestion("DOMIAN", registry)).isEqualTo("DOMAIN");
    assertThat(SettingsCheck.suggestion("XYZ", registry)).isNull();
  }

  @Test
  void registrationsAreChecked() {
    FolderRegistration twice = () -> List.of(new CoreRegistration().settings().get(0));
    assertThatThrownBy(() -> TestTools.registry(twice)).hasMessageContaining("registered twice");
    FolderRegistration secretTwice =
        new FolderRegistration() {
          @Override
          public List<Setting> settings() {
            return List.of();
          }

          @Override
          public List<Secret> secrets() {
            return List.of(Secret.forServices("token-keys", "again", random -> new byte[1]));
          }
        };
    assertThatThrownBy(() -> TestTools.registry(secretTwice))
        .hasMessageContaining("registered twice");
    assertThatThrownBy(() -> Secret.forServices("../x", "bad", random -> new byte[1]))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(Secret.forServices("x", "x", random -> new byte[1]).octalMode()).isEqualTo("0600");
    assertThatThrownBy(
            () -> Setting.optional("lower", SettingsGroup.BACKUP, "d", "", "e", v -> null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Setting.optional("X", SettingsGroup.BACKUP, "d\n", "", "e", v -> null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Setting.optional("X", SettingsGroup.BACKUP, " ", "", "e", v -> null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SettingsGroup("a\nb", 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Finding.error("lower", "x"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(SettingsGroup.OPERATOR.order()).isLessThan(SettingsGroup.BACKUP.order());
  }

  @Test
  void envFileValues() {
    EnvFile file =
        EnvFile.parse(
            "A=\"x \\\" y\" # c\nB='a b'\nC=plain # note\nD=\"open\nE='open\nF=\"x\" y\nG=a\t#t\n");
    assertThat(file.entries())
        .extracting(EnvFile.Entry::key, EnvFile.Entry::value)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("A", "x \" y"),
            org.assertj.core.groups.Tuple.tuple("B", "a b"),
            org.assertj.core.groups.Tuple.tuple("C", "plain"),
            org.assertj.core.groups.Tuple.tuple("G", "a"));
    assertThat(file.invalidLines()).containsExactly(4, 5, 6);
    assertThat(EnvFile.quote("plain-1.0:x@y")).isEqualTo("plain-1.0:x@y");
    assertThat(EnvFile.quote("a b")).isEqualTo("'a b'");
    assertThat(EnvFile.quote("it's")).isEqualTo("\"it's\"");
    assertThat(EnvFile.parse("X=1").appendix(List.of("Y=2"))).isEqualTo("\nY=2\n");
    assertThat(EnvFile.parse("").appendix(List.of("Y=2"))).isEqualTo("Y=2\n");
  }
}
