# Operations: off-deploy

> Created by `/init` on 2026-12-11. Basis: the Software Factory operations conventions (`conventions/README.md` in the factory repo).
> Where nothing is stated, the convention applies. Every deviation is in `.factory/delivery.json` and listed under "Deviations" below with a reason.
> **Never put secret values here**, only their names.

**Operating mode:** delivered, not deployed. off-deploy is delivered as the image `ghcr.io/open-fitness-framework/off-deploy` (`linux/amd64`), which carries the operator CLI, the token server and the Compose bundle, and deployed by each operator's deployment folder (usually a small repository of the operator's, created with `off-deploy setup`). Only the CI test environment runs here; this document records what an operator's deployment needs to know to run off-deploy's own parts. What the stack's services (OFE, OFC, OVA) need is in their own `docs/operations.md`; the bundle implements it.

## 1. Environments and placement

| Environment | Host | Domain | Port (127.0.0.1) | Trigger | Data |
|---|---|---|---|---|---|
| test | GitHub runner (CI only) | – | – | every PR (from PROJ-2) | test values from `deploy/compose.test.yml`: the token server of the built image; its signing key is generated at test time by the image (`token rotate`) into a throw-away volume, `accounts.yaml` is the test file `deploy/test/accounts.yaml` (100 test clients and one removed one, PROJ-4) with the hashes of their secrets in `deploy/test/client-secrets` (the E2E tests derive the secrets from the client ids at test time), the token settings are those of a local-mode stack (`https://auth.localhost/`, `https://ofe|ofc|ova.localhost/`, `STACK_ORG` `local`), the token server runs with its limits of 256 MB and 0.5 vCPU (the load test of PROJ-4 measures within them), the health token the test value in `deploy/test/health-token`; a second token server on port 8081 reads `deploy/test/accounts-broken.yaml`, which does not parse, so the E2E tests see a failed critical component (PROJ-3); a local registry (`registry:3`, pinned) on `127.0.0.1:5000`, to which the stack end-to-end test (PROJ-6) pushes the built image and from which it runs a whole stack with `off-deploy setup` and `up` in local mode on the ports 18080 and 18443 (generated secrets, a MinIO with object lock from the test's `compose.override.yml`, the test value `test-only-minio-password`), and removes it with its volumes afterwards; `BackupIT` (PROJ-10) does the same with a second stack on the ports 28080 and 28443, a backup folder and a MinIO over TLS on port 29000 (passwords and certificate made at test time). `BackupIT` first goes through the quick start (PROJ-12) with a data server and a stand-in for GitHub that exist only in the test, then runs the commands of the README's quick start on the same stack, and at the end its commands for removing the stack (PROJ-13); `StackIT` also installs the real check pack from GitHub into a folder whose stack is never started. If GitHub or Sigstore cannot be reached, a normal run shows a warning, and a run with `OFF_DEPLOY_E2E_RELEASE_RUN=true` (a release run) fails. The upgrade test starts from the highest published release of the same major version below the version under test, read from GHCR without an account; before the first release it uses two images of the build (PROJ-19) |

Staging, production, hosts, domains and ports belong to each operator's deployment. `environments` in `.factory/delivery.json` keeps only `test`. A hosted demo stack, if one comes, gets its own deployment repository.

Server provisioning: none in this project (`provisioning` is left out of `.factory/delivery.json`).

## 2. Orchestration tier and resources

- **Tier:** none of its own. `tier` in `.factory/delivery.json` is `compose` because the schema requires one; without staging and production nothing is deployed. The stack itself is a Compose project on one host, started by the CLI from the deployment folder.
- **Reason:** operating mode "delivered, not deployed"; every stack is run by its operator.
- **Target tier later:** none for this project.
- **Capacity of the factory server:** not applicable; nothing of off-deploy runs on the factory server.
- **Image:** the CI image built by the delivery pipeline is `linux/amd64` only and never pushed. The published image comes from the release workflow (factory-pipelines release component), tagged `X.Y.Z` and `X.Y`, never `latest`.
- **Ports:** the proxy publishes `HTTP_PORT` (default 80) and `HTTPS_PORT` (default 443) on the host, nothing else; domain mode needs 80 and 443. Token server, OFE, OFC and OVA answer HTTP on container port `8080`, reached only through the stack's Caddy; management port `9464` for metrics when `METRICS=on`, only on the internal network `<STACK_NAME>-metrics`, never published.
- **Resources per instance:**
  - **token server:** 256 MB memory limit, 0.5 vCPU (raised from 0.25 by PROJ-4, AC-24); one instance per stack; no writable volume, only read-only mounts of `accounts.yaml` and `secrets/`; stateless, so several instances could run side by side;
  - **CLI:** runs on demand in a short-lived container, started by the host wrapper `off-deploy` (printed by `off-deploy wrapper`) as root with the host's Docker socket and the deployment folder mounted at the same absolute path; `setup` and `check` start one more short container of the same image, without network, to measure the free disk;
  - **token-refresh** (PROJ-7): the off-deploy image running `off-deploy token refresh`, 128 MB, read-only root; keeps the OFE's OFC token fresh;
  - **backup service** (PROJ-10, only with `BACKUP_TARGET`): `BACKUP_MEMORY`, 512 MB; the off-deploy image running restic and `pg_dump` on a schedule, read-only root, no port, no Docker socket; `off-deploy backup`, `backup list` and the steps of `restore` run in one more short container with the same limit;
  - **one-shot containers** (`ofc-blobs-init`, `ofe-init`, `ofc-migrate`, `ova-migrate`, `ca-export`, CLI runs): short-lived, outside the sum below.
- **Memory limits as settings** (PROJ-6): `PROXY_MEMORY` (128M), `OFC_MEMORY` (512M), `OVA_MEMORY` (1G), `POSTGRES_MEMORY` (1G), `TOKEN_SERVER_MEMORY` (256M) in `.env`, at least 64M each; the token server's 0.5 vCPU is fixed in the bundle. PROJ-7 adds `OFE_MEMORY` (1G, at least 512M; the OFE's heap is half of it), `RUNNER_MEMORY` (2.5G, at least 2498M: the OFE's sizing rule for the runner with the built-in checks and one plug-in, 512 + 150 + 2 × (768 + 150) MiB; the runner's heap is 512 MiB, each check worker's 768 MiB) and `RUNNER_CPUS` (2); sizes may be decimal with a unit (`2.5G`). `token-refresh` has a fixed 128 MB. The one-shot steps of `up` run without a limit of their own and end before the services start.
- **Host for a whole stack** (defaults of the bundle, all settings): proxy 128 MB, ofe 1 GB, runner 2.5 GB, token-refresh 128 MB, ofc 512 MB, ova 1 GB, postgres 1 GB, token server 256 MB: 6656 MiB, and with the backup service (512 MB) 7168 MiB in all, at most 7 GiB (7168 MiB; PROJ-10 AC-4, checked by `scripts/check-bundle`; before PROJ-10 the limit was 7 GB). Minimum host 8 GB RAM, 4 vCPU, 40 GB disk; recommended 16 GB and about 12 GB free disk per concurrent 5 GB GML job.

## 3. State, backup and restore

**State** of off-deploy's own parts, for the operator's deployment (`state` in `.factory/delivery.json` stays empty because nothing runs here). All of it lives in the deployment folder or in a volume of the stack's Compose project, never in the release:

| Type | Name | Content | PITR | Back up |
|---|---|---|---|---|
| file | `.env` | the settings file with the release reference (`OFF_DEPLOY_IMAGE`); in the deployment repository | – | yes, through the deployment repository's git |
| file | `compose.override.yml` | the operator's optional Compose override; in the deployment repository | – | yes, through the deployment repository's git |
| file | `accounts.yaml` | accounts: `id`, optional `org`, `roles`, optional publisher `label`, and `removed: true` for retired ids (PROJ-4); written by the operator and by `off-deploy client add|remove`, which rewrite the file keeping only its leading comment, mode and owner; in the deployment repository | – | yes, through the deployment repository's git |
| file | `packs.yaml` | the installed check packs with version and the digest of their `SHA256SUMS`, and the definitions kept from removed versions (PROJ-9); in the deployment repository | – | yes, through the deployment repository's git; the bundle's backup also includes it |
| file | `secrets/token-keys` | token signing keys, each a private P-256 JWK with the time it signs from: the signing key, a next key published ahead of its time and a previous key kept for 24 h after a rotation (mode `0600`, owner `10001:10001`, format in `docs/decisions/PROJ-4-token-keys-with-signing-times.md`; the PROJ-2 format is still read and converted by the next `token rotate`; the first key written by `off-deploy setup`, later ones by `off-deploy token rotate`) | – | recommended: the bundle's backup service when the operator opts in, otherwise a copy kept elsewhere |
| file | `secrets/token-server-health-token` | the token for the token server's `/health` (256 random bits, base64url; mode `0600`, owner `10001:10001`; written once by `off-deploy setup`) | – | no: delete it and run `off-deploy setup` for a new one |
| file | `secrets/client-secrets` | SHA-256 hashes of the client secrets, one per active client, never a secret itself (mode `0600`, owner `10001:10001`, format in `docs/decisions/PROJ-4-client-secrets-file.md`; created empty by `off-deploy setup`, written by `off-deploy client add|secret|remove`) | – | recommended, the same way as `secrets/token-keys` |
| file | `jwks.json` | the token server's public JWKS, derived from the keys and regenerated by `off-deploy token jwks` | – | no, derived from `secrets/token-keys` |
| file | `secrets/ofe-signing-key` | the OFE's issuer key, a private P-256 JWK whose `kid` starts with the OFE's issuer (`https://ofe.<host>/#key-<yyyymmdd>-<4 hex>`; mode `0600`, owner `10001:10001`; generated once by `off-deploy setup`, PROJ-7). Reports stay verifiable only with it | – | **yes**, the same way as `secrets/token-keys`: without it every report the OFE issued becomes unverifiable; while `ofe-issuer.yaml` exists, `setup` and `up` refuse to generate a new one (`ISSUER_KEY_MISSING`) |
| file | `ofe-issuer.yaml` | the OFE's issuer and its key's `kid`, written by the first `off-deploy up` that starts the OFE (PROJ-7); `check` and `up` refuse another issuer (`ISSUER_CHANGED`) or key (`ISSUER_KEY_CHANGED`) while it exists; in the deployment repository | – | yes, through the deployment repository's git; without it nothing is protected until the next `up` writes it again |
| file | `secrets/ofe-health-token` | the token for the OFE's `/health` (as the other health tokens, PROJ-7); `off-deploy status` reads it | – | no: delete it, run `off-deploy setup` and `up` for a new one |
| file | `secrets/ofe-client-secret` | the client secret of the reserved account `ofe` (role `ofc:publish`, org `STACK_ORG`), with which `token-refresh` gets the OFE's OFC token; its hash is in `secrets/client-secrets` (PROJ-7) | – | no: delete it and run `off-deploy setup` (new secret and hash) and `up` |
| volume | `ofe-ofc-token` | the OFE's OFC token (`OFE_OFC_TOKEN_FILE`), a short-lived `ofc:publish` token written by `token-refresh` every 5 minutes through a temporary file and rename (mode `0600`, owner `10001:10001`); mounted read-only by `ofe`, by no other service | – | no, written again by `token-refresh` within seconds of its start |
| volume | `ofe-data`, `ofe-keys` | the OFE's data directory (reports, evidence, pending publications) and its key history `history.json` (created empty by `ofe-init`); content: the OFE's `docs/operations.md` | – | yes, by the backup service (PROJ-10) |
| volume | `ofe-jobs` | the job volume shared by `ofe` and `runner` (snapshots up to about 5 GB need about 12 GB free disk) | – | no, as the OFE's document says; a restart loses queued and running jobs |
| directory | `packs/` in the deployment folder | the verified files of each pack release and the plug-in JARs, artifacts and definitions mounted read-only into `ofe`, `runner` and `ova` (PROJ-9); about three times a pack's size, at most a little over 1.5 GiB per pack | – | no, `up` downloads and verifies them again from `packs.yaml`, which needs GitHub; not in git |
| file | `secrets/postgres-password` | the password of the stack's PostgreSQL superuser `postgres` (256 random bits, base64url; mode `0600`, owner `10001:10001`; written once by `off-deploy setup`, PROJ-6); used only by PostgreSQL's first start, which also creates the roles below and reads all three passwords from their files (the container's `POSTGRES_PASSWORD` is only a placeholder, PROJ-10) | – | recommended, the same way as `secrets/token-keys`: PostgreSQL keeps the password it was created with |
| file | `secrets/ofc-db-password`, `secrets/ova-db-password` | the passwords of the roles `ofc` and `ova`, each owning its database (as above, PROJ-6) | – | recommended, as above: the roles keep the passwords they were created with |
| file | `secrets/ofc-health-token`, `secrets/ova-health-token` | the tokens for the OFC's and the OVA's `/health` (as above, PROJ-6); `off-deploy status` reads them | – | no: delete one, run `off-deploy setup` and `up` for a new one |
| file | `secrets/s3-secret-key` | the secret access key of `S3_ACCESS_KEY_ID`, only with `OFC_BLOB_STORE=s3`; provided by the operator with `off-deploy secret set s3-secret-key` (from standard input; mode `0600`, owner `10001:10001`), never by `setup` (PROJ-6) | – | no: the operator's store holds it; set it again after a restore |
| volume | `postgres-data` | the stack's PostgreSQL 19 with the databases `ofc` and `ova` (their content: the services' `docs/operations.md`); a volume of another major version is never converted | – | yes, by the backup service (PROJ-10) |
| volume | `ofc-blobs` | the OFC's artifact bytes with `OFC_BLOB_STORE=file` (default); with `s3` the operator's bucket holds them | – | yes, by the backup service (PROJ-10); a bucket is the operator's |
| file | `secrets/backup-password`, `secrets/backup-s3-secret-key` | the password of the restic repository and, for an S3 target, the secret access key of `BACKUP_S3_ACCESS_KEY_ID` (mode `0600`, owner `10001:10001`); provided by the operator with `off-deploy secret set`, never generated (PROJ-10) | – | **keep a copy outside the host**: without the password no backup can be restored; never part of a backup |
| file | `secrets/.release.json` | the release the stack last ran with, the last upgrade with the id of its backup, and the backups the retention keeps for upgrades (PROJ-11; no secrets; mode `0600`, owner `10001:10001`; written by `up`, `upgrade` and `rollback`); never in a backup, because it describes this host's volumes | – | no: without it the release is read from the stack's containers, but `off-deploy rollback` is no longer possible |
| volume | `backup-state` | the result of the last backup, the time of the next one, restic's cache of file lists and a lock (PROJ-10) | – | no: without it the service makes a backup at its next start |
| volume | `caddy-config`, `caddy-ca` | Caddy's autosave configuration; the copy of the internal root certificate the token server, the OFE, the OFC and the OVA read in local mode (written by `up` before the services start) | – | no, written again by `up` |
| volume | Caddy data (`caddy-data`) | the proxy's certificates (domain mode) and its internal certificate authority (local mode) | – | optional: domain mode obtains new certificates (subject to the CA's rate limits); in local mode a new internal CA means the services get the new root certificate on the next start |

- **Backup and restore:** up to each operator's deployment. What to back up is in the last column; what is lost without it:
  - without `.env`, `compose.override.yml`, `accounts.yaml` or `packs.yaml` the deployment has to be configured again by hand; that is why they belong in the deployment repository's git.
  - `secrets/` is never committed. The bundle's backup service includes it only if the operator opts in; otherwise the operator keeps a copy elsewhere. Losing `secrets/token-keys` means a new signing key: every outstanding token stops working and every client fetches a new one. Losing `secrets/client-secrets` means every client needs a new client secret. Losing the OFE's signing key `secrets/ofe-signing-key` makes earlier reports unverifiable; with `ofe-issuer.yaml` in git, `setup` and `up` refuse to replace it and ask for the backup.
  - Derived and rebuildable state (`jwks.json`, the OFE's OFC token, check-pack directories) needs no backup.
- **The stack's own state** (OFC and OVA databases, OFE data volume and key history, OFC blob store) is defined by the services' `docs/operations.md`, section 3, and is not restated here. The bundle's backup service backs it up the way those documents require; the job volume is not backed up, as the OFE's document says.

## 4. Health

Endpoints of the token server (PROJ-3):

- `/livez`: 200 while the process runs. The Compose healthcheck of the token server (bundle and test environment) uses it.
- `/readyz`: 200 when `signing-key` and `accounts` are up, otherwise 503; the body is only `ready` or `not ready`.
- `/health`: only with `Authorization: Bearer <token from HEALTH_TOKEN_FILE>`, otherwise 401 without details. JSON with `status` (`up`, `degraded` when only `jwks-published` is down, `down` with HTTP 503 when a critical component is down), `version` and `commit` (`APP_VERSION`, `GIT_COMMIT` of the image) and `checks`: per component `status` (`up`/`down`), `critical`, and `latencyMs` or `error`. The format is the one of OFE, OFC and OVA ([decision](decisions/PROJ-3-health-response-as-the-off-services.md)).
- Every component gets 3 s; one that does not answer is `down` with `error: "timeout"`, and the endpoint answers within about 3 s. Results are reused for 2 s, and concurrent requests share a running check.
- Without `HEALTH_TOKEN_FILE` the token server starts and `/health` always answers 401. A named file that is missing, unreadable or empty stops the start (`HEALTH_TOKEN_FILE_INVALID`); a `HEALTH_TOKEN` variable stops it too (`HEALTH_TOKEN_IN_ENVIRONMENT`).

| Component | Critical | What is checked | Errors |
|---|---|---|---|
| `signing-key` | yes | the signing-key file loads with at least one valid P-256 key (the JWKS is derived from the same file) | `key not loadable` |
| `accounts` | yes | `accounts.yaml` and `secrets/client-secrets` load, and every active account has exactly one hash and no hash belongs to another id (PROJ-4) | `accounts not loadable`, `accounts and secrets differ` |
| `jwks-published` | no | the JWKS fetched from `OFF_DEPLOY_PUBLIC_JWKS_URL` (HTTPS through the proxy, no redirects, at most 64 KiB, 2.5 s) holds exactly the public keys of the signing-key file | `not configured`, `timeout`, `connection failed`, `tls failed`, `status <code>`, `too large`, `not a JWKS`, `keys differ`, `ca file not loadable`, `own keys not loadable` |

A change of a component between up and down is logged once, with the file problem for `signing-key` and `accounts`; the log never holds the health token, key material or the request's `Authorization` header.

`off-deploy status` calls the `/health` of every service of the stack (OFE, OFC, OVA) and of the token server, each with its health token from `secrets/`, and prints one line per component. In local mode the OFE trusts the internal CA (PROJ-8), so its `gateway-jwks` is up as in domain mode; when the token server is down, the OFE keeps working with its cached keys and becomes `degraded` once they are older than 5 minutes. `up` waits for `/readyz` of the OFE (a connected, matching runner), the OFC, the OVA and the token server, and for the healthy containers of the proxy, PostgreSQL, `runner` and `token-refresh`.

**External dependencies not checked by the token server's `/health`:**

| Dependency | Used by | Why it is not a health component |
|---|---|---|
| OFE, OFC, OVA and PostgreSQL of the stack | the stack | each service has its own `/livez`, `/readyz` and `/health`; the token server does not depend on them, and `off-deploy status` shows them |
| Caddy (the stack's proxy) | services and clients reaching the token server | covered indirectly by `jwks-published`, which fetches the JWKS through the proxy; Caddy has no `/health` of its own in the convention's format |
| Docker Engine (host socket) | CLI | only the short-lived CLI container uses it; a CLI command that cannot reach it fails with exit code `4` |
| GHCR (service images, the `off-deploy` image) | CLI (`up`, `upgrade`, `rollback`), the host | needed only when pulling; a running stack does not depend on it; the command fails with exit code `4` |
| GitHub Releases and attestations (check packs: `api.github.com`, `github.com`, `release-assets.githubusercontent.com`) | CLI (`pack install`, `up` when pack files are missing) | needed only then, without an account (60 API requests per hour and address); the command fails with exit code `4` and changes nothing |
| Sigstore's trust root (`tuf-repo-cdn.sigstore.dev`) | CLI, to verify a pack's attestation | as above |
| The stack's OFC write API | CLI (`pack install`, `up` when a pack waits) | needed only then; the OFC's own `/health` covers it |
| Backup target (a path on the host or S3, through restic) | backup service | not used by the token server; a failed backup must not make a service unready. `off-deploy status` shows it as degraded with the reason, and the service logs it; heartbeats are up to the operator's deployment |
| ACME CA (Let's Encrypt or another, domain mode) and public DNS | Caddy | needed only when obtaining or renewing certificates; Caddy retries and logs failures |
| Maven Central (off-core and other libraries) | build only | not used at runtime |

## 5. Observability and watchdog

Logs, metrics, heartbeats and alerts are set up by each operator's deployment; here `observability.enabled` is `false` and `watchdog.provider` is `none`. The bundle ships no log or metrics stack. What off-deploy provides for them:

- **Logs:** one JSON line per event on stdout, with named events (token issued, client refused, key rotated, accounts reloaded) and `X-Request-Id`. Never tokens, client secrets, key material or claim values beyond `sub`. Built so far (PROJ-4): plain lines on stderr with `event=token_issued` (client id, audience, `kid`, request id) and `event=client_refused` (client id or `(not a valid client id)`, request id, reason `unknown_client`, `removed_client` or `wrong_secret`); a request without a valid `X-Request-Id` gets a generated one, which the answer carries. The JSON format is known debt (`docs/architecture.md`, section 9).
- **App metrics (`/metrics`):** off by default. `METRICS=on` in `.env` (PROJ-6) sets `OFE_METRICS_ENABLED` (PROJ-7), `OFC_METRICS_ENABLED`, `OVA_METRICS_ENABLED` and the token server's `OFF_DEPLOY_METRICS_ENABLED` to `true` on port `9464` and attaches the four services to the internal network `<STACK_NAME>-metrics`, which the operator's Prometheus container joins (targets `ofe:9464`, `ofc:9464`, `ova:9464`, `token-server:9464`); the runner has no network and never joins it; nothing is published on the host. The token server's metrics: `off_deploy_tokens_issued_total{audience}`, `off_deploy_clients_refused_total{reason}`, `off_deploy_http_requests_total{route,method,status}` (fixed routes, others `unmatched`), `off_deploy_build_info{version,commit}` and the JVM's metrics. No `sub` or client as a metric label.
- **Heartbeat:** `/readyz` (section 4).

## 6. Secrets

No Infisical project here: each operator's deployment provides the values. `off-deploy setup` generates them once into the deployment folder's `secrets/` (mode `0700`, owner `10001:10001`) with the modes and owners each service requires (so far `0600`, `10001:10001`), writing each to a temporary file in `secrets/` that it renames into place, and never overwrites them. `off-deploy check` checks type, mode and owner without reading them. The features that add secrets register them in the CLI (`FolderRegistration`). off-deploy reads them only from mounted files, never from environment variables.

| Name | Purpose |
|---|---|
| `HEALTH_TOKEN_FILE` | access to `/health` of the token server; in a deployment folder the file `secrets/token-server-health-token`, generated by `off-deploy setup` |
| `OFF_DEPLOY_TOKEN_KEYS_FILE` | the token signing keys (private JWKs); default `secrets/token-keys` in the deployment folder |
| `OFF_DEPLOY_CLIENT_SECRETS_FILE` | hashes of the client secrets |
| `postgres-password` | the stack's PostgreSQL superuser password, `secrets/postgres-password`, generated by `setup` (PROJ-6) |
| `ofc-db-password`, `ova-db-password` | the passwords of the database roles `ofc` and `ova`, generated by `setup`, mounted as `OFC_DATABASE_PASSWORD_FILE` and `OVA_DATABASE_PASSWORD_FILE` (PROJ-6) |
| `ofc-health-token`, `ova-health-token` | the OFC's and the OVA's `HEALTH_TOKEN_FILE`, generated by `setup` (PROJ-6) |
| `ofe-signing-key`, `ofe-health-token` | the OFE's `OFE_SIGNING_KEY_FILE` and `HEALTH_TOKEN_FILE`, generated by `setup` (PROJ-7) |
| `ofe-client-secret` | the client secret of the reserved account `ofe`, mounted only into `token-refresh` as `OFF_DEPLOY_REFRESH_CLIENT_SECRET_FILE`; `client add|secret|remove ofe` refuse it (`CLIENT_RESERVED`), `setup` generates it (PROJ-7) |
| `s3-secret-key` | the OFC's `OFC_S3_SECRET_ACCESS_KEY_FILE` with `OFC_BLOB_STORE=s3`; provided by the operator with `off-deploy secret set s3-secret-key` (e.g. `infisical secrets get S3_SECRET_KEY --plain \| off-deploy secret set s3-secret-key`); `check` and `up` exit 2 naming that command while it is missing. Run `off-deploy up` after changing it: the OFC is recreated with the new file (PROJ-6) |
| `backup-password` | the password of the backup repository; provided by the operator with `off-deploy secret set backup-password`, required with `BACKUP_TARGET` (PROJ-10). Another value later makes backups fail with "wrong password"; changing the password of an existing repository is not supported |
| `backup-s3-secret-key` | the secret access key of `BACKUP_S3_ACCESS_KEY_ID`, required only with an S3 target; provided the same way (PROJ-10) |

Not a secret, but read the same way: `OFF_DEPLOY_ACCOUNTS_FILE` names `accounts.yaml` when it is not in the deployment folder (the image's working directory `/deployment`).

Settings of the token server's tokens (PROJ-4), not secrets. The bundle passes them; the CLI derives them from the host names and `STACK_ORG` in `.env`. A missing one stops the start (`SETTING_MISSING`), an invalid one too (`SETTING_INVALID`):

| Name | Purpose |
|---|---|
| `OFF_DEPLOY_ISSUER` | `iss` of every token, the token server's public base URL, e.g. `https://auth.example.org/` |
| `OFF_DEPLOY_AUDIENCE_OFE`, `OFF_DEPLOY_AUDIENCE_OFC`, `OFF_DEPLOY_AUDIENCE_OVA` | `aud` of the tokens for each service, its public base URL, e.g. `https://ofe.example.org/`: an `https` URL ending in `/`, without user info, query or fragment |
| `OFF_DEPLOY_STACK_ORG` | the organisation of accounts without `org`; in `.env` the setting `STACK_ORG` (default: `DOMAIN` in lower case in domain mode, `local` in local mode) |

Settings of `off-deploy token refresh` (PROJ-7, the bundle's `token-refresh` service), not secrets; each is required (`SETTING_MISSING`, exit 2):

| Name | Purpose |
|---|---|
| `OFF_DEPLOY_REFRESH_TOKEN_URL` | the token endpoint, in the bundle `http://token-server:8080/token` on the private network |
| `OFF_DEPLOY_REFRESH_CLIENT_ID`, `OFF_DEPLOY_REFRESH_CLIENT_SECRET_FILE` | the client (`ofe`) and the file with its secret |
| `OFF_DEPLOY_REFRESH_AUDIENCE` | `ofe`, `ofc` or `ova`; the bundle uses `ofc` |
| `OFF_DEPLOY_REFRESH_TOKEN_FILE` | the token file it writes every 5 minutes (after a failure it keeps the file and tries again every 30 s); logs `event=token_refreshed` and `event=token_refresh_failed` with a reason, never the token or the secret |

Settings of the token server's health check (PROJ-3), not secrets:

| Name | Purpose |
|---|---|
| `OFF_DEPLOY_PUBLIC_JWKS_URL` | the HTTPS URL of the token server's JWKS as served through the proxy, e.g. `https://auth.example.org/.well-known/jwks.json`; checked by `jwks-published`. Unset: `jwks-published` is down with `not configured` and `/health` is `degraded`. Another scheme than `https` stops the start (`SETTING_INVALID`) |
| `OFF_DEPLOY_CA_FILE` | optional PEM file with extra CA certificates trusted for that fetch, in addition to the JDK's (e.g. Caddy's internal CA in local mode) |
| `APP_VERSION`, `GIT_COMMIT` | set by the image; reported by `/health` |

The convention's `HEALTH_TOKEN` variable is never read: the token comes only from the file named by `HEALTH_TOKEN_FILE`, as in the OFF services.

The secrets of the stack's services (OFE signing key, health tokens, database passwords, the OFE's OFC token) are listed in the services' own `docs/operations.md`, section 6; the bundle generates and mounts them the same way.

Secrets of the bundle's own parts, whose names the feature that builds them fixes and adds to this table:
- the PostgreSQL superuser password of the stack's `postgres` instance: `postgres-password` (PROJ-6, in the table above);
- the backup's credentials: `backup-password` and `backup-s3-secret-key` (PROJ-10, in the table above).

In CI only the release workflow uses secrets (PROJ-19): `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY`, the organisation's GitHub App that opens the pull request with the next version. They belong to the organisation and are passed by name to the publish stage.

## 7. Feature flags

- **OpenFeature + flagd:** not set up yet (the first feature that needs a flag sets it up).
- **File:** `flags/flags.json`, per-environment differences via targeting on `environment`.

## 8. Additional requirements

- **Availability target:** none for off-deploy; each operator decides for their stack.
- **Retention obligations:** none here. Backup retention of the bundle defaults to 7 daily, 4 weekly, 12 monthly and is a setting (`BACKUP_KEEP_DAILY`, `BACKUP_KEEP_WEEKLY`, `BACKUP_KEEP_MONTHLY`). The backup of an upgrade is kept besides them for 30 days or until the next upgrade has succeeded (PROJ-11). An artifact that was legally deleted stays in older backups until the retention removes them, and a restore brings it back.
- **Data location:** none imposed; each operator is the controller of their stack. The [operator guide](guide/data-protection.md) explains the EU considerations and what personal data the services hold.
- **Secrets as files:** every secret is a mounted file, as all OFF services require.
- **Customer requirements:** none.
- **Nothing private exposed** (PRD success criteria): PostgreSQL, the runner, the metrics ports (`9464`) and every `/health` are never published by the proxy or bound to a host port; only `/livez`, `/readyz`, the JWKS, `/token` and the services' public routes are. The bundle's Compose file and Caddyfile enforce it, and the stack end-to-end test checks it.
- **Restore onto a new host** (PRD success criteria): restoring the last backup together with `secrets/` gives back the same reports, evidence, policies and issuer key. Met by the bundle's backup service and `off-deploy restore`; the test `BackupIT` in CI proves it (PROJ-10), instead of the convention's weekly restore test on a host, which belongs to deployed projects.
- **The OFE's issuer identity** (PROJ-7): the OFE's issuer is its public URL `https://<OFE host>/` (with the port when `HTTPS_PORT` is not 443), and its key's `kid` must name it. If one of `MODE`, `DOMAIN`, `OFE_HOST` or `HTTPS_PORT` changes before the first `up`, the key names another issuer: `check` warns (`ISSUER_KEY_MISMATCH`), and `setup` and `up` move the old key to `secrets/ofe-signing-key.replaced-<UTC time>` (same mode and owner, never deleted) and generate one for the new issuer, printing one line with both issuers and the file. After the first `up`, `ofe-issuer.yaml` holds the issuer: a change is refused (`ISSUER_CHANGED`), and the record may be deleted only if no report was issued under it; the next `up` then replaces the key the same way. A moved-aside key can be put back by hand (rename it to `secrets/ofe-signing-key` and change the settings back); remove it once it is no longer needed. Local mode is for trying out: its reports carry a `localhost` issuer that nobody can reach from another machine, and `up` says so.
- **Job data in local mode** (PROJ-8): the OFE accepts jobs as in domain mode and downloads data only from public HTTPS addresses on port 443. A local file is refused, a private address ends the job with `DOWNLOAD_BLOCKED`. The bundle sets neither `OFE_DOWNLOAD_ALLOWLIST` nor `OFE_DOWNLOAD_CA_FILE`; an operator who sets them for `ofe` in `compose.override.yml` does so at their own risk, because everyone who may submit jobs then reaches those addresses.
- **Loss on restart:** queued and running OFE jobs and the job volume are not backed up; a restart or restore loses them. The [operator guide](guide/troubleshooting.md#a-restart-loses-jobs) says so.
- **Upgrades without a merge** (PRD success criteria): `off-deploy upgrade` changes only the release reference and runs, in this order, the check of the folder with the new release, the pull of all images, the backup, the change of the release reference, the migrations, the restart and the wait for `/readyz`; `off-deploy rollback --yes` brings back the previous release and restores the upgrade's backup (PROJ-11).
- **Host requirements:** Docker Engine 25.0 (API 1.44) or later on one `linux/amd64` host, and DNS names in domain mode; nothing else. The host needs no Compose plugin: the image brings its own Docker CLI and Compose plugin and drives the Engine through the socket (decided in issue #11). Minimum 8 GB RAM, 4 vCPU, 40 GB disk where Docker stores its data, `kernel.yama.ptrace_scope` 1 or higher (section 2). `off-deploy setup` and `off-deploy check` stop on another platform or an older Engine (`HOST_UNSUPPORTED`, exit 2) and warn below the sizes (`--strict` makes the warnings errors); the minimum Engine API version is stated in the CLI (`HostRequirements`). No arm64, no high availability, no several hosts.
- **Pinned images** (PROJ-19): every image in the bundle stands as `image: name:tag@sha256:<digest>` at each service that uses it, never `latest`; `scripts/check-bundle` checks it, because Dependabot updates only this form. The release notes list each service's version and the critical vulnerabilities known on the day of the release.
- **Updates** (PROJ-19): Dependabot proposes them once a week (`.github/dependabot.yml`): one pull request each for OFE, OFC and OVA, one per kind for everything else. The normal CI runs the whole stack test on them; nothing is merged automatically. If a new service version needs another setting, the test fails: add the change to the pull request or close it. Not proposed: new major versions of Java and PostgreSQL, factory-pipelines (the factory raises it itself) and the organisation's `tf-*` workflows. By hand, with version and SHA-256 in the `Dockerfile`: Docker CLI, Compose, restic and the PostgreSQL client.
- **Logs on the host:** Docker's log driver with rotation keeps the JSON lines; the bundle sets the rotation, the operator may change it with an override.

## 9. Deviations from the convention

| What | Instead of the convention | Reason | Date |
|---|---|---|---|
| none | – | – | 2026-12-11 |

## 10. Runbooks

- **Delivery:** the image `ghcr.io/open-fitness-framework/off-deploy` (CLI, token server, Compose bundle with pinned service images), published by the release workflow (below); none yet before the first release.
- **Release** (PROJ-19): `.github/workflows/release.yml` on the release component of factory-pipelines; the general flow is in the [component's guide](https://github.com/thorsten-reitz/factory-pipelines/blob/v0.5.0/java-release/README.md). Special here: the whole stack test runs with exactly the image that is published, and the images the bundle pins are scanned.
  1. **Prerequisites**, once, before the first rehearsal or release: section 11.
  2. **Prepare:** on a branch from the current `main`, run `scripts/release/prepare.py X.Y.Z` (needs git, a JDK and access to GitHub). It sets the version in the POMs and `README.md`, dates the changelog section, adds "Service versions" and "Manual steps", and writes the release's deployment folder as test data for the next release. If something is wrong it says so and changes no file. Read the section, commit (`chore(PROJ-19): release X.Y.Z`), open a pull request and merge it.
  3. **Rehearse** (optional): `git tag vX.Y.Z-rc.1 <commit>` and push the tag. The same run publishes to `off-deploy-rehearsal` and marks the GitHub release as a pre-release; it also needs the approval.
  4. **Tag:** `git tag vX.Y.Z <merge commit>` and push the tag. A wrong form, a commit that is not on `main` or a released version stops the run before anything is built.
  5. **Approve:** the run waits at the environment `release`. Look at the run's summary first: it lists the critical vulnerabilities per pinned image. They do not stop a release; you decide. Without the approval nothing is published.
  6. **Afterwards:** check the GitHub release and merge the pull request with the next `-SNAPSHOT` version. After the very first release, make the GHCR package `off-deploy` public at once: until then `BackupIT` fails in every CI run, because it starts its upgrade from the published release.
- **A release run failed** (PROJ-19): before the approval nothing is published. For an outage (registry, vulnerability database, GitHub) use "Re-run failed jobs". For an error in the code, fix it on `main`; the tag cannot be moved, so release the next patch version. After the approval, "Re-run failed jobs" finishes the release: what is already published is recognised and not pushed again. If only the job "Findings in the release notes" failed, run it again.
- **A bad release was published** (PROJ-19): never move or delete a tag or an image. Release a fixed patch version and say so at the top of the bad release's notes, with a link to the fixed one.
- **Patch release for an older line** (PROJ-19): the tagged commit has to be on `main`, so this works only as long as the fix can be released from there; `X.Y` then names the new patch, and higher lines stay as they are.
- **Dry run** (PROJ-19): every pull request that changes `.github/workflows/release.yml`, `.factory/release.json` or `scripts/release/` starts one; by hand with "Run workflow" on the workflow `release`. It does everything up to the approval and publishes nothing.
- **Turn backups on** (PROJ-10): set `BACKUP_TARGET` in `.env` to a folder on another disk (it has to exist; it is never created) or to `s3:https://<host>/<bucket>[/<path>]` with `BACKUP_S3_ACCESS_KEY_ID`; run `off-deploy secret set backup-password` (and `backup-s3-secret-key`), keep a copy of the password elsewhere, then `off-deploy up`. `BACKUP_SECRETS=on` puts `secrets/` into the backup: whoever has the backup and its password can then sign reports in the issuer's name. `off-deploy status` shows the last and the next backup, `off-deploy backup list` all of them.
- **Restore into the same stack** (PROJ-10): `off-deploy down`, `off-deploy restore latest` (shows what would be lost), then with `--yes`, then `off-deploy up`. After an interrupted restore run the same command again; until then `up` and `backup` refuse (`RESTORE_INCOMPLETE`).
- **Restore onto a new host** (PROJ-10): a folder with an `.env` that holds `OFF_DEPLOY_IMAGE`, `STACK_NAME` and the backup settings; `off-deploy secret set backup-password` (and `backup-s3-secret-key`); `off-deploy restore latest --yes`, `off-deploy setup`, `off-deploy up`. Without `BACKUP_SECRETS=on`, put `secrets/ofe-signing-key` back by hand before `setup`; clients then need new client secrets.
- **Start anew at a target whose repository is gone on purpose** (PROJ-10): the service refuses to create a second repository at a target it has used, because an unmounted disk looks the same. Run `off-deploy down`, remove the volume `<STACK_NAME>_backup-state`, then `off-deploy up`.
- **Upgrade** (PROJ-11): `off-deploy upgrade <X.Y.Z>`; or change `OFF_DEPLOY_IMAGE` in `.env` (by hand or through git) and run `off-deploy upgrade`. It needs `BACKUP_TARGET` or `--no-backup`, which gives up the way back. Commit `.env` afterwards. If it fails after the backup (`UPGRADE_FAILED`), fix the cause and run `off-deploy upgrade` again, or go back.
- **Roll back an upgrade** (PROJ-11): `off-deploy rollback` says to which release and backup it would go; `off-deploy rollback --yes` does it. Everything stored since that backup is lost; with `OFC_BLOB_STORE=s3` newer objects stay in the bucket without an entry in the OFC. After an interruption run it again; until then the other commands refuse (`ROLLBACK_INCOMPLETE`). Commit `.env` afterwards.
- **Deploy, rollback, incident:** runbooks of each operator's deployment, written down in the [operator guide](guide/README.md) (`off-deploy upgrade`, `off-deploy rollback`, `off-deploy status`). The runbooks above are the short form for this project; the guide is what operators read (PROJ-13).

## 11. One-time steps (human)

- [x] GitHub Actions allowed in the repo, GHCR not blocked (for PROJ-2; confirmed in the spec's prerequisites)
- [ ] Before the first rehearsal or release (PROJ-19): the GitHub environment `release` with the maintainer as required reviewer, limited to tags `v*`
- [ ] Before the first rehearsal or release (PROJ-19): a repository ruleset for tags `v*` with "Restrict updates" and "Restrict deletions", without bypass
- [ ] Before the first release (PROJ-19): the organisation's release app installed for off-deploy; its secrets `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY` come from the organisation. With it the checks of the next-version pull request start by themselves
- [ ] Right after the first release (PROJ-19): the GHCR package `off-deploy` made public, so that operators and the upgrade test can pull without credentials
- [x] The operator guide (PROJ-13, `docs/guide`) covers state (section 3), health components (4), secret names (6) and resources (2) for every operator's deployment

## 12. Check by the factory

- **Date:** 2026-12-11 (PROJ-1, issue #2)
- **Result:** gaps found and closed in this document; one contradiction aligned in `.factory/delivery.json`. No decision was left for the human: the operating mode, the data location and PITR were already decided, and no requirement needs this project to run the app itself.
- **Basis:** `docs/briefing.md`, `docs/PRD.md`, `docs/stack.md`, `docs/architecture.md`, `docs/design-system.md`, the specs of PROJ-2 and PROJ-3, `.factory/delivery.json`, `.factory/setup.json`, `.github/workflows/delivery.yml`, against the factory's operations conventions and the template for `docs/operations.md`. **No app code yet:** the repository holds only the skeleton (the Maven modules with one class), so the check used the briefing, PRD and `docs/stack.md` for everything that is still planned.
- **Checked items:**
  - **State:** off-deploy's own state completed in section 3 (added: `.env`, `compose.override.yml`, the OFE's OFC token, check-pack directories, Caddy data) with a backup decision per entry; the stack's state points to the services' documents instead of restating it. `state` in `.factory/delivery.json` stays empty.
  - **Dependencies:** the three health components stay as they are; every external dependency that is not a component is now listed in section 4 with the reason.
  - **Requirements:** availability, retention, data location and customer requirements were mapped already; added the operational requirements from the briefing and PRD that were missing (nothing private exposed, restore onto a new host, loss on restart, upgrades, host requirements, pinned images, log rotation) in section 8.
  - **Operating mode and tier:** "delivered, not deployed" confirmed; `environments` holds only `test`, `tier` stays `compose` as the schema requires, `backup`, `observability` and `watchdog` are off. A hosted demo stack is a non-goal of the PRD and would get its own deployment repository, so no question on the operating mode.
  - **Secrets:** the token server's three secret files are listed; added the planned secrets of the bundle's own parts (PostgreSQL superuser password, restic password and backup target credentials) with the feature that fixes their names. No secret value is committed in the repository (`.env` and `secrets/` are in `.gitignore`).
  - **Deviations:** none. Reading secrets from files (`…_FILE`) is a variant the template offers for delivered projects, not a deviation.
  - **`.factory/delivery.json`:** the `$schema` URL named the moving tag `v0`; it now names `v0.4.2`, the version the caller workflow and the check `delivery-config` pin.
