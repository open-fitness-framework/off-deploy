# PROJ-7: The OFE's issuer and signing key are recorded at its first start and protected afterwards

**Status:** in force
**Date:** 2026-12-12
**Source:** [features/PROJ-7-ofe-in-the-stack/design.md](../../features/PROJ-7-ofe-in-the-stack/design.md), Decision Log

## Context
The OFE signs every report with `secrets/ofe-signing-key` under its issuer, its public URL `https://<OFE host>/` (with the port when `HTTPS_PORT` is not 443). A report stays verifiable only while that issuer serves that key. The OFE itself only refuses a key whose `kid` does not start with its configured issuer; a new key for the same issuer, or a changed issuer together with a new key, would start silently and leave every earlier report unverifiable (spec AC-9 to AC-11, EC-6, EC-9).

## Decision
- Right before `off-deploy up` starts the OFE for the first time, it writes `ofe-issuer.yaml` into the deployment folder (outside `secrets/`, committed with the folder): the issuer, the signing key's `kid` and the time. A later `up` never changes it.
- While the record exists:
  - `setup` and `up` never generate a signing key; a missing key is `ISSUER_KEY_MISSING` (exit 2, restore `secrets/` from a backup);
  - `check` and `up` refuse a key with another `kid` (`ISSUER_KEY_CHANGED`) and settings that give another issuer (`ISSUER_CHANGED`, naming both; the record may be deleted only if no report was issued under it); `up` then starts nothing.
- Without the record nothing is protected (EC-9): `setup` generates a missing key for the current issuer; a key whose `kid` names another issuer is refused (`ISSUER_KEY_MISMATCH`) and never replaced by the CLI: the operator deletes it and runs `setup`.
- The key is a private P-256 JWK with `kid` `<issuer>#key-<yyyymmdd>-<4 hex>`, as the OFE generates them.

## Alternatives considered
- Rely on the OFE's own `kid` check: it does not notice a replaced key for the same issuer.
- Keep the record under `secrets/`: it would not be committed, and a restored folder without `secrets/` could not tell which key is missing.
- Replace a key of another issuer automatically while no record exists: it would go against the PROJ-6 record (a generated secret is never replaced), and a folder restored without its record would lose a key that signed reports.

## Consequences
- Changing `MODE`, `DOMAIN`, `OFE_HOST` or `HTTPS_PORT` after the first `up` needs a deliberate deletion of the record; the operator guide explains when that is safe.
- A key rotation of the OFE (planned) must keep the recorded key in the OFE's key history and update the record in the same command; replacing the file is refused.
- Backups of the deployment must include `secrets/ofe-signing-key`; `ofe-issuer.yaml` is in git.

## Check
- `git grep -n '"ofe-issuer.yaml"' -- off-deploy-cli/src/main` finds the name only in `IssuerRecord`.
- `git grep -n 'IssuerRecord.write' -- off-deploy-cli/src/main` finds only `UpCommand`.
- `git grep -nE 'ISSUER_KEY_MISSING|ISSUER_KEY_CHANGED|ISSUER_CHANGED|ISSUER_KEY_MISMATCH' -- off-deploy-cli/src/main` finds the codes only in `OfeRegistration`.
- `OfeRegistrationTest` covers the refusals; it must stay green.
