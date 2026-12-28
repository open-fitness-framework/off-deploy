# Features

> Central overview. `/init` creates the feature map, `/write-spec` the specs, the factory maintains the status.

Next free ID: PROJ-20

| ID | Feature | Type | Status | Folder |
|----|---------|------|--------|--------|
| PROJ-1 | Conventions check | Platform | Done | [PROJ-1-conventions-check](PROJ-1-conventions-check/) |
| PROJ-2 | CI and test environment | Platform | Done | [PROJ-2-ci-test](PROJ-2-ci-test/) |
| PROJ-3 | Health check | Platform | Done | [PROJ-3-health-check](PROJ-3-health-check/) |
| PROJ-4 | Token server: accounts, client-credentials endpoint, minting, two-phase key rotation | Product | Done | [PROJ-4-token-server](PROJ-4-token-server/) |
| PROJ-5 | Deployment folder: host wrapper, `setup` and `check`, settings and secrets registry, release reference, host checks | Product | Done | [PROJ-5-deployment-folder](PROJ-5-deployment-folder/) |
| PROJ-6 | Compose stack: Caddy, OFC, OVA, PostgreSQL, file or S3 storage, domain and local mode at the edge, `up`/`down`/`logs`/`status`, `secret set`, metrics profile | Product | Done | [PROJ-6-compose-stack](PROJ-6-compose-stack/) |
| PROJ-7 | OFE and runner in the stack: issuer key and identity, token wiring, publishing to the OFC, `token-refresh` | Product | Done | [PROJ-7-ofe-in-the-stack](PROJ-7-ofe-in-the-stack/) |
| PROJ-8 | Local mode for the OFE: trusting Caddy's internal CA | Product | Done | [PROJ-8-local-mode-for-the-ofe](PROJ-8-local-mode-for-the-ofe/) |
| PROJ-9 | Check packs: install, remove, list | Product | Done | [PROJ-9-check-packs](PROJ-9-check-packs/) |
| PROJ-10 | Backup and restore with restic | Product | Planned | [PROJ-10-backup-and-restore](PROJ-10-backup-and-restore/) |
| PROJ-11 | Upgrade and rollback of a stack, compatibility of deployment folders | Product | Planned | [PROJ-11-upgrade-and-rollback](PROJ-11-upgrade-and-rollback/) |
| PROJ-12 | Stack end-to-end test in CI (the quick start in local mode) | Product | Planned | [PROJ-12-quick-start-end-to-end](PROJ-12-quick-start-end-to-end/) |
| PROJ-13 | Quick start and operator guide | Product | Planned | [PROJ-13-quick-start-and-operator-guide](PROJ-13-quick-start-and-operator-guide/) |
| PROJ-14 | Native secrets-store source (Infisical) for operator-provided secrets | Product | Roadmap | |
| PROJ-15 | Rotation of the OFE's issuer key through the CLI | Product | Roadmap | |
| PROJ-16 | Check packs from private GitHub repositories | Product | Roadmap | |
| PROJ-17 | Local data folder: jobs on files of the operator's own machine in local mode | Product | Roadmap | |
| PROJ-18 | Backups to an SFTP server | Product | Roadmap | |
| PROJ-19 | Publishing releases: release workflow, version set in the release notes, Dependabot for service images and libraries | Platform | Planned | [PROJ-19-publishing-releases](PROJ-19-publishing-releases/) |

**Build order:**
```
P0: PROJ-1 → PROJ-2 → PROJ-3
P1: PROJ-5 (starts once PROJ-2 is done) → PROJ-4 (needs PROJ-3, PROJ-5) · PROJ-6 (needs PROJ-4, PROJ-5) → PROJ-7 (needs PROJ-4, PROJ-6)
P2: PROJ-8 (needs PROJ-7 and OFE 0.4.0, which has the gateway CA setting) · PROJ-9 (needs PROJ-7) · PROJ-10 (needs PROJ-7, PROJ-9)
P3: PROJ-19 (before the first release) · PROJ-11 (needs PROJ-9, PROJ-10) · PROJ-12 (needs PROJ-8 to PROJ-10) → PROJ-13 (needs PROJ-10 to PROJ-12)
Later: PROJ-14 (needs PROJ-6) · PROJ-15 (needs PROJ-7, PROJ-10) · PROJ-16 (needs PROJ-9) · PROJ-17 (needs PROJ-8) · PROJ-18 (needs PROJ-10)
Product features start once PROJ-2 is done.
```

**Status:** Roadmap (no spec yet) → Planned (spec written) → Done (merged). Progress in between is shown on the board.
