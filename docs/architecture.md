# Architecture: off-deploy

**As of:** PROJ-6 (Compose stack), 2026-12-12. Entries marked planned are not built yet.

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
  wrapper["scripts/off-deploy"] -.->|"docker run"| cli
```

An arrow means "may depend on". A dependency that is not drawn is not allowed. All Java modules also use off-core.

| Building block | Path | Responsible for | Public part | May depend on |
|---|---|---|---|---|
| Token server | `off-deploy-token/` | accounts, client secrets, minting, keys and rotation, JWKS, client-credentials endpoint, health, metrics. Built so far: accounts (`Accounts`, `Account`, `Role`), client-secret hashes (`ClientSecrets`), signing keys with their times and two-phase rotation (`SigningKeys`), token minting (`Tokens`, `TokenSettings`), `POST /token`, JWKS, `/livez`, `/readyz`, `/health` with the components `signing-key`, `accounts`, `jwks-published`, `/metrics` on a management port of its own when `OFF_DEPLOY_METRICS_ENABLED=true` (`MetricsSettings`, `internal.TokenMetrics`); files are read on each request and parsed again only when their bytes change; the client side of the client-credentials grant that keeps a token file fresh (`TokenRefresh`, `TokenRefreshSettings`, PROJ-7) | HTTP API; the classes above for the CLI's `client` and `token` commands | off-core |
| CLI | `off-deploy-cli/` | operator commands, deployment folder, settings, check packs, backup and restore, upgrade; drives `docker compose`. Built so far: `token serve`, `token rotate`, `token mint`, `token refresh`, `client add|secret|remove|list`, `setup`, `check`, `wrapper`, `up`, `down`, `status`, `logs`, `ca`, `config`, `secret set`; the deployment folder in `…cli.folder` (registry of settings, secrets, folder checks and setup steps, `.env` reader and writer, the OFE's registration with its issuer record and the reserved account `ofe` (`OfeRegistration`, `IssuerRecord`, `OfeSigningKey`, `ReservedAccount`), host checks and Docker access through the image's Docker CLI, `FolderAccess` for the commands that write accounts and secrets under the folder's lock); the stack in `…cli.stack` (`StackEnvironment` derives the bundle files and Compose variables from `.env`, `Stack` runs `docker compose` and probes the services over the stack's private network); the runnable JAR of the image | `off-deploy` commands; `FolderRegistration` for features that add settings and secrets | Token server, bundle |
| Compose bundle | `off-deploy-cli/src/main/resources/bundle/` | Compose files, Caddyfile, settings template, pinned service images. Built: `compose.yml` with Caddy (`proxy`, its Caddyfile inline), PostgreSQL (databases `ofc` and `ova` on the internal network `db`), the OFE (`ofe`), its check runner (`runner`, no network), `token-refresh` (the off-deploy image keeping the OFE's OFC token fresh), the OFC, the OVA, the token server and the one-shot steps of profile `steps` (`ofc-blobs-init`, `ofe-init`, `ofc-migrate`, `ova-migrate`, `ca-export`) that `up` runs; `compose.local.yml` for local mode (the internal CA for the OFE), `compose.s3.yml` for `OFC_BLOB_STORE=s3` and `compose.metrics.yml` for `METRICS=on`. Every image is pinned by digest; settings come only as variables the CLI passes | the settings and override points | – |
| Host wrapper | `scripts/off-deploy` (shipped in the CLI's JAR, printed by `off-deploy wrapper`) | starts the image the folder's `.env` names, as root, with the Docker socket, the folder at the same absolute path and the operator's uid and gid ([decision](decisions/PROJ-5-wrapper-starts-the-folders-release.md)) | the `off-deploy` command on the host | – |
| E2E tests | `off-deploy-e2e/` | tests against `BASE_URL` (run only when it is set; in CI against the built image) and the stack end-to-end test `StackIT` (needs `IMAGE` and Docker: pushes the image to the test environment's registry and runs the wrapper like an operator) | – | CLI (build order only) |

**Rules:**
- The token server knows no picocli and no Docker; the CLI only translates commands into calls of the token logic and of `docker compose`.
- Commands write only into the deployment folder, never into the release.
- The services are configured only through their documented settings.
- The `runner` has no network, no secrets and no settings but the check settings; only `ofe` talks to it, over the job volume.
- The CLI reaches the services only over the stack's private network, by joining its own container to it; nothing but the proxy's two ports is published ([decision](decisions/PROJ-6-cli-reaches-the-stack-on-its-private-network.md)).

## 3. Key flows

**CI on a pull request** (PROJ-2): `.github/workflows/delivery.yml` calls factory-pipelines, which runs the checks from `.factory/setup.json`, builds the image from `Dockerfile`, scans it, starts `deploy/compose.test.yml` (the one-shot `keygen` runs `off-deploy token rotate --yes` into a throw-away volume, then `token-server` starts with `token serve`, the test health token, 100 test accounts with their secret hashes and the limits of 256 MB and 0.5 vCPU, and `token-server-broken` on port 8081 with an `accounts.yaml` that does not parse), waits for `/livez` and `/readyz`, and runs the `e2e` command against `BASE_URL` (the broken instance shows a failed critical component, PROJ-3). A push to `main` builds the image and deploys nothing.

**Setup and check of a deployment folder** (PROJ-5): the operator runs `off-deploy setup --image <tag>` (optionally `--domain`); the wrapper starts that image, the CLI checks the folder, the host (Engine reachable, linux/amd64, Engine API ≥ 1.44, rootless, RAM, CPUs, free disk through a short container of its own image, `ptrace_scope`) and the stack name (`docker ps` by Compose project label), pulls the tag to pin its registry digest, then writes `secrets/` (each secret through a temporary file, owner `10001`), `accounts.yaml`, `.gitignore` and `.env` last (owner: the operator). Later runs of `setup` add only what is missing; `check` reports every wrong setting or secret with its fix and changes nothing. Both refuse to run from another release than the folder's (`RELEASE_MISMATCH`).

**A machine client gets a token** (PROJ-4): the operator runs `off-deploy client add <id> --role …`; under the lock `secrets/.lock` the CLI writes the SHA-256 hash of a new random secret to `secrets/client-secrets` and the account to `accounts.yaml` (each through a temporary file renamed into place; the first file is put back if the second write fails) and prints the secret once. The client sends `POST /token` with `grant_type=client_credentials`, `audience=ofe|ofc|ova` and its credentials (form body or HTTP Basic). The token server reads `accounts.yaml`, `secrets/client-secrets` and `secrets/token-keys`, compares the hash in constant time, takes the account's roles for that service and signs an ES256 token (15 minutes; `iss`, `aud`, `sub`, `roles`, `iat`, `exp`, plus `org` for the OVA and `label` for the OFC) with the key that signs at that time. Refusals are one 401 `invalid_client` for every cause; the log names the cause. `token mint` signs the same claims from the CLI for up to 24 h.

**Key rotation** (PROJ-4): `off-deploy token rotate --yes` adds a key that signs 10 minutes later, so services that cache the JWKS see it first, and removes a previous key once its successor has signed for 24 h 60 s; the token server switches by the time in the file without a restart ([decision](decisions/PROJ-4-token-keys-with-signing-times.md)). `--emergency --yes` replaces every key at once.

**Start of the stack** (PROJ-6): `off-deploy up` runs `check`, writes the bundle files and the operator details to a temporary folder in its container and derives the Compose variables from `.env` (host names, public URLs with `HTTPS_PORT` when it is not 443, issuer and audiences, memory limits, the files for S3 and metrics). It probes `HTTP_PORT` and `HTTPS_PORT` with a short container (`PORT_IN_USE`, exit 2), pulls missing images, runs `ofc-blobs-init`, `ofe-init` (owner and empty key history of the OFE's volumes), `ofc-migrate` and `ova-migrate` one after the other with `docker compose run` (PostgreSQL's init script creates the roles and databases `ofc` and `ova` on the first start; a failed step starts nothing, exit 1). In local mode it then starts the proxy and `ca-export` copies Caddy's internal root certificate into the volume `caddy-ca`, which the OFE, the OFC and the OVA need to start and the token server reads for its `jwks-published` check (`CA_NOT_EXPORTED`, exit 1). It labels `ofe` and `runner` with one revision from `docker compose config --hash`, so a change of either recreates both; before the OFE's first start it writes `ofe-issuer.yaml` (PROJ-7, [decision](decisions/PROJ-7-issuer-identity-is-recorded-and-protected.md)); then `docker compose up --detach --remove-orphans`, which recreates only what changed. The CLI then joins `<STACK_NAME>_default` and waits until the proxy, PostgreSQL, `runner` and `token-refresh` run healthy and `/readyz` of the OFE, the OFC, the OVA and the token server answers 200 (default 5 minutes, `NOT_READY`, exit 1), and prints the public URLs. `down` removes the containers and keeps the volumes; `status` reads each service's `/health` with its health token from `secrets/`.

**A request through the proxy** (PROJ-6): Caddy answers `https://ofe|ofc|ova|auth.<host>[:HTTPS_PORT]` with automatic public certificates (domain mode) or its internal CA (local mode), redirects `HTTP_PORT` to HTTPS, refuses `/health` and `/metrics` with 404, replaces `X-Forwarded-For`, keeps an `X-Request-Id` of 1 to 128 characters of `[A-Za-z0-9._-]` (else sets a UUID) and returns it, and passes request bodies unchanged to `ofe:8080`, `ofc:8080`, `ova:8080` or `token-server:8080`. The OFC and the OVA read the token server's JWKS at `http://token-server:8080/` and the OVA reads the OFC at `http://ofc:8080/`, all on the private network. The OFE's issuer keys they read at its issuer URI, i.e. through the proxy: its host name is on their fetch allowlists (`OFC_FETCH_ALLOWED_HOSTS`, `OVA_FETCH_ALLOWED_HOSTS`), because it resolves to a private address inside the stack, and in local mode they trust `caddy-ca` (`OFC_FETCH_CA_FILE`, `OVA_FETCH_CA_FILE`).

**The OFE publishes to the OFC** (PROJ-7): `token-refresh` runs `off-deploy token refresh`: every 5 minutes (after a failure every 30 s) it gets an `ofc:publish` token from `http://token-server:8080/token` with the reserved client `ofe` ([decision](decisions/PROJ-7-reserved-account-ofe.md)) and writes it to the volume `ofe-ofc-token` through a temporary file and rename. The OFE reads that file before every publication and publishes its reports, evidence and own artifact set to the OFC's public URL through the proxy (in local mode trusting `caddy-ca`); the OFC sees the publisher `STACK_ORG`. The OFE checks job tokens against the token server's JWKS through the proxy (`https://auth.<host>/.well-known/jwks.json`).

Planned: a machine client submitting an OFE job in local mode (PROJ-8: the OFE needs a CA setting for the gateway JWKS), check-pack install, backup and restore, upgrade.

## 4. Data and state

| What | Where | Owner (writes) | Read by |
|---|---|---|---|
| Settings, release reference | deployment folder `.env`: the settings every feature registers (`FolderRegistration`; a setting may derive its default from others, as `STACK_ORG` from `MODE` and `DOMAIN`), grouped and commented; `OFF_DEPLOY_IMAGE` with tag and digest; owned by the operator | operator, CLI (`setup` adds missing settings; `upgrade` planned) | CLI (`setup`, `check`, wrapper reads `OFF_DEPLOY_IMAGE`), bundle |
| Accounts | deployment folder `accounts.yaml` (or `OFF_DEPLOY_ACCOUNTS_FILE`): per account `id`, optional `org`, `roles`, optional `label`, `removed: true` for retired ids | operator, CLI (`setup` writes the empty frame; `client add|remove` rewrite it keeping the leading comment) | token server (`/token`, `/readyz`, `/health`), CLI (`check`, `client`, `token mint`) |
| Check-pack list (planned) | deployment folder `packs.yaml` | CLI (`pack install/remove`) | CLI |
| Token signing keys | deployment folder `secrets/token-keys` (or `OFF_DEPLOY_TOKEN_KEYS_FILE`): keys with the time each signs from, format in [decisions/PROJ-4-token-keys-with-signing-times.md](decisions/PROJ-4-token-keys-with-signing-times.md); the PROJ-2 format is still read | CLI (`setup` creates the first key, `token rotate`) | token server (`/token`, `/readyz`, `/health`, JWKS), CLI (`token mint`) |
| Health token | the file named by `HEALTH_TOKEN_FILE`, read once at start; in a deployment folder `secrets/token-server-health-token`; in CI the test value `deploy/test/health-token` | CLI (`setup`, once) | token server (`/health`) |
| Client-secret hashes | deployment folder `secrets/client-secrets` (or `OFF_DEPLOY_CLIENT_SECRETS_FILE`), format in [decisions/PROJ-4-client-secrets-file.md](decisions/PROJ-4-client-secrets-file.md) | CLI (`setup` creates it empty, `client add|secret|remove`) | token server (`/token`, `/readyz`, `/health`), CLI (`check`, `client list`) |
| The OFE's secrets and issuer (PROJ-7) | deployment folder `secrets/ofe-signing-key` (private P-256 JWK, `kid` `<issuer>#key-<yyyymmdd>-<4 hex>`), `secrets/ofe-health-token`, `secrets/ofe-client-secret` (the reserved account `ofe`, its hash in `client-secrets`), generated by `setup`; `ofe-issuer.yaml` (issuer, `kid`, time) written by the first `up` and committed with the folder; `check`, `setup` and `up` refuse a missing key, another key or another issuer while it exists ([decision](decisions/PROJ-7-issuer-identity-is-recorded-and-protected.md)); without it, `setup` and `up` move a key of another issuer to `secrets/ofe-signing-key.replaced-<UTC time>` and generate a new one ([decision](decisions/PROJ-7-key-of-another-issuer-is-moved-aside.md)) | CLI (`setup`, `up`) | OFE (Compose secrets), token-refresh, CLI (`check`, `status`) |
| Secrets of the stack (PROJ-6) | deployment folder `secrets/`: `postgres-password` (PostgreSQL superuser), `ofc-db-password`, `ova-db-password`, `ofc-health-token`, `ova-health-token`, generated once by `setup`; `s3-secret-key` provided by the operator through `off-deploy secret set` and required only with `OFC_BLOB_STORE=s3` ([decision](decisions/PROJ-6-settings-and-secrets-are-registered.md)) | CLI (`setup`, `secret set`) | PostgreSQL, OFC, OVA (as Compose secrets), CLI (`status` reads the health tokens) |
| JWKS | served by the token server from `secrets/token-keys`, published through the proxy at `https://auth.<host>/.well-known/jwks.json` | CLI (`token rotate`) | OFC, OVA (over the private network), clients |
| The services' data (PROJ-6) | Docker volumes of the Compose project: `postgres-data` (one PostgreSQL 19 with the databases `ofc` and `ova`, each with its own role), `ofc-blobs` (the OFC's artifacts with `OFC_BLOB_STORE=file`; with `s3` the operator's bucket), `caddy-data` (certificates, the internal CA), `caddy-config`, `caddy-ca` (the internal root certificate for the token server, the OFE, the OFC and the OVA), `ofe-data` (reports, evidence, pending publications), `ofe-jobs` (the job volume shared by `ofe` and `runner`), `ofe-keys` (the OFE's key history `history.json`), `ofe-ofc-token` (the OFE's OFC token, written by `token-refresh`) | the services | the services, backup service (planned) |

Backup and restore: see [operations.md](operations.md).

## 5. Interfaces

### Provided

| Interface | Kind | For whom | Defined in |
|---|---|---|---|
| Token endpoint `POST /token` | HTTP API, OAuth 2.0 client credentials; tokens with the claims the services check | machine clients | `docs/design-system.md`, `features/PROJ-4-token-server/spec.md` |
| JWKS `/.well-known/jwks.json` | HTTP, public; read from the key file on each request | OFE, OFC, OVA | `docs/design-system.md` |
| `/livez`, `/readyz` | health without details; `/readyz` checks the critical components `signing-key` and `accounts` (accounts and client-secret hashes load and agree) | operators' deployments, Compose healthchecks (`/livez`), CI test environment | `docs/operations.md` |
| `/health` | health per component, only with the token from `HEALTH_TOKEN_FILE`; format as the OFF services ([decision](decisions/PROJ-3-health-response-as-the-off-services.md)) | operators, `off-deploy status` (planned) | `docs/operations.md` |
| `/metrics` | Prometheus metrics of the OFE, the OFC, the OVA and the token server on port 9464 (never the runner), only with `METRICS=on` and only on the internal network `<STACK_NAME>-metrics` | operators' Prometheus | `docs/operations.md` |
| Public URLs | `https://ofe.<host>/` (the OFE's issuer), `https://ofc.<host>/`, `https://ova.<host>/`, `https://auth.<host>/` (with `:HTTPS_PORT` when it is not 443) through Caddy on `HTTP_PORT` and `HTTPS_PORT`; `/health` and `/metrics` are 404 there | machine clients, browsers | `docs/operations.md` |
| `off-deploy` commands (`setup`, `check`, `wrapper`, `up`, `down`, `status`, `logs`, `ca`, `config`, `secret set`, `token serve`, `token rotate`, `token mint`, `token refresh`, `client add|secret|remove|list`; the rest planned) | CLI | operators | `docs/design-system.md` |
| Deployment folder format | `.env`, `accounts.yaml` (with the reserved account `ofe`), `.gitignore`, `secrets/`, `ofe-issuer.yaml`, an optional `compose.override.yml`; compatible within a major version | operators | `docs/design-system.md`, [decision](decisions/PROJ-6-settings-and-secrets-are-registered.md) |
| Host wrapper `off-deploy` | POSIX `sh` script, environment `OFF_DEPLOY_DIR`, `OFF_DEPLOY_HOST_UID`, `OFF_DEPLOY_HOST_GID` for the commands | operators' hosts | [decision](decisions/PROJ-5-wrapper-starts-the-folders-release.md) |
| The `off-deploy` image | OCI image, the release: runnable JAR, Docker CLI and Compose plugin; user 10001; default command `token serve` | operators | `Dockerfile`, `docs/operations.md` |

### Consumed

| Interface | Kind | Used by | What for |
|---|---|---|---|
| off-core | library (Maven Central, released versions only) | token server | strict JSON, JCS, ES256 signing |
| OFE, OFC, OVA images and their settings | OCI images on GHCR, pinned by digest (OFE 0.3.0, OFC 0.1.1, OVA 0.1.0) | bundle | the stack |
| The services' token contract | JWT/JWKS rules in their `docs/operations.md` | token server | what tokens must contain |
| OFC write API | HTTPS | OFE (reports, evidence, its artifact set, with the token from `token-refresh`); CLI (`pack install`, planned) | publishing |
| The token server's `POST /token` | HTTP on the private network, client credentials | token-refresh | the OFE's OFC token |
| GitHub Releases of check packs | HTTPS | CLI | downloading and verifying packs |
| The token server's own JWKS through the proxy (`OFF_DEPLOY_PUBLIC_JWKS_URL`) | HTTPS, no redirects | token server (`jwks-published`) | checking that the published keys are the server's own |
| Docker Engine (API 1.44 or later) | Docker socket, through the image's Docker CLI | CLI, wrapper | `setup`/`check`: version, host size, own image, Compose project labels, pulling the release; the stack commands: `docker compose` with the bundle, `docker network connect` of the CLI's own container |
| Caddy 2.11, PostgreSQL 19 (images pinned by digest), restic (planned) | images and programs | bundle | proxy and TLS, databases, backups |

## 6. Cross-cutting

- **Errors:** CLI messages with a code and what to do (`ERROR <CODE>: …`, `WARNING <CODE>: …` on stderr; `--json` gives one document with created files, warnings and errors), fixed exit codes; token endpoint errors in RFC 6749 format, other HTTP errors as RFC 9457 problem details (`docs/design-system.md`).
- **Logging:** planned: JSON lines with named events; no tokens, secrets or key material. Today plain Logback lines on stderr (see Known debt).
- **Security:** only the proxy publishes ports (`HTTP_PORT`, `HTTPS_PORT`); PostgreSQL is on the internal network `db` with one role per service; the proxy replaces client `X-Forwarded-For` and accepts only well-formed `X-Request-Id` values; ES256 tokens with one audience per service; client secrets stored only as SHA-256 hashes, compared in constant time, one refusal for every cause; all secrets as files with the modes each service requires; nothing private published by the proxy.
- **Configuration:** the deployment folder's `.env` for the stack; the CLI passes the bundle only variables it derived from `.env` (`OFF_DEPLOY_HOST_*`, `OFF_DEPLOY_URL_*`, issuer, audiences, memory limits), never secret values, and an operator's `compose.override.yml` last; `OFF_DEPLOY_…` variables and `…_FILE` secrets for the token server (`HEALTH_TOKEN_FILE`, never a `HEALTH_TOKEN` variable). The token settings `OFF_DEPLOY_ISSUER`, `OFF_DEPLOY_AUDIENCE_OFE|OFC|OVA` and `OFF_DEPLOY_STACK_ORG` are required; the CLI derives them from the host names and `STACK_ORG` (`TokenSettings`, `FolderAccess.tokenSettings`).
- **Health:** one check engine behind `/readyz` and `/health` in the token server: components in parallel, 3 s each, results reused for 2 s; fixed error texts, never paths, URLs or secrets in responses.
- **Concurrency:** the token server's requests run on virtual threads; Jetty's selector and acceptor run on a small pool of platform threads, because a selector on a virtual thread pins the only carrier when the JVM sees one CPU (the 0.5 vCPU limit). Under that limit JIT compiling competes with the requests for the CPU quota: the image runs the JVM with only the C1 compiler (`-XX:TieredStopAtLevel=1`), and `token serve` warms up its token path right after it starts listening (it mints with a throw-away in-memory key before it listens, then sends requests to its own `/token` that are refused before any token or log line).
- **Testing:** JUnit 5 + AssertJ; E2E against `BASE_URL` in CI; the stack end-to-end test in CI with a Docker daemon (`docs/stack.md`).

## 7. Deployment

See [operations.md](operations.md). CI: `.github/workflows/delivery.yml` (factory-pipelines) on every pull request and push to `main`; the image from `Dockerfile` (multi-stage: Maven in Temurin 21 JDK, runtime Temurin 21 JRE, both pinned by digest); the test environment `deploy/compose.test.yml`. The test environment also runs a local registry on `127.0.0.1:5000`, to which `StackIT` pushes the built image so that `setup` pins a digest as on an operator's host. The token server's Compose healthcheck (test environment and bundle) requests `/livez` through bash's `/dev/tcp`, because the image has no curl.

## 8. Decisions

The decisions of `/init` are in [stack.md](stack.md) and [operations.md](operations.md).

- [PROJ-7-key-of-another-issuer-is-moved-aside.md](decisions/PROJ-7-key-of-another-issuer-is-moved-aside.md): only while there is no `ofe-issuer.yaml`, `setup` and `up` move a signing key whose `kid` names another issuer to `secrets/ofe-signing-key.replaced-<UTC time>` (same mode and owner) and generate one for the current issuer, printing one line; a narrow exception to the PROJ-6 rule that generated secrets are never replaced. In force.
- [PROJ-7-issuer-identity-is-recorded-and-protected.md](decisions/PROJ-7-issuer-identity-is-recorded-and-protected.md): the first `up` records the OFE's issuer and key `kid` in `ofe-issuer.yaml`; while it exists, `setup`, `check` and `up` refuse a missing key (no new one is generated), another key and another issuer; without it a key of another issuer is moved aside and replaced by `setup` and `up`. In force.
- [PROJ-7-reserved-account-ofe.md](decisions/PROJ-7-reserved-account-ofe.md): the account `ofe` (role `ofc:publish`, org `STACK_ORG`) belongs to the stack: `setup` adds it with `secrets/ofe-client-secret`, the `client` commands refuse it, `check` refuses changes to it. In force.
- [PROJ-7-folder-checks-and-setup-steps-are-registered.md](decisions/PROJ-7-folder-checks-and-setup-steps-are-registered.md): checks across the folder and setup steps beyond settings and secrets are registered through `FolderRegistration` too; a secret generator gets the settings and may be refused. In force; adds to the PROJ-6 registry record.
- [PROJ-4-token-keys-with-signing-times.md](decisions/PROJ-4-token-keys-with-signing-times.md): the key file holds each key with the time it signs from; the signing key is the latest one whose time has come; `token rotate` publishes the next key 10 minutes ahead and keeps the previous one 24 h 60 s; the PROJ-2 format is still read. In force; replaces the PROJ-2 record.
- [PROJ-4-client-secrets-file.md](decisions/PROJ-4-client-secrets-file.md): client secrets are 256 random bits, stored only as SHA-256 hashes in `secrets/client-secrets`, one per active account, written only by the `client` commands. In force.
- [PROJ-5-wrapper-starts-the-folders-release.md](decisions/PROJ-5-wrapper-starts-the-folders-release.md): the host wrapper reads only `OFF_DEPLOY_IMAGE` and starts exactly that image as root with the socket, the folder at the same path and `OFF_DEPLOY_DIR`/`OFF_DEPLOY_HOST_UID`/`OFF_DEPLOY_HOST_GID`; commands refuse another release. In force.
- [PROJ-6-settings-and-secrets-are-registered.md](decisions/PROJ-6-settings-and-secrets-are-registered.md): every feature registers its settings, secrets and rules through `FolderRegistration`; `setup` adds what is missing and generates missing secrets, `check` checks what is registered; a secret the operator provides has no generator, is written only by `off-deploy secret set` and is required only when a setting has a given value. In force; replaces the PROJ-5 record.
- [PROJ-6-cli-reaches-the-stack-on-its-private-network.md](decisions/PROJ-6-cli-reaches-the-stack-on-its-private-network.md): the CLI's container joins `<STACK_NAME>_default` to probe `/readyz` and `/health`; the services publish no port of their own. In force.
- [PROJ-5-settings-and-secrets-are-registered.md](decisions/PROJ-5-settings-and-secrets-are-registered.md): the registry without operator-provided secrets. Replaced by [PROJ-6-settings-and-secrets-are-registered.md](decisions/PROJ-6-settings-and-secrets-are-registered.md).
- [PROJ-3-health-response-as-the-off-services.md](decisions/PROJ-3-health-response-as-the-off-services.md): `/health` of the token server answers `up` / `degraded` / `down` with `checks` keyed by component (`up`/`down`, `critical`, `latencyMs` or a fixed `error`), as OFE, OFC and OVA do. In force.
- [PROJ-2-token-key-file-format.md](decisions/PROJ-2-token-key-file-format.md): the signing keys are one JSON file of private P-256 JWKs, current key first, at most two, `kid` = RFC 7638 thumbprint, written only by `token rotate` (and created once by `setup`). Replaced by [PROJ-4-token-keys-with-signing-times.md](decisions/PROJ-4-token-keys-with-signing-times.md).

## 9. Known debt

- Log lines are plain Logback text on stderr, not yet the JSON lines with named events from `docs/stack.md` (PROJ-2). PROJ-4 added the events `token_issued` and `client_refused` as `event=…` text with the request id, without changing the format.
