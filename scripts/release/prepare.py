#!/usr/bin/env python3
"""Prepares a release on a branch (PROJ-19, AC-5, AC-6 and AC-13).

    scripts/release/prepare.py X.Y.Z [--date YYYY-MM-DD]

Sets the version in all POMs and in README.md, turns "## [Unreleased]" of CHANGELOG.md into the
release's section with "Service versions" and "Manual steps", and writes the release's deployment
folder as test data for the next one. It works on a copy and writes the result back at the end, so a
failure leaves every file as it was. Then commit, open a pull request, merge it and tag the merge
commit. Needs git, a JDK and access to GitHub. Runbook: docs/operations.md, section 10.
"""

from __future__ import annotations

import argparse
import datetime
import io
import os
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import urllib.request
from pathlib import Path

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))
import bundle_images  # noqa: E402

VERSION = re.compile(r"(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)")
TEST_DATA = "off-deploy-cli/src/test/resources/previous-release"
README_LINE = re.compile(r"^(\s*release=)(\S+)$", re.M)
COMPONENT = re.compile(r"factory-pipelines/\.github/workflows/java-release-build\.yml@(v\d+\.\d+\.\d+)\b")

Images = dict[str, bundle_images.Image]


class Failure(Exception):
    """The release cannot be prepared; nothing was changed."""


def number(version: str) -> tuple[int, int, int]:
    match = VERSION.fullmatch(version)
    if match is None:
        raise Failure(f"'{version}' is not a version. Write X.Y.Z, for example 0.2.0")
    return tuple(int(part) for part in match.groups())  # type: ignore[return-value]


def previous_release(version: str, tags: list[str]) -> str | None:
    """The highest release below the version; fails if the version cannot be released any more."""
    wanted = number(version)
    released = sorted(number(tag[1:]) for tag in tags if tag.startswith("v") and VERSION.fullmatch(tag[1:]))
    if wanted in released:
        raise Failure(f"{version} is already released (tag v{version})")
    if any(other[:2] == wanted[:2] and other > wanted for other in released):
        raise Failure(f"a higher patch of {wanted[0]}.{wanted[1]} is already released")
    lower = [other for other in released if other < wanted]
    return ".".join(map(str, lower[-1])) if lower else None


# the changelog


def split_section(text: str) -> tuple[str, str, str]:
    """The changelog before, in and after the section Unreleased."""
    match = re.search(r"^## \[Unreleased\][^\n]*\n", text, re.M)
    if match is None:
        raise Failure("CHANGELOG.md has no section '## [Unreleased]'")
    end = re.search(r"^(## \[|\[[^\]]+\]: \S)", text[match.end():], re.M)
    stop = match.end() + end.start() if end else len(text)
    return text[: match.end()], text[match.end(): stop], text[stop:]


def split_manual_steps(section: str) -> tuple[str, str]:
    """The changes, and what the maintainer wrote under "### Manual steps"."""
    match = re.search(r"^### Manual steps[ \t]*$", section, re.M)
    if match is None:
        return section.strip(), ""
    rest = section[match.end():]
    end = re.search(r"^### ", rest, re.M)
    steps, after = (rest[: end.start()], rest[end.start():]) if end else (rest, "")
    return (section[: match.start()].rstrip() + "\n\n" + after).strip(), steps.strip()


def version_table(now: Images, before: Images | None, previous: str | None) -> str:
    if before is None:
        lines = ["| Service | This release |", "|---|---|"]
        return "\n".join(lines + [f"| {image.name} | {image.version} |" for image in now.values()])
    lines = [f"| Service | This release | {previous} |", "|---|---|---|"]
    for repository, image in now.items():
        old = before.get(repository)
        rebuilt = old is not None and old.version == image.version and old != image
        lines.append(
            f"| {image.name} | {image.version}{' (new build)' if rebuilt else ''} | {old.version if old else '–'} |"
        )
    lines += [f"| {old.name} | – | {old.version} |" for repository, old in before.items() if repository not in now]
    return "\n".join(lines)


def with_release_section(changelog: str, version: str, now: Images, before: Images | None, previous: str | None) -> str:
    """The changelog with everything the release's section needs, still under Unreleased."""
    if re.search(r"^## \[" + re.escape(version) + r"\]", changelog, re.M):
        raise Failure(f"CHANGELOG.md already has a section for {version}. Undo the earlier preparation first")
    head, section, tail = split_section(changelog)
    if re.search(r"^### Service versions[ \t]*$", section, re.M):
        raise Failure("the section Unreleased already has 'Service versions'; this script writes it")
    changes, steps = split_manual_steps(section)
    if not changes:
        if before is None:
            raise Failure("the section Unreleased of CHANGELOG.md is empty: there is nothing to release")
        if now == before:
            raise Failure(f"nothing changed since {previous}: Unreleased is empty and the service images are the same")
        names = [image.name for repository, image in now.items() if before.get(repository) != image]
        changes = "### Changed\n\n- New images: " + (", ".join(names) or "fewer services") + ". See the versions below."
    body = (
        f"\n{changes}\n\n### Service versions\n\n{version_table(now, before, previous)}\n\n"
        f"### Manual steps\n\n{steps or 'None'}\n"
    )
    return head + body + ("\n" + tail if tail else "")


def with_readme_release(readme: str, version: str) -> str:
    changed, count = README_LINE.subn(lambda match: match.group(1) + version, readme)
    if count != 1:
        raise Failure(f"README.md has to name the release in exactly one line 'release=X.Y.Z', found {count}")
    return changed


# the repository


def run(*command: str, cwd: Path) -> str:
    done = subprocess.run(command, cwd=cwd, check=False, stdout=subprocess.PIPE, stderr=subprocess.PIPE, encoding="utf-8")
    if done.returncode != 0:
        detail = (done.stdout + done.stderr).strip()[-4000:]
        raise Failure(f"'{' '.join(command)}' ends with {done.returncode}\n{detail}")
    return done.stdout


def images_of(root: Path) -> Images:
    files = sorted((root / bundle_images.BUNDLE).glob("compose*.yml"))
    return bundle_images.pinned(file.read_text(encoding="utf-8") for file in files)


def images_of_release(root: Path, version: str) -> Images:
    tag = f"refs/tags/v{version}"
    names = run("git", "ls-tree", "--name-only", tag, bundle_images.BUNDLE + "/", cwd=root).splitlines()
    return bundle_images.pinned(
        run("git", "show", f"{tag}:{name}", cwd=root)
        for name in names
        if re.fullmatch(r"compose.*\.yml", name.rsplit("/", 1)[-1])
    )


def copy_of(root: Path, target: Path) -> None:
    """The repository's files as they are now, without ignored ones and without .git."""
    for name in run("git", "ls-files", "-z", "--cached", "--others", "--exclude-standard", cwd=root).split("\0"):
        if name and (root / name).is_file():
            (target / name).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(root / name, target / name)


def component(root: Path, target: Path) -> Path:
    """The release component of factory-pipelines, in the version the release workflow calls."""
    versions = set(COMPONENT.findall((root / ".github/workflows/release.yml").read_text(encoding="utf-8")))
    if len(versions) != 1:
        raise Failure("release.yml has to call java-release-build.yml with one version")
    url = f"https://codeload.github.com/thorsten-reitz/factory-pipelines/tar.gz/refs/tags/{versions.pop()}"
    try:
        with urllib.request.urlopen(url, timeout=60) as answer:
            archive = answer.read()
        with tarfile.open(fileobj=io.BytesIO(archive), mode="r:gz") as tar:
            tar.extractall(target, filter="data")
    except (OSError, tarfile.TarError) as problem:
        raise Failure(f"the release component cannot be downloaded from {url}: {problem}") from problem
    found = list(target.glob("*/java-release/release.py"))
    if len(found) != 1:
        raise Failure(f"{url} has no java-release/release.py")
    return found[0]


def write_back(copy: Path, root: Path, names: list[str]) -> list[str]:
    """Replaces the changed files, all of them or none."""
    changed = [n for n in names if not (root / n).is_file() or (root / n).read_bytes() != (copy / n).read_bytes()]
    before = {name: (root / name).read_bytes() if (root / name).is_file() else None for name in changed}
    done: list[str] = []
    try:
        for name in changed:
            done.append(name)
            (root / name).parent.mkdir(parents=True, exist_ok=True)
            (root / name).write_bytes((copy / name).read_bytes())
    except OSError as problem:
        for name in done:
            content = before[name]
            if content is None:
                if (root / name).is_file():
                    (root / name).unlink()
            else:
                (root / name).write_bytes(content)
        raise Failure(f"the files cannot be written: {problem}") from problem
    return changed


def prepare(root: Path, version: str, date: str) -> list[str]:
    number(version)
    if run("git", "remote", cwd=root).strip():
        run("git", "fetch", "--quiet", "--tags", "origin", cwd=root)
    previous = previous_release(version, run("git", "tag", "--list", "v*", cwd=root).split())
    now = images_of(root)
    before = images_of_release(root, previous) if previous else None
    changelog = with_release_section(
        (root / "CHANGELOG.md").read_text(encoding="utf-8"), version, now, before, previous
    )
    readme = with_readme_release((root / "README.md").read_text(encoding="utf-8"), version)

    with tempfile.TemporaryDirectory(prefix="off-deploy-prepare-") as work:
        copy = Path(work) / "repository"
        copy_of(root, copy)
        (copy / "CHANGELOG.md").write_text(changelog, encoding="utf-8")
        (copy / "README.md").write_text(readme, encoding="utf-8")
        script = component(root, Path(work) / "component")
        run(sys.executable, str(script), "--project", str(copy), "prepare-version", version, "--date", date, cwd=copy)
        print("building the release's deployment folder ...", file=sys.stderr)
        run("./mvnw", "-B", "-q", "-DskipTests", "-DskipITs", "-pl", "off-deploy-cli", "-am", "package", cwd=copy)
        jars = [copy / f"off-deploy-cli/target/off-deploy-cli-{version}-{kind}.jar" for kind in ("all", "tests")]
        java = Path(os.environ["JAVA_HOME"], "bin", "java") if os.environ.get("JAVA_HOME") else Path("java")
        run(
            str(java), "-cp", os.pathsep.join(map(str, jars)),
            "org.openfitnessframework.off.deploy.cli.folder.ReleaseFolder", version, str(copy / TEST_DATA), cwd=copy,
        )
        poms = [p.relative_to(copy).as_posix() for p in sorted(copy.rglob("pom.xml")) if "target" not in p.parts]
        data = [p.relative_to(copy).as_posix() for p in sorted((copy / TEST_DATA).iterdir())]
        return write_back(copy, root, [*poms, "README.md", "CHANGELOG.md", *data])


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("version")
    parser.add_argument("--date", default=datetime.datetime.now(datetime.timezone.utc).date().isoformat())
    args = parser.parse_args(argv)
    try:
        if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", args.date):
            raise Failure(f"'{args.date}' is not a date. Write YYYY-MM-DD")
        changed = prepare(Path(__file__).resolve().parents[2], args.version, args.date)
    except (Failure, OSError, ValueError) as problem:
        print(f"ERROR: {problem}\nNo file was changed.", file=sys.stderr)
        return 1
    print("\n".join(changed))
    print(
        f"\n{args.version} is prepared. Commit the files, open a pull request, merge it, then tag the merge"
        f" commit with v{args.version}.",
        file=sys.stderr,
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
