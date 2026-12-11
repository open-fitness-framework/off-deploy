# QA Report: PROJ-3 Health Check (#7)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-11 · **Commit:** `7508b0d` (code state; this report is committed on top)

## Result
**Production-ready:** Yes, with one caveat: the factory job has no Docker daemon, so the image, the Compose healthchecks and the E2E run against the built image (including the broken second instance) are first proven by the CI run of this PR.
- Acceptance criteria: 10 of 10 passed locally as far as the container allows (AC-7 and AC-8 in the image itself: CI of this PR)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (one unexplained hang during manual testing, see "Bugs")

## Acceptance Criteria
- ✅ AC-1: `/livez` answers 200 with the key file missing, `accounts.yaml` not parsing and a component hanging (`HealthEndpointTest`, `TokenServerTest`); in the E2E run also on the broken instance.
- ✅ AC-2: `/readyz` answers 200 (`ready`) with both critical components up, also when `jwks-published` is down, and 503 (`not ready`) when `accounts` or `signing-key` is down or times out; the body never names a component (unit tests, E2E `HealthIT`).
- ✅ AC-3: without a header, with `Bearer wrong`, `Basic <token>`, the bare token and `Bearer ` the answer is the same 401 problem JSON with `WWW-Authenticate: Bearer`, no component names (unit tests, E2E, curl).
- ✅ AC-4: with the token from `HEALTH_TOKEN_FILE` the body has exactly `status`, `version`, `commit`, `checks`; `checks` has exactly `signing-key`, `accounts`, `jwks-published` (= `health.components`), each with `status`, `critical` and `latencyMs` (up) or `error` (down).
- ✅ AC-5: `accounts.yaml` that does not parse → `status: down`, HTTP 503; only `jwks-published` down → `degraded`, HTTP 200 (unit tests, E2E against both instances).
- ✅ AC-6: a hanging component is `down` with `timeout`; measured values below.
- ✅ AC-7: `APP_VERSION=1.2.3`, `GIT_COMMIT=0123…4567` are returned exactly (unit test); `APP_VERSION=9.8.7`, `GIT_COMMIT=abc123` through `token serve` (CLI test). The E2E test compares `commit` with `GITHUB_SHA`, which the pipeline passes to the image build as `GIT_COMMIT`: CI.
- ✅ AC-8: `HealthIT` covers `/livez`, `/readyz` and `/health` (401 without and with a wrong token, the full report, a failed non-critical component on the main instance, a failed critical component on `token-server-broken`). Passed locally against the runnable JAR (main on 8080, a second instance with a broken `accounts.yaml` on 8081): 6 tests, 0 failures. In CI against the image.
- ✅ AC-9: a log capture over a server lifetime with a right and a wrong token, a broken key file and accounts file contains neither token nor `"d"` (`HealthEndpointTest`, and `MainTest` with the image's `logback.xml`); responses carry no paths, URLs or key material. Jetty would log request headers only at DEBUG, which the image never enables.
- ✅ AC-10: `HEALTH_TOKEN=some-secret-value java -jar … token serve` → `ERROR HEALTH_TOKEN_IN_ENVIRONMENT: the environment variable HEALTH_TOKEN is set, …`, exit 2, the value is not shown. `deploy/compose.test.yml` and the bundle set no `HEALTH_TOKEN`.

## Edge Cases
- ✅ EC-1: all three components exist in the code; `health.components` is unchanged.
- ✅ EC-2: without `HEALTH_TOKEN_FILE` the server starts (warning in the log), `/health` answers 401 to every token, `/livez` and `/readyz` 200. A named file that is missing or empty stops the start with `HEALTH_TOKEN_FILE_INVALID` (exit 2).
- ✅ EC-3: 50 concurrent `/health` requests against a JWKS URL that never answers caused exactly 1 fetch (connections counted at the silent server); 5 rounds of 100 concurrent requests: all 200. Unit test: 20 concurrent requests share one running check.
- ✅ EC-4: unset → `jwks-published` `down` with `not configured`, `degraded`, `/readyz` 200 (unit, E2E). Unreachable → `connection failed` / `timeout`; untrusted certificate → `tls failed`; redirect → `status 302` (not followed); body over 64 KiB → `too large`; matching keys through a local HTTPS server with a test-time certificate and `OFF_DEPLOY_CA_FILE` → `up`, a rotation that was not published → `keys differ`.

## Measured Limits
- ✅ AC-6 (`/health`, unit test): two components hang forever → both `down`/`timeout` with `latencyMs: 3000`; the endpoint answered after 3.0 s (limit: down after at most 3 s, answer within 5 s) · Method: `HealthEndpointTest` measures the request time, 1 run per build.
- ✅ AC-6 (`/health`, real JWKS fetch): `OFF_DEPLOY_PUBLIC_JWKS_URL` pointed at a local port that accepts and never answers; 5 runs, each after the 2 s cache had expired: 2.52 s, 2.52 s, 2.52 s, 2.52 s, 2.52 s (`jwks-published` `timeout`), the first after start 2.83 s · Method: curl `time_total` against the runnable JAR.
- ✅ AC-6 (concurrency): 50 concurrent requests in the same set-up: slowest 2.62 s; 5 × 100 concurrent: slowest 2.63 s · Method: curl via `xargs -P`.
- ✅ AC-6 (`/readyz`): with a hanging critical component 503 after about 3 s, below 5 s (unit test).

## Bugs
- None open.
- **Observation (not reproduced):** during manual testing, a token server started for the E2E run (old build) answered `/livez` but did not answer one `/health` request for 120 s, after about two minutes of idle time. It could not be reproduced (E2E run, 75 s idle, bursts of 50 and 5 × 100 concurrent requests). As a precaution, the check engine was changed to hold no lock while it logs or completes a check (`ReentrantLock` instead of `synchronized`, which pins virtual threads on Java 21); every test and the measurements above ran on that version.

## Security
- No findings. Token comparison over SHA-256 digests with `MessageDigest.isEqual` (constant time, length not leaked); `HealthToken.toString()` never shows it. Every 401 is identical. Error texts are fixed; paths and file problems go only to the log. The JWKS fetch accepts only `https` URLs without user information, follows no redirects, reads at most 64 KiB and verifies the host name. The committed test token `test-health-token` is a recognisable test value used only by `deploy/compose.test.yml`; test certificates are made with `keytool` at test time. gitleaks on every commit: no leaks.

## Automated Tests
- Unit/integration: `off-deploy-token` 84 tests (line coverage 97 %, branch 92 %; gates 90 %/85 %), `off-deploy-cli` 11 tests (93 %/83 %; gates 80 %/70 %).
- E2E: `off-deploy-e2e` `HealthIT` (4 tests) and `TokenServerIT` (2 tests), run when `BASE_URL` is set.
- Checks: `format`, `verify`, `delivery-config`, `workflows`, `dockerfile`, `compose-test`, `compose-bundle` green locally.

## Screenshots
- None: no visible UI.
