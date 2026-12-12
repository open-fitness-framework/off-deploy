# Design: PROJ-7 OFE and Runner in the Stack: Issuer Key, Token Wiring and Publishing to the OFC

**Spec:** [spec.md](spec.md)

**Architecture impact:** Building blocks: the Compose bundle gets the services `ofe`, `runner` and `token-refresh`, the one-shot step `ofe-init` and a fourth file `compose.local.yml`; the CLI gets `token refresh` and the registration `OfeRegistration`, and the folder registry gets folder checks and setup steps (secrets may be generated from the settings and refused when missing); the token server module gets the client side of the client-credentials grant (`TokenRefresh`). Key flows: "start of the stack" changes (local mode starts the proxy and exports its root first; `ofe-init`; the issuer record; `ofe` and `runner` recreated together); new flows "the OFE publishes to the OFC" and "token refresh"; the OFE job submission stays planned for local mode. Data and state: new secrets `ofe-signing-key`, `ofe-health-token`, `ofe-client-secret`; new file `ofe-issuer.yaml` in the deployment folder; new volumes `ofe-data`, `ofe-jobs`, `ofe-keys`, `ofe-ofc-token`; the reserved account `ofe` in `accounts.yaml`. Interfaces: the public URL `https://ofe.<host>/`; the command `token refresh`; the error codes `ISSUER_KEY_MISSING`, `ISSUER_KEY_CHANGED`, `ISSUER_KEY_MISMATCH`, `ISSUER_KEY_INVALID`, `ISSUER_RECORD_INVALID`, `ISSUER_CHANGED`, `CLIENT_RESERVED`, `ACCOUNT_RESERVED`; consumed: the OFE image 0.3.0 and its settings. Records: new `docs/decisions/PROJ-7-issuer-identity-is-recorded-and-protected.md`, new `docs/decisions/PROJ-7-key-of-another-issuer-is-moved-aside.md` (a narrow exception to the PROJ-6 record), new `docs/decisions/PROJ-7-reserved-account-ofe.md`, new `docs/decisions/PROJ-7-folder-checks-and-setup-steps-are-registered.md` (adds to the PROJ-6 registry record, which stays in force).

## A) Components
```
Compose bundle (off-deploy-cli/src/main/resources/bundle/)
+-- compose.yml
|   +-- proxy              + the OFE's host name as network alias and site ofe.<host> → ofe:8080
|   |                        (/health and /metrics 404 for every site)
|   +-- ofe-init           one-shot step (profile "steps"): owner 10001 for the volumes ofe-keys and
|   |                        ofe-ofc-token, the empty key history {"keys":[]} if there is none
|   +-- runner             `ofe runner` from the OFE image (same digest as ofe): user 10002:10001, no
|   |                        network, read-only, no capabilities, no-new-privileges, no secrets, only
|   |                        OFE_JOB_DIR and OFE_CHECK_WORKER_MAX_HEAP (768 MiB), JAVA_OPTS -Xmx512m,
|   |                        RUNNER_MEMORY, RUNNER_CPUS, 1024 processes, the job volume read-write
|   +-- token-refresh      `off-deploy token refresh` from the off-deploy image: the client ofe's
|   |                        secret, writes the OFC token into the volume ofe-ofc-token; 128 MB
|   +-- ofe                `ofe serve`: issuer and URLs from the CLI, signing key, health token,
|   |                        key history, gateway (token server through the proxy), publishing to the
|   |                        OFC with the token file, evidence links at the OFC; heap OFE_MEMORY / 2
|   +-- ofe and runner carry one label with the revision of both, so both are recreated together
+-- compose.local.yml      new, local mode: OFE_OFC_CA_FILE and the volume caddy-ca for ofe
+-- compose.metrics.yml    + the OFE's metrics on 9464, ofe on the metrics network (never the runner)

off-deploy-cli
+-- folder
|   +-- FolderRegistration + folder checks (setup and check) and setup steps (after the secrets)
|   +-- Secret             generator gets the settings and the time; optional refusal when missing
|   +-- OfeRegistration    OFE_MEMORY, RUNNER_MEMORY, RUNNER_CPUS and their rules; the secrets
|   |                        ofe-signing-key, ofe-health-token, ofe-client-secret; the checks of the
|   |                        issuer record and the reserved account; the setup step for the account
|   +-- OfeSigningKey      a new P-256 private JWK with kid <issuer>#key-<yyyymmdd>-<4 hex>; reads kid
|   +-- IssuerRecord       ofe-issuer.yaml: read, compare, write once
|   +-- ReservedAccount    the account ofe: checks it, adds it with the hash of its secret
+-- stack
|   +-- StackEnvironment   + OFE host, URL, issuer, report id base, OFC and evidence URLs, heap,
|   |                        compose.local.yml, the ofe/runner revision
|   +-- Stack              + ofe in readiness and status, ofe-init, local mode: proxy and ca-export
|                            before the rest, the issuer record before the start, the OFE's URL
+-- commands: token refresh (new); client add|secret|remove refuse ofe; up writes the record

off-deploy-token
+-- TokenRefresh           every 5 min a new token from POST /token (client credentials), written
|                          through a temporary file and rename; on failure keep it, retry every 30 s
+-- TokenRefreshSettings   OFF_DEPLOY_REFRESH_… variables of the service
```

## B) Data Model
New settings in `.env` (group Resources; registered, added to existing folders by `setup`):

| Setting | Default | Rule |
|---|---|---|
| `OFE_MEMORY` | `1G` | size, at least `512M` (the OFE's heap is half of it) |
| `RUNNER_MEMORY` | `2.5G` | size, at least `2498M` (AC-20: 512 + 150 + 2 × (768 + 150) MiB) |
| `RUNNER_CPUS` | `2` | a positive number of CPUs, e.g. `1.5` |

Sizes may now have a decimal part with `M` or `G` (`2.5G`, as Docker reads it: 2.5 GiB), so the default of AC-19 is written as the spec says; bytes stay whole numbers.

New secrets in `secrets/` (mode `0600`, owner `10001:10001`, generated once by `setup`):
- `ofe-signing-key`: one private P-256 JWK (`kty`, `crv`, `x`, `y`, `d`, `kid`, `alg` ES256), `kid` = `<issuer>#key-<yyyymmdd>-<4 hex>` as `ofe keys generate` writes it, because the OFE refuses a key whose `kid` does not start with its issuer. Never generated while an issuer record exists (AC-10).
- `ofe-health-token`: 256 random bits, as the other health tokens.
- `ofe-client-secret`: the client secret of the reserved account `ofe` (256 random bits, base64url); its SHA-256 hash in `secrets/client-secrets`.

New file in the deployment folder, owned by the operator and meant for git:
- `ofe-issuer.yaml`: a comment saying what it protects, then `issuer`, `kid` and `recordedAt`; written by the first `up` that starts the OFE, never changed afterwards by any command.

`accounts.yaml`: the account `ofe` with the role `ofc:publish` and no `org` (so it belongs to `STACK_ORG`); a `label` set by the operator is allowed.

New volumes of the Compose project: `ofe-data` (reports, evidence, pending publications), `ofe-keys` (key history `history.json`), `ofe-jobs` (job directories and the runner's socket), `ofe-ofc-token` (the OFC token file, only `token-refresh` and `ofe` mount it).

## C) Technical Decisions
- **The OFE is configured only through its documented settings** (Technical Constraints, AC-4): `OFE_ISSUER` = `OFE_PUBLIC_BASE_URL` = the OFE's public URL, `OFE_REPORT_ID_BASE` = `<URL>reports/`, the gateway settings from the token server's issuer, the OFE audience and the JWKS through the proxy, `OFE_OFC_BASE_URL` and `OFE_EVIDENCE_BASE_URL` = `<OFC URL>artifacts/sha256/`. `OFE_OFC_CA_FILE` exists only in `compose.local.yml`, so in domain mode it is not set at all.
- **What must exist before `ofe serve` starts, exists first** (AC-1, AC-4): the OFE 0.3.0 refuses to start without its token file, its OFC CA file and a configured key history (checked against the released JAR). So `up` runs `ofe-init` with the other steps (empty history, owners of the volumes), in local mode starts the proxy and runs `ca-export` before the rest, and `ofe` waits for `token-refresh` to be healthy (its token file is there).
- **`token-refresh` is a command of the off-deploy image** (AC-13, AC-14, AC-16; Product Decision on the reserved account): it asks the token server on the private network (`http://token-server:8080/token`, audience `ofc`, the client `ofe` with its secret file), writes the token through a temporary file and rename with mode `0600`, every 5 minutes, and every 30 s after a failure while keeping the last file; one log line per attempt, never the token or the secret. Clock and waiting are injected, so the 5 minutes and 30 s are tested with a test clock.
- **`ofe` and `runner` are recreated together** (AC-7): before starting, the CLI asks Compose for the configuration hashes of both services, makes one revision from them and puts it as a label on both. A change of either (settings, image, an operator's override) changes the label of both, so one `docker compose up` recreates both.
- **The runner as the OFE documents it** (AC-6, AC-19): the hardening of the OFE's test environment, the runner's heap 512 MiB in `JAVA_OPTS`, the workers' 768 MiB in `OFE_CHECK_WORKER_MAX_HEAP`; the OFE's heap set to half of `OFE_MEMORY` in its `JAVA_OPTS`.
- **The issuer is recorded and compared** (AC-9 to AC-11, EC-6, EC-9): `up` writes `ofe-issuer.yaml` with the derived issuer and the key's `kid` right before it starts the stack, if there is none. `check` (and so `up`) compares: another derived issuer → `ISSUER_CHANGED`, another `kid` → `ISSUER_KEY_CHANGED`. With a record, a missing key is refused by `setup`, `check` and `up` (`ISSUER_KEY_MISSING`) instead of being generated.
- **A key of another issuer without a record is moved aside and replaced** (follows from the OFE's `kid` rule, EC-6; decided by the human on issue #24, option B): if no record exists and the key's `kid` belongs to another issuer, `check` warns (`ISSUER_KEY_MISMATCH`), and `setup` (a setup step) and `up` (right before it writes the record) rename the old key to `secrets/ofe-signing-key.replaced-<UTC time>`, keeping mode and owner, generate a key for the current issuer and print one line naming both issuers and the file. Rejected: refusing until the operator deletes the key by hand (EC-6 would not hold), deleting the old key (a folder restored without its record would lose it), generating the key at the first `up` (changes AC-8). Record: `docs/decisions/PROJ-7-key-of-another-issuer-is-moved-aside.md`.
- **The reserved account is kept by `setup`** (AC-12, AC-17, EC-1, EC-2): a setup step, under the folder's lock, adds the account `ofe` and makes the hash in `secrets/client-secrets` match `secrets/ofe-client-secret` (a new secret after EC-2 replaces the hash). `setup` and `check` refuse an `ofe` account with other roles, another org or `removed: true` (`ACCOUNT_RESERVED`); `client add|secret|remove ofe` exit 2 with `CLIENT_RESERVED`.
- **Readiness and status include the OFE** (AC-1, AC-18): `ofe` joins the services probed at `http://<service>:8080/readyz` and `/health` (with `secrets/ofe-health-token`); `runner` and `token-refresh` count as ready when their containers are healthy. A `degraded` OFE keeps the exit code 0.
- **Nothing more is published** (AC-22): only the proxy has ports; the proxy answers `/health` and `/metrics` with 404 on every site; the runner has no network.

## D) Dependencies
- Image `ghcr.io/open-fitness-framework/off-engine:0.3.0`, pinned by the digest of its index from the release notes (AC-1, AC-6).
- No new library.

## E) Backend Needed?
No new server. One more long-running process of the off-deploy image (`token refresh`); the OFE is the released image.

## F) Operations
- **New dependencies → health check:** none in the token server. The OFE's own `/health` (`signing-key`, `storage`, `runner`, `gateway-jwks`, `ofc`) is shown by `status`; `token-refresh` has a Compose health check (token file present).
- **New state → `state`:** none in `.factory/delivery.json` (operating mode delivered). `docs/operations.md` section 3 gets `secrets/ofe-signing-key`, `secrets/ofe-health-token`, `secrets/ofe-client-secret`, `ofe-issuer.yaml` and the volumes `ofe-data`, `ofe-keys`, `ofe-jobs`, `ofe-ofc-token` with their backup decision; the line "the OFE's OFC token … minted again from the token keys" becomes "fetched again by `token-refresh`".
- **New secrets (names only):** none for this repository. In an operator's folder: `secrets/ofe-signing-key`, `secrets/ofe-health-token`, `secrets/ofe-client-secret` (generated by `setup`); listed in `docs/operations.md` section 6.
- **Feature flag:** none (the stack is not released yet).
- **Changed limits:** new memory limits `OFE_MEMORY` 1G, `RUNNER_MEMORY` 2.5G, `RUNNER_CPUS` 2, and 128 MB for `token-refresh`; the stack's sum grows to 6656 MiB (AC-24).
- **Checks:** `scripts/check-bundle` renders the four files with the new variables.

## G) Cost drivers
- **AC-15 (publishing checked in the stack test):** the token refresh, the token server and the OFC end to end in `StackIT` · listed.
- **AC-6/AC-7 (hardening checked, recreated together):** `docker inspect` in `StackIT`, the revision label · listed.
- **AC-9 to AC-11 (issuer record):** a file in the folder and its checks in `check` and `up` · **not listed**; cheaper variant: no record, rely on the OFE refusing a key of another issuer.
- **AC-14/AC-16 (refresh with a test clock):** an injected clock in `TokenRefresh`, unit tests only · listed (Product Decision).
- **AC-23 (ready within 5 minutes):** measured by `StackIT` · **not listed**; cheaper variant: no time limit for the OFE's start.

## H) Consequences
At the load from the spec (one OFE, one runner, one job at a time):
- **Memory:** limits proxy 128 MB, OFC 512 MB, OVA 1 GB, PostgreSQL 1 GB, token server 256 MB, OFE 1 GB, runner 2.5 GB, token-refresh 128 MB: 6656 MiB (≈ 6.98 GB, 6.5 GiB), at most 7 GB (AC-24, operations section 2). The backup service (512 MB, PROJ-10) is not there yet.
- **Response time:** `up` on a fresh folder: the OFE's start and the runner's `hello` add about 10 to 20 s to PROJ-6's start; the first token adds no wait unless the token server is slow (then 30 s). Within 5 minutes (AC-23).
- **Storage growth:** reports and evidence in `ofe-data` as the OFE documents (at most 256 MiB evidence per report); the job volume needs about 12 GB free for a 5 GB snapshot (operator guide); the key history and the token are bytes.
- **Running cost:** none.

## I) Shared code
**off-core `0.3.0`** (read from: the installed package, as in PROJ-5 and PROJ-6)
- **Reused:** nothing new; the OFE's key is written with the JDK's key generator and Jackson, its `kid` only read.
- **Candidate to move:** none. Writing an OFE issuer key in the format of `ofe keys generate` belongs to the OFE's format, not to off-core's signing; it stays here.

## Decision Log
- **The OFE's issuer and key `kid` are recorded in `ofe-issuer.yaml` at the first `up`; `check` and `up` refuse another issuer or key, `setup` never creates a key while the record exists, and a key without a record that names another issuer is refused** | **Simpler alternative:** let the OFE refuse a key of another issuer at its start | **Why not enough:** the OFE only compares the `kid` with its configured issuer; a new key for the same issuer, or a changed issuer with a new key, would start silently and leave earlier reports unverifiable (AC-9 to AC-11) (2026-12-12) → record docs/decisions/PROJ-7-issuer-identity-is-recorded-and-protected.md
- **The account `ofe` is reserved: `setup` adds and repairs it, `check` refuses a changed one, the `client` commands refuse it** | **Simpler alternative:** an ordinary account the operator creates with `client add` | **Why not enough:** AC-12 and AC-17 demand it; later features that need a reserved account (e.g. publishing check packs) follow the same rule (2026-12-12) → record docs/decisions/PROJ-7-reserved-account-ofe.md
- **Folder registrations may add folder checks and setup steps, a generator gets the settings and the time, and a secret may be refused when missing** | **Simpler alternative:** handle the issuer and the account inside `DeploymentFolder` | **Why not enough:** the PROJ-6 record keeps feature names out of `setup` and `check`; the key needs the issuer for its `kid`, and the missing-key refusal must replace the generic "run setup" (2026-12-12) → record docs/decisions/PROJ-7-folder-checks-and-setup-steps-are-registered.md
- **`ofe` and `runner` carry one revision label from both services' Compose hashes** | **Simpler alternative:** compare container ids after `up` and force-recreate the other | **Why not enough:** two restarts instead of one, and a window with an OFE and a runner of different configurations (2026-12-12)
- **`compose.local.yml` for the OFE's CA file** | **Simpler alternative:** `OFE_OFC_CA_FILE` with an empty value in domain mode | **Why not enough:** AC-4 says it is not set in domain mode; an empty value is a setting the OFE may refuse (2026-12-12)
- **Local mode starts the proxy and runs `ca-export` before the other services** | **Simpler alternative:** keep PROJ-6's order and let the OFE restart until the file exists | **Why not enough:** the OFE stops at start without its CA file; restarts in a loop make `up` slow and the log noisy (2026-12-12)
- **`token-refresh` reaches the token server on the private network** | **Simpler alternative:** through the proxy at `https://auth.<host>/token` | **Why not enough:** in local mode it would have to trust the internal CA; the OFC checks only the token's claims, not how it was fetched (2026-12-12)
- **The OFE's heap is half of `OFE_MEMORY`, at least 512M for the setting** | **Simpler alternative:** the image's 75 % | **Why not enough:** AC-19 asks for an explicit heap within the limit; downloads and Jetty need memory outside the heap (2026-12-12)
- **`token-refresh` has a fixed limit of 128 MB, not a setting** | **Simpler alternative:** a setting `TOKEN_REFRESH_MEMORY` | **Why not enough:** nothing to tune; AC-19 names the three settings (2026-12-12)

## Implementation

- **Built as planned:** the services `ofe`, `runner`, `token-refresh` and the step `ofe-init` in `compose.yml`, `compose.local.yml` for the CA file, the OFE's metrics in `compose.metrics.yml`; `OfeRegistration` (settings `OFE_MEMORY`, `RUNNER_MEMORY`, `RUNNER_CPUS`, the three secrets, the issuer check), `IssuerRecord` (`ofe-issuer.yaml`), `OfeSigningKey` (P-256 JWK with the OFE's `kid` form `<issuer>#key-<yyyymmdd>-<4 hex>`, checked with `ofe keys show` of the OFE 0.3.0 JAR), `ReservedAccount`, folder checks and setup steps in the registry, the secret generator's context (random, settings, time) and refusal; `TokenRefresh` in the token module and `off-deploy token refresh`; `up` exports the CA before the start in local mode, runs `ofe-init`, takes the revision of `ofe` and `runner` from `docker compose config --hash` and records the issuer right before the start; `status` and readiness include the OFE, `runner` and `token-refresh`.
- **A key of another issuer** (after the acceptance's finding F-1 and the human's answer, option B): without a record, `setup` and `up` move it aside and replace it instead of refusing it, also when `HTTPS_PORT` changes between `setup` and the first `up` (as in the stack test, which no longer deletes the key by hand).
- **Additional codes:** `ISSUER_KEY_INVALID` (the key file is not a JWK with a `kid`), `ISSUER_RECORD_INVALID` (the record cannot be read), `RESERVED_ACCOUNT_MISSING` (`check` before `setup` added the account), `CONFIG_INVALID` from `up` when Compose cannot generate the configuration of `ofe` and `runner`.
- **Checks of the generated configuration:** `scripts/check-bundle` now also checks with `jq` the sum of the memory limits (AC-24: 6656 MiB ≈ 6.98 GB with the defaults), the runner's hardening (AC-6), that only the proxy publishes ports (AC-22), the token volume's users (AC-13), the CA file per mode (AC-4) and the OFE's metrics per `METRICS` (AC-21).
- **Not run here:** the stack test (`StackIT`) needs Docker and runs in CI; it covers AC-1, AC-2, AC-5, AC-6, AC-7, AC-9, AC-13, AC-15, AC-18, AC-21, AC-22, AC-23.

