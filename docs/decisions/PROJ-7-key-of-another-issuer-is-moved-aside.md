# PROJ-7: Without an issuer record, a signing key of another issuer is moved aside and replaced

**Status:** in force
**Date:** 2026-12-12
**Source:** [features/PROJ-7-ofe-in-the-stack/design.md](../../features/PROJ-7-ofe-in-the-stack/design.md), Decision Log; the human's answer on issue #24 (option B with the move-aside rule). A narrow exception to [PROJ-6-settings-and-secrets-are-registered.md](PROJ-6-settings-and-secrets-are-registered.md) ("a generated secret is never replaced"), which stays in force for every other secret.

## Context
The OFE 0.3.0 refuses to start with a signing key whose `kid` does not start with `<issuer>#`. `setup` generates `secrets/ofe-signing-key` for the issuer the settings give at that moment. When `MODE`, `DOMAIN`, `OFE_HOST` or `HTTPS_PORT` change before the OFE's first start, or after a local trial whose issuer record the operator deleted (spec EC-6), the key names another issuer and the OFE cannot start. The PROJ-6 rule would leave the operator to delete a root-owned secret by hand.

## Decision
- **Condition:** only while the deployment folder has **no** `ofe-issuer.yaml`, and only for `secrets/ofe-signing-key` whose `kid` names another issuer than the settings give. With a record, the key is never replaced (`ISSUER_KEY_CHANGED`, `ISSUER_CHANGED`, `ISSUER_KEY_MISSING` stay as they are). A key that cannot be read as a JWK with a `kid` is never replaced (`ISSUER_KEY_INVALID`).
- **Who:** `setup` (as a setup step after the secrets are written) and `up` (right before it writes the issuer record, after the steps and before the services start). `check` changes nothing: it reports a warning `ISSUER_KEY_MISMATCH` naming both issuers and saying that `setup` and `up` will replace the key.
- **Move aside, never delete:** the old file is renamed, under the lock of `secrets/`, to `secrets/ofe-signing-key.replaced-<UTC timestamp>` (`yyyyMMdd'T'HHmmss'Z'`), which keeps its mode and owner. Then a new key for the current issuer is written the usual way (temporary file, `0600`, `10001:10001`, renamed into place). If the new key cannot be written, the old one is moved back.
- **One line:** the command prints one line naming the old issuer, the new one and the file the old key was moved to; never key material.

## Alternatives considered
- Keep the refusal and let the operator delete the key (option A): EC-6 would not hold as written, and the operator needs `sudo` for a secret owned by `10001`.
- Delete the old key when replacing it: a folder restored without its record (EC-9) and with changed settings would lose a key that may have signed reports; moving it aside keeps the replacement reversible by hand.
- Generate the key at the first `up` instead of at `setup` (option C): changes AC-8 and still fails after a local trial (EC-6).

## Consequences
- A folder restored without `ofe-issuer.yaml` and with settings that give another issuer gets a new key; the old one stays in `secrets/` and the operator can move it back and change the settings back.
- Moved-aside keys stay in `secrets/` until the operator removes them; backups of `secrets/` include them.

## Check
- `git grep -n 'REPLACED_PREFIX' -- off-deploy-cli/src/main` finds the name only in `OfeKeyReplacement` and `OfeRegistration`.
- `git grep -n 'OfeKeyReplacement' -- off-deploy-cli/src/main` finds, besides the class itself, only `OfeRegistration` (the setup step and the warning) and `UpCommand`.
- `OfeRegistrationTest` (`setupMovesAKeyOfAnotherIssuerAsideWhileThereIsNoRecord`, `setupNeverReplacesTheKeyWhileThereIsARecord`) and `StackCommandsTest` (`afterAModeChangeDeletingTheRecordIsEnoughToStartAgain`) must stay green.
