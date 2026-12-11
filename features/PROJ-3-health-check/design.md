# Design: PROJ-3 Health Check

**Spec:** [spec.md](spec.md)

**Architecture impact:** Building blocks: the token server gets `/health` and a shared check engine behind `/readyz` and `/health`; the Compose bundle gets its first file (`compose.yml` with the token server and its `/livez` healthcheck); Key flows: the CI test environment starts a second, deliberately broken token server; Interfaces: `/health` is no longer planned, the token server now consumes the public JWKS URL through the proxy (`jwks-published`); Cross-cutting: new settings `HEALTH_TOKEN_FILE`, `OFF_DEPLOY_PUBLIC_JWKS_URL`, `OFF_DEPLOY_CA_FILE`. Records: new `docs/decisions/PROJ-3-health-response-as-the-off-services.md`.

## A) Components
```
off-deploy-token (token server, no picocli, no Docker)
+-- HealthSettings                  public: HEALTH_TOKEN_FILE, OFF_DEPLOY_PUBLIC_JWKS_URL, OFF_DEPLOY_CA_FILE,
|                                   APP_VERSION, GIT_COMMIT from the environment; refuses a HEALTH_TOKEN variable
+-- SettingsException               public: a setting that stops the start, with its error code
+-- TokenServer                     /livez (unchanged), /readyz (critical components only, no details),
|                                   /health (401 without the right token, otherwise the report)
+-- SigningKeys                     + the RFC 7638 thumbprints of its public keys (for jwks-published)
+-- internal
    +-- HealthToken                 reads the token file once; compares "Bearer <token>" in constant time
    +-- HealthComponent             name, critical yes/no, its probe
    +-- HealthChecks                runs the probes in parallel on virtual threads, 3 s per component,
    |                               caches each result for 2 s and shares a running probe between requests
    +-- JwksPublishedProbe          fetches the public JWKS (HTTPS, no redirects, 64 KiB, 2.5 s) and compares
                                    its keys with the server's own

off-deploy-cli
+-- token serve                     reads HealthSettings; prints ERROR <CODE> and exits 2 on a refused setting

off-deploy-e2e
+-- HealthIT (BASE_URL)             /livez, /readyz, /health without, with a wrong and with the test token;
                                    the broken instance (BROKEN_BASE_URL, default http://localhost:8081):
                                    /readyz 503 and /health "down" with accounts down

deploy/compose.test.yml             token-server: test token as Compose secret, HEALTH_TOKEN_FILE, /livez healthcheck;
|                                   + token-server-broken on port 8081 with an accounts.yaml that does not parse
+-- deploy/test/health-token        recognisable test value "test-health-token", no secret
+-- deploy/test/accounts-broken.yaml

off-deploy-cli/src/main/resources/bundle/compose.yml   first file of the bundle: the token server with its
                                                       /livez healthcheck, limits from docs/operations.md
```

## B) Data Model
Nothing is stored on disk. In memory:
- the health token, read once at start (only to compare against presented tokens, never logged or returned);
- per component the last result (status, latency or error) for 2 seconds, and the probe running right now.

The `/health` response (HTTP 200 for `up` and `degraded`, 503 for `down`):
- `status`: `up`, `degraded` (only a non-critical component is down) or `down` (a critical one is down);
- `version`, `commit`: exactly `APP_VERSION` and `GIT_COMMIT` (outside the image: the JAR version or `development`, and `unknown`);
- `checks`: an object keyed by component name, exactly `signing-key`, `accounts`, `jwks-published` (the order of `health.components`); each with `status` (`up`/`down`), `critical`, and `latencyMs` when up or `error` when down.

Fixed error texts (never paths, URLs, key material, tokens or exception messages): `timeout`, `check failed`, `key not loadable`, `accounts not loadable`, `not configured`, `ca file not loadable`, `own keys not loadable`, `connection failed`, `tls failed`, `status <code>`, `too large`, `not a JWKS`, `keys differ`.

| Component | Critical | Up when |
|---|---|---|
| `signing-key` | yes | the key file loads with at least one valid P-256 key (same check as `/readyz` since PROJ-2) |
| `accounts` | yes | `accounts.yaml` loads (frame check of PROJ-2; PROJ-4 adds the client-secret hashes) |
| `jwks-published` | no | the JWKS fetched from `OFF_DEPLOY_PUBLIC_JWKS_URL` holds exactly the public keys of the key file |

## C) Technical Decisions
- **One check engine for `/readyz` and `/health`** (AC-2, AC-5, EC-3): `/readyz` asks only the critical components, `/health` all of them; both share the 2-second cache and the running probe, so polling by Compose, an operator and `off-deploy status` never multiplies the checks.
- **Timeouts** (AC-6): every component gets 3 s from the request; components run in parallel, so an endpoint answers after about 3 s at worst. A probe that hangs keeps running and is reused, never started again. The JWKS fetch itself gives up after 2.5 s and is cancelled.
- **Token handling** (AC-3, AC-9, AC-10, EC-2): `HEALTH_TOKEN` in the environment stops `token serve` with `ERROR HEALTH_TOKEN_IN_ENVIRONMENT`, naming the variable and never its value. A named token file is read once at start; a file that is missing, unreadable or empty stops the start (`HEALTH_TOKEN_FILE_INVALID`), because an operator who named a file wants `/health`. Without `HEALTH_TOKEN_FILE` the server starts and `/health` always answers 401. Presented and expected token are hashed with SHA-256 and compared in constant time. Every 401 has the same body and a `WWW-Authenticate: Bearer` header; the presented value is never logged.
- **Response format as the OFF services** (AC-4, AC-5): `up` / `degraded` / `down`, `checks` keyed by name, as OFE, OFC and OVA answer. The pipeline's deploy gate only needs "not `down`" and the commit, which this format gives.
- **`jwks-published` fetch** (EC-4, Technical Requirements): only `https` URLs are accepted (another value stops the start with `SETTING_INVALID`); redirects are not followed; the body is limited to 64 KiB; the extra CA certificates of `OFF_DEPLOY_CA_FILE` are trusted in addition to the JDK's own; host names are verified. Up when the sets of RFC 7638 thumbprints of the fetched and the own public keys are equal, so a JWKS from before a rotation is `keys differ`.
- **Logging** (AC-9): a component's change between up and down is logged once with its fixed error and, for the key and accounts files, the file problem (which names the file, never key material); no log per request.
- **Test environment** (AC-8): the test token is a committed, recognisable test value (`test-health-token`) mounted as a Compose secret; a second token server with an `accounts.yaml` that does not parse shows a failed critical component; `jwks-published` is unset in CI, so the main instance is `degraded`, which shows a failed non-critical component.
- **Compose healthcheck on `/livez` without curl** (Technical Requirements): the image has bash, so the healthcheck sends one HTTP request through bash's `/dev/tcp`; no tool is added to the image.

## D) Dependencies
- No new runtime packages. The JDK's `HttpClient` fetches the JWKS; off-core's `OffJson` parses it; Jackson 3 (already used) writes the `/health` JSON.
- Test scope only: `logback-classic` in `off-deploy-token` (version already in the parent POM) to check that no token reaches the log (AC-9). The HTTPS test server uses the JDK's `HttpsServer` with a certificate made by the JDK's `keytool` at test time; nothing is committed.

## E) Backend Needed?
Yes: new HTTP endpoint and checks in the existing token server; no database.

## F) Operations
- **New dependencies → health check:** the public JWKS through the proxy, already listed as `jwks-published` (not critical). `health.components` stays `["signing-key", "accounts", "jwks-published"]`; every component exists in the code (EC-1).
- **New state → `state`:** none (the result cache is memory only).
- **New secrets (names only):** none new; `HEALTH_TOKEN_FILE` is already in `docs/operations.md`, section 6. New settings (not secrets): `OFF_DEPLOY_PUBLIC_JWKS_URL`, `OFF_DEPLOY_CA_FILE`, added to section 6.
- **Feature flag:** none (platform spec).
- **Changed limits:** none. `deploy/compose.test.yml` gets a second token server (256 MB like the first) for the E2E tests only.
- **Pipeline:** `.factory/setup.json` gets the check `compose-bundle` (`docker compose config` of the bundle file).

## G) Cost drivers
- **AC-8 (a failed component in E2E):** a second token-server container in the CI test environment, a few seconds and 256 MB on the runner · **not listed** (the spec has no such section), cheaper variant: show only the non-critical failure (`jwks-published` unset) in E2E and the critical one in unit tests.
- **AC-6 (timeouts) and EC-3 (no parallel checks):** the check engine with cache and shared running probes is the largest part of the code · **not listed**, cheaper variant: run the checks one after another without a cache; the file checks are fast, but the JWKS fetch could then be started once per request.

## H) Consequences
Assumed load: a Compose healthcheck every few seconds, an operator's `/health` now and then.
- **Memory:** a few KB for the cache and at most one running fetch per component; the token server stays well under its 256 MB limit.
- **Response time:** `/livez` immediate; `/readyz` and `/health` a few milliseconds from the cache or the file checks; with an unreachable JWKS URL at most about 3 s (limit 5 s).
- **Storage growth:** none.
- **Running cost:** none; at most one JWKS fetch through the stack's own proxy every 2 seconds while someone polls `/health`.

## I) Shared code
**off-core `0.3.0`** (read from: the installed JAR in the local Maven repository, the version in `pom.xml`)
- **Reused:** `OffJson` to parse the fetched JWKS strictly (EC-4); the key handling of PROJ-2 (`SigningKeys`, `Jwk.thumbprint`) for the comparison.
- **Candidate to move:** none. The health engine is small and each OFF service has its own; it would move into off-core only if a second component asked for it (placement rule: JWKS publishing stays in off-deploy).

## Decision Log
- **Decision:** `/health` answers `up` / `degraded` / `down` with `checks` keyed by component name, as OFE, OFC and OVA do. | **Simpler alternative:** the `ok` of the factory convention's example. | **Why not enough:** `off-deploy status` (PROJ-5) prints the `/health` of every service and of the token server side by side; one vocabulary across the stack keeps that a plain lookup, and the pipeline's gate only needs "not `down`". (2026-12-11) → record docs/decisions/PROJ-3-health-response-as-the-off-services.md
- **Decision:** one check engine with a 2-second cache behind `/readyz` and `/health`. | **Simpler alternative:** call the probes directly in each request. | **Why not enough:** EC-3 forbids parallel checks against the same component, and AC-6 needs a timeout that does not leave a hanging fetch per request. (2026-12-11)
- **Decision:** a named but missing, unreadable or empty health token file stops the start. | **Simpler alternative:** start and answer 401 as without the setting. | **Why not enough:** a typo in the path would look like a wrong token forever; EC-2 only covers the setting being unset. (2026-12-11)
- **Decision:** the test token is the committed test value `test-health-token`. | **Simpler alternative:** generate it at container start. | **Why not enough:** the E2E tests must know it, and the pipeline passes them only `BASE_URL`; the OFE does the same, and the value is no secret. (2026-12-11)
- **Decision:** a second, broken token server in `deploy/compose.test.yml`. | **Simpler alternative:** break the shared instance during the test. | **Why not enough:** the files are read-only mounts, and breaking the shared instance would affect the other E2E tests. (2026-12-11)
- **Decision:** the bundle gets its first `compose.yml` with only the token server. | **Simpler alternative:** leave the bundle empty until PROJ-6. | **Why not enough:** the Technical Requirements ask for the `/livez` healthcheck in the bundle's Compose file; PROJ-6 adds the other services and the secrets mounts around it. (2026-12-11)

## Implementation
- **Token server** (`off-deploy-token`): `HealthSettings` and `SettingsException` (public), `TokenServer.start(settings, health)` with `/health`; in `internal`: `HealthToken`, `HealthComponent`, `HealthChecks`, `JwksPublishedProbe`. `SigningKeys.thumbprints()` computes the RFC 7638 thumbprints from the keys for the comparison. `/readyz` now uses the same check engine (critical components only); its body stays `ready` / `not ready`. `/health` and `/readyz` send `Cache-Control: no-store`.
- **CLI:** `token serve` reads `HealthSettings`, prints `ERROR HEALTH_TOKEN_IN_ENVIRONMENT`, `ERROR HEALTH_TOKEN_FILE_INVALID` or `ERROR SETTING_INVALID` and exits with 2. The start log names version and commit; warnings say when `HEALTH_TOKEN_FILE` or `OFF_DEPLOY_PUBLIC_JWKS_URL` is unset.
- **Test environment:** `deploy/compose.test.yml` uses a YAML anchor for the two token servers (`token-server` on 8080, `token-server-broken` on 8081), the Compose secret `health_token` from `deploy/test/health-token` and `HEALTH_TOKEN_FILE=/run/secrets/health_token`. E2E `HealthIT` reads the broken instance from `BROKEN_BASE_URL` (default `http://localhost:8081`), waits up to 60 s for its `/livez`, and compares `commit` with `GITHUB_SHA` when it is set (the pipeline builds the image with `GIT_COMMIT=${{ github.sha }}`).
- **Bundle:** `bundle/compose.yml` with only the token server: image `${OFF_DEPLOY_IMAGE}`, `accounts.yaml` and `secrets/` read-only from the deployment folder, no host port, 256 MB and 0.25 vCPU, `/livez` healthcheck. It sets no `HEALTH_TOKEN_FILE` yet: the file is created by `setup` (PROJ-5), and a named but missing file would stop the start. New check `compose-bundle` in `.factory/setup.json`.
- **Tests:** unit tests for settings, token comparison, the check engine (status, cache, shared running check, timeout, logging), the JWKS probe against a local HTTPS server whose certificate `keytool` makes at test time, and the endpoints, including a hanging component (answer after about 3 s, below 5 s) and a check that neither the token nor key material reaches the log. `off-deploy-token` got `logback-classic` in test scope and a `logback-test.xml` with the image's log levels (Jetty logs request headers at DEBUG, which the image never enables).
- **Locking:** each component's state is guarded by a `ReentrantLock` that is never held while a check runs, logs or completes (virtual threads on Java 21 are pinned by `synchronized`); changed after an unexplained hang during manual testing, see the QA report.
- **Added beyond the plan:** `jackson-databind` in test scope of `off-deploy-e2e` to read the `/health` JSON (AC-8).
- **Not testable in the factory:** the image, the Compose healthchecks and the E2E run against the built image happen first in CI on this PR. The E2E tests passed locally against the runnable JAR (`token serve` on 8080 and a second instance with a broken `accounts.yaml` on 8081), and the healthcheck command was run by hand against the running JAR (exit 0) and after stopping it (exit 1).
