# PROJ-6: Settings and secrets of the deployment folder are registered per feature, including secrets the operator provides

**Status:** in force
**Date:** 2026-12-12
**Source:** [features/PROJ-6-compose-stack/design.md](../../features/PROJ-6-compose-stack/design.md), Decision Log; replaces [PROJ-5-settings-and-secrets-are-registered.md](PROJ-5-settings-and-secrets-are-registered.md)

## Context
The deployment folder holds the settings (`.env`) and secrets (`secrets/`) of every part of the stack. PROJ-5 made them registered per feature, with secrets that `setup` generates. PROJ-6 needs a secret nobody can generate: the S3 secret access key belongs to the operator's object store, and is needed only when `OFC_BLOB_STORE=s3`. Its spec (Technical Constraints) asks to extend the registry instead of adding a special case.

## Decision
- Every feature that needs a setting, a secret or a rule across settings implements `FolderRegistration` (package `org.openfitnessframework.off.deploy.cli.folder`) once and lists the class in `off-deploy-cli/src/main/resources/META-INF/services/org.openfitnessframework.off.deploy.cli.folder.FolderRegistration`.
- A `Setting` has a name (`UPPER_SNAKE_CASE`), a `SettingsGroup` (comment heading and order), a description, a default, an example and a rule for its value; a `SettingsRule` checks several settings at once.
- A `Secret` has a file name in `secrets/`, a description, a mode and an owner (`0600`, `10001:10001` for the services), and **either** a generator **or** a requirement:
  - generated (`Secret.forServices`): `setup` creates it once (temporary file in `secrets/`, mode and owner set, renamed into place) and never replaces it; `check` reports it missing.
  - provided by the operator (`Secret.fromOperator`, with a `Secret.Requirement` of one setting and value, e.g. `OFC_BLOB_STORE=s3`): never created by `setup`; written only by `off-deploy secret set <name>`, which reads the value from standard input (never from an argument or a terminal) and writes it through a temporary file and rename with the registered mode and owner; `check` requires it only while the setting has that value, and its message names the exact `off-deploy secret set <name>` command.
- `setup` writes every registered setting with three comment lines (what, default, example) under its group's heading, adds a missing one at the end of `.env` and never changes an existing line. `check` reports unknown, duplicate, missing and invalid settings and checks each present secret's type, mode and owner without reading it.
- No code outside the registrations names a feature's setting or secret, except where the feature's own code reads it.

## Alternatives considered
- Keep the PROJ-5 record and handle `s3-secret-key` as a special case in `check`: every later operator-provided secret (e.g. backup target credentials) would need another one.
- Let `setup` create an empty placeholder file for the operator to fill: an empty secret would pass silently or be written by an editor with the wrong owner and mode; `secret set` keeps owner, mode and atomic replacement in one place.
- Accept the value as an argument of `secret set`: it would stay in the shell history and in process listings.

## Consequences
- PROJ-7, PROJ-10 and later features register their settings and secrets, generated or provided, and get `setup`, `check`, the `.env` comments and `secret set` for free.
- A setting name or secret file registered twice stops the CLI at start (a programming error, found by any test that loads the registry). A secret with both a generator and a requirement is a programming error too.

## Check
- `git grep -n 'FolderRegistration' -- '*/src/main/*.java'` finds only the interface, `Registry` and the registration classes.
- `git grep -nE '"(OFE_HOST|OFC_HOST|OVA_HOST|AUTH_HOST|token-server-health-token)"' -- off-deploy-cli/src/main` finds the names only in `CoreRegistration` and `HostNames`.
- `git grep -n 'Secret.fromOperator' -- '*/src/main/*.java'` finds only registration classes; `SecretSetCommand` is the only command that writes such a secret.
- Every class listed in the `META-INF/services` file implements `FolderRegistration`.
