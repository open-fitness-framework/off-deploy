# PROJ-19: Every release leaves its deployment folder as test data

**Status:** in force
**Date:** 2026-12-28
**Source:** [features/PROJ-19-publishing-releases/design.md](../../features/PROJ-19-publishing-releases/design.md), Decision Log

## Context
Within a major version a deployment folder of an earlier release keeps working (PROJ-11). Its test needs a folder written by the previous release. PROJ-11 had it replaced only when the format changes, which somebody has to notice; the spec (AC-13) asks for every release, without a step by hand.

## Decision
- `scripts/release/prepare.py` writes the folder the new release's `setup` makes to `off-deploy-cli/src/test/resources/previous-release/` and replaces the one before. It is part of the release's pull request.
- The folder holds only `.env`, `.gitignore`, `accounts.yaml` and `packs.yaml`, never `secrets/`; the digest of the image is a recognisable test value.

## Alternatives considered
- Only when the format changes, as before: a forgotten update goes unnoticed.
- Attaching the folder to the GitHub release: tests would need the network, and the first build after a release would differ from the last.

## Consequences
- A feature that adds a file `setup` writes into the folder and git keeps adds it to `ReleaseFolder.FILES`.
- Only the folder of the last release is kept; older ones are in git's history.

## Check
- `CompatibilityTest` checks the stored folder with the current code and what `ReleaseFolder` writes.
