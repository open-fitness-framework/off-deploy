# PROJ-2: The token signing keys are one JSON file of private P-256 JWKs

**Status:** replaced by [PROJ-4-token-keys-with-signing-times.md](PROJ-4-token-keys-with-signing-times.md)
**Date:** 2026-12-11
**Source:** [features/PROJ-2-ci-test/design.md](../../features/PROJ-2-ci-test/design.md), Decision Log

## Context
The token server signs tokens with ES256 and publishes its public keys as a JWKS. A rotation needs the previous key next to the current one, so that tokens signed before the rotation stay valid. `docs/operations.md` already names the file `secrets/token-keys` and calls its content private JWKs. PROJ-2 needed a key for the CI test environment, which is generated at test time by the image itself.

## Decision
- The signing keys live in one file, `secrets/token-keys` in the deployment folder (`OFF_DEPLOY_TOKEN_KEYS_FILE` may name another path).
- The file is a JSON object with the single member `keys`: a list of one or two private EC P-256 JWKs with exactly `kty`, `crv`, `x`, `y`, `d`, `kid`, `alg` (`ES256`) and `use` (`sig`). The first key is the current one, the second the previous one.
- `kid` is the RFC 7638 thumbprint of the public key.
- Only `off-deploy token rotate --yes` writes the file: mode `0600` in a `0700` folder, replaced atomically; a file that is not valid is never replaced. The token server only reads it. Addition by PROJ-5 (2026-12-11): `off-deploy setup` creates the file with one key when it is missing (content from `SigningKeys.newKeyFile`, owner `10001:10001`), and never replaces an existing one.
- The JWKS is derived from this file and never contains `d`.

## Alternatives considered
- One PEM file per key: no room for the previous key without a naming scheme; off-core reads JWKs directly.
- A key per file with a pointer to the current one: more files to keep consistent during a rotation.

## Consequences
- PROJ-4 (token endpoint, rotation) and PROJ-5 (`setup`) build on this format; a change is a migration of the deployment folder.
- off-core's `SoftwareSigner.fromJwk` validates each key, so a key that is not P-256, or whose `d` does not match `x`/`y`, is refused.

## Check
- `git grep -nF '"secrets/token-keys"' -- '*/src/main/*.java'` finds the path only in `TokenServerSettings`.
- `git grep -nF 'SigningKeys.rotate(' -- '*/src/main/*'` finds only `RotateCommand` (the only writer).
- `git grep -nF 'SigningKeys::newKeyFile' -- '*/src/main/*'` finds only `CoreRegistration` (the first key of `setup`).
- `git grep -n '"d"' -- off-deploy-token/src/main` finds nothing outside `internal/Jwk.java`.
