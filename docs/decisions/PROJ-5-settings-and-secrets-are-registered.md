# PROJ-5: Settings and secrets of the deployment folder are registered per feature

**Status:** replaced by PROJ-6-settings-and-secrets-are-registered.md
**Date:** 2026-12-11
**Source:** [features/PROJ-5-deployment-folder/design.md](../../features/PROJ-5-deployment-folder/design.md), Decision Log

## Context
The deployment folder holds the settings (`.env`) and secrets (`secrets/`) of every part of the stack. PROJ-5 builds `setup` and `check`; PROJ-6, PROJ-7, PROJ-10 and later features bring settings and secrets of their own. The spec (AC-25) demands that they are handled without changes to `setup` and `check`.

## Decision
- Every feature that needs a setting, a secret or a rule across settings implements `FolderRegistration` (package `org.openfitnessframework.off.deploy.cli.folder`) once and lists the class in `off-deploy-cli/src/main/resources/META-INF/services/org.openfitnessframework.off.deploy.cli.folder.FolderRegistration`.
- A `Setting` has a name (`UPPER_SNAKE_CASE`), a `SettingsGroup` (comment heading and order), a description, a default, an example and a rule for its value; a `Secret` has a file name in `secrets/`, a description, a generator, a mode and an owner (`Secret.forServices`: `0600`, `10001:10001`); a `SettingsRule` checks several settings at once.
- `setup` writes every registered setting with three comment lines (what, default, example) under its group's heading, adds a missing one at the end of `.env` and never changes an existing line; it generates a missing secret once (temporary file in `secrets/`, mode and owner set, renamed into place) and never replaces one. `check` reports unknown, duplicate, missing and invalid settings and checks each secret's type, mode and owner without reading it.
- No code outside the registrations names a feature's setting or secret, except where the feature's own code reads it.

## Alternatives considered
- One fixed list of settings and secrets in `setup` and `check`: every feature would change their code, against AC-25.
- All settings and secrets of the planned stack in PROJ-5: rejected in the spec (PROJ-5 would fix names PROJ-6 and PROJ-7 own).

## Consequences
- PROJ-6, PROJ-7 and PROJ-10 register their settings and secrets and get `setup`, `check` and the `.env` comments for free; PROJ-11 adds renames and removals on top of the same registry.
- A setting name or secret file registered twice stops the CLI at start (a programming error, found by any test that loads the registry).

## Check
- `git grep -n 'FolderRegistration' -- '*/src/main/*.java'` finds only the interface, `Registry` and the registration classes.
- `git grep -nE '"(OFE_HOST|OFC_HOST|OVA_HOST|AUTH_HOST|token-server-health-token)"' -- off-deploy-cli/src/main` finds the names only in `CoreRegistration` and `HostNames`.
- Every class listed in the `META-INF/services` file implements `FolderRegistration`.
