# QA Report: PROJ-4 Token Server (#14)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-11, AC-24 again on 2026-12-12 after the acceptance · **Commit:** `d1990a0` (plus the docs line for EC-7 in this commit); AC-24 rework on the commit of this update

## Result
**Production-ready:** Yes, with one limit of the test environment: the factory job has no Docker daemon and does not run as root. AC-24 is therefore measured here under an emulated quota of 0.5 vCPU, the limit the spec sets since 2026-12-12 (see "Measured limits"); the CI test environment runs the same load test with the real container limits on every pull request, and that run is the proof. The chown to `10001:10001` is exercised through the owner fake of PROJ-5 and, by hand, as the warning path for a non-root user.
- Acceptance criteria: 24 of 24 passed (AC-24 here under an emulated 0.5 vCPU quota; the measurement with the real limit is the CI run)
- Bugs: Critical 0 · High 2 (fixed) · Medium 0 · Low 1 (fixed)

## How it was tested
- **Unit and component tests** (`./mvnw -B verify`): token module 118 tests (`AccountsTest`, `ClientSecretsTest`, `SigningKeysTest`, `TokensTest` verifying with Nimbus JOSE+JWT, `TokenEndpointTest` against a started server with a test clock, `RotationWithoutRefusalTest`, the health tests of PROJ-3), CLI module 80 tests (`ClientCommandsTest`, `MainTest`, `FolderCommandsTest`, the folder tests of PROJ-5). Coverage gates met in both modules.
- **E2E tests** (`off-deploy-e2e`, run in CI against the built image in `deploy/compose.test.yml`): `TokenEndpointIT` (body and HTTP Basic credentials, the token verified with Nimbus against the published JWKS, refusals, grant and scope errors) and `TokenLoadIT` (AC-24). Run here against the built JAR as a local token server with the test files of `deploy/test/`: 7 of 7 green (`TokenEndpointIT`, `TokenLoadIT`, `TokenServerIT`); `HealthIT` passed except the case that needs the second, broken server on port 8081, which only the CI environment starts.
- **By hand** with the built JAR (`off-deploy-cli-…-all.jar`) in a hand-made deployment folder, as a non-root user, with a stand-in `docker` program that answers the release check like the folder's release: `client add|secret|remove|list`, `token mint`, `token rotate` (also `--emergency`, without `--yes`), `token serve` with and without its settings, and `curl` against `/token`, `/readyz`, `/health` and the JWKS while editing the files.

## Acceptance Criteria
**Accounts and clients**
- ✅ AC-1: valid accounts with `org`, `label`, `removed` load in the server and in `check`; an account without `org` gets `STACK_ORG` (`sub` `local` for `pub-1` by hand, `AccountsTest`).
- ✅ AC-2: unknown key, unknown role, duplicate id, bad id or org, label without `ofc:publish` → `ACCOUNTS_INVALID` naming account and rule, exit 2 (`AccountsTest`, `MainTest.checkNamesBrokenAccountsAndAccountsWithoutSecrets`); `/readyz` 503 and `accounts` down (`TokenEndpointTest.anInvalidFileStopsTokensUntilItIsValidAgain`).
- ✅ AC-3: `client add ci-acme --roles ofe:submit,ova:evaluate --org acme` → account written, 43-character secret printed once with the note, only a 64-hex hash in `secrets/client-secrets` (mode 0600), exit 0; by hand and in `ClientCommandsTest`.
- ✅ AC-4: `CLIENT_ID_EXISTS` and `CLIENT_ID_RETIRED`, exit 2, both files unchanged (hashes compared before and after).
- ✅ AC-5: `client secret ci-acme` → new secret printed once; by hand the old secret got 401 and the new one 200 at the running server.
- ✅ AC-6: without `--yes` exit 2 `CONFIRMATION_REQUIRED` and nothing changed; with `--yes` the account stays with `removed: true`, its hash is gone and `/token` answers 401.
- ✅ AC-7: `client list` and `--json` show id, org, roles, label, removed; no secret or hash.
- ✅ AC-8: by hand, a key file copied in, an account added and a secret replaced took effect on the next request without a restart (`TokenEndpointTest.changedFilesApplyOnTheNextRequest`).

**Token endpoint**
- ✅ AC-9: 200 with `Cache-Control: no-store`, `token_type` `Bearer`, `expires_in` 900, for body and HTTP Basic credentials (by hand, `TokenEndpointIT`).
- ✅ AC-10: header exactly `alg`, `kid`, `typ`; claims exactly `iss`, `aud` (one string), `sub`, `roles`, `iat`, `exp` = `iat` + 900, `org` only for the OVA, `label` only for the OFC; `sub` = org for OFE and OFC, account id for the OVA; verified with Nimbus against the JWKS (`TokensTest`, `TokenEndpointIT`).
- ✅ AC-11: a token for the OFE is refused by a verifier configured for the OVA (`TokensTest.aTokenForOneServiceIsRefusedByAnother`).
- ✅ AC-12: wrong secret, unknown id and removed client give the same 401 body with `WWW-Authenticate: Basic`; one log line each with client id, request id and the reason, no secret (by hand: the three secrets used appear 0 times in the server log).
- ✅ AC-13: `unsupported_grant_type`, `invalid_request` for a missing or unknown audience, `invalid_scope` for an audience without role (by hand and `TokenEndpointTest.grantTypeAudienceAndScopeErrors`).
- ✅ AC-14: without `OFF_DEPLOY_ISSUER` → `SETTING_MISSING`, exit 2; with `http://auth.localhost` → `SETTING_INVALID`, exit 2 (by hand; all four settings in `TokenSettingsTest`).

**Minting by hand**
- ✅ AC-15: `token mint --account pub-1 --audience ofc` printed one token with the claims of AC-10 and `exp - iat` = 3600; `PT24H` accepted, `PT24H1S` → `LIFETIME_INVALID`, removed account → `ACCOUNT_REMOVED`, exit 2 and no token.

**Key rotation**
- ✅ AC-16: `token rotate --yes` added a next key; the JWKS published both at once (next key first); the current key still signed; the command printed the time 10 minutes later. A second run added no key and said so.
- ✅ AC-17: with a test clock 10 minutes later the next key signs without restart or write; the former key stays published (`TokenEndpointTest.theNextKeySignsTenMinutesAfterTheRotationWithoutRestart`).
- ✅ AC-18: a previous key is kept until 24 h 60 s after its successor started and the command says until when; afterwards it is removed (`SigningKeysTest.previousKeyIsKeptForADayAndSixtySecondsThenRemoved`, `MainTest`).
- ✅ AC-19: `RotationWithoutRefusalTest` runs clients every minute and verifiers refreshing the JWKS every 5 minutes through a full rotation with a test clock: no token refused.
- ✅ AC-20: `--emergency --yes` leaves one key that signs at once and a token signed before fails against the new JWKS (`SigningKeysTest`, `MainTest`); without `--yes` exit 2 with the warning that every outstanding token stops working (by hand).

**Health, registry and safety**
- ✅ AC-21: by hand, an account added to `accounts.yaml` without a hash → `/readyz` 503, `/health` `accounts` down with `accounts and secrets differ`, the log names `hand-made`; `check` names the ids with `ACCOUNTS_SECRETS_DIFFER`, exit 2 (`MainTest`).
- ✅ AC-22: `setup` creates `secrets/client-secrets` (`{"clients":[]}`, 0600) and `STACK_ORG` (domain mode: `DOMAIN` in lower case, local mode: `local`) and adds them to an existing folder (`MainTest.setupRegistersTheStackOrganisationAndTheHashesFile`, `FolderCommandsTest`).
- ✅ AC-23: secrets only in the one-time print; `client list` without hashes; tokens only from `mint` on stdout and in the `/token` response; logs checked by hand (no secret, hash or token) and in `HealthEndpointTest.neitherTheTokenNorKeyMaterialReachesTheLog` and `ClientCommandsTest`.

**Load**
- ✅ AC-24: see "Measured limits".

## Edge Cases
- ✅ EC-1: after a jump back the server keeps the key it used last and never uses an unpublished key (`TokenEndpointTest`, `SigningKeysTest` for a clock behind every key).
- ✅ EC-2: two `client add` at the same time both land, one after the other (`ClientCommandsTest.concurrentAddsBothLand`); every write goes through a temporary file and a rename.
- ✅ EC-3: by hand, an `accounts.yaml` that does not parse → `/token` 503 with problem details; after the fix `/readyz` 200 again without a restart.
- ✅ EC-4: 9,000-byte body → 413 `invalid_request`; `application/json` → 400 `invalid_request` (by hand; chunked bodies in `TokenEndpointTest.aLargeChunkedBodyIsRefusedToo`).
- ✅ EC-5: `GET /token` → 405 with `Allow: POST`.
- ✅ EC-6: different client ids in body and Basic → 400 `invalid_request` (`TokenEndpointTest.malformedRequestsAreInvalidRequest`).
- ✅ EC-7: `client remove` keeps the account with its org as a tombstone; `docs/design-system.md` now says that account and org ids never change or come back.
- ✅ EC-8: a PROJ-2 key file is read (first key signs) and `check` accepts it; the first `rotate` writes the new format and keeps the previous key 24 h 60 s (`SigningKeysTest.proj2FormatIsReadAndTurnedIntoTheNewFormatOnRotate`).

## Measured Limits
- ✅ AC-24 (here, emulated 0.5 vCPU): 1,000 `/token` requests from 20 parallel clients over 100 accounts: 1,000 answered 200, p50 31 ms, **p95 91 ms** (limit 500 ms), max 171 ms; `/livez` 200 afterwards. · Method: `TokenLoadIT` (with `TokenEndpointIT` and `TokenServerIT`, all green) against the built JAR started like the image (`-XX:MaxRAMPercentage=75 -XX:TieredStopAtLevel=1`, `-Xmx192m` for the 256 MB limit), pinned to one core with `taskset -c 0` and held to 50 ms of every 100 ms by a SIGSTOP/SIGCONT duty cycle from start to end, which is how a CFS quota of 0.5 vCPU throttles a busy process. Accounts and hashes from `deploy/test/`, secrets derived at test time, 20 warm-up requests before, time per request measured at the client. Two further runs with the same load generator: p95 91 and 94 ms. · Margin at the former limit: the same setup at 0.25 vCPU (25 ms of every 100 ms) gave p95 196 ms in `TokenLoadIT` and 189 to 192 ms in three further runs. · Calibration: the commit the acceptance measured (p95 507 ms in CI at 0.25 vCPU) gave p95 381 to 398 ms at 0.25 and 174 to 191 ms at 0.5 vCPU in this emulation, so the emulation is somewhat milder than the CI runner. · `deploy/compose.test.yml` runs the token server with `mem_limit: 256m` and `cpus: 0.5`, and `TokenLoadIT` repeats the measurement in CI, where the test fails above 500 ms. The container has no restart policy there, so a crash would fail the final `/livez`.

## Bugs
- **B-1 (High, fixed):** with one CPU (what the JVM sees under 0.25 vCPU) the server stopped answering after the first requests. Javalin's all-virtual thread pool ran Jetty's selector on a virtual thread, which pinned the only carrier in `epoll`. Steps: start the token server with `-XX:ActiveProcessorCount=1`, send a few requests to `/token`, then `/livez` → time-out. Fixed: Jetty's selector and acceptor now run on a small platform-thread pool, requests on virtual threads; the load test above passes on one core.
- **B-3 (High, fixed, found by the acceptance):** in the CI test environment (0.25 vCPU) the load test measured p95 507 ms. Cause: in the first burst the JVM spent more CPU time on JIT compiling (C2 for Jetty, Javalin and the EC arithmetic) than on the requests, all within the same quota; server CPU was about 2.6 ms per request against about 0.8 ms once compiled. Fixed: the image runs the JVM with only the C1 compiler (`-XX:TieredStopAtLevel=1`), and `token serve` warms up its token path (minting with a throw-away in-memory key before it listens, then 200 refused requests to its own `/token`); about 1.3 ms per request in the first burst; p95 196 ms at an emulated 0.25 vCPU. In addition the spec raised the token server's limit to 0.5 vCPU (2026-12-12): `docs/operations.md`, the bundle and `deploy/compose.test.yml` now say `cpus: 0.5`; p95 91 ms there. `TokenServerTest.warmUpAtStartLeavesNoLogLineTokenOrKey` checks that the warm-up leaves no log line, no token and no published key.
- **B-2 (Low, fixed):** `client remove` without `--yes` said held tokens stay valid "at most 15 minutes"; minted tokens may last 24 hours. The message now names both.

## Security
- Secrets: 32 bytes from `SecureRandom`, stored only as SHA-256, compared with `MessageDigest.isEqual`; a hash is computed for unknown ids as well, so the time does not tell whether an id exists. One 401 body for every refusal.
- No secret, hash, private key or token in logs or error output (checked by hand and by tests); `toString` of the key and secret classes names only ids.
- Input: body capped at 8 KiB before parsing, content type checked, repeated parameters and conflicting credentials refused; request ids outside `[A-Za-z0-9._-]{1,128}` are replaced, so they cannot inject log lines; client ids that are not valid ids are logged as `(not a valid client id)`.
- Files: written through a temporary file and a rename under the folder lock; secrets mode 0600; the owner is never made worse than before.
- No findings open.

## Automated Tests
- Unit: token module 118, CLI module 80, all green with coverage gates.
- E2E: `TokenEndpointIT` (4), `TokenLoadIT` (1), plus the existing `TokenServerIT` and `HealthIT`; they run in CI against the built image.
