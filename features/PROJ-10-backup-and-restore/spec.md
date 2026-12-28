# PROJ-10: Backup and Restore with restic

**Status:** Planned
**Created:** 2026-12-27
**Revised:** 2026-12-28 (a restore completes `.env`, AC-17 and AC-18)

## Dependencies
- PROJ-7 (OFE and runner in the stack): the volumes `ofe-data` and `ofe-keys`, the issuer record `ofe-issuer.yaml` — merged
- PROJ-6 (Compose stack): PostgreSQL with the databases `ofc` and `ova`, the volume `ofc-blobs`, `up`/`down`/`status`, `secret set` — merged
- PROJ-5 (Deployment folder): the registry of settings and secrets, `setup`, `check` — merged
- PROJ-9 (Check packs): `packs.yaml` and rebuilding the packs from it — merged
- The backup rules in section 3 of the `docs/operations.md` of off-engine, off-catalogue and off-evaluator

## User Stories
- As an operator I want my stack backed up every day without setting up anything on the host so that a lost disk does not cost me my reports.
- As a self-hosting issuer I want a restored stack to have the same reports, evidence and issuer key so that every report I issued stays verifiable.
- As an operator I want to restore onto a new host from the backup and a few secrets so that I am not dependent on the old machine.
- As an operator I want to go back to an earlier backup after a mistake or a failed upgrade, without losing data by accident.
- As an operator I want `status` to tell me when backups fail or are missing so that I do not find out when I need one.

## Out of Scope
- Contents of an S3 bucket used as the OFC's store (`OFC_BLOB_STORE=s3`): the operator protects the bucket (versioning, object lock), as the OFC documents
- SFTP and every other target than a path on the host and S3 (SFTP is on the roadmap, PROJ-18)
- Point-in-time recovery of the databases; up to a day of data can be lost
- Alerts, heartbeats and e-mails about failed backups
- Setting the old data aside before a restore
- Restoring single reports, one service or one database
- The job volume, queued and running jobs, the OFE's OFC token, unpacked check packs, Caddy's certificates: lost, or rebuilt by `up`
- `off-deploy upgrade` running a backup first, and rollback of an upgrade (PROJ-11)
- Rotating the OFE's issuer key (PROJ-15); reading secrets from a secrets store (PROJ-14)
- Changing the password of an existing backup repository

## Acceptance Criteria

**Turning backups on**
- [ ] AC-1: Given PROJ-5's registry, then the settings `BACKUP_TARGET` (empty), `BACKUP_TIME` (`03:00`, UTC), `BACKUP_KEEP_DAILY` (7), `BACKUP_KEEP_WEEKLY` (4), `BACKUP_KEEP_MONTHLY` (12), `BACKUP_SECRETS` (`off`), `BACKUP_MEMORY` (512M) and `BACKUP_S3_ACCESS_KEY_ID` (empty) are registered with these defaults, and `setup` adds them to new and existing folders.
- [ ] AC-2: Given an empty `BACKUP_TARGET`, then `up` starts no backup service; in domain mode `check` and `status` print a warning `BACKUP_OFF` saying that nothing is backed up and naming the setting, and their exit code does not change; in local mode they print nothing about it.
- [ ] AC-3: Given `BACKUP_TARGET` is an absolute path on the host or an S3 address over HTTPS, then `check` accepts it; anything else, an SFTP address included, exits 2 naming the setting and the two forms. A target without the secrets it needs (always `backup-password`; `backup-s3-secret-key` for S3) exits 2 naming each missing one and the `off-deploy secret set` command.
- [ ] AC-4: Given the bundle's default settings and a target, when the configuration is generated, then the memory limits of all long-running services, the backup service included, add up to at most 7 GiB (7168 MiB); this replaces the 7 GB of PROJ-7, AC-24.

**Backing up**
- [ ] AC-5: Given a running stack with a target, when `off-deploy backup` runs, then it writes one encrypted backup to the target (creating the repository the first time), prints its id, time and size and whether secrets are included, and exits 0; no service is stopped or restarted.
- [ ] AC-6: Given a backup, then it holds the OFE's data and key history, a dump of the databases `ofc` and `ova`, the OFC's files with `OFC_BLOB_STORE=file`, and the folder's `.env`, `compose.override.yml`, `accounts.yaml`, `packs.yaml` and `ofe-issuer.yaml` as far as they exist; it holds the files of `secrets/` only with `BACKUP_SECRETS=on`, and never the backup's own credentials.
- [ ] AC-7: Given a backup runs while reports are issued and published, then the OFE's data is read first, the databases next and the OFC's files last, so that after a restore every entry of the OFC finds its file, and every report missing in the restored OFC still has the OFE's record that it is to be published.
- [ ] AC-8: Given the backup service with a test clock, then it runs one backup a day at `BACKUP_TIME`; when it starts and the last successful backup is older than 24 hours or there is none, it runs one at once; after a failure it tries again every hour until one succeeds.
- [ ] AC-9: Given a successful backup, then the service keeps the 7 newest daily, 4 weekly and 12 monthly backups (or as set) of this `STACK_NAME`, removes the others and frees their space; backups of other stacks in the same repository are never touched.
- [ ] AC-10: Given the target cannot be reached, the password is wrong, or a dump fails, when a backup runs, then `off-deploy backup` exits non-zero with `ERROR BACKUP_FAILED` naming the step and the cause, the service logs the same as one line, earlier backups stay unchanged, and the unfinished backup is never listed or offered for a restore.
- [ ] AC-11: Given a target, when `status` runs, then it prints the time of the last successful backup and of the next one; when the last attempt failed or the last success is older than 36 hours, the backup is shown as degraded with the reason, and the exit code stays 0.
- [ ] AC-12: Given backups at the target, when `off-deploy backup list` runs, then it prints per backup of this stack the id, time, off-deploy release, size and whether secrets are included, newest first; `--json` gives the same as one JSON document. It also works with a stopped stack.
- [ ] AC-13: Given any backup or restore, then no password, key or secret appears in an environment variable, a command line, a log or the output.

**Restoring**
- [ ] AC-14: Given a service of the stack is running, when `off-deploy restore` runs, then it exits 2 with `ERROR STACK_RUNNING`, says to run `off-deploy down`, and changes nothing.
- [ ] AC-15: Given a stopped stack, when `off-deploy restore latest` or `restore <id>` runs without `--yes`, then it prints the backup's id, time, age and release, says that all data newer than it will be lost, exits 2 and changes nothing.
- [ ] AC-16: Given a stopped stack that has issued and published more reports and policies since a backup, when `restore <id> --yes` runs and then `up`, then the OFE, the OFC and the OVA hold exactly the reports, evidence, definitions and policies of the backup with the same bytes, the newer ones are gone, and a report issued before the backup verifies with the OFE's published keys.
- [ ] AC-17: Given an empty folder on a host without any data of the stack, holding only an `.env` with the release, `STACK_NAME` and the backup settings, and the backup's credentials set with `off-deploy secret set`, when `restore latest --yes`, `setup` and `up` run for a backup made with `BACKUP_SECRETS=on` of a stack whose `HTTP_PORT` and `HTTPS_PORT` are not the defaults, then the stack answers at the same addresses and has the same data as in AC-16, the same issuer, issuer key and token keys, and a client gets a token with its earlier client secret.
- [ ] AC-18: Given a folder in which some of the backed-up files are missing and others differ, when a restore runs, then it writes the missing ones with their mode and owner, overwrites none, names each one that differs, and puts the backup's version of a differing file next to it as `<name>.restored`, except for a secret, which is only named. `.env` is completed setting by setting: each setting of the backup that the file does not have and the folder's release knows, such as `MODE`, `DOMAIN` or `HTTPS_PORT`, is added with the backup's value; a setting the file has keeps its value, and each one that differs is named. `OFF_DEPLOY_IMAGE` is never taken from the backup and never named as differing. AC-19 and AC-21 are checked with the completed settings, before anything is written.
- [ ] AC-19: Given the folder's `ofe-signing-key` is not the key in the backup's issuer record, when a restore runs, then it exits 2 with `ERROR ISSUER_KEY_CHANGED` naming both key ids, because the restored reports would no longer verify, and changes nothing.
- [ ] AC-20: Given a restore was interrupted or failed after it began to replace data, when `up` or `backup` runs, then it exits 2 with `ERROR RESTORE_INCOMPLETE` and names the command to run; a new `restore --yes` runs from the start and clears this state when it finishes.
- [ ] AC-21: Given a backup made by a newer off-deploy release than the folder's, or with another `OFC_BLOB_STORE`, when a restore runs, then it exits 2 with `ERROR BACKUP_NEWER_RELEASE` or `ERROR BLOB_STORE_DIFFERS` naming both values, and changes nothing. A backup of an older release is restored, and the next `up` migrates its databases.

**Targets and load**
- [ ] AC-22: Given a path on the host and an S3 store as targets, then a backup, `backup list` and a restore succeed with each of them in the stack test.
- [ ] AC-23: Given 10,000 files with 1 GB in all in the OFC's store, when a backup and a restore run in the CI test environment with the default `BACKUP_MEMORY`, then neither is killed by the memory limit, and each finishes within 10 minutes (measured from the start of the command to its exit).

## Edge Cases
- EC-1: A scheduled backup and `off-deploy backup` meet → the second one does not start; the command exits 1 with `ERROR BACKUP_RUNNING`.
- EC-2: The backup is interrupted by `down`, a restart or a lost connection → nothing incomplete is offered for a restore; a lock it left behind does not block later backups.
- EC-3: The OFE deletes a publication record while its data is read → the backup succeeds; the report is then in the databases read afterwards.
- EC-4: A backup is restored whose pending publications are older than the OFE's 24-hour retry window → the OFE gives them up, as it documents; the reports stay in the OFE's data.
- EC-5: The path on the host does not exist or is full → the backup fails naming the path; it never creates a missing folder, because an unmounted disk would be filled on the wrong device.
- EC-6: `BACKUP_TARGET` changes → the first backup there creates a new repository; the old one stays as it is.
- EC-7: `backup-password` is replaced by another value → backups fail with the cause "wrong password"; the repository is never created anew.
- EC-8: A backup without secrets is restored on a new host → the data is restored, and the command names the missing `ofe-signing-key`; `setup` refuses to create a new one as in PROJ-7, AC-10, until the operator puts the old one back.
- EC-9: An artifact was legally deleted after the backup → a restore brings it back, because the record of its deletion is newer than the backup. The command says so for every restore, and the operator repeats the deletion.
- EC-10: Client accounts were removed after the backup → `accounts.yaml` in the folder is kept (AC-18), so they stay removed.
- EC-11: The database major version of the backup is older than the bundle's → the dump is loaded into the bundle's version.
- EC-12: Too little free disk for a restore → it exits before it replaces anything, naming the space needed and free.

## Load and limits
- **Expected load:** one stack per host; up to about 20 GB of reports, evidence and artifacts on the minimum host (40 GB disk); some hundred new files a day.
- **Limits:** the backup service has 512 MB (`BACKUP_MEMORY`), and the whole stack at most 7 GiB (AC-4); 1 GB in 10,000 files within 10 minutes (AC-23); at most one day of data is lost when backups succeed (AC-8).

## Technical Constraints
- restic and the PostgreSQL client are part of the off-deploy image, pinned by version and checksum (`docs/stack.md`), so the host needs nothing but Docker.
- The backup service has no access to the Docker socket: it runs permanently, and the socket would give it full control of the host.
- `backup-password` is provided by the operator and never generated: a password that exists only on the host would be lost with it.

## Open Questions
- [ ] _none_

## Product Decisions
- **A permanent backup service, and 7 GiB for the stack** (2026-12-27): backups need no setup on the host; 512 MB fits exactly into 7 GiB, and the limits are upper bounds that the services rarely reach together.
  - Rejected: only a command scheduled by the host, because it is easily forgotten; lowering PostgreSQL's default to 512 MB, because existing folders keep their value and large catalogues get slower.
- **Without a target, backups are off, with a warning in domain mode** (2026-12-27): the quick start needs no edit, and local mode is for trying out.
  - Rejected: a folder on the host by default, because it fills the disk and does not survive the loss of the host; a required target, because existing folders would stop working after an upgrade.
- **A restore replaces the data after `--yes`** (2026-12-27): destructive commands need `--yes`; an interrupted restore blocks `up`.
  - Rejected: setting the old data aside, because it needs twice the disk space; only into an empty stack, because deleting volumes by hand is error-prone.
- **A restore fills in missing files of the folder and overwrites none** (2026-12-27): a new host needs only a few settings and secrets, and a deliberate change, such as a removed account, is never undone.
  - Rejected: overwriting the folder with the backup, for the same reason; leaving the files to git, because not every operator uses it.
- **`secrets/` is backed up only if the operator turns it on** (briefing, 2026-12-11): whoever has the backup and its password could sign reports in the issuer's name.
- **The operator provides the backup password** (2026-12-27): so a copy exists outside the host from the start.
  - Rejected: generating it in `setup`, because it would exist only on the host the backup is for.
- **The OFE's data is read before the databases** (2026-12-27): otherwise a report published during the backup could be missing in the restored OFC without being published again. The OFC's files come last, as the OFC documents.
- **Targets are a path on the host and S3** (2026-12-27, cost-driver review): the original criterion also had SFTP, as the briefing names it. SFTP needs its own key, a check of the server's identity and a test server; it becomes a feature of its own (roadmap, PROJ-18).
  - Rejected: SFTP now, because of that extra work; SFTP without a stack test, because a target that does not work is noticed only when it is needed.
- **Failed backups are shown by `status` and in the log only** (2026-12-27): alerts and heartbeats are a non-goal of the PRD.
- **A restore completes `.env` setting by setting** (2026-12-28): a new host's `.env` holds only a few settings. Without the others, `setup` would add their defaults, the OFE's issuer would no longer be the recorded one, and `up` would refuse to start (`ISSUER_CHANGED`) for every stack with its own domain or port. Found in the pre-check before the handover.
  - Rejected: the operator brings the complete old `.env`, because the restore would then depend on a copy outside the backup.

## Accepted cost drivers
- AC-16/AC-17 "restore into the same stack and onto a new host, tested for real" (dominant): kept, because the PRD requires a restore onto a new host, and an untested restore is no backup (2026-12-27).
- AC-23 "10,000 files with 1 GB within the memory limit and 10 minutes" (notable): kept, because it is the only proof that 512 MB is enough; the number of files drives restic's memory (2026-12-27).
