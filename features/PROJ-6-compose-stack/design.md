# Design: PROJ-6 Compose Stack: Proxy, Catalogue, Evaluator and Database

**Spec:** [spec.md](spec.md)

**Architecture impact:** Building blocks: the Compose bundle grows from the token server to the whole stack without the OFE (proxy, PostgreSQL, OFC and OVA with their migrations, two small one-shot helpers) in three Compose files; the CLI gets the stack commands (`up`, `down`, `logs`, `status`, `ca`, `config`, `secret set`) in a new package `…cli.stack`; the token server gets `/metrics`. Key flows: new flow "start of the stack" (no longer planned) and "operator secret piped in". Data and state: new secrets in `secrets/` (PostgreSQL passwords, OFC and OVA health tokens, the operator's `s3-secret-key`), new volumes `postgres-data`, `ofc-blobs`, `caddy-data`, `caddy-config`, `caddy-ca`; the services' data is no longer planned. Interfaces: new commands, the token server's `/metrics` (no longer planned), the proxy's public routes, the metrics network `<STACK_NAME>-metrics`; the CLI now consumes the OFC and OVA images, Caddy and PostgreSQL, and their `/readyz` and `/health`. Cross-cutting: issuer and audiences carry `HTTPS_PORT` when it is not 443. Records: new `docs/decisions/PROJ-6-settings-and-secrets-are-registered.md` replaces `docs/decisions/PROJ-5-settings-and-secrets-are-registered.md` (as the spec demands); new `docs/decisions/PROJ-6-cli-reaches-the-stack-on-its-private-network.md`.

## A) Components
```
Compose bundle (off-deploy-cli/src/main/resources/bundle/, inside the image)
+-- compose.yml            the stack in domain mode with the file store and without metrics:
|   +-- proxy              Caddy: the only published ports (HTTP_PORT, HTTPS_PORT, listened on
|   |                      inside with the same numbers), sites ofc./ova./auth.<host>, /health → 404,
|   |                      X-Request-Id checked or generated, network aliases of the public host names
|   +-- postgres           one PostgreSQL 19, runs as 10001; first start creates the roles and
|   |                      databases ofc and ova from the password files (init script inline)
|   +-- ofc-migrate        `ofc migrate`, one-shot (profile "steps": only `up` runs it, explicitly)
|   +-- ova-migrate        `ova migrate`, one-shot (same)
|   +-- ofc-blobs-init     one-shot (same): makes the file store volume writable for 10001
|   +-- ca-export          one-shot (same), local mode only: copies Caddy's internal root certificate
|   |                      into the volume caddy-ca, which the token server reads (OFF_DEPLOY_CA_FILE,
|   |                      passed empty in domain mode)
|   +-- ofc, ova           the services, configured only through their documented settings
|   +-- token-server       as before, plus health token, public JWKS URL, metrics settings
+-- compose.s3.yml         OFC_BLOB_STORE=s3: the S3 settings and the s3-secret-key file for the OFC
+-- compose.metrics.yml    METRICS=on: metrics on, network <STACK_NAME>-metrics (internal) joined by
                           ofc, ova and token-server

off-deploy-cli
+-- folder (PROJ-5)
|   +-- StackRegistration  the settings of AC-23, the generated secrets (postgres-password,
|   |                      ofc-db-password, ova-db-password, ofc-health-token, ova-health-token),
|   |                      the operator secret s3-secret-key (required when OFC_BLOB_STORE=s3) and
|   |                      the rules of AC-17, AC-24, AC-25
|   +-- Secret             gets "provided by the operator, required when <setting>=<value>"
+-- stack (new)
|   +-- StackEnvironment   everything Compose needs from the folder: the settings, the derived host
|   |                      names, public URLs (with the port), issuer and audiences, which bundle files
|   +-- Compose            runs `docker compose` with the bundle files (+ compose.override.yml), the
|   |                      folder as project directory and STACK_NAME as project name
|   +-- StackNetwork       joins the CLI's own container to the stack's network and asks /readyz and
|   |                      /health of ofc, ova and token-server there
|   +-- Stack              up, down, logs, status, ca, config
+-- commands: up [--timeout] · down · logs [service] [--follow] [--tail N] · status [--json] · ca ·
              config · secret set <name>

off-deploy-token
+-- metrics                /metrics on its own port (OFF_DEPLOY_METRICS_ENABLED/PORT): tokens issued,
                           clients refused, requests, JVM; closed by default (AC-26)

scripts/off-deploy          passes stdin to the container (-i, and -t on a terminal)
off-deploy-e2e/StackIT     the stack in local mode in CI, through the wrapper, from a local registry
deploy/compose.test.yml    + a local registry on port 5000 for StackIT
```

## B) Data Model
New settings in `.env` (registered, written by `setup`, added to existing folders):

| Setting | Group | Default | Rule |
|---|---|---|---|
| `HTTP_PORT`, `HTTPS_PORT` | Hosts and TLS | `80`, `443` | 1–65535, different; domain mode only 80/443 (AC-24) |
| `OPERATOR_NAME` | Operator details | empty | 1–200 characters without control characters |
| `OPERATOR_URL`, `LEGAL_NOTICE_URL`, `PRIVACY_URL` | Operator details | empty | absolute http(s) URL |
| `CONTACT_EMAIL` | Operator details | empty | plain e-mail address |
| `OFC_BLOB_STORE` | Artifact storage | `file` | `file` or `s3` |
| `S3_ENDPOINT` | Artifact storage | empty (AWS) | http(s) URL |
| `S3_REGION` | Artifact storage | `us-east-1` | text |
| `S3_BUCKET`, `S3_ACCESS_KEY_ID` | Artifact storage | empty | required with `s3` |
| `S3_PATH_STYLE` | Artifact storage | `false` | `true`/`false` |
| `METRICS` | Metrics | `off` | `on`/`off` |
| `PROXY_MEMORY`, `OFC_MEMORY`, `OVA_MEMORY`, `POSTGRES_MEMORY`, `TOKEN_SERVER_MEMORY` | Resources | `128M`, `512M`, `1G`, `1G`, `256M` | bytes or with `M`/`G`, at least 64M |

New secrets in `secrets/` (mode `0600`, owner `10001:10001`): generated once by `setup`: `postgres-password`, `ofc-db-password`, `ova-db-password` (256 random bits each), `ofc-health-token`, `ova-health-token`; provided by the operator through `secret set`: `s3-secret-key` (never generated; required only with `OFC_BLOB_STORE=s3`).

New volumes of the stack's Compose project: `postgres-data` (databases `ofc` and `ova`), `ofc-blobs` (file store), `caddy-data` (certificates, internal CA), `caddy-config`, `caddy-ca` (copy of the internal root certificate, derived). `down` keeps them all.

## C) Technical Decisions
- **The bundle is three Compose files the CLI chooses by settings** (AC-4, AC-16, AC-26): S3 and metrics each add a file, local mode differs only by variables the CLI passes (`OFF_DEPLOY_CADDY_CERTIFICATES`, `OFF_DEPLOY_CA_FILE`) and the step `ca-export` it runs; the base file alone is a valid stack. Caddyfile and PostgreSQL init script are inline `configs` of the Compose file, so the bundle needs no file on the host and `docker compose config` shows the generated Caddy configuration (AC-4). An operator's `compose.override.yml` is added last.
- **Compose runs with the folder as project directory, STACK_NAME as project name and the values from the CLI** (AC-1, AC-9): the CLI passes every setting plus the derived values (host names, public URLs with the port, issuer, audiences, Caddy's certificate mode) as environment of `docker compose` and an empty env file, so Compose and `check` read `.env` the same way.
- **Migrations first, then the stack** (AC-1, AC-6): `up` runs `check`, pulls missing images (`--policy missing`: images are pinned by digest), runs `ofc-migrate` and `ova-migrate` with `docker compose run --rm` (PostgreSQL starts as their dependency), and only when both succeed `docker compose up -d --remove-orphans`. A failed migration stops `up` before any service starts, naming it with its last 20 log lines.
- **`up` changes only what changed** (AC-5): `docker compose up -d` recreates only services whose configuration changed; the environment passed is the same on every run. A replaced `s3-secret-key` changes a label of the OFC (inode and time of the file, never its content), so the next `up` restarts exactly the OFC (EC-7).
- **The CLI joins the stack's private network to ask the services** (AC-1, AC-7, AC-22): the CLI's own container (`--rm`, removed after the command) is connected to `<STACK_NAME>_default`, then it polls `http://ofc:8080/readyz`, `ova` and `token-server` until `--timeout` (default 5 minutes) and reads each `/health` with the token from `secrets/`. `/health` stays unpublished (AC-11). PostgreSQL and the proxy count as ready when their containers run (PostgreSQL healthy).
- **Same port numbers inside and outside** (AC-9, AC-10, AC-24): Caddy listens on `HTTP_PORT`/`HTTPS_PORT` inside its container too and carries the public host names as network aliases, so `https://auth.localhost:8443/.well-known/jwks.json` reaches the proxy from inside the stack exactly as from the host; services talk to each other over plain HTTP on the private network (`OFC_FETCH_ALLOWED_HOSTS`, `OVA_FETCH_ALLOWED_HOSTS`).
- **Local mode: Caddy's internal CA, exported for the token server** (AC-2, AC-3, AC-10, EC-8): `local_certs`; a one-shot `ca-export` copies the root certificate into the volume `caddy-ca`, which the token server reads as `OFF_DEPLOY_CA_FILE` (it reads the file on every probe, so a new root counts at the next `up`). `ca` prints the root from the running proxy.
- **Header rules in the proxy** (AC-12, AC-13): Caddy trusts no client's `X-Forwarded-For` (its default without `trusted_proxies`) and sets only the address it saw; an `X-Request-Id` that does not match `[A-Za-z0-9._-]{1,128}` is replaced by a generated one, and the answer carries the id; request bodies are streamed, no `encode`, no body limit (the OFC enforces its own).
- **One PostgreSQL run as 10001** (AC-14): its password files have the same owner and mode as every other secret; the init script creates the roles and databases `ofc` and `ova` with their passwords and revokes `CONNECT` from `PUBLIC`, so neither role can connect to the other's database.
- **Operator secrets in the registry** (AC-17 to AC-19, Technical Constraints): a `Secret` without generator, required when one setting has one value; `setup` never creates it, `check` reports it missing only when required, with the `secret set` command. `secret set` reads stdin (at most 64 KiB, one trailing line break dropped), refuses a terminal, an empty value, a value as argument, an unknown or a generated name, and writes through the existing atomic secret writer under the folder lock.
- **Port in use** (EC-1): before anything starts, `up` checks every port the stack's own proxy does not already hold with a short container of its own image that publishes it; a refusal names the port (exit 2).
- **Public URL changes** (EC-4): `check` compares the `OFC_PUBLIC_BASE_URL` of an existing OFC container of the stack with the derived one and warns `PUBLIC_URL_CHANGED`.
- **`config`** (AC-4): prints `docker compose config` of the folder, the generated configuration CI checks with `caddy adapt`; it holds no secret (secrets are files).
- **Metrics network** (AC-26): with `METRICS=on`, `ofc`, `ova` and `token-server` open their management port `9464` and join `<STACK_NAME>-metrics` (internal, nothing published); an operator's Prometheus joins it by name.
- **Exit codes** as `docs/design-system.md`: `up` 2 for settings, 4 for Docker or registry, 1 for a failed migration or not ready; `status` 0/1/4.

## D) Dependencies
- `io.prometheus:prometheus-metrics-core`, `-exporter-httpserver`, `-instrumentation-jvm` in `off-deploy-token` (BOM already in the parent; `docs/stack.md` lists the Prometheus Java client) for the token server's `/metrics` (AC-26).
- Images pinned by tag and digest in the bundle: `caddy:2.11.9-alpine`, `postgres:19-alpine` (the major the OFC and OVA test with), `ghcr.io/open-fitness-framework/off-catalogue:0.1.1`, `ghcr.io/open-fitness-framework/off-evaluator:0.1.0` (AC-1).
- Test only: `registry:3` in `deploy/compose.test.yml` (StackIT needs a registry digest for the release check) and MinIO (`cgr.dev/chainguard/minio`, as the OFC tests with) in StackIT's own override (AC-16).

## E) Backend Needed?
No new server. The CLI drives Docker Compose; the services are the released OFC and OVA images.

## F) Operations
- **New dependencies → health check:** none in the token server. The stack's new parts have their own (`/readyz`, `/health` of OFC and OVA; PostgreSQL's `pg_isready`); `status` shows them.
- **New state → `state`:** none in `.factory/delivery.json` (operating mode delivered). `docs/operations.md` section 3 gets the new secrets and volumes with their backup decision.
- **New secrets (names only):** none for this repository. In an operator's folder: `secrets/postgres-password`, `secrets/ofc-db-password`, `secrets/ova-db-password`, `secrets/ofc-health-token`, `secrets/ova-health-token` (generated), `secrets/s3-secret-key` (operator, S3 only); listed in `docs/operations.md` section 6.
- **Feature flag:** none (the stack is new; nothing switches on for existing stacks).
- **Changed limits:** none of the token server's. The memory limits of section 2 become settings with the same defaults.
- **Checks:** `compose-bundle` in `.factory/setup.json` (`scripts/check-bundle`) renders the base file alone and all three bundle files together with every variable the CLI sets; `compose-test` gets the registry. `deploy/compose.test.yml` changes (pipeline configuration, listed in the PR).

## G) Cost drivers
- **AC-8 (real tokens through the proxy):** gateway settings of OFC and OVA pointing to the token server, the CI stack test · listed.
- **AC-16 (S3 with MinIO and object lock):** a second bundle file and MinIO in the stack test · listed.
- **AC-12/AC-13 (bodies unchanged, headers not trusted):** proxy rules and a 64 MiB upload in the stack test · listed.
- **AC-26 (metrics profile):** a bundle file and the token server's `/metrics` · listed.
- **AC-27 (ready within 5 minutes):** measured by the stack test · listed.
- **AC-1/AC-7/AC-22 (readiness and status of every service):** the CLI joins the stack's network · **not listed**; cheaper variant: rely on Compose healthchecks only, without per-component status.
- **CI stack test through the wrapper with a local registry:** needed so that `setup` can pin a digest of the unpushed CI image · **not listed**; cheaper variant: test the bundle with `docker compose` alone, without the CLI.
- **EC-1 (port in use):** one short container per `up` · **not listed**; cheaper variant: let Compose fail and print its message.

## H) Consequences
At the load from the spec (one stack per host, a few publishers and agents, uploads up to 64 MiB):
- **Memory:** limits proxy 128 MB, OFC 512 MB, OVA 1 GB, PostgreSQL 1 GB, token server 256 MB, about 2.9 GB (operations section 2); one-shot containers outside.
- **Response time:** `up` on a fresh folder with images present: PostgreSQL init and both migrations take tens of seconds, then the JVM starts; well within 5 minutes (AC-27). A second `up` takes seconds. `status` about a second.
- **Storage growth:** the services' data as their documents say; the proxy's certificates a few KB.
- **Running cost:** none.

## I) Shared code
**off-core `0.3.0`** (read from: the installed package, as in PROJ-5)
- **Reused:** nothing new; the token server's metrics and the stack commands do not touch JSON signing.
- **Candidate to move:** none. Compose wiring and stack commands are off-deploy's own.

## Decision Log
- **Settings and secrets stay registered per feature; a secret may be provided by the operator, has then no generator, and is required only when a setting has a certain value; `check` names `off-deploy secret set <name>`** | **Simpler alternative:** keep PROJ-5's record and generate every secret | **Why not enough:** an S3 key belongs to the operator and cannot be generated; the spec's Technical Constraints demand the replacement (2026-12-12) → record docs/decisions/PROJ-6-settings-and-secrets-are-registered.md
- **The CLI joins its own container to `<STACK_NAME>_default` to reach `/readyz` and `/health` of the services; nothing of them is published for it** | **Simpler alternative:** publish the services' ports on 127.0.0.1, or route `/health` through the proxy | **Why not enough:** AC-11 forbids both; later commands (`pack install`, `backup`, `upgrade`) reach the services the same way (2026-12-12) → record docs/decisions/PROJ-6-cli-reaches-the-stack-on-its-private-network.md
- **Bundle as three Compose files chosen by the CLI** | **Simpler alternative:** one file with every variant switched by variables | **Why not enough:** a secret file mounted for S3 must not exist in file mode, and a network for metrics must not exist with metrics off (2026-12-12)
- **Migrations with `docker compose run` before `up`, in a profile** | **Simpler alternative:** `depends_on` with `service_completed_successfully` | **Why not enough:** Compose would start the OVA while the OFC's migration fails, and run each migration again whenever `up` restarts the one-shot (AC-6) (2026-12-12)
- **Same port numbers inside the proxy, public host names as network aliases** | **Simpler alternative:** an internal JWKS URL for `jwks-published` | **Why not enough:** AC-10 demands the JWKS served through the proxy; the public URL must work from inside (2026-12-12)
- **The internal root certificate reaches the token server through a one-shot copy into a volume** | **Simpler alternative:** mount Caddy's data volume into the token server | **Why not enough:** that volume holds the CA's private key (2026-12-12)
- **PostgreSQL runs as 10001** | **Simpler alternative:** password files owned by PostgreSQL's user | **Why not enough:** the init script and the OFC/OVA need the same password files, and all secrets keep one owner (2026-12-12)
- **CI starts the stack through the wrapper from a local registry** | **Simpler alternative:** run `docker compose` on the bundle directly | **Why not enough:** the criteria are about `off-deploy up` and its commands; `setup` needs a registry digest (2026-12-12)
- **`config` prints the generated Compose configuration** | **Simpler alternative:** none for AC-4: CI must see the configuration a domain-mode folder produces without starting it (2026-12-12)
