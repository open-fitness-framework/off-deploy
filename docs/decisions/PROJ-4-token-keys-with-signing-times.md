# PROJ-4: The token signing keys carry the time they sign from

**Status:** in force
**Date:** 2026-12-11
**Source:** [features/PROJ-4-token-server/design.md](../../features/PROJ-4-token-server/design.md), Decision Log
**Replaces:** [PROJ-2-token-key-file-format.md](PROJ-2-token-key-file-format.md)

## Context
PROJ-2 stored the current and the previous signing key in one JSON file, current key first. PROJ-4 rotates in two phases: a new key is published in the JWKS before it signs, so that services that cache the JWKS already know it, and the previous key stays published until every token it signed has expired. That needs a third key and, per key, the time it starts signing. The token server reads the file on each request and must pick the signing key from the file and the clock alone, even when the host clock jumps back.

## Decision
- The keys stay in one file, `secrets/token-keys` (`OFF_DEPLOY_TOKEN_KEYS_FILE`), mode `0600`, owner `10001:10001`, replaced atomically.
- The file is a JSON object with the single member `keys`: a non-empty list of entries `{"jwk": <private EC P-256 JWK>, "signsFrom": "<ISO-8601 instant>"}`, written in UTC with whole seconds. The JWK has exactly `kty`, `crv`, `x`, `y`, `d`, `kid` (RFC 7638 thumbprint), `alg` (`ES256`) and `use` (`sig`); `kid` and `signsFrom` differ between entries. `rotate` writes at most three: the previous, the signing and the next key.
- The signing key at a time is the key with the latest `signsFrom` that is not after it; a key whose time has not come yet is published but does not sign. The token server remembers the key it used last and keeps using it while the clock is before that key's time (a jump back).
- `off-deploy token rotate --yes` removes a previous key once its successor has signed for 24 h 60 s (longer than the longest token, 24 h, plus clock skew), and adds a key that signs 10 minutes later unless such a key is already waiting. `--emergency --yes` replaces every key with one that signs at once. In a folder without a key file, `rotate` writes one key that signs at once; `setup` does the same.
- The JWKS lists every key of the file, the latest `signsFrom` first, and never contains `d`.
- A file in the PROJ-2 format (a list of bare JWKs) is still read: its first key signs, its second is the previous key. The next `token rotate` writes the new format and keeps that previous key for 24 h 60 s from then.

## Alternatives considered
- Keep the PROJ-2 list and add the next key as a third, unmarked entry: the order alone cannot say when the next key starts signing, so the server could not switch without a rewrite of the file at the right moment.
- A time per file (a key file per phase): more files to keep consistent during a rotation.
- Switching keys by a second command run after the wait: an operator who forgets it leaves the next key unused; the time in the file needs no second step.

## Consequences
- The key switch needs no process restart and no command at the switch time; a cron job that runs `token rotate --yes` daily gives a rotation without refused tokens.
- Folders from PROJ-2 and PROJ-5 keep working without a migration step.
- A wrong host clock moves the switch time; a jump back cannot make the server sign with an unpublished key.

## Check
- `git grep -nF '"signsFrom"' -- '*/src/main/*.java'` finds the member only in `SigningKeys`.
- `git grep -nF '.rotate(now' -- '*/src/main/*.java'` finds only `RotateCommand` (the only writer besides `setup`).
- `git grep -nF 'SigningKeys.newKeyFile' -- '*/src/main/*'` finds only `CoreRegistration` (the first key of `setup`).
- `git grep -n '"d"' -- off-deploy-token/src/main` finds nothing outside `internal/Jwk.java`.
