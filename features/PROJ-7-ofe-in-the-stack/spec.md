# PROJ-7: OFE and Runner in the Stack: Issuer Key, Token Wiring and Publishing to the OFC

**Status:** Planned
**Created:** 2026-12-12

## Dependencies
- PROJ-6 (Compose stack): proxy with network aliases, the internal CA's root in `caddy-ca`, `up`/`down`/`status`, the settings registry entries and the metrics profile — merged
- PROJ-4 (Token server): accounts, `POST /token`, the OFE audience `OFF_DEPLOY_AUDIENCE_OFE` — merged
- PROJ-5 (Deployment folder): the registry of settings and secrets, `setup`, `check`, the host names (`OFE_HOST`), the host check of `kernel.yama.ptrace_scope` — merged
- The released OFE image 0.3.0 (`ghcr.io/open-fitness-framework/off-engine`, pinned by tag and digest): `ofe serve`, `ofe runner`, the gateway settings, publishing to the OFC (`OFE_OFC_*`) and `OFE_EVIDENCE_BASE_URL`, as in its `docs/operations.md`

## User Stories
- As an operator I want `off-deploy up` to bring up the OFE and its check runner with the rest of the stack so that the stack can issue signed reports without wiring anything by hand.
- As a self-hosting issuer I want the OFE's issuer identity and signing key created once and protected from being changed or lost by accident so that every report I issue stays verifiable.
- As an issuer I want every report the OFE issues, and the OFE's own artifacts, published to the stack's OFC with evidence links pointing at the OFC so that reports are findable and their evidence stays retrievable.
- As an operator I want the OFE's publishing token kept fresh automatically so that publishing never stops because a token expired.
- As a requester's CI pipeline I want to submit jobs at `https://<OFE host>/` with a token from the stack's token server (domain mode).
- As an operator I want `status` to show the OFE's components too so that I see a disconnected runner or a failing publication in the same place as everything else.

## Out of Scope
- Submitting jobs in local mode: the OFE cannot trust Caddy's internal CA for the token server's JWKS until off-engine has a CA-file setting for the gateway JWKS (PROJ-8)
- Check packs: plug-in JARs, external checks, artifact directories, fitness profiles, the plug-in allowlist and the check configuration (PROJ-9)
- Backing up the OFE's data volume, key history and signing key (PROJ-10)
- A command to rotate the OFE's signing key; the operator guide shows `ofe keys rotate` through `docker compose` until then (roadmap, after PROJ-10)
- Rotating the client secret of the reserved account `ofe`
- Publishing to another catalogue than the stack's own OFC, e.g. the public OFF catalogue (operator guide later)
- Settings for the OFE's job limits, download controls and retry window; the OFE's defaults apply
- A stack test of a job submitted in domain mode (CI cannot obtain public certificates); domain mode is checked in the generated configuration

## Acceptance Criteria

**Bring the stack up**
- [ ] AC-1: Given a folder made by `setup` in local mode, when `off-deploy up` runs, then besides PROJ-6's services it starts `ofe`, `runner` and `token-refresh`, waits until the OFE's `/readyz` answers 200 (the runner is connected and matches), prints the OFE's public URL with the note `job API not available in local mode yet: the OFE cannot verify the token server's keys`, and exits 0.
- [ ] AC-2: Given the stack from AC-1, then through the proxy over HTTPS `https://ofe.localhost/.well-known/jwks.json` serves the OFE's issuer JWKS holding the public key of `secrets/ofe-signing-key`, `https://ofe.localhost/openapi.json` and `/livez` answer 200, and `/health` answers 404.
- [ ] AC-3: Given `MODE=domain` and `DOMAIN=example.org`, when the bundle's configuration is generated, then Caddy requests a public certificate for `ofe.example.org` (or `OFE_HOST`) in addition to PROJ-6's names, and the OFE's host name is a network alias of the proxy.

**Wiring of the OFE**
- [ ] AC-4: Given a running stack, then the OFE runs with `OFE_ISSUER` and `OFE_PUBLIC_BASE_URL` equal to the OFE's public URL `https://<OFE host>/` (with the port when `HTTPS_PORT` is not 443), a report id base under that URL, `OFE_GATEWAY_ISSUER` equal to the token server's issuer, `OFE_GATEWAY_AUDIENCE` equal to `OFF_DEPLOY_AUDIENCE_OFE`, `OFE_GATEWAY_JWKS_URL` equal to the token server's JWKS URL through the proxy (`https://<auth host>/.well-known/jwks.json`), `OFE_OFC_BASE_URL` equal to the OFC's public URL, and `OFE_EVIDENCE_BASE_URL` equal to `<OFC public URL>artifacts/sha256/`; in local mode `OFE_OFC_CA_FILE` names the internal CA's root from `caddy-ca`, in domain mode it is not set.
- [ ] AC-5: Given a running stack in local mode, when a client with `ofe:submit` gets a token from `https://auth.localhost/token` and submits a job to the OFE, then the answer is the OFE's own `503` with `GATEWAY_JWKS_UNAVAILABLE`, passed through unchanged by the proxy.

**Runner**
- [ ] AC-6: Given a running stack, then the `runner` service runs `ofe runner` from the same image digest as `ofe`, as user `10002:10001`, with no network, a read-only root file system, all capabilities dropped, `no-new-privileges`, no secrets, no `OFE_…` setting other than the permitted check settings, and the job volume shared read-write with `ofe`; `docker inspect` of both containers shows exactly this.
- [ ] AC-7: Given a running stack, when the configuration of `ofe` or `runner` changes and `up` runs, then both are recreated together, and the OFE's `/readyz` answers 200 again before `up` exits.

**Issuer key and identity**
- [ ] AC-8: Given PROJ-5's registry, then `secrets/ofe-signing-key` (a private P-256 JWK for the OFE's issuer, mode `0600`, owner `10001:10001`) and `secrets/ofe-health-token` are registered and generated by `setup`, and the key history lives in the volume `ofe-keys`; running `setup` again leaves the key byte-identical.
- [ ] AC-9: Given a folder in which `up` has not yet started the OFE, when `up` starts it for the first time, then `up` writes a record of the issuer and the signing key's `kid` into the deployment folder (outside `secrets/`, so it is kept with the folder's other committed files), and a later `up` leaves it unchanged.
- [ ] AC-10: Given that record and `secrets/ofe-signing-key` missing, when `setup` or `up` runs, then it exits 2 with `ERROR ISSUER_KEY_MISSING`, says to restore `secrets/` from a backup because a new key would leave earlier reports unverifiable, and generates no key; given a key whose `kid` differs from the record, `check` and `up` exit 2 with `ERROR ISSUER_KEY_CHANGED`; given no record, `setup` generates a missing key.
- [ ] AC-11: Given that record, when `DOMAIN`, `OFE_HOST`, `MODE` or `HTTPS_PORT` change so that the derived issuer differs from it, then `check` and `up` exit 2 with `ERROR ISSUER_CHANGED` naming the recorded issuer and the new one, say that the record may be deleted only if no report was issued under the recorded issuer, and `up` starts nothing.

**Publishing to the OFC and its token**
- [ ] AC-12: Given PROJ-5's registry, then `setup` adds the reserved account `ofe` (role `ofc:publish`, org `STACK_ORG`) to `accounts.yaml` and generates its client secret `secrets/ofe-client-secret` (mode `0600`, owner `10001:10001`) with its hash in `secrets/client-secrets`, in a new folder and in an existing one.
- [ ] AC-13: Given a running stack, then `token-refresh` has written an `ofc:publish` token for the OFC, obtained from the token server's `POST /token` with the client `ofe`, to the OFE's `OFE_OFC_TOKEN_FILE` through a temporary file and rename (mode `0600`, owner `10001:10001`); no other service mounts the file, and no token or secret appears in any log.
- [ ] AC-14: Given `token-refresh` with a test clock, when 5 minutes have passed since it wrote the last token, then it gets a new token and replaces the file with it.
- [ ] AC-15: Given a running stack, then the OFE's `/health` reports the component `ofc` up, its artifact set `published`, and the OFC lists the OFE's definitions (`GET v1/artifacts?id=` with the ids the OFE ships), and `GET v1/publisher` with the token in the OFE's token file answers `publisher: true` and `sub` equal to `STACK_ORG`.
- [ ] AC-16: Given `token-refresh` with a test clock and a token server that cannot be reached, then it keeps the last token file, logs one line per failed attempt without the secret, retries every 30 s, and writes a new token at the first attempt after the token server is reachable again.
- [ ] AC-17: Given the reserved account, when `off-deploy client remove ofe`, `client secret ofe` or `client add ofe` runs, then it exits 2 with `ERROR CLIENT_RESERVED`; given `accounts.yaml` changes the account `ofe` (other roles, another org, `removed: true`), then `check` exits 2 naming it.

**Status, settings and metrics**
- [ ] AC-18: Given a running stack, when `off-deploy status` runs, then it also prints one line per component of the OFE's `/health` (`signing-key`, `storage`, `runner`, `gateway-jwks`, `ofc`), read with `secrets/ofe-health-token`; in local mode `gateway-jwks` is down, the OFE is `degraded` and the exit code is 0 when everything else is up.
- [ ] AC-19: Given PROJ-5's registry, then `OFE_MEMORY` (1G), `RUNNER_MEMORY` (2.5G) and `RUNNER_CPUS` (2) are registered with these defaults and added to existing folders by `setup`; the runner process runs with a 512 MiB heap and each check worker with 768 MiB (`OFE_CHECK_WORKER_MAX_HEAP`), and the `ofe` service's heap is set explicitly within `OFE_MEMORY`.
- [ ] AC-20: Given `RUNNER_MEMORY` below 2498 MiB (the OFE's sizing rule for the runner with the built-in checks and one plug-in: 512 + 150 + 2 × (768 + 150) MiB), when `check` or `up` runs, then it exits 2 naming the setting and the minimum.
- [ ] AC-21: Given `METRICS=on`, then the OFE's metrics are served on port 9464 on the network `<STACK_NAME>-metrics` like the other services'; the runner never joins it, and with `METRICS=off` the OFE's metrics port is closed.

**Nothing private exposed**
- [ ] AC-22: Given a running stack, then the host still publishes only `HTTP_PORT` and `HTTPS_PORT`; the OFE's own port, its metrics port and the runner are not reachable from the host, and the OFE's `/health` and `/metrics` answer 404 through the proxy.

**Load**
- [ ] AC-23: Given the pinned images are already on the host, when `up` runs on a fresh folder in the CI test environment, then every service, the OFE with a connected runner included, is ready within 5 minutes (measured from the start of `up` to its exit).
- [ ] AC-24: Given the bundle's default settings, then the sum of the memory limits of all long-running services is at most 7 GB, so the stack fits the 8 GB minimum host (checked on the generated configuration).

## Edge Cases
- EC-1: `accounts.yaml` already has an operator's account with the id `ofe` (e.g. made before PROJ-7) → `setup` and `check` exit 2 naming it; the operator renames it by hand (removing it would retire the id).
- EC-2: `secrets/ofe-client-secret` is deleted → `setup` generates a new one and replaces its hash; `token-refresh` uses it after the next `up`.
- EC-3: `token rotate --emergency` invalidates the OFE's token → the OFE's `ofc` component shows `token_rejected` until the next refresh, within 5 minutes; publications are retried by the OFE.
- EC-4: The runner is killed (e.g. by its memory limit) → Docker restarts it; the OFE reconnects; the running job fails with `RUNNER_FAILED` as the OFE defines; `status` shows `runner` down meanwhile.
- EC-5: `kernel.yama.ptrace_scope` is 0 on the host → PROJ-5's host check warns; the runner logs `runner.isolation_degraded` and runs.
- EC-6: `MODE` changes from local to domain after a local trial → AC-11 refuses; if no report worth keeping was issued, the operator deletes the issuer record and runs `up` again; the operator guide says that local mode is for trying out and its reports carry a `localhost` issuer.
- EC-9: The folder is restored or copied without its issuer record → nothing is protected until the next `up` writes it again from the current key and issuer.
- EC-7: `down` and `up`, or a restart of `ofe` → queued and running jobs are lost, as the OFE documents; reports, evidence and pending publications stay in the data volume.
- EC-8: `OFE_HOST` overrides the OFE's name (e.g. `issuer.example.net`) → the proxy alias, the certificate, the issuer and the audience all use it.

## Load and limits
- **Expected load:** one OFE and one runner per stack; one job at a time in the runner (the OFE's design); jobs of a few CI pipelines; snapshots up to about 5 GB, which need about 12 GB of free disk on the job volume (the operator guide says so).
- **Limits:** memory limits as in AC-19 (OFE 1 GB, runner 2.5 GB, the whole stack at most 7 GB, AC-24); `up` ready within 5 minutes with images present (AC-23); token refresh every 5 minutes (AC-14, with a test clock).

## Technical Constraints
- None beyond `docs/stack.md` and the OFE's `docs/operations.md` (the runner's hardening, the sizing rule, secrets as files with mode `0600` and owner `10001`, `OFE_OFC_TOKEN_FILE` read before every publication). The OFE is configured only through its documented settings: no `JAVA_TOOL_OPTIONS` trust stores or other workarounds for the missing gateway CA setting.

## Open Questions
- [ ] _none_

## Product Decisions
- **PROJ-7 now, job submission in local mode with PROJ-8** (2026-12-12): the OFE checks the gateway JWKS only over HTTPS and has no CA-file setting for it, so in local mode its job API answers 503. Domain mode works with OFE 0.3.0. PROJ-8 adds the CA file and the stack test of a job once off-engine has the setting (issue to be filed in off-engine).
  - Rejected: folding PROJ-8 into PROJ-7 and waiting for an off-engine release, because everything else of PROJ-7 can be built and tested now.
- **The issuer is derived from the OFE's host name** (2026-12-12): `OFE_ISSUER` = `OFE_PUBLIC_BASE_URL` = `https://<OFE_HOST>/`; operators choose another identity through `OFE_HOST`. Once the OFE has started, a changed issuer is refused (AC-11).
  - Rejected: a separate issuer setting, because two names for one identity can drift apart.
- **The OFE's key is generated once and never replaced silently** (2026-12-12): `setup` creates it; a missing or different key is refused once the OFE has started (AC-10); rotation comes after backups (PROJ-10).
  - Rejected: a rotation command now, because rotation without a backed-up key history can lose verifiability.
- **`token-refresh` uses the client-credentials endpoint with a reserved account `ofe`** (2026-12-12): the service holds one client secret that can get only OFC publish tokens; the signing keys stay with the token server.
  - Rejected: minting with the signing keys in the refresh service (a second container holding the keys); the token server writing the file (makes it stateful).
- **Runner sizes as settings** (2026-12-12): `OFE_MEMORY`, `RUNNER_MEMORY`, `RUNNER_CPUS`, sized for the built-in checks plus one plug-in; `check` enforces the OFE's sizing rule. PROJ-9 can tighten it to the installed packs.
  - Rejected: the OFE's defaults (1 GiB workers, 75 % heap), because they do not fit the runner's 2.5 GB.
- **Local mode starts the OFE, degraded** (2026-12-12): its JWKS, OpenAPI and publishing work and are tested; `status` shows `gateway-jwks` down; job requests get the OFE's own 503.
  - Rejected: not starting the OFE in local mode, because nothing of PROJ-7 would be tested in CI.
- **Publishing is always on, evidence links point at the OFC** (2026-12-12): the stack's own OFC through its public URL; the OFE's 24 h retry window; no setting for another catalogue.
- **The issuer and key are recorded in the folder at the first `up`** (2026-12-12, cost-driver review): AC-9 to AC-11 compare against that record.
  - Rejected: reading the issuer from the reports in the OFE's data volume, because it couples off-deploy to the OFE's storage layout and needs a container with access to the volume; the record does not protect a folder copied without it until its next `up` (EC-9).
- **The 5-minute refresh is proven with a test clock** (2026-12-12, cost-driver review): AC-14 and AC-16 in unit tests; the stack test checks that a valid token is there and that publishing works (AC-13, AC-15).
  - Rejected: measuring the refresh over 6 minutes in the stack test, because it adds about 6 minutes to every pull request.
- **AC-15 checks the publisher, not the owner** (2026-12-12, pre-check before handover): the OFC 0.1.1 shows a publisher's `sub` only to the caller of `GET /v1/publisher`, never in the public lookup; since the first publisher of an id owns it, the definitions being there plus the OFE publishing as `STACK_ORG` proves the ownership.
  - Rejected: checking the owner in the public lookup, which the OFC does not show.

## Accepted cost drivers
- AC-15 "the OFE publishes its artifact set to the OFC, checked in the stack test" (notable): kept, because it is the only end-to-end proof that the token refresh, the token server and the OFC fit together (2026-12-12).
- AC-6/AC-7 "runner hardening checked; `ofe` and `runner` recreated together" (notable): kept, because the OFE documents that both must be updated together, so off-deploy does it (2026-12-12).
