#!/usr/bin/env python3
"""Lists the critical vulnerabilities of every image the bundle pins (PROJ-19, AC-14, EC-2).

    scripts/release/scan.py --out <folder>

Needs trivy. Writes findings.md (for the run's summary and the release notes) and trivy's report per
image. Findings do not fail the script; an image that could not be scanned does.
"""

from __future__ import annotations

import argparse
import datetime
import json
import os
import subprocess
import sys
import time
from pathlib import Path

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))
import bundle_images  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
ATTEMPTS = 3


class ScanError(Exception):
    """An image has no usable report."""


def scan(image: str, report: Path, pause: float = 20) -> None:
    command = [
        "trivy", "image", "--quiet", "--timeout", "10m", "--platform", "linux/amd64", "--scanners", "vuln",
        "--severity", "CRITICAL", "--format", "json", "--output", str(report), image,
    ]
    for attempt in range(1, ATTEMPTS + 1):
        report.unlink(missing_ok=True)
        code = subprocess.run(command, check=False).returncode
        if code == 0:
            return
        print(f"trivy ends with {code} for {image} (attempt {attempt} of {ATTEMPTS})", file=sys.stderr)
        if attempt < ATTEMPTS:
            time.sleep(pause)
    raise ScanError(f"{image} could not be scanned. Is its registry or the vulnerability database unreachable?")


def findings(report: Path, image: str) -> list[tuple[str, str, str, str]]:
    """Id, package, installed version and fixed version ("" if there is none) of each vulnerability."""
    try:
        data = json.loads(report.read_text(encoding="utf-8"))
    except (OSError, ValueError) as problem:
        raise ScanError(f"the report for {image} cannot be read: {problem}") from problem
    if not isinstance(data, dict) or data.get("ArtifactName") != image:
        raise ScanError(f"the report is not one for {image}")
    system = ((data.get("Metadata") or {}).get("OS") or {}).get("Family")
    # Trivy ends with 0 for an image whose system it does not know, without having looked at its packages
    if not system or system == "none" or not data.get("Results"):
        raise ScanError(f"trivy recognised no packages in {image}")
    found = set()
    for result in data["Results"]:
        for entry in result.get("Vulnerabilities") or []:
            if entry.get("Severity") == "CRITICAL":
                found.add(
                    tuple(str(entry.get(k) or "") for k in ("VulnerabilityID", "PkgName", "InstalledVersion", "FixedVersion"))
                )
    return sorted(found)


def cell(text: str) -> str:
    """Text from a report, safe in a table of the notes."""
    return text.replace("\\", "\\\\").replace("|", "\\|").replace("<", "&lt;").replace("`", "'").replace("\n", " ")


def markdown(date: str, results: list[tuple[bundle_images.Image, list[tuple[str, str, str, str]]]]) -> str:
    lines = [
        "## Critical vulnerabilities in the pinned images",
        "",
        f"Scanned with Trivy on {date}. The list says nothing about whether the stack is affected.",
    ]
    for image, found in results:
        lines += ["", f"### {image.name} `{image.repository}:{image.tag}`", ""]
        if not found:
            lines.append("None.")
            continue
        fixed = sum(1 for entry in found if entry[3])
        lines += [
            f"{len(found)} critical: {fixed} with a fix, {len(found) - fixed} without.",
            "",
            "| Vulnerability | Package | Installed | Fixed in |",
            "|---|---|---|---|",
        ]
        lines += [
            f"| {cell(i)} | {cell(package)} | {cell(installed)} | {cell(fix) or 'no fix'} |"
            for i, package, installed, fix in found
        ]
    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--out", required=True, type=Path)
    out = parser.parse_args(argv).out
    out.mkdir(parents=True, exist_ok=True)
    date = datetime.datetime.now(datetime.timezone.utc).date().isoformat()
    try:
        files = sorted((ROOT / bundle_images.BUNDLE).glob("compose*.yml"))
        results = []
        for image in bundle_images.pinned(f.read_text(encoding="utf-8") for f in files).values():
            report = out / (image.repository.rsplit("/", 1)[-1] + ".json")
            print(f"scanning {image.reference}", file=sys.stderr)
            scan(image.reference, report)
            results.append((image, findings(report, image.reference)))
    except (ScanError, ValueError) as problem:
        print(f"::error::{problem}" if os.environ.get("GITHUB_ACTIONS") else f"ERROR: {problem}", file=sys.stderr)
        return 1
    (out / "findings.md").write_text(markdown(date, results), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
