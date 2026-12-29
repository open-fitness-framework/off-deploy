# Changelog

All notable changes to off-deploy, in the format of [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Versions follow [Semantic Versioning](https://semver.org/): within a major version a deployment folder of an earlier release keeps working.

Changes go under "Unreleased". `scripts/release/prepare.py` turns them into the release's section and adds the versions of the services. Steps an operator has to do by hand for the upgrade go under a heading "Manual steps" (third level) there.

## [Unreleased]

## [0.1.0] - 2026-12-29

### Added

- The stack: OFF Engine (OFE), OFF Catalogue (OFC), OFF Evaluator (OVA), PostgreSQL and Caddy in one Docker Compose project, started from a deployment folder with `off-deploy setup`, `check`, `up`, `down`, `status` and `logs`.
- TLS with automatic certificates for a domain, and a local mode with an internal certificate authority (`off-deploy ca`).
- A token server for the short-lived tokens of the services, with accounts managed by `off-deploy client`.
- Check packs, installed with `off-deploy pack install` after a check of their origin.
- Backups to a folder or an S3 store, on a schedule and with `off-deploy backup`, and `off-deploy restore`.
- `off-deploy upgrade` and `off-deploy rollback`.
- A quick start in the README from an empty server to the first fitness decisions, and an operator guide with one page per task (`docs/guide`).
- `off-deploy version` shows the release and the commit it was built from.

### Service versions

| Service | This release |
|---|---|
| OFE (off-engine) | 0.4.0 |
| OFC (off-catalogue) | 0.1.1 |
| OVA (off-evaluator) | 0.1.0 |
| Caddy | 2.11.9 |
| PostgreSQL | 19.0 |

### Manual steps

None
