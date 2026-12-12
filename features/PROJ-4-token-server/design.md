# Design: PROJ-4 Token Server: Accounts, Client Credentials, Minting and Key Rotation

**Spec:** [spec.md](spec.md)

**Architecture impact:** Building blocks: the token server gets accounts with their fields, client-secret hashes, token minting and two-phase rotation; the CLI gets the commands `client add|secret|remove|list` and `token mint`, and `token rotate` changes; Key flows: new flow "a machine client gets a token", new flow "key rotation"; Data and state: `accounts.yaml` gets its fields, `secrets/client-secrets` is built (no longer planned), `secrets/token-keys` gets a new format with a time per key, the new setting `STACK_ORG`; Interfaces: `POST /token` is built (no longer planned), new commands, new token server settings `OFF_DEPLOY_ISSUER`, `OFF_DEPLOY_AUDIENCE_OFE|OFC|OVA`, `OFF_DEPLOY_STACK_ORG`, `OFF_DEPLOY_CLIENT_SECRETS_FILE`; Cross-cutting: the CLI's error codes grow. Records: new `docs/decisions/PROJ-4-token-keys-with-signing-times.md`, which replaces `docs/decisions/PROJ-2-token-key-file-format.md`; new `docs/decisions/PROJ-4-client-secrets-file.md`.

## A) Components
```
off-deploy-token (token logic and the HTTP server; no picocli, no Docker)
+-- Accounts                  reads accounts.yaml: id, org, roles, label, removed; every rule of AC-1/AC-2,
|                             all problems at once, each naming the account and the rule; writes the file
|                             back (header comment kept) for the client commands
+-- ClientSecrets             reads and writes secrets/client-secrets (SHA-256 hashes per client id);
|                             generates a 256-bit secret; compares in constant time; finds accounts and
|                             hashes that differ (AC-21)
+-- SigningKeys               the key file in the new format: each key with the time it signs from;
|                             picks the signing key for a time, publishes all keys, rotates (normal and
|                             emergency), still reads the PROJ-2 format (EC-8)
+-- TokenSettings             OFF_DEPLOY_ISSUER, OFF_DEPLOY_AUDIENCE_OFE|OFC|OVA (https, ending in /),
|                             OFF_DEPLOY_STACK_ORG; a missing or invalid one stops the start (AC-14)
+-- Tokens                    builds one ES256 JWT: header alg/kid/typ, claims iss, aud, sub, roles, iat,
|                             exp, org (OVA), label (OFC) exactly per audience (AC-10); used by /token and
|                             by token mint
+-- TokenServer               POST /token (client credentials, body or HTTP Basic), 405 for other
|                             methods, size and content-type limits, X-Request-Id; JWKS, /readyz, /health
|   +-- file cache            reads the three files on every request and parses again only when the bytes
|                             changed (AC-8 without a parse per request, AC-24)
|   +-- key memory            remembers the key it signed with last, so a clock that jumps back never makes
|                             it sign with an older key (EC-1)
|   +-- health "accounts"     accounts and secrets load and agree; "accounts and secrets differ" (AC-21)

off-deploy-cli
+-- client add <id> --roles … [--org] [--label] [--json]   (AC-3, AC-4)
+-- client secret <id> [--json]                            (AC-5)
+-- client remove <id> --yes                               (AC-6)
+-- client list [--json]                                   (AC-7)
+-- token mint --account <id> --audience ofe|ofc|ova [--lifetime PT1H]   (AC-15)
+-- token rotate [--emergency] --yes                       (AC-16 to AC-20)
+-- folder access             for these commands: reads .env, runs the release check of the PROJ-5
|                             record, takes STACK_ORG and the host names (issuer and audiences for mint),
|                             holds a lock file while writing, writes each file through a temporary file
+-- TokenRegistration         registers STACK_ORG and secrets/client-secrets with PROJ-5's registry (AC-22)
+-- check                     reads the account rules and the agreement of accounts and hashes (AC-2, AC-21)
```

## B) Data Model
**`accounts.yaml`** (the operator's file, in the deployment repository): `accounts:` is a list; each account has
- `id`: 1 to 64 characters of `a-z 0-9 . _ -`, unique, never reused (a removed account stays as a tombstone);
- `roles`: a non-empty list from `ofe:submit`, `ofc:publish`, `ova:evaluate`, `ova:policy-admin`, no role twice;
- `org` (optional): same rule as an id; missing means the stack's `STACK_ORG`;
- `label` (optional): 1 to 128 characters without control characters, only with `ofc:publish`;
- `removed` (optional): `true` marks a tombstone.

Unknown keys, wrong types, duplicates: invalid. The client commands write the file again in this order of keys, keeping the comment lines at its top.

**`secrets/client-secrets`** (mode `0600`, owner `10001:10001`): a JSON object `{"clients":[…]}` with one entry per active client: `id` and `sha256` (the SHA-256 of the secret, 64 lower-case hex digits). New folders get `{"clients":[]}` from `setup`. The secret itself (32 random bytes, base64url, 43 characters) is printed once and stored nowhere.

**`secrets/token-keys`** (new format): `{"keys":[{"jwk":{…private P-256 JWK…},"signsFrom":"2026-12-11T18:00:00Z"}, …]}`. From the times alone:
- the **current** key is the one with the latest `signsFrom` that has passed;
- a **next** key has a `signsFrom` in the future (published, not signing);
- a **previous** key stopped signing at the `signsFrom` of the key after it and is removed by `token rotate` once that is more than 24 h 60 s ago.

The PROJ-2 format (a list of bare JWKs, current first) is still read: the first key is current, the second previous. The first `token rotate` writes the new format and keeps the old previous key for another 24 h 60 s, because its stop time is unknown.

**Setting `STACK_ORG`** in `.env` (group Identity): default `DOMAIN` in domain mode, `local` in local mode, written by `setup`; same rule as an org id.

**Token server settings** (environment, from the bundle): `OFF_DEPLOY_ISSUER`, `OFF_DEPLOY_AUDIENCE_OFE`, `OFF_DEPLOY_AUDIENCE_OFC`, `OFF_DEPLOY_AUDIENCE_OVA` (https URLs ending in `/`), `OFF_DEPLOY_STACK_ORG`, and `OFF_DEPLOY_CLIENT_SECRETS_FILE` for another path of the hashes file. The CLI derives the same issuer and audiences from the host names: `https://<auth host>/`, `https://<ofe host>/` and so on.

## C) Technical Decisions
- **Times in the key file instead of a state the server writes:** the server and `token mint` pick the signing key only from the clock and the `signsFrom` times, so a next key becomes current after 10 minutes without a restart and without the server writing anything (AC-16, AC-17). Removal is `token rotate`'s job (AC-18).
- **The server remembers its last key:** if the clock jumps back before a key's `signsFrom`, it goes on signing with the key it used last instead of an older one; it never signs with a key that is not in the file, so never with one that is not published (EC-1).
- **Files read on every request, parsed only when they change:** the bytes are read each time and compared with the last ones; equal bytes reuse the parsed accounts, hashes and keys. Changes apply on the next request (AC-8) and 1,000 requests at 0.5 vCPU do not parse YAML and validate keys 1,000 times (AC-24).
- **One answer for every refused client:** a wrong secret, an unknown and a removed client all get the same `401 invalid_client` body and `WWW-Authenticate: Basic`; for an unknown id the server still hashes and compares, so the time taken does not tell them apart either (AC-12). The log line holds the client id (only if it has the form of an id), the request id and the reason, never the secret.
- **Request checks in a fixed order:** size (413 above 8 KiB, read no further), content type, repeated or conflicting parameters (EC-4, EC-6), `grant_type` (AC-13), `audience`, then the client (AC-12), then the role for the audience (`invalid_scope`). An invalid accounts, secrets or key file gives 503 problem details (EC-3).
- **Claims built in one place:** `/token` (15 minutes) and `token mint` (1 hour by default, at most 24 hours) call the same builder, so both give exactly the claims of AC-10; tokens are checked in tests with Nimbus against the JWKS, as a service would (AC-10, AC-11, AC-19).
- **The client commands write whole files through a temporary file and a lock:** `secrets/.lock` is held while a command reads and writes; files are renamed into place, so a second command waits and no file is ever half written (EC-2). `client add` writes the hash first and then the account, and undoes the hash if the account cannot be written.
- **Owners:** `secrets/client-secrets` and `secrets/token-keys` are written with mode `0600` and owner `10001:10001` (AC-3); `accounts.yaml` keeps its owner and mode. If the owner cannot be set (not root), the command stops with `OWNER_NOT_SETTABLE` and changes nothing, unless the file already had the owner it would keep: then it goes on and warns, so it never makes an owner worse.
- **Release check for the new commands:** the commands that work on a folder with `.env` (`client …`, `token mint`, `token rotate`) refuse another release than the folder's, as the PROJ-5 record requires. `token rotate` in a folder without `.env` (the CI key generator) needs no release check, as before.
- **`STACK_ORG` default from the mode:** a registered setting may compute its default from the other settings; `setup` uses it for `STACK_ORG` (AC-22). This extends PROJ-5's registry without changing its rules.
- **Rotation rules:** `token rotate` while a next key is still waiting adds no further key and says from when it signs; `token rotate` without a key file creates a key that is current at once (CI's key generator); `--emergency` replaces every key with one new current key (AC-20).

## D) Dependencies
- No new packages. JWT signing with off-core's `SoftwareSigner` and JCS; Jackson's YAML module (already used) for `accounts.yaml`; Nimbus JOSE+JWT stays test-only.

## E) Backend Needed?
Yes: the token endpoint is server logic (AC-9 to AC-13); the files stay the only storage.

## F) Operations
- **New dependencies → health check:** none. The `accounts` component (critical) now also checks the hashes file and the agreement (`accounts and secrets differ`).
- **New state → `state`:** none in `.factory/delivery.json` (delivered, not deployed); `secrets/client-secrets` is already in `docs/operations.md` section 3, now with its format; the key file's format changes (section 3 and the new record).
- **New secrets (names only):** `OFF_DEPLOY_CLIENT_SECRETS_FILE` (already listed); the file `secrets/client-secrets` is generated by `setup`.
- **Feature flag:** none.
- **Changed limits:** the token server's CPU limit goes from 0.25 to 0.5 vCPU, as the spec decides after the first acceptance (2026-12-12): `docs/operations.md`, the bundle's `compose.yml` and `deploy/compose.test.yml`. `deploy/compose.test.yml` gets `cpus: 0.5` for the token server (needed by AC-24), the token settings, a hashes file and 100 test accounts. The bundle's `compose.yml` passes the token settings; the `compose-bundle` check in `.factory/setup.json` sets example values for them.

## G) Cost drivers
- **AC-16 to AC-19 (two-phase rotation):** times per key, the key memory and a test with a clock that runs through a whole rotation · listed in the spec.
- **AC-24 (load at 256 MB / 0.5 vCPU):** the file cache, and the CI test environment with 100 accounts and the CPU limit · listed in the spec.
- **AC-8 (no restart for changes):** reading three files on every request · **not listed**; cheaper variant: reload on a signal or every few seconds.
- **The release check in the new commands** (PROJ-5 record): two `docker inspect` calls per command · **not listed**; cheaper variant: none without replacing the record.

## H) Consequences
At the load from the spec (100 accounts, well under one request per second, bursts of 20 at once):
- **Memory:** a few hundred KB for the cached files; the token server stays far below its 256 MB limit.
- **Response time:** about 1 ms of CPU per token once compiled (three small file reads, one SHA-256, one ECDSA signature, Jetty); at 0.5 vCPU a burst of 20 requests therefore takes about 50 ms of wall time per round. The burst of AC-24 is measured in CI against p95 ≤ 500 ms.
- **Storage growth:** about 100 bytes per account in `accounts.yaml` and per client in `secrets/client-secrets`; tombstones stay. The key file holds 1 to 3 keys in normal use.
- **Running cost:** none.

## I) Shared code
**off-core `0.3.0`** (read from: installed package in `~/.m2`, class list and signatures)
- **Reused:** `SoftwareSigner` (ES256 signatures, key validation; AC-10), strict JSON (`OffJson`) for the key and hashes files, JCS for the JWT header and claims.
- **Candidate to move:** none. JWT claims, the JWKS and client credentials stay here by the placement rule in `docs/stack.md`.

## Decision Log
- **The key file holds a `signsFrom` time per key; the signing key follows from the clock** | **Simpler alternative:** keep the PROJ-2 format and switch at once | **Why not enough:** a service that refreshed its JWKS shortly before would refuse new tokens; the spec decides two phases and replaces the PROJ-2 record (2026-12-11) → record docs/decisions/PROJ-4-token-keys-with-signing-times.md
- **`secrets/client-secrets` is a JSON list of id and SHA-256 hash, written only by the client commands (and created empty by `setup`)** | **Simpler alternative:** hashes inside `accounts.yaml` | **Why not enough:** `accounts.yaml` goes into git; hashes are secrets and live in `secrets/` (2026-12-11) → record docs/decisions/PROJ-4-client-secrets-file.md
- **Every account must have a hash while it is active** | **Simpler alternative:** accounts without a secret for people | **Why not enough:** the spec makes every account a client and AC-21 reports an active account without a hash (2026-12-11)
- **Parsed files reused while their bytes are equal** | **Simpler alternative:** parse on every request | **Why not enough:** validating keys and parsing 100 accounts per request under the CPU limit risks AC-24 (2026-12-11)
- **The token server needs `OFF_DEPLOY_STACK_ORG` as well** | **Simpler alternative:** default it to `local` | **Why not enough:** a domain-mode stack would put clients without `org` into the wrong organisation without anyone noticing; a missing setting stops the start like the four of AC-14 (2026-12-11)
- **The client commands write `accounts.yaml` as a whole, keeping only its top comment** | **Simpler alternative:** edit the YAML text in place | **Why not enough:** in-place edits of YAML break on hand-formatted files; a whole file written through a temporary file is never half written (EC-2) (2026-12-11)
- **Labels with control characters are invalid** | **Simpler alternative:** any text of 1 to 128 characters | **Why not enough:** the OFC ignores such labels; `check` catches it before a client relies on it (2026-12-11)
- **The JSON log lines stay for later** | **Simpler alternative:** – | **Why:** the spec asks for log lines without secrets, not for the format; the plain lines carry `event=…` names and the request id, and the debt stays in `docs/architecture.md` (2026-12-11)

## Implementation
Notes from the build where it differs from or adds to the design above:
- **Jetty's threads:** with `cpus: 0.25` (and with 0.5) the JVM sees one CPU, and Javalin's all-virtual thread pool ran Jetty's selector on a virtual thread that pinned the only carrier: the server stopped answering after the first requests. The token server now gives Jetty a small platform-thread pool (2 to 16 threads) for selector and acceptor and runs the requests on virtual threads. Found with the load test on one core; the CI test environment runs with the real limit.
- **CPU limit and CPU per request (after acceptance, AC-24):** in the CI test environment the burst measured p95 507 ms under 0.25 vCPU. The spec then raised the limit to 0.5 vCPU (2026-12-12); the build changes it in `docs/operations.md`, the bundle and `deploy/compose.test.yml`, and also makes the first burst cheaper. Most of the CPU in the first burst went to the JIT compiler (C2 compiling Jetty, Javalin and the EC arithmetic while requests waited for the same quota). Two changes, measured under an emulated quota of 25 ms CPU per 100 ms on one core: the image runs the JVM with `-XX:TieredStopAtLevel=1` (only the quick C1 compiler; ECDSA signing costs the same, about 250 µs, the rest gets cheaper), and `token serve` warms up: before it listens it mints 200 tokens per audience with a throw-away in-memory key, and right after it sends 200 requests with an unsupported grant type to its own `/token` over the loopback interface (no log line, no token, the key is never published). Server CPU in the first burst of 1,000 requests fell from about 2.6 ms to about 1.25 ms per request; p95 from about 390 ms to about 200 ms in the emulation at 0.25 vCPU, and to about 90 ms at 0.5 vCPU (old code there: about 180 ms). Rejected: platform threads instead of virtual threads for the requests (same result), more warm-up rounds (no gain, slower start), dropping the `token_issued` log line (`docs/operations.md` requires it).
- **The first key of `setup`** signs from the system clock (`Instant.now()`), because the generator of a registered secret gets only the random source; `token rotate` and the tests use the command's clock.
- **The lock** `secrets/.lock` is a file lock across processes; within one JVM a second command waits and retries instead of failing on Java's overlapping-lock error.
- **Owner of the secrets:** the `client` commands set `10001:10001` as `setup` does; where that is not possible (no root) they keep the file's previous owner and warn (`SECRET_OWNER_WRONG`) and stop only if the owner would get worse (`OWNER_NOT_SETTABLE`). `token rotate` in a folder without `.env` (the CI `keygen`) keeps the owner it can set.
- **New error codes:** `ARGUMENT_INVALID`, `CLIENT_ID_EXISTS`, `CLIENT_ID_RETIRED`, `CLIENT_UNKNOWN`, `CLIENT_REMOVED`, `CONFIRMATION_REQUIRED`, `ACCOUNT_UNKNOWN`, `ACCOUNT_REMOVED`, `ROLE_MISSING`, `LIFETIME_INVALID`, `KEY_FILE_INVALID`, `CLIENT_SECRETS_INVALID`, `ACCOUNTS_SECRETS_DIFFER`; the token server reports its token settings with the existing `SETTING_MISSING` and `SETTING_INVALID`.
- **Logs:** plain lines with `event=token_issued` and `event=client_refused` as decided; the JSON format stays known debt.
- **CI test environment:** 100 test accounts and the hashes of secrets the E2E tests derive from the client ids at test time (`deploy/test/client-secrets`); no secret is committed.
