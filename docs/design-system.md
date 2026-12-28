# Design System: CLI, Settings and API Guide

> Decided with `/init` on 2026-12-11. off-deploy has no graphical UI. Its "design" is the operator CLI, the settings file and deployment folder, and the token server's HTTP API. The factory follows this guide for every command, setting and endpoint. It follows the OFE's guide wherever the two overlap.

## Principles

1. **Operators first.** The reader knows Docker and a little Linux, not Java or OFF internals. Every message says what happened and what to do next.
2. **Nothing silent.** A setting that is unknown, renamed, removed or invalid is reported by name. Nothing is fixed up or ignored quietly.
3. **Safe by default.** Secrets never appear in output. Keys are never overwritten. Destructive steps need `--yes`.
4. **Same words as OFF.** Roles and artifacts are named as in the specification and `off-design` ("issuer", "report", "trust policy", "check pack"). No synonyms of our own.
5. **Small surface.** Few commands, few settings; every setting has a safe default unless it is identity (host names, issuer).

## CLI (`off-deploy`)

- **Commands:** `setup`, `check`, `status`, `up`, `down`, `logs`, `ca`, `config`, `secret set`, `pack install|remove|list|schema`, `token mint|jwks|rotate|serve|refresh` (`token refresh` runs as the stack's `token-refresh` service), `client add|secret|remove|list`, `backup`, `backup list`, `restore`, `upgrade [<version>]`, `rollback`, `version`, `wrapper`. Each command works on the deployment folder given by `--dir` (default: the current directory).
- **Output:** results to stdout; diagnostics and progress to stderr, never parsed. Human-readable by default; `--json` gives one JSON document.
- **Messages:** one line per problem: `ERROR <CODE>: <what happened>. <what to do>.`, for example `ERROR SETTING_UNKNOWN: OFC_HOSTNAME is not a setting (did you mean OFC_HOST?). Fix the name in .env.` Codes are `UPPER_SNAKE_CASE`, in one documented enum.
- **Exit codes:**
  - `0` success;
  - `1` the command ran but the stack is not healthy (`status`, `up`, `upgrade` and `rollback` waiting for `/readyz`), a backup failed or a check pack was refused;
  - `2` usage error or invalid settings, accounts or pack list;
  - `3` internal error;
  - `4` a dependency is unreachable (Docker, the registry, GitHub Releases, Sigstore's trust root).
- **No interactive prompts.** Destructive steps (`restore`, `rollback`, `pack remove`, `token rotate`, `client remove`) refuse without `--yes` and say what they would do.
- **Secrets in output:** only `client add` and `client secret` print a client secret, once each, and say it cannot be shown again. Tokens printed by `token mint` go to stdout only, never to logs.
- **Secrets as input:** a secret the operator provides (e.g. `s3-secret-key`) is piped into `off-deploy secret set <name>` from standard input; a value as an argument or typed at a terminal is refused, and the value is never printed.

## Deployment folder and settings

- **Files:** `.env` (settings), `accounts.yaml`, `packs.yaml`, optional `compose.override.yml`, `secrets/` and `packs/` (never committed), `.gitignore`. `setup` writes them with comments; nothing else in the folder comes from the release.
- **Settings file:** one `KEY=value` per line, grouped under comment headings (Identity, Hosts and TLS, Operator details, Resources, Backup). Every line has a comment above it saying what it does, its default and an example. Names are `UPPER_SNAKE_CASE` without a service prefix where they are off-deploy's own (`MODE`, `OFE_HOST`, `BACKUP_TARGET`); sizes in bytes or with `M`/`G` suffixes, durations in ISO 8601, as in the OFE.
- **Release reference:** one line, `OFF_DEPLOY_IMAGE=ghcr.io/open-fitness-framework/off-deploy:X.Y.Z@sha256:…`, the only thing `upgrade` and `rollback` change in the committed files. Another command never starts a release the stack did not last run with (`RELEASE_CHANGED`).
- **Changed settings:** within a major version a folder of an earlier release keeps working. A renamed setting still applies under its old name (warning `SETTING_RENAMED`; both names set is an error), a removed one is ignored with a warning (`SETTING_REMOVED`), a missing one has its default. The feature that owns the setting registers the old name.
- **Check packs:** `packs.yaml` is written by the `pack` commands only (`setup` creates it empty). `PACK_OWNERS` in `.env` lists the GitHub owners whose packs may be installed, separated by commas (default `open-fitness-framework`). A pack is named `<name>@<version>` or `<owner>/<name>@<version>`, always with an exact version. No option or setting skips the check of a pack's origin. Commands, codes and the rules for pack releases: [check-packs.md](check-packs.md).
- **Backups:** `BACKUP_TARGET` is an absolute path on the host or `s3:https://<host>/<bucket>[/<path>]`; empty means no backups. `restore <id|latest>` says what would be lost and needs `--yes`. A restore never overwrites a file of the folder: it writes missing ones, adds missing settings to `.env`, and puts the backup's version of a differing file next to it as `<name>.restored` (a differing secret is only named).
- **YAML files:** small and flat; unknown keys are errors.
- **Accounts:** account ids and org ids never change and are never reused, because the services keep them and an org owns its OFC entries. `client remove` leaves the account in `accounts.yaml` marked `removed: true` with its org, so the id and an org named only by removed accounts stay reserved; never delete such an entry. The id `ofe` is reserved for the stack (the OFE publishing to the OFC with `ofc:publish` and the org `STACK_ORG`): `setup` adds it, the `client` commands refuse it (`CLIENT_RESERVED`), and `check` refuses a changed entry (`ACCOUNT_RESERVED`).

## Token server API

- **Endpoints:** `POST /token` (OAuth 2.0 client-credentials grant, `application/x-www-form-urlencoded`, parameters `grant_type`, `audience` naming the service (`ofe`, `ofc`, `ova`), client credentials in the body or HTTP Basic); `GET /.well-known/jwks.json` (also served by the proxy as a static file); `/livez`, `/readyz`, `/health`; `/openapi.json`.
- **Token response:** RFC 6749 JSON (`access_token`, `token_type` `Bearer`, `expires_in`). Errors use RFC 6749's error format (`invalid_client`, `invalid_request`, `unsupported_grant_type`, `invalid_scope` for an audience the client may not use) with HTTP 400 or 401; every other error is RFC 9457 problem details, as in the services.
- **Refusals** never say which part of a credential was wrong.
- **Headers:** `X-Request-Id` taken over (1 to 128 characters of `[A-Za-z0-9._-]`) or generated, logged and returned.

## Documentation

- English, short sentences, one task per page section; every command shown is copy-pasteable and tested in CI where the quick start runs it.
- Words for people and roles follow `off-design`.
