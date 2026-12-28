# Product Requirements Document

> Created with `/init` on 2026-12-11 from [`docs/briefing.md`](briefing.md). Runs [`off-engine`](https://github.com/open-fitness-framework/off-engine) (OFE), [`off-catalogue`](https://github.com/open-fitness-framework/off-catalogue) (OFC) and [`off-evaluator`](https://github.com/open-fitness-framework/off-evaluator) (OVA). Builds on [`off-core`](https://github.com/open-fitness-framework/off-core).

## Vision

`off-deploy` is the open-source way to run the whole Open Fitness Framework (OFF) reference implementation as one stack on one host: an OFE that issues signed fitness reports, an OFC that makes them findable, and an OVA that turns them into fitness decisions. It must be simple enough for many stakeholders to replicate from a public release alone, with nothing but Docker on the host.

The services deploy nothing themselves and accept writes only with tokens from a token issuer. `off-deploy` adds what is missing between released images and a working stack: TLS and routing, a minimal token issuer, keys and secrets, check packs, backups and upgrades. It is released like a product: a concrete deployment is a small folder of its own that names a release, never a fork.

## Target group

- **Self-hosting issuers**, who run one OFE that signs reports in their domain, publish to their own OFC and give their customers' CI pipelines access to submit jobs.
- **Organisations that need a private catalogue**, for example for evidence with personal data, and run the whole stack for themselves.
- **Evaluating teams and communities**, who try OFF out locally or on a small server.
- **Developers** of the OFF services, check packs and agents, who need a complete, realistic stack.
- **Operators** of all of the above. They know Docker and a little Linux, not Java.
- **Machines** using a stack: CI pipelines submitting OFE jobs, agents calling the OVA, the OFE publishing to the OFC.

## Core functions (roadmap)

The first version runs one OFE (with its check runner), one OFC and one OVA on one amd64 host, behind Caddy, with PostgreSQL and a file blob store, configured from one settings file in a deployment folder. It ships one versioned image, `off-deploy`, holding the Compose bundle, an operator CLI (setup, status, check-pack install, backup and restore, upgrade) and a token server that mints tokens for the services' token contract and serves its JWKS and a client-credentials endpoint. It runs in two TLS modes: real domains with automatic certificates, and a local mode for trying OFF out. The feature list is in [`features/INDEX.md`](../features/INDEX.md).

## Success criteria

- **A first report in under 30 minutes:** on a fresh amd64 host, an operator following the quick start, with no edit outside the settings file:
  1. sets up a deployment in local mode;
  2. installs `off-checks-inspire-tn`;
  3. registers a requester client, gets a token from the client-credentials endpoint and submits a job;
  4. gets a signed report that the stack's OFC holds with its evidence;
  5. gets a fitness decision from the OVA for it.
- **The same in domain mode** with real certificates; a report from it verifies anywhere through the public issuer JWKS.
- **Tokens:** a token for one service is refused by the other two; unauthenticated writes get `401`; public reads work without a token; a key rotation during a run causes no `401`; a removed client gets no new token.
- **Nothing private is exposed:** no metrics port, database, runner or `/health` is reachable from outside the host.
- **Restore works:** restoring the last backup, together with `secrets/`, onto a new host gives back the same reports, evidence, policies and issuer key, and a report issued before the backup still verifies.
- **Upgrades work and need no merge:** a deployment folder made with the previous release, including a Compose override, is upgraded by changing its release reference only, keeps all data and needs no step beyond the release notes.
- **CI** runs the first criterion in local mode for every change and every proposed service update, with stand-ins for GitHub and for the sample data's server; the real check pack is also installed from GitHub (PROJ-12).

## Constraints

- **Language and build:** Java 21 minimum, Maven Wrapper, multi-module; same quality gates and release component as the sibling OFF repositories. Details in [`docs/stack.md`](stack.md).
- **Dependencies:** `org.open-fitness-framework:off-core` as a released version from Maven Central only (0.3.0 at `/init`) for strict JSON and ES256 signing. The stack pins released service images by tag and digest: OFE 0.4.x, OFC 0.1.x, OVA 0.1.x.
- **Simplicity:** the only host requirements are Docker Engine with the Compose plugin and, in domain mode, DNS names. No GitHub account, secrets store, SSH deploy chain or factory host tooling is needed to run a stack. Every addition is weighed against that.
- **The services as built are fixed:** `off-deploy` configures them only through their documented settings. A missing setting is fixed in the service repository (briefing section 8), not worked around here.
- **Token contract:** fixed by the services as built; the token server must not extend it. Anything beyond it (user management, sign-in, organisations, plans, quotas, metering) is out of scope; such an issuer can replace the token server without changing the stack.
- **Deployments are folders, not forks:** a deployment folder holds the release reference (`off-deploy` image tag and digest), the settings file, `accounts.yaml`, the check-pack list, an optional Compose override and an uncommitted `secrets/`. Anything an operator needs to change is a setting or an override. Within a major version every release reads the folders earlier releases wrote.
- **Versioning:** `off-deploy` has its own semantic version, independent of the services'; the major version promises compatibility of deployment folders.
- **Host size:** defaults fit 8 GB RAM, 4 vCPU and 40 GB disk with small snapshots; the docs recommend 16 GB and about 12 GB free disk per concurrent 5 GB GML job. All sizes are settings.
- **Data protection:** GDPR, with the operator of each stack as controller. `off-deploy` itself stores only account names, roles and hashed client secrets. The docs point out what the OFC stores (publisher `sub`s and labels, public evidence) and that evidence must not contain personal data. No data location is imposed; the docs explain the EU considerations.
- **Hosting:** none in this project. Stacks are run by operators from their deployment folders. See [`docs/operations.md`](operations.md).
- **UI language(s):** English only, no i18n: CLI messages, settings-file comments, token server responses and the operator docs. The stack's only web pages are the OFC's own.
- **Schedule:** no fixed date. The first release is made when the quick-start criterion passes in CI.
- **Follow-ups in other repositories** (not built here, briefing section 8):
  - `off-engine`: a CA-file setting for the gateway JWKS (needed for local mode);
  - `off-engine`, `off-catalogue`, `off-evaluator`: one rule for secret-file modes and owners, and the same `/readyz` body;
  - `off-catalogue`, `off-evaluator`: READMEs still say "in development" or "not yet implemented";
  - `off-checks-inspire-tn`: a release supporting OFE 0.3.x, with a declared minimum OFE version;
  - the other OFF briefings and architecture docs: replace `off-deploy-light` with `off-deploy`.

## Non-goals

- Anything in front of the services beyond the token server: user management, sign-in, organisations, plans, quotas, metering, a portal UI.
- Several OFE instances (issuers) in one stack.
- High availability, several hosts, Kubernetes or Helm; arm64 hosts.
- An external key store for the OFE signing key.
- A bundled monitoring stack, alerting or heartbeats.
- A discovery UI beyond the OFC's own pages.
- Automated publishing to the public OFF catalogue or federation with it; the operator guide documents the manual setting only.
- Running a hosted stack (staging, production, demo) from this repository.
