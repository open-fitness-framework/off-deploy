# PROJ-19: Pinned images stand literally in the Compose files

**Status:** in force
**Date:** 2026-12-28
**Source:** [features/PROJ-19-publishing-releases/design.md](../../features/PROJ-19-publishing-releases/design.md), Decision Log

## Context
Dependabot proposes new versions of the images the bundle pins. It reads every service's image, but replaces only text of the form `image: name:tag@digest`. The OFE's image stood behind a YAML anchor and would never have been updated (spec AC-18, EC-6).

## Decision
- Every pinned image is written out as `image: name:tag@sha256:<digest>` at each service that uses it, repeated where services share it. No anchor, no variable, no quotes, no `latest`.
- One image has one version in the whole bundle.
- The images the CLI sets (`OFF_DEPLOY_IMAGE`, `OFF_DEPLOY_DATABASE_IMAGE`) are no pins and stay variables.

## Alternatives considered
- Keeping the anchor and raising the OFE by hand: the most important service would be the one nobody is reminded of.

## Consequences
- The OFE's reference stands twice; the check below refuses two different versions.
- The release scripts read the versions from the same lines.

## Check
- `scripts/check-bundle` (check `compose-bundle`) fails for any other form.
