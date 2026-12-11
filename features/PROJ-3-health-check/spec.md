# PROJ-3: Health Check

**Status:** Planned
**Type:** Platform
**Created:** 2026-12-11

## Dependencies
- PROJ-2 (CI and test environment)

## Prerequisites (human)
- [x] List of health components in `docs/operations.md` (section "Health") confirmed: `signing-key` (critical), `accounts` (critical), `jwks-published`

## User Stories
- As an operator's deployment I want to check whether the token server is ready and runs the right version so that the stack's start and upgrade can wait for it and fail clearly.
- As an operator I want to see the state of every component of the token server in a protected place so that I quickly know what failed when tokens are refused.

## Out of Scope
- Heartbeats and alerts (up to each operator's deployment)
- App metrics (`/metrics`, a product feature)
- `off-deploy status` across the whole stack (a product feature)

## Acceptance Criteria
- [ ] AC-1: Given the token server runs, when `/livez` is requested, then it answers HTTP 200, even if a dependent component is down.
- [ ] AC-2: Given all critical components are up, when `/readyz` is requested, then it answers HTTP 200; otherwise HTTP 503. In both cases the body contains no details about components or errors.
- [ ] AC-3: Given a request to `/health` without an `Authorization` header or with a wrong token, then the token server answers HTTP 401 without details.
- [ ] AC-4: Given a request to `/health` with `Authorization: Bearer <token from HEALTH_TOKEN_FILE>`, then the token server answers JSON with `status`, `version`, `commit` and `checks`; `checks` has exactly one entry per component from `health.components` in `.factory/delivery.json`, each with `status`, `critical` and `latencyMs` or `error`.
- [ ] AC-5: Given a critical component is down, when `/health` is requested, then `status` is `down` and the response is HTTP 503; if only a non-critical one is down, `status` is `degraded` and the response is HTTP 200.
- [ ] AC-6: Given a component does not respond, when `/health` or `/readyz` is requested, then it counts as `down` with `error: "timeout"` after at most 3 seconds, and the endpoint answers within at most 5 seconds.
- [ ] AC-7: Given the image was built with `GIT_COMMIT` and `APP_VERSION`, then `/health` returns exactly these values in `commit` and `version`.
- [ ] AC-8: Given the E2E tests in CI, then they cover all three endpoints, including 401 without a token and a failed component (caused in the test environment, e.g. an `accounts.yaml` that does not parse).
- [ ] AC-9: Given a health request, then neither the health token, nor any key material, client secret or token appears in the response or the log.
- [ ] AC-10: Given `HEALTH_TOKEN` is set as an environment variable, then the token server refuses to start and names the variable, as the OFF services do; the token is read only from `HEALTH_TOKEN_FILE`.

## Edge Cases
- EC-1: A component from `health.components` does not exist in the code yet → add the check anyway, or remove the component from `health.components` with a reason in `docs/operations.md` (listed in the PR).
- EC-2: `HEALTH_TOKEN_FILE` is not set → `/health` always answers 401, the token server still starts.
- EC-3: Many concurrent requests to `/health` → checks do not run several times in parallel against the same component (a short cache of a few seconds is allowed).
- EC-4: The public JWKS URL is not set, or not reachable from inside the container (e.g. in the CI test environment without a proxy) → `jwks-published` is `down` with an error (`"not configured"` when unset), `status` is `degraded`, `/readyz` stays 200.

## Technical Requirements (optional)
- Format and rules: Software Factory conventions, section health check.
- Compose healthcheck in `deploy/compose.test.yml` and in the bundle's Compose file on `/livez`.
- `jwks-published` uses two new settings of the token server: `OFF_DEPLOY_PUBLIC_JWKS_URL` (the HTTPS URL of the JWKS as served through the proxy) and `OFF_DEPLOY_CA_FILE` (optional PEM file with extra CA certificates for that fetch). Without `OFF_DEPLOY_PUBLIC_JWKS_URL`, `jwks-published` is `down` with `error: "not configured"`, so `status` is `degraded`. The CI test environment leaves it unset. The fetch follows no redirects and is limited in size and time; the component is `up` when the fetched JWKS holds the same public keys as the server's own.
- `accounts` checks that `accounts.yaml` loads (the frame check from PROJ-2); PROJ-4 extends it to the client-secret hashes.
- `signing-key` checks that the key file loads with at least one valid P-256 key, as `/readyz` does since PROJ-2.
- Both new settings are added to `docs/operations.md` (section 6 or the configuration list) by this feature.

## Open Questions
- [ ] _none_

## Product Decisions
- `/readyz` and `/livez` stay public without details, `/health` only with a token (2026-12-11).
