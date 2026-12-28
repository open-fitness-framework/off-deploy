#!/usr/bin/env python3
"""Puts the findings of scan.py into the notes of a published GitHub release (PROJ-19, AC-15).

    scripts/release/add_findings.py <tag> <findings.md>

Needs gh with a token that may edit releases. Running it again replaces the section.
"""

from __future__ import annotations

import subprocess
import sys
from pathlib import Path

BEGIN = "<!-- findings: begin -->"
END = "<!-- findings: end -->"


def with_findings(notes: str, findings: str) -> str:
    section = f"{BEGIN}\n{findings.strip()}\n{END}\n"
    head, begin, rest = notes.partition(BEGIN)
    if not begin:
        return notes.rstrip() + "\n\n" + section
    _, end, tail = rest.partition(END)
    if not end:
        raise ValueError(f"the notes have {BEGIN} without {END}")
    return head + section + tail.lstrip("\n")


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    tag, findings = argv[0], Path(argv[1]).read_text(encoding="utf-8")
    if not findings.strip():
        print("ERROR: the list of findings is empty", file=sys.stderr)
        return 1
    notes = subprocess.run(
        ["gh", "release", "view", tag, "--json", "body", "--jq", ".body"],
        check=True, stdout=subprocess.PIPE, encoding="utf-8",
    ).stdout
    subprocess.run(
        ["gh", "release", "edit", tag, "--notes-file", "-"],
        check=True, input=with_findings(notes, findings), encoding="utf-8",
    )
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
