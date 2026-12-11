# Briefing: OFF deployment (`off-deploy`)

**Status:** draft for `/init`, 2026-12-11 · **Runs:** [`off-engine`](https://github.com/open-fitness-framework/off-engine) (OFE), [`off-catalogue`](https://github.com/open-fitness-framework/off-catalogue) (OFC), [`off-evaluator`](https://github.com/open-fitness-framework/off-evaluator) (OVA) · **Repository:** public under open-fitness-framework, Apache 2.0

## 1 Context

The Open Fitness Framework (OFF) reference implementation has three services on top of the shared library `off-core`:

| Component | Spec roles | Purpose |
| --- | --- | --- |
| OFF Engine (OFE) | Assessor, report issuer; snapshot binding | Runs fitness checks and issues signed reports. |
| OFF Catalogue (OFC) | Repository, discovery; profile and definition publication | Makes reports, profiles and definitions findable and retrievable. |
| OFF Evaluator (OVA) | Evaluator; trust policy store; request building | Builds evaluation requests and produces fitness decisions. |

None of the service repositories deploys anything. Each delivers an image, health endpoints, JSON logs and metrics, and leaves environments, hosts, secrets, TLS, backups and monitoring to "the combined deployment" (OFE `docs/architecture.md` section 1; each service's `docs/operations.md`).

`off-deploy` is the open-source way to run the whole OFF stack: OFE, OFC and OVA together on one host. It must be simple enough that many stakeholders can replicate it from this repository alone: issuers who run their own OFE, organisations that need a private catalogue, communities trying OFF out, and developers testing against a full stack.

The services as built do not work without a token source:
- the OFE's job API binds to loopback only;
- the OFC refuses all writes;
- the OVA's signed-in endpoints answer `503`.

So `off-deploy` ships a minimal token tool that implements the token contract the services check. Each service's `docs/operations.md` describes it, under the services' name for any token issuer, "gateway" (the `…_GATEWAY_…` settings).

**Border:** the token contract is the boundary of this project. Anything that sits in front of the services and issues tokens is out of scope: user management, sign-in, organisations, plans, quotas and metering. Such a token issuer can replace the token tool without any change to the stack (3.4).

## 2 Users

- **Self-hosting issuers**, who run one OFE that signs reports in their domain, publish them to their own OFC and give their customers' CI pipelines tokens to submit jobs.
- **Organisations that need a private catalogue**, for example for evidence with personal data (EUDR plot geometries), and run the whole stack for themselves.
- **Evaluating teams and communities**, who try OFF out locally or on a small server before committing to it.
- **Developers** of the OFF services, check packs and agents, who need a complete, realistic stack.
- **Operators** of all of the above: install, configure, add check packs, issue tokens, back up, restore and upgrade. They know Docker and a little Linux, not Java.
- **Machines** using a deployed stack: CI pipelines submitting OFE jobs, agents calling the OVA, the OFE publishing to the OFC.

## 3 Responsibilities and scope of the first version

The first version runs one OFE, one OFC and one OVA on one amd64 host with Docker Engine and the Compose plugin. Everything is configured from one settings file. Nothing outside this repository is required apart from the released images and, in domain mode, DNS names.

### 3.1 The stack

- **One Compose project**, with these services:
  - `proxy`: Caddy;
  - `ofe` and `runner`, both from the OFE image;
  - `ofc`;
  - `ova`;
  - `postgres`: one instance with separate `ofc` and `ova` databases and roles;
  - `token-refresh`: the token tool, keeping the OFE's OFC token fresh (3.4);
  - `backup` (3.6);
  - one-shot `ofc-migrate` and `ova-migrate`, which run before `serve`.
- **Pinned versions:** images are pinned by tag and digest, never `latest`. A release of this repo is one tested combination (3.7). The first version targets OFE 0.3.x, OFC 0.1.x and OVA 0.1.x.
- **What the services require, taken over unchanged.** Each service's `docs/operations.md` lists what the combined deployment must provide; the stack implements those lists rather than restating them:

  | Service | State | Secret files | Hardening and resources |
  | --- | --- | --- | --- |
  | OFE (ops sections 1, 3, 6) | data volume (reports, evidence, publications), key history; job volume not backed up | signing key, health token, OFC token: mode 0600, owner 10001 | runner: no network, read-only, no capabilities; identical read-only plug-in mounts in `ofe` and `runner`; runner heap set explicitly; host `kernel.yama.ptrace_scope ≥ 1` |
  | OFC (ops sections 3, 6) | `ofc` database; file blob store volume | health token, database password | 512 MB limit; `java.io.tmpdir` on disk |
  | OVA (ops sections 3, 6) | `ova` database | health token, database password | 1 GB, 1 vCPU; read-only `OVA_DEFINITIONS_DIR` |

- **The OFC stores blobs as files by default** (`OFC_BLOB_STORE=file`). An option switches it to any S3-compatible store; the OFC's object-lock rules then apply.
- **The OFE publishes every succeeded job to the stack's own OFC**, and its evidence links point at the OFC's copies (`OFE_EVIDENCE_BASE_URL`).
- **UI:** the OFC's own read-only pages (OFC PROJ-15) are the stack's UI. There are no accounts and no other UI.
- **Never published:** PostgreSQL, the runner, the metrics ports (9464), and `/health` outside the host.

### 3.2 Deployments, setup and configuration

- **A deployment is not a fork.** `off-deploy` is released like a product. A concrete deployment lives in a folder of its own, usually a small repository of its operator's, which holds only:
  - which `off-deploy` release it uses;
  - its settings file;
  - its list of check packs, with versions;
  - optionally a Compose override file for local changes (an extra volume, a different memory limit, an extra service);
  - its `secrets/` directory, which is never committed.

  Nothing in a deployment folder is a copy of a file of this repository. Every command takes the deployment folder as its working place and reads the release's files from the release itself. One host may run several deployments side by side, each with its own folder and Compose project name.
- **Everything an operator may change is a setting or an override.** If a real deployment needs to edit a file of the release, that is a missing setting and a bug in `off-deploy`.
- **wetransform's and every other operator's stacks work the same way:** a private deployment repository per stack, pointing at a public release.
- **One settings file** (`.env`) in the deployment folder, documented line by line. It holds:
  - mode (`domain` or `local`);
  - host names;
  - issuer identity;
  - operator details shown by the OFC (name, legal notice, privacy, contact);
  - resource sizes;
  - backup target.

  Every other setting is derived from these in the Compose file.
- **One setup command**, run once, which:
  - creates a new deployment folder with a commented settings file, an empty check-pack list and a `.gitignore` that keeps `secrets/` out of git;
  - checks the host prerequisites (Docker, Compose, architecture, `ptrace_scope`, free disk);
  - generates the OFE signing key and key history, the token tool's signing key, the health token and database passwords, into a `secrets/` directory with the owners and modes each service demands;
  - never overwrites an existing key. The OFE key is generated once because reports must stay verifiable.
- **A status command** that calls each service's `/health` with the health token and prints one line per component.
- **Secrets are files, never environment variables**, as every service requires. No external secrets store is needed.

### 3.3 TLS and routing

The services require HTTPS among themselves:
- the OFC fetches each issuer's JWKS over HTTPS only;
- the OFE publishes to the OFC over HTTPS only;
- the OFE fetches the token JWKS over HTTPS, or plain HTTP on loopback.

So TLS is part of the stack even on one host, and every internal call goes through the proxy.

- **Domain mode:** public DNS names for the OFE, the OFC and the OVA. Caddy obtains certificates automatically. Inside the Compose network, the public names resolve to the proxy (network aliases), so internal calls never leave the host. Those private addresses go on the services' fetch allowlists (`OFC_FETCH_ALLOWED_HOSTS`, `OVA_FETCH_ALLOWED_HOSTS`).
- **Local mode:** names under `.localhost`, with Caddy's internal certificate authority. Its root certificate is handed to every service's CA-file setting (`OFC_FETCH_CA_FILE`, `OFE_OFC_CA_FILE`, `OVA_FETCH_CA_FILE`), plus the OFE gateway CA setting that is still missing (section 8).
  - Reports signed in local mode name a `.localhost` issuer and are for trying OFF out only. The setup says so.
- **Routes** follow what the services' operations docs require:
  - **Public:**
    - the OFE's issuer JWKS and OpenAPI;
    - the OFC's read API, pages and `/artifacts/sha256/*`;
    - the token tool's JWKS;
    - `/livez` and `/readyz`.
  - **With a token:**
    - the OFE job API;
    - OFC writes;
    - the OVA API.
  - **Proxy behaviour:**
    - body limit at least 64 MiB;
    - request bodies are never re-encoded;
    - `X-Forwarded-For` is always set by the proxy;
    - `X-Request-Id` is passed through or generated.
- **The issuer identity is permanent.** The OFE's issuer URI and the OFC's public base URL end up in signed reports. The docs tell operators to choose them before the first real report.

### 3.4 Token tool

A small Java tool in this repository, built on `off-core`, released as its own image from this repository.

- **What it is:**
  - a CLI that holds one signing key (ES256) and mints tokens;
  - its JWKS, a static file served by the proxy at a public URL;
  - its accounts file, which names accounts and their roles.

  It has no user management, no login and no UI.
- **Tokens meet the contract the services already check** (OFE, OFC and OVA `docs/operations.md`, sections 6 and 8):
  - one fixed `iss`;
  - one `aud` per service (`OFE_GATEWAY_AUDIENCE`, `OFC_…`, `OVA_…`), so a token for one service is refused by the others;
  - short `exp`;
  - roles `ofe:submit`, `ofc:publish`, `ova:evaluate`, `ova:policy-admin`;
  - `sub` and `org`: for the OFE and the OFC, `sub` is the organisation. For the OVA, `sub` is the person or machine, with `org` added;
  - an optional publisher label claim for the OFC.
- **Commands:**
  - `mint`: account, service and lifetime;
  - `accounts`: list, add, remove;
  - `rotate`: publishes the new key in the JWKS before signing with it, and keeps the old key until its tokens have expired, so no `401` follows;
  - `jwks`: writes the JWKS file.
- **The OFE's own token:** `token-refresh` keeps `OFE_OFC_TOKEN_FILE` filled with a valid `ofc:publish` token for the issuer organisation, replacing it before it expires.
- **Remote clients**, such as a requester's CI pipeline, get tokens the operator mints and hands over. How long such tokens may live is an open question (section 9).
- **Replaceable:** an operator may switch the token tool off and point the three `…_GATEWAY_…` settings at any identity provider that meets the contract. The docs show how.

### 3.5 Check packs

A check pack such as `off-checks-inspire-tn` must reach three places, and today nobody does all three:
- the OFE: the plug-in JAR and its artifacts directory, identical in `ofe` and `runner`, with the JAR's SHA-256 on `OFE_PLUGIN_ALLOWLIST`;
- the OVA: its definitions in `OVA_DEFINITIONS_DIR`;
- the OFC: its definitions published, because the OFE never publishes third-party definitions (OFE ops section 10).

`off-deploy` does all three in one step:
- **One command installs a released pack** and records it in the deployment's check-pack list, so the list alone can rebuild the pack directories after a restore or upgrade:
  1. downloads it from GitHub Releases;
  2. checks `SHA256SUMS` and the attestation;
  3. unpacks it into the shared read-only directories;
  4. updates the allowlist;
  5. publishes the definitions to the stack's OFC with an `ofc:publish` token, but never the ISO schemas that the pack's docs say must not be republished;
  6. restarts `ofe`, `runner` and `ova` together.
- **Removing a pack** is the reverse, apart from the OFC, where artifacts are immutable.
- **Compatibility:** the command refuses a pack whose declared minimum OFE version the pinned OFE does not meet.
- **Trust:** the docs warn that a plug-in JAR is as trusted as the OFE's signing key.

### 3.6 Backup and restore

- **A `backup` service** runs restic on a schedule (daily by default) to any restic target: a local path, SFTP or S3.
  - It backs up:
    - a dump of the `ofc` and `ova` databases;
    - the OFE data volume and key history;
    - the OFC blob volume, after the database so the blobs are at least as new;
    - the check configuration and the `secrets/` directory, the latter only if the operator opts in.
  - Retention defaults to 7 daily, 4 weekly and 12 monthly.
- **A restore command** restores a chosen snapshot into a stopped stack in the order the services require (OFC ops section 3). A restore test in CI proves it.
- **Not backed up:** the job volume and the OFE's in-memory jobs. Restarts lose queued and running jobs; the docs say so.

### 3.7 Upgrades and releases

- **A release of `off-deploy` is a tested set of image digests** plus the Compose file, the commands and the token tool, all under one version. It has a stable download that a deployment folder can reference (section 9). Release notes list each service's version and any manual step.
- **Compatibility of deployment folders:** within a major version, a release reads every deployment folder that an earlier release of that major version wrote. A new setting gets a default. A renamed or removed setting is reported by name with what to do, and never ignored silently.
- **An upgrade command** changes the deployment folder's release reference and then runs, in this order:
  1. backup;
  2. pull;
  3. run `ofc migrate` and `ova migrate` from the new images;
  4. restart `ofe` and `runner` together (runner protocol);
  5. wait for every `/readyz`.

  Rollback means the previous release plus a restore, because migrations follow expand/contract but are not reversed.
- **Renovate** proposes new service versions. CI (section 5) decides whether they become a release.

### 3.8 Logs and metrics

- **Logs:** all services log JSON lines to stdout, kept by Docker's log driver with rotation. `off-deploy` ships no log or metrics stack.
- **Metrics:** an optional Compose profile enables the services' metrics ports on an internal network for an operator's own Prometheus. The docs show the Grafana Alloy setup the services were built for.

### 3.9 Documentation for people replicating it

- **A README quick start:** from a fresh host to a first signed report, evaluated by the OVA, in local mode and in domain mode.
- **An operator guide:**
  - setting up a deployment repository, and what goes into git and what doesn't;
  - settings and Compose overrides;
  - tokens and accounts;
  - check packs;
  - backup and restore;
  - upgrades;
  - replacing the token tool with an identity provider.
- **`docs/operations.md`** from the Software Factory template, as in the service repositories.

## 4 Out of scope for the first version

- Anything in front of the services beyond the token tool: user management, sign-in, organisations, plans, quotas, metering and a portal UI (section 1, border).
- Several OFE instances (issuers) in one stack: a second issuer runs a second stack.
- High availability, several hosts, Kubernetes or Helm.
- arm64 hosts: the OFC image is amd64 only.
- An external key store for the OFE signing key (a future OFE feature).
- A bundled monitoring stack, alerting or heartbeats.
- A separate discovery UI.
- Federation with, or publishing to, the public OFF catalogue (section 9).

## 5 Constraints

- **Simplicity first:** the only host requirements are Docker Engine with the Compose plugin and, in domain mode, DNS names. No GitHub account, secrets store, SSH deploy chain or factory host tooling is required to run the stack. Every addition must be weighed against that.
- **The services as built are fixed:** `off-deploy` configures them only through their documented settings. Where a setting is missing, the fix belongs in the service repository (section 8), not in a workaround here.
- **Token contract:** fixed by the services as built; the token tool must not extend it.
- **factory-pipelines** is used for this repository's own CI: checks, Renovate, and an end-to-end test that brings the stack up and runs one job, publication and evaluation. Its deploy tiers assume one repository builds and runs one image, which does not fit a bundle of released images. Running a stack on factory-managed hosts through the `compose` tier would first need that tier to accept released images (section 8).
- **Token tool:** Java 21 on `off-core`, like the services; Maven; an image built with the factory-pipelines release component.
- **Data protection:** the operator of a stack is the controller. The docs point out what the OFC stores (publisher `sub`s and labels, public evidence) and that the OFC's publisher terms apply.

## 6 Success criteria

- **A first report in under 30 minutes:** on a fresh amd64 host, an operator who follows the quick start goes through these steps with no edit outside the settings file:
  1. installs the stack in local mode;
  2. installs `off-checks-inspire-tn`;
  3. mints a requester token and submits a job;
  4. gets a signed report that the stack's OFC holds with its evidence;
  5. gets a fitness decision from the OVA for it.
- **The same in domain mode** with real certificates. A report from it verifies anywhere, using the public issuer JWKS.
- **Tokens:**
  - a token for one service is refused by the other two;
  - unauthenticated writes get `401`;
  - public reads work without a token;
  - a key rotation during the run causes no `401`.
- **Nothing private is exposed:** no metrics port, database or `/health` is reachable from outside the host.
- **Restore works:** restoring the last backup onto a new host gives back the same reports, evidence, policies and issuer key. A report issued before the backup still verifies afterwards.
- **Upgrades work:** an upgrade from the previous release keeps all data and needs no manual step beyond the release notes.
- **Upgrades need no merge:** a deployment folder made with the previous release, including a Compose override, is upgraded by changing its release reference only. No file in it is edited by hand.
- **CI** runs the first criterion (local mode) for every change and every proposed image update.

## 7 Candidate feature map

| # | Feature | Depends on |
| --- | --- | --- |
| 1 | Compose stack: proxy, OFC, OVA, PostgreSQL, migrations, domain mode | — |
| 2 | Deployment folder, setup and status commands: release reference, settings file, Compose override, host checks, keys and secrets with correct modes | 1 |
| 3 | Token tool: CLI, accounts file, JWKS, rotation; its image | — |
| 4 | OFE and runner in the stack: token wiring, publishing to the OFC, `token-refresh` | 1, 2, 3 |
| 5 | Local mode with Caddy's internal CA | 4, OFE gateway CA setting (section 8) |
| 6 | Check pack install and removal | 4 |
| 7 | Backup and restore with restic, restore test | 1, 4 |
| 8 | Releases, version set, stable download, upgrade command, compatibility of deployment folders, Renovate | 1, 2, 4 |
| 9 | End-to-end CI on factory-pipelines | 4, 5, 6 |
| 10 | Quick start and operator guide | all |

## 8 Changes needed in other repositories

| Repository | Change | Needed for |
| --- | --- | --- |
| off-engine | a CA-file setting for the gateway JWKS (today HTTPS with the JDK trust store, or HTTP on loopback only) | local mode |
| off-engine, off-catalogue, off-evaluator | one rule for secret-file modes and owners (the OFE demands 0600, the OFC's test setup mounts 0444) and the same `/readyz` body | one setup command for all three |
| off-catalogue, off-evaluator | READMEs still say "in development" or "not yet implemented" | the quick start's links |
| off-checks-inspire-tn | a release (0.1.1) that supports OFE 0.3.x; a declared minimum OFE version that the install command can read | 3.5, success criteria |
| off-engine, off-evaluator and the other OFF briefings | replace `off-deploy-light` with `off-deploy` and drop "light" as a name | consistency |
| factory-pipelines | optional: a deploy tier that runs released images, so a stack can run on factory-managed hosts | a hosted demo, not v1 |

## 9 Open questions for `/init`

- **Token lifetimes and remote clients:** short-lived tokens suit `token-refresh`, but a requester's CI pipeline outside the host cannot mint its own. Options:
  - longer-lived tokens per account, revoked by rotating keys;
  - a tiny client-credentials endpoint in the token tool.

  The recommendation is longer-lived tokens with a documented maximum in v1, since the endpoint makes the tool a server.
- **Publishing to the public OFF catalogue** instead of the stack's own OFC: possible by pointing `OFE_OFC_BASE_URL` at it with a token that catalogue's operator issues. Whether `off-deploy` supports this in v1, and who keeps that token fresh, is open. The recommendation is to document it, not automate it.
- **Default sizes for a small host:** memory for the runner and OVA, PostgreSQL settings, and the job volume (a 5 GB GML snapshot needs about 12 GB of free disk).
- **Proxy:** Caddy is assumed for automatic certificates and its internal CA. Confirm.
- **Where the setup, status, install, backup and upgrade commands live:** shell scripts, a small CLI in the token tool's image, or `docker compose run` services. The recommendation is one small CLI in the tool image, so the host needs nothing but Docker.
- **How a deployment folder references a release:**
  - a versioned `off-deploy` image that carries the Compose file and the commands, so the reference is one image tag and digest (fits the CLI-in-image recommendation);
  - a tagged release archive;
  - a Git tag used as a submodule.

  The recommendation is the image. Renovate in a deployment repository can then propose upgrades like any other image update.
- **Versioning of `off-deploy`:** semantic versioning of its own, because the major version promises compatibility of deployment folders (3.7), independent of the services' versions.
