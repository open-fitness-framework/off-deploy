# PROJ-6: Compose Stack: Proxy, Catalogue, Evaluator and Database

**Status:** Planned
**Created:** 2026-12-11

## Dependencies
- PROJ-5 (Deployment folder): settings and secrets registry, `setup`, `check`, host names, wrapper — merged
- PROJ-4 (Token server): `POST /token`, `iss`/`aud` settings and clients, needed to publish and evaluate through the stack (#14)
- PROJ-3 (Health check): the token server's `/health`, used by `status` — merged

## User Stories
- As an operator I want `off-deploy up` to bring up a working catalogue and evaluator behind HTTPS with one command so that I can publish profiles and definitions and evaluate without wiring anything by hand.
- As an operator trying OFF on my laptop I want local mode to work without a domain so that I can test everything before I buy a domain.
- As an operator I want my artifacts stored on disk by default, or in an S3-compatible bucket when I need it, so that storage fits my host.
- As an operator I want to put secrets I own (an S3 key) into the deployment from my secrets store without them ending up in my shell history.
- As an operator I want `status` to show every component of every service in one place so that I know what is wrong when something fails.
- As a publisher or agent I want to reach the OFC, the OVA and the token endpoint at stable HTTPS addresses so that my tooling works the same on every stack.

## Out of Scope
- The OFE and its runner, TLS between containers and the OFE's token file (PROJ-7)
- The OFE trusting Caddy's internal CA in local mode (PROJ-8, needs the off-engine change)
- Check packs (PROJ-9), backups and restore (PROJ-10), upgrades (PROJ-11)
- Running behind an existing reverse proxy on the host ("external proxy" mode)
- A native secrets-store integration such as Infisical (PROJ-14, roadmap); secrets are piped in through stdin here
- An option of `down` that deletes data; operators use Docker directly for that
- The OFC's deletion credential and `ofc artifact delete`
- Moving existing blobs between the file store and S3

## Acceptance Criteria

**Bring the stack up**
- [ ] AC-1: Given a folder made by `setup` in local mode, when `off-deploy up` runs, then it runs `check`, pulls the pinned images, runs `ofc migrate` and `ova migrate` once, starts the proxy, PostgreSQL, the OFC, the OVA and the token server, waits until every `/readyz` answers 200, prints the public URLs, and exits 0.
- [ ] AC-2: Given the stack from AC-1, then over HTTPS on `HTTPS_PORT` the OFC's pages load at `https://ofc.localhost/`, the OVA answers `/livez` at `https://ova.localhost/livez`, and `https://auth.localhost/.well-known/jwks.json` serves the token server's JWKS; the certificates come from Caddy's internal CA.
- [ ] AC-3: Given local mode, when `off-deploy ca` runs, then it prints the internal CA's root certificate as PEM so that the operator can trust it in a browser; in domain mode it exits 2 and says that domain mode uses public certificates.
- [ ] AC-4: Given `MODE=domain` and `DOMAIN=example.org`, when the bundle's configuration is generated, then Caddy requests automatic public certificates for exactly `ofc.example.org`, `ova.example.org` and `auth.example.org` (and their overrides), and `HTTP_PORT` redirects to HTTPS. (CI checks the generated configuration; it cannot obtain public certificates.)
- [ ] AC-5: Given a running stack, when `up` runs again, then nothing is restarted that has not changed and the exit code is 0.
- [ ] AC-6: Given a migration fails, when `up` runs, then no service of the stack is started with the old schema, `up` exits 1 naming the migration's service and printing its last log lines.
- [ ] AC-7: Given a service is not ready within `--timeout` (default 5 minutes), then `up` exits 1 naming every service that is not ready.

**Wiring of the services**
- [ ] AC-8: Given a running stack, then the OFC and the OVA accept tokens from the stack's token server: a client with `ofc:publish` gets a token at `https://auth.<host>/token` and publishes a definition through `https://ofc.<host>/v1/definitions` (201), and a client with `ova:evaluate` calls the OVA through `https://ova.<host>/` without `401`; a token for the OVA is refused by the OFC (`401`).
- [ ] AC-9: Given a running stack, then the OFC's public base URL, the OVA's evaluator id and the token server's issuer and audiences are the public `https` URLs of their host names (with the port when `HTTPS_PORT` is not 443), and the OVA reaches the OFC and both reach the token server's JWKS over the stack's private network without leaving the host.
- [ ] AC-10: Given a running stack, then the token server's `/health` reports `jwks-published` up in local mode, i.e. the JWKS served through the proxy equals its own.

**Nothing private exposed; proxy behaviour**
- [ ] AC-11: Given a running stack, then the host publishes only `HTTP_PORT` and `HTTPS_PORT`; PostgreSQL, the services' own ports and the metrics ports are not reachable from the host, and `/health` of every service answers 404 through the proxy.
- [ ] AC-12: Given an upload of 64 MiB to the OFC through the proxy, then it reaches the OFC unchanged (the stored digest equals the uploaded file's); request bodies are never re-encoded.
- [ ] AC-13: Given a request with a client-supplied `X-Forwarded-For`, then the service receives only the address the proxy saw; given an `X-Request-Id` of 1 to 128 characters of `[A-Za-z0-9._-]`, then the service and the response carry the same value, otherwise the proxy generates one.

**Database**
- [ ] AC-14: Given a running stack, then one PostgreSQL instance holds the databases `ofc` and `ova`, each with its own role and password; the `ofc` role cannot connect to `ova` and the other way round; the superuser password is a third secret; all three are registered with PROJ-5's registry and generated by `setup`.

**Artifact storage**
- [ ] AC-15: Given the default `OFC_BLOB_STORE=file`, when an artifact is published and the stack is taken `down` and `up` again, then the artifact is still served byte-identical.
- [ ] AC-16: Given `OFC_BLOB_STORE=s3` with `S3_ENDPOINT`, `S3_REGION`, `S3_BUCKET`, `S3_ACCESS_KEY_ID` and `S3_PATH_STYLE`, and the secret `s3-secret-key` set, when an artifact is published, then it is stored in the bucket (CI uses MinIO with object lock) and served byte-identical through the OFC.
- [ ] AC-17: Given `OFC_BLOB_STORE=s3` and a missing S3 setting or a missing `s3-secret-key`, when `check` or `up` runs, then it exits 2 naming what is missing and, for the secret, the exact `off-deploy secret set s3-secret-key` command.

**Operator-provided secrets**
- [ ] AC-18: Given a secret the registry marks as provided by the operator, when its value is piped into `off-deploy secret set <name>` (e.g. `infisical secrets get S3_SECRET_KEY --plain | off-deploy secret set s3-secret-key`), then it is written to `secrets/` with mode `0600` and owner `10001:10001` through a temporary file and rename, nothing of the value is printed or logged, and the exit code is 0.
- [ ] AC-19: Given `secret set` with an empty input, a value passed as an argument, an unknown name or the name of a secret `setup` generates, then it exits 2 with the reason and changes nothing.

**Commands**
- [ ] AC-20: Given a running stack, when `off-deploy down` runs, then every container of the stack is stopped and removed, every volume and the deployment folder stay, and a following `up` serves the same data.
- [ ] AC-21: Given a running stack, when `off-deploy logs [service] [--follow] [--tail N]` runs, then it shows the JSON log lines of that service (or all) as Docker has them.
- [ ] AC-22: Given a running stack, when `off-deploy status` runs, then it prints one line per component of every service's `/health` (OFC, OVA, token server), using the health tokens from `secrets/`, and exits 0 when all are up or degraded, 1 when a critical component is down, and 4 when a service cannot be reached; `--json` gives one JSON document.

**Settings, defaults and metrics**
- [ ] AC-23: Given PROJ-5's registry, then `HTTP_PORT`, `HTTPS_PORT`, `OPERATOR_NAME`, `OPERATOR_URL`, `LEGAL_NOTICE_URL`, `PRIVACY_URL`, `CONTACT_EMAIL`, `OFC_BLOB_STORE`, the S3 settings, `METRICS` and a memory limit per service are registered with defaults (ports 80 and 443; memory: proxy 128 MB, OFC 512 MB, OVA 1 GB, PostgreSQL 1 GB, token server 256 MB), and `setup` adds them to existing folders.
- [ ] AC-24: Given `MODE=domain` and `HTTP_PORT` or `HTTPS_PORT` other than 80 and 443, then `check` exits 2 because automatic certificates need them; in local mode any free ports are accepted and the URLs carry the port.
- [ ] AC-25: Given `MODE=domain` and an empty `OPERATOR_NAME`, `LEGAL_NOTICE_URL` or `PRIVACY_URL`, then `check` prints a warning naming them and exits 0; in local mode it does not warn. Set values appear in the OFC's page footer.
- [ ] AC-26: Given `METRICS=on`, when the stack runs, then the OFC's, the OVA's and the token server's metrics are served on an internal Docker network that an operator's Prometheus container can join, and none of them is published on the host; with `METRICS=off` (default) the metrics ports are closed.

**Load**
- [ ] AC-27: Given the pinned images are already on the host, when `up` runs on a fresh folder in the CI test environment, then every service is ready within 5 minutes (measured from the start of `up` to its exit).

## Edge Cases
- EC-1: `HTTP_PORT` or `HTTPS_PORT` is already in use on the host → `up` exits 2 naming the port, before starting anything.
- EC-2: In domain mode the DNS names do not point at the host yet → the stack starts, Caddy keeps retrying the certificates and logs why; `status` shows the services up; the operator guide explains the DNS records.
- EC-3: The S3 bucket has no versioning or object lock → the OFC's `storage` health component reports it as the OFC defines; `up` exits 1 if the OFC is not ready.
- EC-4: `MODE` is changed between `up` runs → Caddy switches between public and internal certificates on the next `up`; the services' public URLs change, which `check` warns about once artifacts exist (the OFC's public base URL ends up in published links).
- EC-5: `up` while another stack with the same `STACK_NAME` runs from another folder → refused by PROJ-5's `STACK_NAME_IN_USE`.
- EC-6: The PostgreSQL volume was created by another major version → `up` exits 1 with PostgreSQL's message; data is never deleted or converted automatically.
- EC-7: `secret set` while the stack runs → the file is replaced atomically; the operator guide says which services need `up` again to read it.
- EC-8: The internal CA's root certificate changes (Caddy data volume lost) → the services that trust it get the new root on the next `up`; browsers need the new certificate from `off-deploy ca`.

## Load and limits
- **Expected load:** one stack per host; a few publishers and agents; artifacts up to 64 MiB per upload; the services' own limits apply (their `docs/operations.md`).
- **Limits:** memory limits per service as in AC-23 (about 3 GB without the OFE); `up` ready within 5 minutes with images present (AC-27).

## Technical Constraints
- Beyond `docs/stack.md` (Caddy, one PostgreSQL instance, services configured only through their documented settings):
- This spec replaces the decision record `PROJ-5-settings-and-secrets-are-registered` with one that adds secrets provided by the operator: they have no generator, `setup` never creates them, and they can be required only when a setting has a certain value (e.g. `s3-secret-key` when `OFC_BLOB_STORE=s3`); `check` then names the `off-deploy secret set` command. The build writes the new record and sets the old one to "replaced by <file>".
- The wrapper passes stdin to the container (`docker run -i`, and `-t` when stdin and stdout are a terminal), so `secret set` can read a pipe and `logs --follow` stops on Ctrl-C. This stays within the record `PROJ-5-wrapper-starts-the-folders-release`: the wrapper still only starts the image.

## Open Questions
- [ ] _none_

## Product Decisions
- **Local mode at the edge comes with PROJ-6** (2026-12-11): CI cannot obtain public certificates, so the stack is tested in local mode on every pull request; PROJ-8 shrinks to the OFE trusting Caddy's internal CA, the only part waiting for off-engine.
  - Rejected: domain mode only with a CI-only test CA, because it is test code no operator uses and local mode would wait for off-engine.
- **Plain HTTP on the stack's private network, TLS only at Caddy** (2026-12-11): the OFC and the OVA allow it for allowlisted internal hosts as built; nothing of that network is published. PROJ-7 adds HTTPS where the OFE demands it.
  - Rejected: all traffic through Caddy over HTTPS, because every service would need the CA file and every call a TLS hop.
- **File store by default, S3 as an option now** (2026-12-11): S3-compatible storage with object lock from day one.
  - Rejected: file store only with S3 later, because operators with object storage should not wait for another feature.
- **Commands** (2026-12-11): `up` waits for readiness and names what is not ready; `down` keeps all data; `logs` passes through; `status` aggregates every service's `/health`.
  - Rejected: `down --delete-data`, because deleting a catalogue must not be one flag away.
- **Operator details warn in domain mode** (2026-12-11): publicly reachable catalogues usually need a legal notice and privacy statement; local mode stays quiet.
  - Rejected: required in domain mode (blocks quick trials on a real domain); no warning (easy to forget).
- **Ports 80/443 by default, settable** (2026-12-11): domain mode needs them for automatic certificates; local mode can use any free port.
  - Rejected: always 80/443, because a laptop with 443 in use could not run the stack.
- **No external-proxy mode in v1** (2026-12-11): the stack needs its own 80/443 in domain mode.
  - Rejected: Caddy behind the operator's proxy now, because of the extra header-trust rules and a second test path.
- **Operator secrets through stdin, native Infisical later** (2026-12-11): `secret set` reads from a pipe, so any store works (Infisical, Vault, 1Password, pass) without a runtime dependency; a native Infisical source becomes PROJ-14 on the roadmap.
  - Rejected: only writing files by hand (needs sudo and is error-prone); only a built-in Infisical source now (vendor tie-in, `up` fails when the store is down, a new credential on the host).

- **Start-up limit at 5 minutes** (2026-12-11): AC-27 uses the same figure as `up`'s default timeout, so busy shared CI runners do not make it flaky.
  - Rejected: 3 minutes (flaky); no limit (a hanging stack would go unnoticed).

## Accepted cost drivers
- AC-16 "S3 storage, tested with MinIO and object lock" (notable): kept, because operators with object storage get it from day one (2026-12-11).
- AC-8 "publish and evaluate through the proxy with real tokens" (notable): kept, because it is the proof that the services accept the token server's tokens (2026-12-11).
- AC-12/AC-13 "uploads unchanged, client headers not trusted" (notable): kept, because the services rely on the proxy for both (2026-12-11).
- AC-26 "metrics profile" (notable): kept, because monitoring needs only one setting and the network name is fixed for the operator guide (2026-12-11).
- AC-27 "ready within 5 minutes" (notable): kept at 5 minutes, see Product Decisions (2026-12-11).
