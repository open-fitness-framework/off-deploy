# Architecture: off-deploy

**As of:** `/init` (project setup), 2026-12-11. No code yet; every entry is planned. The first run of `/document-architecture` after code exists checks this document against the code.

This document describes the system as it is on the default branch, not plans. It stays at about 300 lines; a topic that needs more room gets its own file under `docs/` and a link. Decisions that bind later features are in [decisions/](decisions/); decisions of a single feature are in its `design.md`. Maintained with `/document-architecture`: running it again checks this document against the code.

## 1. Context

off-deploy runs the OFF reference implementation (OFE, OFC, OVA) as one Docker Compose stack on one host. It delivers one image that holds the Compose bundle, an operator CLI and a minimal token server. Operators run stacks from deployment folders of their own that name an off-deploy release; machines and people use the stack's services through its proxy.

```mermaid
flowchart LR
  operator["Operator"] -->|"off-deploy CLI"| folder["Deployment folder"]
  folder -->|"names release"| image["off-deploy image (this repo)"]
  image -->|"docker compose"| stack["Stack: Caddy, OFE + runner, OFC, OVA, PostgreSQL, token server, backup"]
  clients["CI pipelines, agents"] -->|"client credentials, HTTPS"| stack
  stack -->|"pulls"| images["OFE, OFC, OVA images (GHCR)"]
  image -->|"check packs"| releases["Check pack releases (GitHub)"]
  stack -->|"restic"| target["Backup target"]
```

| Neighbour | Relation | Repo / link |
|---|---|---|
| off-engine (OFE) | runs its image as `ofe` and `runner`; configured through its documented settings; trusts the token server's JWKS | open-fitness-framework/off-engine |
| off-catalogue (OFC) | runs its image; the OFE publishes to it; check packs publish their definitions to it | open-fitness-framework/off-catalogue |
| off-evaluator (OVA) | runs its image; gets check-pack definitions in `OVA_DEFINITIONS_DIR` | open-fitness-framework/off-evaluator |
| off-core | library: strict JSON, JCS, ES256 signing for tokens | open-fitness-framework/off-core |
| off-checks-inspire-tn and other check packs | released plug-ins the CLI installs into OFE, OFC and OVA | open-fitness-framework/off-checks-inspire-tn |
| Operators' deployment folders | deploy off-deploy; one folder (usually a repository) per stack | – |

## 2. Building blocks

```mermaid
flowchart TD
  cli["off-deploy-cli"] --> token["off-deploy-token"]
  cli --> bundle["Compose bundle"]
  e2e["off-deploy-e2e (tests)"] -.-> cli
  wrapper["scripts/off-deploy (planned)"] -.->|"docker run"| cli
```

An arrow means "may depend on". A dependency that is not drawn is not allowed. All Java modules also use off-core.

| Building block | Path | Responsible for | Public part | May depend on |
|---|---|---|---|---|
| Token server | `off-deploy-token/` | accounts, client secrets, minting, keys and rotation, JWKS, client-credentials endpoint, health, metrics. Built so far: the signing-key file (read, rotate), the frame check of `accounts.yaml`, `/livez`, `/readyz`, `/health` with the components `signing-key`, `accounts`, `jwks-published`, JWKS | HTTP API; `token` commands through the CLI | off-core |
| CLI | `off-deploy-cli/` | operator commands, deployment folder, settings, check packs, backup and restore, upgrade; drives `docker compose`. Built so far: `token serve`, `token rotate`; the runnable JAR of the image | `off-deploy` commands | Token server, bundle |
| Compose bundle | `off-deploy-cli/src/main/resources/bundle/` | Compose files, Caddyfile, settings template, pinned service images. Built so far: `compose.yml` with the token server and its `/livez` healthcheck | the settings and override points | – |
| Host wrapper (planned) | `scripts/off-deploy` | starts the pinned image with the Docker socket and the deployment folder | the `off-deploy` command on the host | – |
| E2E tests | `off-deploy-e2e/` | tests against `BASE_URL` (run only when it is set; in CI against the built image) and, later, the stack end-to-end test | – | CLI (build order only) |

**Rules:**
- The token server knows no picocli and no Docker; the CLI only translates commands into calls of the token logic and of `docker compose`.
- Commands write only into the deployment folder, never into the release.
- The services are configured only through their documented settings.

## 3. Key flows

**CI on a pull request** (PROJ-2): `.github/workflows/delivery.yml` calls factory-pipelines, which runs the checks from `.factory/setup.json`, builds the image from `Dockerfile`, scans it, starts `deploy/compose.test.yml` (the one-shot `keygen` runs `off-deploy token rotate --yes` into a throw-away volume, then `token-server` starts with `token serve` and the test health token, and `token-server-broken` on port 8081 with an `accounts.yaml` that does not parse), waits for `/livez` and `/readyz`, and runs the `e2e` command against `BASE_URL` (the broken instance shows a failed critical component, PROJ-3). A push to `main` builds the image and deploys nothing.

Planned: setup of a deployment folder, start of the stack, a machine client getting a token and submitting an OFE job, check-pack install, backup and restore, upgrade.

## 4. Data and state

| What | Where | Owner (writes) | Read by |
|---|---|---|---|
| Settings, release reference (planned) | deployment folder `.env` | operator, CLI (`setup`, `upgrade`) | CLI, bundle |
| Accounts | deployment folder `accounts.yaml` (or `OFF_DEPLOY_ACCOUNTS_FILE`); so far only the frame `accounts:` (a list) is checked | operator, CLI (`client add/remove`, planned) | token server (`/readyz`, `/health`) |
| Check-pack list (planned) | deployment folder `packs.yaml` | CLI (`pack install/remove`) | CLI |
| Token signing keys | deployment folder `secrets/token-keys` (or `OFF_DEPLOY_TOKEN_KEYS_FILE`), format in [decisions/PROJ-2-token-key-file-format.md](decisions/PROJ-2-token-key-file-format.md) | CLI (`token rotate`; `setup` planned) | token server (`/readyz`, `/health`, JWKS) |
| Health token | the file named by `HEALTH_TOKEN_FILE`, read once at start; in CI the test value `deploy/test/health-token` | operator (`setup` planned) | token server (`/health`) |
| Client-secret hashes (planned) | deployment folder `secrets/` | CLI (`setup`, `client add`) | token server |
| Secrets of the services (planned) | deployment folder `secrets/` | CLI (`setup`) | OFE, OFC, OVA |
| JWKS (planned) | deployment folder, served by Caddy | CLI (`token jwks`, `token rotate`) | services, clients |
| The services' data (planned) | Docker volumes and PostgreSQL of the stack | the services | the services, backup service |

Backup and restore: see [operations.md](operations.md).

## 5. Interfaces

### Provided

| Interface | Kind | For whom | Defined in |
|---|---|---|---|
| Token endpoint `POST /token` (planned) | HTTP API, OAuth 2.0 client credentials | machine clients | `docs/design-system.md` |
| JWKS `/.well-known/jwks.json` | HTTP, public; read from the key file on each request | OFE, OFC, OVA | `docs/design-system.md` |
| `/livez`, `/readyz` | health without details; `/readyz` checks the critical components `signing-key` and `accounts` | operators' deployments, Compose healthchecks (`/livez`), CI test environment | `docs/operations.md` |
| `/health` | health per component, only with the token from `HEALTH_TOKEN_FILE`; format as the OFF services ([decision](decisions/PROJ-3-health-response-as-the-off-services.md)) | operators, `off-deploy status` (planned) | `docs/operations.md` |
| `/metrics` (planned) | metrics | operators' deployments | `docs/operations.md` |
| `off-deploy` commands (`token serve`, `token rotate`; the rest planned) | CLI | operators | `docs/design-system.md` |
| Deployment folder format (planned) | file format, compatible within a major version | operators | `docs/design-system.md` |
| The `off-deploy` image | OCI image, the release: runnable JAR, Docker CLI and Compose plugin; user 10001; default command `token serve` | operators | `Dockerfile`, `docs/operations.md` |

### Consumed

| Interface | Kind | Used by | What for |
|---|---|---|---|
| off-core | library (Maven Central, released versions only) | token server | strict JSON, JCS, ES256 signing |
| OFE, OFC, OVA images and their settings | OCI images on GHCR | bundle | the stack |
| The services' token contract | JWT/JWKS rules in their `docs/operations.md` | token server | what tokens must contain |
| OFC write API | HTTPS | CLI (`pack install`) | publishing check-pack definitions |
| GitHub Releases of check packs | HTTPS | CLI | downloading and verifying packs |
| The token server's own JWKS through the proxy (`OFF_DEPLOY_PUBLIC_JWKS_URL`) | HTTPS, no redirects | token server (`jwks-published`) | checking that the published keys are the server's own |
| Docker Engine with Compose | Docker socket | CLI | running the stack |
| Caddy, PostgreSQL, restic | images and programs | bundle | proxy and TLS, databases, backups |

## 6. Cross-cutting

- **Errors:** CLI messages with a code and what to do, fixed exit codes; token endpoint errors in RFC 6749 format, other HTTP errors as RFC 9457 problem details (`docs/design-system.md`).
- **Logging:** planned: JSON lines with named events; no tokens, secrets or key material. Today plain Logback lines on stderr (see Known debt).
- **Security:** ES256 tokens with one audience per service; client secrets stored only as hashes; all secrets as files with the modes each service requires; nothing private published by the proxy.
- **Configuration:** the deployment folder's `.env` for the stack; `OFF_DEPLOY_…` variables and `…_FILE` secrets for the token server (`HEALTH_TOKEN_FILE`, never a `HEALTH_TOKEN` variable).
- **Health:** one check engine behind `/readyz` and `/health` in the token server: components in parallel, 3 s each, results reused for 2 s; fixed error texts, never paths, URLs or secrets in responses.
- **Testing:** JUnit 5 + AssertJ; E2E against `BASE_URL` in CI; the stack end-to-end test in CI with a Docker daemon (`docs/stack.md`).

## 7. Deployment

See [operations.md](operations.md). CI: `.github/workflows/delivery.yml` (factory-pipelines) on every pull request and push to `main`; the image from `Dockerfile` (multi-stage: Maven in Temurin 21 JDK, runtime Temurin 21 JRE, both pinned by digest); the test environment `deploy/compose.test.yml`. The token server's Compose healthcheck (test environment and bundle) requests `/livez` through bash's `/dev/tcp`, because the image has no curl.

## 8. Decisions

The decisions of `/init` are in [stack.md](stack.md) and [operations.md](operations.md).

- [PROJ-3-health-response-as-the-off-services.md](decisions/PROJ-3-health-response-as-the-off-services.md): `/health` of the token server answers `up` / `degraded` / `down` with `checks` keyed by component (`up`/`down`, `critical`, `latencyMs` or a fixed `error`), as OFE, OFC and OVA do. In force.
- [PROJ-2-token-key-file-format.md](decisions/PROJ-2-token-key-file-format.md): the signing keys are one JSON file of private P-256 JWKs, current key first, at most two, `kid` = RFC 7638 thumbprint, written only by `token rotate`. In force.

## 9. Known debt

- Log lines are plain Logback text on stderr, not yet the JSON lines with named events from `docs/stack.md` (PROJ-2; to be done with the token endpoint, PROJ-4).
