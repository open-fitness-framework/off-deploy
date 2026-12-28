# PROJ-11: Renamed and removed settings are registered

**Status:** in force
**Date:** 2026-12-28
**Source:** [features/PROJ-11-upgrade-and-rollback/design.md](../../features/PROJ-11-upgrade-and-rollback/design.md), Decision Log

## Context
A deployment folder of an earlier release of the same major version must work without an edit (spec AC-19 to AC-21). Unknown settings are errors, so a changed name would stop the stack.

## Decision
- The feature that owns a setting registers its old name in `FolderRegistration.renamed()` (old name to new name) or `FolderRegistration.removed()` (name to what the operator should do), and keeps the entry until the next major version.
- The value under an old name applies as if it had the new one, with the warning `SETTING_RENAMED`; both names set is an error (`SETTING_DUPLICATE`). A removed setting is ignored with the warning `SETTING_REMOVED`.
- A setting missing in `.env` has its default. Only a setting without a default is an error. A new setting without a default is therefore possible only with a new major version.
- No command rewrites `.env` for this; the operator renames the line when they like.

## Alternatives considered
- A list of old names in the check: generic code would name the settings of features, against the PROJ-6 registry record.
- Rewriting `.env` in the upgrade: only the release line may change in the committed files (AC-8).

## Consequences
- Code reads settings only through the registry's effective values, never by name from the file.
- `src/test/resources/previous-release/` of `off-deploy-cli` holds a folder of the previous release; since PROJ-19 every release replaces it with its own ([decision](PROJ-19-every-release-leaves-its-folder-as-test-data.md)).

## Check
- `CompatibilityTest` checks the previous release's folder with the current release.
- `git grep -nE 'Map<String, String> (renamed|removed)\(\)' -- off-deploy-cli/src/main` finds `FolderRegistration`, `Registry` and the features that changed a setting.
