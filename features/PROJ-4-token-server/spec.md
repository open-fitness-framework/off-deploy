# PROJ-4: Token Server: Accounts, Client Credentials, Minting and Key Rotation

**Status:** Planned
**Created:** 2026-12-11

## Dependencies
- PROJ-2 (CI and test environment): the token server, the signing-key file and its [format decision](../../docs/decisions/PROJ-2-token-key-file-format.md), `token rotate`
- PROJ-3 (Health check): the `accounts` health component this spec extends; both change the token server
- PROJ-5 (Deployment folder): the registry of settings and secrets, `STACK_NAME`/`MODE`/`DOMAIN` and the host names, `setup` and `check`

## User Stories
- As an operator I want to add a machine client with an organisation and roles in one command and get its secret once so that a CI pipeline or agent can use the stack.
- As a requester's CI pipeline I want to exchange my client id and secret for a short-lived token for one service so that I can submit OFE jobs, publish to the OFC or evaluate with the OVA.
- As an operator I want to mint a token for a person by hand so that someone can try the API without a client of their own.
- As an issuer running a stack for several customers I want each client to speak for its own organisation so that customers do not see each other's OFE jobs and own their own catalogue entries.
- As an operator I want to rotate the signing key without any client seeing a `401`, and to replace a leaked key at once.
- As an operator I want a removed client to get no new token and its id never to be given to anyone else, because the services record ids permanently.
- As the OFE, OFC and OVA I want tokens exactly as my token contract demands so that I need no change to accept them.

## Out of Scope
- People signing in (passwords, OIDC, a login UI) and user management beyond the accounts file
- Throttling of `/token` (see Product Decisions); rate limits at the proxy
- Two secrets per client for a rollover
- The OFE's own account and keeping `OFE_OFC_TOKEN_FILE` fresh (PROJ-7)
- Wiring `iss`, the audiences and the JWKS URL into the services and Caddy (PROJ-6, PROJ-7)
- Tests against the real OFE, OFC and OVA images (PROJ-12); here tokens are checked against the contract with an independent JOSE library
- RS256 keys; ES256 only

## Acceptance Criteria

**Accounts and clients**
- [ ] AC-1: Given `accounts.yaml` with accounts that each have an `id`, `roles` (a non-empty subset of `ofe:submit`, `ofc:publish`, `ova:evaluate`, `ova:policy-admin`) and optionally `org`, `label` (1 to 128 characters, only with `ofc:publish`) and `removed: true`, when the token server or `off-deploy check` reads it, then it is accepted; an account without `org` belongs to the organisation in the setting `STACK_ORG`.
- [ ] AC-2: Given an `accounts.yaml` with an unknown key, an unknown role, a duplicate id, an id or org that is not 1 to 64 characters of `[a-z0-9._-]`, or a `label` without `ofc:publish`, when `off-deploy check` runs, then it exits 2 with `ERROR ACCOUNTS_INVALID` naming the account and the rule; the token server's `/readyz` answers 503 and `/health` reports `accounts` down.
- [ ] AC-3: Given a folder, when `off-deploy client add ci-acme --roles ofe:submit,ova:evaluate --org acme` runs, then the account is added to `accounts.yaml`, a client secret of 256 random bits is printed once on stdout with a note that it cannot be shown again, only its SHA-256 hash is stored in `secrets/client-secrets` (mode `0600`, owner `10001:10001`), and the exit code is 0.
- [ ] AC-4: Given an existing id, when `client add` runs with it, then it exits 2 with `ERROR CLIENT_ID_EXISTS`; given an id marked `removed`, then it exits 2 with `ERROR CLIENT_ID_RETIRED`; nothing changes in either case.
- [ ] AC-5: Given a client, when `off-deploy client secret ci-acme` runs, then a new secret is printed once, the hash is replaced, and from then on the old secret gets `401` at `/token`.
- [ ] AC-6: Given a client, when `off-deploy client remove ci-acme --yes` runs, then the account stays in `accounts.yaml` marked `removed: true`, its hash is deleted, and its next request to `/token` gets `401`; without `--yes` the command changes nothing and says what it would do.
- [ ] AC-7: Given accounts, when `off-deploy client list` runs (also with `--json`), then it lists id, org, roles, label and whether removed, and never a secret or hash.
- [ ] AC-8: Given a running token server, when `accounts.yaml` or `secrets/client-secrets` changes, then the next request to `/token` uses the new content, without a restart.

**Token endpoint**
- [ ] AC-9: Given an active client with `ofe:submit`, when it sends `POST /token` with `grant_type=client_credentials`, `audience=ofe` and its credentials (in the form body or with HTTP Basic), then the answer is HTTP 200 with `Cache-Control: no-store` and JSON `access_token`, `token_type` `Bearer` and `expires_in` `900`.
- [ ] AC-10: Given that token, then its header has exactly `alg` `ES256`, `kid` of the current signing key and `typ` `JWT`; its claims are exactly `iss` (`OFF_DEPLOY_ISSUER`), `aud` (the audience setting of the requested service), `sub`, `roles` (only the account's roles for that service, as an array), `iat` and `exp` (`iat` + 900 s), plus `org` for the OVA only and `label` for the OFC only when the account has one; `sub` is the account's organisation for the OFE and the OFC, and the account id for the OVA. A token verified with Nimbus JOSE+JWT against `/.well-known/jwks.json` passes with exactly these values.
- [ ] AC-11: Given a token for one audience, when it is checked like a service with another audience does, then it is refused (`aud` mismatch).
- [ ] AC-12: Given a wrong secret, an unknown client id or a removed client, when it calls `/token`, then the answer is HTTP 401 with `WWW-Authenticate: Basic` and the RFC 6749 error `invalid_client`, the same body in all three cases, and one log line with the client id and request id but no secret.
- [ ] AC-13: Given a missing or other `grant_type`, then HTTP 400 `unsupported_grant_type`; given a missing or unknown `audience`, then HTTP 400 `invalid_request`; given an audience for which the account has no role, then HTTP 400 `invalid_scope`.
- [ ] AC-14: Given the token server starts without `OFF_DEPLOY_ISSUER`, `OFF_DEPLOY_AUDIENCE_OFE`, `OFF_DEPLOY_AUDIENCE_OFC` or `OFF_DEPLOY_AUDIENCE_OVA`, or with a value that is not an `https` URL ending in `/`, then it stops with exit code 2 naming the setting.

**Minting by hand**
- [ ] AC-15: Given an active account, when `off-deploy token mint --account ci-acme --audience ova` runs, then stdout is one token with the claims of AC-10 and a lifetime of 1 hour; `--lifetime PT24H` is the maximum; a longer lifetime or a removed account exits 2 and prints no token.

**Key rotation**
- [ ] AC-16: Given a key file with only a current key, when `off-deploy token rotate --yes` runs, then a next key is added, the JWKS publishes both keys at once, the current key still signs, and the command prints the time from which the next key will sign (10 minutes after it was added).
- [ ] AC-17: Given a next key that has been in the key file for 10 minutes, when a token is issued, then it is signed with the next key, which is current from then on, and the former current key stays published as the previous key; no restart and no write by the server is needed.
- [ ] AC-18: Given a previous key that stopped signing more than 24 hours and 60 seconds ago, when `token rotate --yes` runs, then it is removed from the key file; a previous key within that time is kept and the command says until when.
- [ ] AC-19: Given clients requesting tokens every minute and verifiers that refresh the JWKS every 5 minutes, as the services do, when a full rotation (AC-16 to AC-18) runs with a test clock, then no token is refused by any verifier.
- [ ] AC-20: Given a leaked key, when `off-deploy token rotate --emergency --yes` runs, then a new key is current at once, every other key is removed from the key file and the JWKS, and a token signed before fails verification against the new JWKS; without `--yes` it changes nothing and says that every outstanding token will stop working.

**Health, registry and safety**
- [ ] AC-21: Given an active account without a hash in `secrets/client-secrets`, or a hash without an active account, then `/health` reports `accounts` down with the error `accounts and secrets differ` (a fixed text, as the PROJ-3 health record requires), `/readyz` answers 503, and `off-deploy check` exits 2 naming the client ids; the log names them too.
- [ ] AC-22: Given PROJ-5's registry, then `secrets/client-secrets` (empty list of hashes, mode `0600`, owner `10001:10001`) and the setting `STACK_ORG` (default: `DOMAIN` in domain mode, `local` in local mode; same rules as an org id) are registered, so `setup` creates them in a new folder and adds them to an existing one.
- [ ] AC-23: Given any command or request, then no client secret (except the one-time print of AC-3 and AC-5), hash, private key or token (except `token mint` on stdout and the `/token` response) appears on stdout, stderr or in the log.

**Load**
- [ ] AC-24: Given the token server in the CI test environment with its limits of 256 MB and 0.5 vCPU and 100 accounts, when 20 clients send 1,000 `/token` requests in all at the same time, then every request succeeds, the 95th percentile of the response time is at most 500 ms (measured at the client) and the container is not restarted.

## Edge Cases
- EC-1: The host clock jumps back after a rotation → the server keeps signing with the key it used last until the next key's 10 minutes have passed by the new clock; no key is used before it was published.
- EC-2: Two `client add` or `token rotate` run at the same time → one waits for the other (file lock); neither file is ever written half.
- EC-3: `accounts.yaml` or `secrets/client-secrets` is invalid while the server runs (e.g. during a hand edit) → `/token` answers 503 with problem details and `/readyz` 503 until the file is valid again; no token is issued from a file that does not load.
- EC-4: A request body larger than 8 KiB or a content type other than `application/x-www-form-urlencoded` → HTTP 400 `invalid_request` (413 for the size), without reading further.
- EC-5: `GET /token` or another method → HTTP 405.
- EC-6: A client id appears in the request both in the body and in HTTP Basic with different values → HTTP 400 `invalid_request`.
- EC-7: An org id is still named by a removed account only → it stays reserved; the docs say that org ids must never change because they own OFC entries.
- EC-8: The key file still has the PROJ-2 format (current and previous only) → it is read as before; the first `token rotate` writes the new format; `off-deploy check` accepts both.

## Load and limits
- **Expected load:** up to 100 accounts per stack; each active client asks for a token about every 15 minutes, so well under one request per second on average, with bursts when many CI jobs start together.
- **Limits:** AC-24 (20 concurrent clients, p95 ≤ 500 ms within 256 MB and 0.5 vCPU). The token server's CPU limit is 0.5 vCPU in `docs/operations.md`, the bundle and the CI test environment; the build changes all three.

## Technical Constraints
- None beyond `docs/stack.md` and the services' token contract (their `docs/operations.md`, sections 6 and 8). This spec replaces the decision record `PROJ-2-token-key-file-format`, because two-phase rotation needs a next key and per-key times: the build writes a new record for the key file and sets the old one to "replaced by <file>".

## Open Questions
- [ ] _none_

## Product Decisions
- **Each account names its organisation, defaulting to `STACK_ORG`** (2026-12-11): a one-team stack needs no org at all, while an issuer can give each customer its own org, which owns its OFE jobs and OFC entries.
  - Rejected: one organisation per stack, because all clients would share OFE job visibility and OFC ownership.
- **Machine clients only, plus `token mint` for people** (2026-12-11): every account is a client of the client-credentials endpoint; people get a hand-minted token of at most 24 hours. No passwords, no login.
  - Rejected: no minting at all, because trying the API by hand would need a client per person.
- **`iss` and `aud` are public URLs** (2026-12-11): the token server's and each service's public base URL, derived from PROJ-5's host names, so they are unique per stack.
  - Rejected: fixed names (`off-deploy`, `ofe` …), because tokens of two stacks would look alike.
- **Two-phase rotation** (2026-12-11): a new key is published 10 minutes before it signs (two refresh intervals of the services), and the old key stays published for 24 hours and 60 seconds after it stopped signing. Meets the PRD's "no `401` on rotation".
  - Rejected: an immediate switch as PROJ-2 built it, because a service that refreshed less than 30 s earlier would refuse new tokens for up to 30 s.
- **`rotate --emergency` for a leaked key** (2026-12-11): every other key is removed at once and every outstanding token stops working within one service refresh.
  - Rejected: no special path, because a leaked key would stay trusted for about a day.
- **One generated secret per client, shown once** (2026-12-11): 256 random bits, stored as a SHA-256 hash; `client secret` replaces it at once.
  - Rejected: two secrets per client for a rollover, because it adds state for a rare case.
- **No throttling of `/token`, refusals logged** (2026-12-11): 256-bit secrets make guessing infeasible.
  - Rejected: throttling per client id, because it adds in-memory state and locks out a CI with a stale secret.
- **Removed ids are never reused** (2026-12-11): `client remove` leaves a tombstone, because the services treat `sub` and org ids as permanent (OVA change records, OFC ownership).
  - Rejected: only telling operators in the docs.
- **Token lifetimes** (2026-12-11): 15 minutes from `/token`, 1 hour by default and 24 hours at most from `token mint` (decided in `/init`, `docs/stack.md`).
- **Load figure loosened** (2026-12-11): AC-24 measures p95 ≤ 500 ms, so a busy shared CI runner does not make it flaky; it still proves the memory and CPU limits.
  - Rejected: p95 ≤ 200 ms (flaky on shared runners); no load criterion (no proof of the sizing).
- **Files read per request, no grace period** (2026-12-11): changes apply on the next request; an invalid file stops token issuing until fixed (EC-3); `off-deploy check` validates before an operator relies on a change.
  - Rejected: keeping the last valid content for 60 s, because it adds state for a hand-editing case `check` already covers.

- **Token server CPU limit raised to 0.5 vCPU** (2026-12-12): the first build met every criterion except AC-24, where CI measured p95 507 ms under 0.25 vCPU (p50 about 300 ms, so no margin). Half a vCPU costs nothing noticeable on the 4-vCPU minimum host and keeps the burst test meaningful.
  - Rejected: keeping 0.25 vCPU and optimising the token path only (no margin even if it passes once); fewer concurrent clients or p95 ≤ 1 s (weaker proof for a burst of CI jobs); moving AC-24 into a feature of its own (a whole handover for one figure).

## Accepted cost drivers
- AC-16 to AC-19 "two-phase rotation" (dominant): kept, because it makes the PRD's "a key rotation causes no `401`" true (2026-12-11).
- AC-24 "load test within 256 MB and 0.5 vCPU" (notable): kept with p95 ≤ 500 ms, because it is the only proof that the token server's sizing in `docs/operations.md` holds (2026-12-11).
