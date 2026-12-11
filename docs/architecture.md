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
  cli["off-deploy-cli (planned)"] --> token["off-deploy-token (planned)"]
  cli --> bundle["Compose bundle (planned)"]
  e2e["off-deploy-e2e (tests, planned)"] -.-> cli
  wrapper["scripts/off-deploy (planned)"] -.->|"docker run"| cli
```

An arrow means "may depend on". A dependency that is not drawn is not allowed. All Java modules also use off-core.

| Building block | Path | Responsible for | Public part | May depend on |
|---|---|---|---|---|
| Token server (planned) | `off-deploy-token/` | accounts, client secrets, minting, keys and rotation, JWKS, client-credentials endpoint, health, metrics | HTTP API; `token` commands through the CLI | off-core |
| CLI (planned) | `off-deploy-cli/` | operator commands, deployment folder, settings, check packs, backup and restore, upgrade; drives `docker compose` | `off-deploy` commands | Token server, bundle |
| Compose bundle (planned) | `off-deploy-cli/src/main/resources/bundle/` | Compose files, Caddyfile, settings template, pinned service images | the settings and override points | – |
| Host wrapper (planned) | `scripts/off-deploy` | starts the pinned image with the Docker socket and the deployment folder | the `off-deploy` command on the host | – |
| E2E tests (planned) | `off-deploy-e2e/` | tests against `BASE_URL` and the stack end-to-end test | – | CLI (build order only) |

**Rules:**
- The token server knows no picocli and no Docker; the CLI only translates commands into calls of the token logic and of `docker compose`.
- Commands write only into the deployment folder, never into the release.
- The services are configured only through their documented settings.

## 3. Key flows

Nothing built yet. Planned: setup of a deployment folder, start of the stack, a machine client getting a token and submitting an OFE job, check-pack install, backup and restore, upgrade.

## 4. Data and state

| What | Where | Owner (writes) | Read by |
|---|---|---|---|
| Settings, release reference (planned) | deployment folder `.env` | operator, CLI (`setup`, `upgrade`) | CLI, bundle |
| Accounts (planned) | deployment folder `accounts.yaml` | operator, CLI (`client add/remove`) | token server |
| Check-pack list (planned) | deployment folder `packs.yaml` | CLI (`pack install/remove`) | CLI |
| Token keys, client-secret hashes (planned) | deployment folder `secrets/` | CLI (`setup`, `token rotate`, `client add`) | token server |
| Secrets of the services (planned) | deployment folder `secrets/` | CLI (`setup`) | OFE, OFC, OVA |
| JWKS (planned) | deployment folder, served by Caddy | CLI (`token jwks`, `token rotate`) | services, clients |
| The services' data (planned) | Docker volumes and PostgreSQL of the stack | the services | the services, backup service |

Backup and restore: see [operations.md](operations.md).

## 5. Interfaces

### Provided

| Interface | Kind | For whom | Defined in |
|---|---|---|---|
| Token endpoint `POST /token` (planned) | HTTP API, OAuth 2.0 client credentials | machine clients | `docs/design-system.md` |
| JWKS `/.well-known/jwks.json` (planned) | HTTP, public | OFE, OFC, OVA | `docs/design-system.md` |
| `/livez`, `/readyz`, `/health`, `/metrics` (planned) | health and metrics | operators' deployments | `docs/operations.md` |
| `off-deploy` commands (planned) | CLI | operators | `docs/design-system.md` |
| Deployment folder format (planned) | file format, compatible within a major version | operators | `docs/design-system.md` |
| The `off-deploy` image (planned) | OCI image, the release | operators | `docs/operations.md` |

### Consumed

| Interface | Kind | Used by | What for |
|---|---|---|---|
| off-core | library (Maven Central, released versions only) | token server | strict JSON, JCS, ES256 signing |
| OFE, OFC, OVA images and their settings | OCI images on GHCR | bundle | the stack |
| The services' token contract | JWT/JWKS rules in their `docs/operations.md` | token server | what tokens must contain |
| OFC write API | HTTPS | CLI (`pack install`) | publishing check-pack definitions |
| GitHub Releases of check packs | HTTPS | CLI | downloading and verifying packs |
| Docker Engine with Compose | Docker socket | CLI | running the stack |
| Caddy, PostgreSQL, restic | images and programs | bundle | proxy and TLS, databases, backups |

## 6. Cross-cutting

- **Errors:** CLI messages with a code and what to do, fixed exit codes; token endpoint errors in RFC 6749 format, other HTTP errors as RFC 9457 problem details (`docs/design-system.md`).
- **Logging:** JSON lines on stdout with named events; no tokens, secrets or key material.
- **Security:** ES256 tokens with one audience per service; client secrets stored only as hashes; all secrets as files with the modes each service requires; nothing private published by the proxy.
- **Configuration:** the deployment folder's `.env` for the stack; `OFF_DEPLOY_…` variables and `…_FILE` secrets for the token server.
- **Testing:** JUnit 5 + AssertJ; E2E against `BASE_URL` in CI; the stack end-to-end test in CI with a Docker daemon (`docs/stack.md`).

## 7. Deployment

See [operations.md](operations.md).

## 8. Decisions

Nothing recorded yet. The decisions of `/init` are in [stack.md](stack.md) and [operations.md](operations.md).

## 9. Known debt

Nothing yet.
