# PROJ-7: Checks across the deployment folder and setup steps are registered per feature too

**Status:** in force
**Date:** 2026-12-12
**Source:** [features/PROJ-7-ofe-in-the-stack/design.md](../../features/PROJ-7-ofe-in-the-stack/design.md), Decision Log; adds to [PROJ-6-settings-and-secrets-are-registered.md](PROJ-6-settings-and-secrets-are-registered.md), which stays in force

## Context
PROJ-6 registers settings, secrets and rules across settings per feature (`FolderRegistration`) and keeps feature names out of `setup` and `check`. PROJ-7 needs more: the OFE's signing key depends on a setting (its `kid` names the issuer), a missing key must sometimes be refused instead of generated, the issuer record has to be compared with the key and the settings, and the reserved account has to be written into `accounts.yaml` and `secrets/client-secrets`.

## Decision
- `FolderRegistration` gets two more lists, both empty by default:
  - `folderChecks()`: `FolderCheck`s that see the folder, the effective settings, the tools and the time (`FolderState`, with `setup()` telling `setup` from `check`) and add findings; `setup` runs them before it writes anything (an error stops it), `check` and `up` after the settings and secrets checks.
  - `setupSteps()`: `SetupStep`s that `setup` runs after the secrets and `.env` are written, e.g. to add an entry to `accounts.yaml`; they write through `FolderAccess` and report what they added.
- A secret's generator gets a `Secret.Context` (random source, the effective settings, the time), so a secret may depend on settings. A generated secret may have a `Secret.Refusal`: when the file is missing and the refusal gives a finding, `setup` generates nothing and both `setup` and `check` report that finding instead of `SECRET_MISSING`.
- The PROJ-6 rules stay: a generated secret is created once and never replaced by `setup`; no code outside the registrations names a feature's setting or secret.

## Alternatives considered
- Handle the issuer and the account inside `DeploymentFolder`: feature names in the generic code, against the PROJ-6 record.
- A separate command for the OFE's preparation: one more step the operator can forget before `up`.

## Consequences
- Later features with state across files (e.g. check packs with `packs.yaml`, backup settings with a target) add folder checks and setup steps instead of changing `DeploymentFolder`.
- Folder checks must be cheap and must not change files; setup steps must be idempotent (a second `setup` adds nothing).

## Check
- `git grep -nE 'implements (FolderCheck|SetupStep)|FolderCheck|SetupStep' -- off-deploy-cli/src/main` finds the interfaces, `FolderRegistration`, `Registry`, `DeploymentFolder` and registration classes only.
- `git grep -nE 'OfeRegistration|ReservedAccount|IssuerRecord' -- off-deploy-cli/src/main/java/org/openfitnessframework/off/deploy/cli/folder/DeploymentFolder.java` finds nothing.
