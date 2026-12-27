# PROJ-8: Local Mode for the OFE: Trusting Caddy's Internal CA

**Status:** Planned
**Created:** 2026-12-27

## Dependencies
- PROJ-7 (OFE and runner in the stack): the services `ofe` and `runner`, their wiring, `up` and `status` — merged
- PROJ-6 (Compose stack): Caddy's internal CA, its root certificate in the volume `caddy-ca`, `off-deploy ca` — merged
- PROJ-4 (Token server): accounts and `POST /token` — merged
- The released OFE image 0.4.0 (`ghcr.io/open-fitness-framework/off-engine:0.4.0@sha256:fcadd69105ee19b03201fb560fbc23ebfddfd98a3c13363b2b4f556d69c2fe92`): `OFE_GATEWAY_CA_FILE` (off-engine PROJ-28), runner protocol v5 as in 0.3.0

## User Stories
- As someone trying OFF out I want to submit a job to a stack on my own machine so that I get a signed report without buying a domain.
- As a developer of OFF services, check packs or agents I want the whole path from token to published report to work in local mode so that I can develop against a complete stack.
- As an operator I want `status` to show the OFE fully up in local mode so that a degraded OFE always means a real problem.
- As someone trying OFF out I want to be told that local reports are for trying out only so that I do not hand one to somebody who cannot verify it.

## Out of Scope
- Assessing files from the operator's own machine or from a private address: the OFE downloads job data only over HTTPS from public addresses (a local data folder is on the roadmap, PROJ-17)
- Settings for the OFE's download allowlist and download CA file
- Evidence files in the stack test: without a check pack no built-in check that writes evidence can run (PROJ-12)
- Evaluating the report with the OVA in the stack test, and the complete quick start (PROJ-12)
- Upgrading a stack from one off-deploy release to the next, tested with two releases (PROJ-11)
- The quick start and the operator guide (PROJ-13)
- A stack test of a job in domain mode (CI cannot obtain public certificates); domain mode is checked in the generated configuration

## Acceptance Criteria

**Engine 0.4.0**
- [ ] AC-1: Given the bundle, when its configuration is generated in local mode and in domain mode, then `ofe` and `runner` both use the OFE image 0.4.0 with the same tag and digest.
- [ ] AC-2: Given local mode, then the OFE runs with `OFE_GATEWAY_CA_FILE` naming the internal CA's root certificate from the volume `caddy-ca`; given domain mode, then `OFE_GATEWAY_CA_FILE` is not set at all (checked on the generated configuration).
- [ ] AC-3: Given the bundle in either mode, then neither `OFE_DOWNLOAD_ALLOWLIST` nor `OFE_DOWNLOAD_CA_FILE` is set, so the OFE's block of private and loopback addresses stays as the OFE ships it (checked on the generated configuration).
- [ ] AC-4: Given a deployment folder that is complete for the release before this feature, when `setup` runs, then it adds no setting and no secret and leaves every file unchanged.

**A job in local mode**
- [ ] AC-5: Given a stack in local mode for which `up` has just exited 0, when a client with the role `ofe:submit` gets a token from `https://auth.localhost/token` and submits an order for a CSV file with the OFE's built-in attribute completeness check to `https://ofe.localhost/v1/jobs`, then the first request is answered with `202` and a `Location` under `https://ofe.localhost/v1/jobs/` (each URL with the port when `HTTPS_PORT` is not 443).
- [ ] AC-6: Given the job from AC-5, then within 2 minutes of its submission it is `succeeded`, and its report is a signed JWS that verifies with the keys at `https://ofe.localhost/.well-known/jwks.json` and names `https://ofe.localhost/` as its issuer (with the port when `HTTPS_PORT` is not 443).
- [ ] AC-7: Given the report from AC-6, then within 1 minute the stack's OFC lists it for this issuer without a token and serves exactly the same bytes.
- [ ] AC-8: Given the same stack, when an order is submitted without a token, or with a token for the OFC, then the OFE answers `401` and creates no job.

**CLI**
- [ ] AC-9: Given local mode, when `up` succeeds, then it no longer says that the job API is not available, and prints one line saying that reports of this stack are for trying OFF out only, because their issuer (the URL as in AC-6) cannot be reached from other machines; in domain mode it prints neither.
- [ ] AC-10: Given a stack in local mode with every service running, when `status` runs, then the OFE's component `gateway-jwks` is up, the OFE is `up` (not `degraded`), and the exit code is 0.

## Edge Cases
- EC-1: The volume `caddy-data` is lost while the stack is down → the next `up` creates a new internal CA, and all services including the OFE start with its root certificate; jobs work, and earlier reports still verify because the issuer key is separate. Clients need the new certificate from `off-deploy ca`.
- EC-2: The internal root certificate cannot be exported → `up` stops with `ERROR CA_NOT_EXPORTED` before the OFE starts, as in PROJ-7.
- EC-3: An order names a file on the operator's machine, or a URL at a private address → the OFE refuses the order (a file, or a URL that is not `https`) or the job fails with `DOWNLOAD_BLOCKED` (a name that resolves to a private address); nothing is downloaded. An operator can allow an address through `compose.override.yml` at their own risk; off-deploy offers no setting for it.
- EC-4: The client does not trust the internal CA → its TLS connection fails before any request; `up` already points to `off-deploy ca`.
- EC-5: The token server's key is rotated while the stack runs → the OFE fetches the new keys through the proxy as in domain mode, without a restart.
- EC-6: The token server is down → tokens issued before keep working while the OFE holds a cached copy of the keys; afterwards `status` shows `gateway-jwks` down and the OFE `degraded`, as in domain mode.

## Load and limits
- **Expected load:** as in PROJ-7: one job at a time in the runner. Local mode is for one person or a small team trying OFF out.
- **Limits:** no new memory limits and no change of the 7 GB total (PROJ-7, AC-24). The job of the stack test succeeds within 2 minutes (AC-6) and its report is in the OFC within 1 minute after that (AC-7), with a CSV file of at most 1 MB.

## Technical Constraints
- The OFE is configured only through its documented settings, as in PROJ-7: no JVM trust store options.
- If the stack test serves its CSV file from a private address, the OFE's download settings for that come from the test's own `compose.override.yml`, never from the bundle (AC-3).

## Open Questions
- [ ] _none_

## Product Decisions
- **Job data in local mode comes from public HTTPS URLs only** (2026-12-27): the quick start needs only a public sample, the OFE's download block stays as it is, and a data folder can be built and tested on its own (roadmap, PROJ-17).
  - Rejected: a local data folder served to the OFE in this feature, because it adds about 6 criteria, a host name and questions of who can read the files; settings for the OFE's download allowlist and CA file, because a careless entry lets anyone who may submit jobs reach internal addresses.
- **The stack test follows a job up to the OFC** (2026-12-27): token, download, check in the runner, signature and publication are everything this feature makes possible for the first time in local mode.
  - Rejected: also evaluating with the OVA, because PROJ-12 tests it with a check pack and the whole quick start; stopping when the job is accepted, because a failure in download, runner, signing or publishing would show only in PROJ-12.
- **Engine 0.4.0 in both modes** (2026-12-27): one bundle has one OFE version; the CA file is set only in local mode.
- **`up` says that local reports are for trying out** (2026-12-27): the briefing asks for it, and now that local mode issues real reports it matters. It replaces PROJ-7's note that the job API is not available (PROJ-7, AC-1, AC-5 and AC-18 are superseded for local mode).

## Accepted cost drivers
- AC-5 to AC-7 "a real job in the stack test, up to the report in the OFC" (notable): kept, because it is the first end-to-end proof of the path from token to published report; the cheaper variant, stopping at the accepted job, was rejected (2026-12-27).
