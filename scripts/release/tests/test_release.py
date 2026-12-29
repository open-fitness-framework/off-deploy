"""Tests of the release scripts. Run: python3 -B -m unittest discover -s scripts/release/tests"""

import contextlib
import io
import json
import os
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import add_findings  # noqa: E402
import bundle_images  # noqa: E402
import prepare  # noqa: E402
import scan  # noqa: E402


def image(name: str, tag: str, digest: str = "a") -> str:
    return f"    image: {name}:{tag}@sha256:{digest * 64}\n"


OFE = "ghcr.io/open-fitness-framework/off-engine"
CHANGELOG = "# Changelog\n\n## [Unreleased]\n{0}\n## [0.1.0] - 2026-12-28\n\n- First\n\n[link]: https://example.org\n"


def images(*lines: str) -> dict:
    return bundle_images.pinned(["".join(lines)])


class BundleImages(unittest.TestCase):
    def test_order_versions_and_repeated_pins(self):
        found = images(image("postgres", "19.0-alpine"), image("busybox", "1.0"), image(OFE, "0.4.0"), image(OFE, "0.4.0"))
        self.assertEqual([i.version for i in found.values()], ["0.4.0", "19.0", "1.0"])

    def test_two_versions_of_one_image_are_refused(self):
        with self.assertRaises(ValueError):
            images(image("caddy", "1"), image("caddy", "2"))
        with self.assertRaises(ValueError):
            images("    image: ${OFF_DEPLOY_IMAGE:?missing}\n")

    def test_the_bundle_pins_all_five(self):
        found = prepare.images_of(Path(__file__).resolve().parents[3])
        self.assertLessEqual(set(bundle_images.NAMES), set(found))


class Readme(unittest.TestCase):
    def test_the_readme_names_the_release_in_one_place(self):  # PROJ-13, AC-7
        text = (Path(__file__).resolve().parents[3] / "README.md").read_text(encoding="utf-8")
        changed = prepare.with_readme_release(text, "9.8.7")
        self.assertEqual([line for line in changed.splitlines() if "9.8.7" in line], ["release=9.8.7"])


class Versions(unittest.TestCase):
    def test_previous_release(self):
        tags = ["v0.1.0", "v0.1.3", "v0.2.0", "v0.10.0", "v0.2.1-rc.1", "vnext"]
        self.assertEqual(prepare.previous_release("0.3.0", tags), "0.2.0")
        self.assertEqual(prepare.previous_release("0.1.4", tags), "0.1.3")  # EC-7
        self.assertEqual(prepare.previous_release("1.0.0", tags), "0.10.0")
        self.assertIsNone(prepare.previous_release("0.0.9", tags))  # EC-9

    def test_refused_versions(self):
        for version in ("0.1", "v0.3.0", "0.3.0-rc.1", "0.03.0", "0.3.0-SNAPSHOT", "", "0.1.3", "0.1.2"):
            with self.subTest(version), self.assertRaises(prepare.Failure):
                prepare.previous_release(version, ["v0.1.3"])


class Changelog(unittest.TestCase):
    old = images(image(OFE, "0.4.0"), image("caddy", "2.1.0"))
    new = images(image(OFE, "0.5.0"), image("caddy", "2.1.0", "b"))

    def section(self, unreleased, now, before, previous="0.1.0"):
        return prepare.with_release_section(CHANGELOG.format(unreleased), "0.2.0", now, before, previous)

    def test_table_and_steps_come_last(self):
        text = self.section("\n### Manual steps\n\nDo it.\n\n### Fixed\n\n- A bug\n", self.new, self.old)
        self.assertIn("| OFE (off-engine) | 0.5.0 | 0.4.0 |", text)
        self.assertIn("| Caddy | 2.1.0 (new build) | 2.1.0 |", text)
        order = [text.index(part) for part in ("- A bug", "### Service versions", "### Manual steps\n\nDo it.", "## [0.1.0]")]
        self.assertEqual(order, sorted(order))
        self.assertEqual(text.count("### Manual steps"), 1)
        self.assertTrue(text.endswith("[link]: https://example.org\n"))

    def test_changed_images_alone_are_a_change(self):  # AC-6
        text = self.section("", self.new, self.old)
        self.assertIn("New images: OFE (off-engine), Caddy", text)
        self.assertIn("### Manual steps\n\nNone\n", text)

    def test_nothing_changed(self):
        for unreleased, before in (("", self.new), ("\n### Manual steps\n", self.new), ("", None)):
            with self.subTest(unreleased=unreleased, before=before), self.assertRaises(prepare.Failure):
                self.section(unreleased, self.new, before)

    def test_the_first_release_has_no_previous_column(self):  # EC-9
        self.assertIn("| Service | This release |\n", self.section("\n- X\n", self.new, None, None))

    def test_a_prepared_or_incomplete_changelog_is_refused(self):
        with self.assertRaises(prepare.Failure):
            prepare.with_release_section(CHANGELOG.format("\n- X\n"), "0.1.0", self.new, None, None)
        with self.assertRaises(prepare.Failure):
            prepare.with_release_section("# Changelog\n", "0.2.0", self.new, None, None)

    def test_readme_names_the_release_once(self):
        self.assertEqual(prepare.with_readme_release("a\nrelease=0.1.0\nb\n", "0.2.0"), "a\nrelease=0.2.0\nb\n")
        for text in ("a\n", "release=1\nrelease=1\n"):
            with self.assertRaises(prepare.Failure):
                prepare.with_readme_release(text, "0.2.0")


class WriteBack(unittest.TestCase):
    def test_all_files_or_none(self):
        with tempfile.TemporaryDirectory() as work:
            copy, root = Path(work, "copy"), Path(work, "root")
            for folder, text in ((copy, "new"), (root, "old")):
                folder.mkdir()
                Path(folder, "a").write_text(text)
            Path(copy, "b").write_text("new")
            Path(root, "b").mkdir()  # cannot be written
            with self.assertRaises(prepare.Failure):
                prepare.write_back(copy, root, ["a", "b"])
            self.assertEqual(Path(root, "a").read_text(), "old")
            Path(root, "b").rmdir()
            self.assertEqual(prepare.write_back(copy, root, ["a", "b"]), ["a", "b"])
            self.assertEqual(Path(root, "b").read_text(), "new")


def report(name: str, vulnerabilities: list, family: str = "alpine") -> dict:
    return {"ArtifactName": name, "Metadata": {"OS": {"Family": family}}, "Results": [{"Target": "x", "Vulnerabilities": vulnerabilities}]}


def vulnerability(identifier: str, fixed: str = "", severity: str = "CRITICAL") -> dict:
    return {"VulnerabilityID": identifier, "PkgName": "lib|x", "InstalledVersion": "1", "FixedVersion": fixed, "Severity": severity}


class Scan(unittest.TestCase):
    def read(self, content) -> list:
        with tempfile.TemporaryDirectory() as work:
            path = Path(work, "report.json")
            if content is not None:
                path.write_text(content if isinstance(content, str) else json.dumps(content))
            return scan.findings(path, "caddy:2")

    def test_findings_with_and_without_a_fix(self):
        found = self.read(report("caddy:2", [vulnerability("CVE-2", "2"), vulnerability("CVE-1"), vulnerability("CVE-3", severity="HIGH")] * 2))
        self.assertEqual([(entry[0], entry[3]) for entry in found], [("CVE-1", ""), ("CVE-2", "2")])
        caddy = bundle_images.Image("caddy", "2", "sha256:x")
        text = scan.markdown("2026-12-28", [(caddy, found), (caddy._replace(tag="3"), [])])
        self.assertIn("on 2026-12-28", text)
        self.assertIn("2 critical: 1 with a fix, 1 without.", text)
        self.assertIn("| CVE-1 | lib\\|x | 1 | no fix |", text)
        self.assertTrue(text.endswith("`caddy:3`\n\nNone.\n"))

    def test_an_image_that_was_not_scanned_is_never_without_findings(self):  # EC-2
        nothing = report("caddy:2", [])
        for content in (None, "", "[]", {}, report("other", []), report("caddy:2", [], ""), report("caddy:2", [], "none"), nothing | {"Results": []}):
            with self.subTest(content), self.assertRaises(scan.ScanError):
                self.read(content)

    def run_main(self, trivy: str) -> tuple[int, Path]:
        work = Path(self.enterContext(tempfile.TemporaryDirectory()))
        tool = work / "trivy"
        tool.write_text(f"#!{sys.executable}\nimport json, sys\nout = sys.argv[sys.argv.index('--output') + 1]\n{trivy}\n")
        tool.chmod(0o755)
        with mock.patch.dict(os.environ, PATH=f"{work}:{os.environ['PATH']}"), mock.patch("time.sleep"), \
                contextlib.redirect_stderr(io.StringIO()):
            return scan.main(["--out", str(work / "out")]), work / "out/findings.md"

    def test_every_pinned_image_is_listed(self):
        code, findings = self.run_main(f"json.dump({report('?', [])!r} | {{'ArtifactName': sys.argv[-1]}}, open(out, 'w'))")
        self.assertEqual(code, 0)
        self.assertEqual(len(re.findall("^None[.]$", findings.read_text(), re.M)), 5)

    def test_a_failing_scan_fails_and_lists_nothing(self):
        code, findings = self.run_main("sys.exit(1)")
        self.assertEqual((code, findings.exists()), (1, False))


class Findings(unittest.TestCase):
    def test_adding_twice_replaces_the_section(self):
        once = add_findings.with_findings("Notes\n", "## A\n")
        twice = add_findings.with_findings(once + "\nafter\n", "## B\n")
        self.assertTrue(once.startswith("Notes\n\n<!--"))
        self.assertNotIn("## A", twice)
        self.assertIn("## B", twice)
        self.assertTrue(twice.startswith("Notes") and twice.endswith("after\n"))
        with self.assertRaises(ValueError):
            add_findings.with_findings(add_findings.BEGIN, "x")

    def test_main_edits_the_release(self):
        with tempfile.TemporaryDirectory() as work:
            path = Path(work, "findings.md")
            path.write_text("## A\n")
            with mock.patch("subprocess.run", return_value=subprocess.CompletedProcess([], 0, "Notes")) as run:
                self.assertEqual(add_findings.main(["v1.2.3", str(path)]), 0)
            self.assertEqual(run.call_args.args[0][:4], ["gh", "release", "edit", "v1.2.3"])
            self.assertIn("Notes\n\n<!--", run.call_args.kwargs["input"])


if __name__ == "__main__":
    unittest.main()
