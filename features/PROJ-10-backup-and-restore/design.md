# Design: PROJ-10 Backup and Restore with restic

**Spec:** [spec.md](spec.md)

**Architecture impact:** Building blocks: CLI gets the package `…cli.backup` and the commands `backup`, `backup list`, `restore`; the Compose bundle gets the service `backup` and three small files; Key flows: new flows "A backup" and "A restore"; Data and state: new volume `backup-state`, new secrets `backup-password` and `backup-s3-secret-key`, new notes `secrets/.restore-incomplete` and `<name>.restored`; Interfaces: the new commands, restic and the PostgreSQL client as programs in the image, the backup target; Cross-cutting: security (what the backup service may read) and concurrency (backups are kept apart by a lock in the backup's own volume); Deployment: the image contains restic and the PostgreSQL client. Records: new `docs/decisions/PROJ-10-a-manifest-completes-a-backup.md`, `docs/decisions/PROJ-10-backup-service-has-no-docker-socket.md`, `docs/decisions/PROJ-10-restore-marks-the-folder-until-it-finishes.md`

## A) Components
```
off-deploy commands
+-- setup, check      settings and secrets of the backup, warning BACKUP_OFF
+-- up, down, logs    start and stop the backup service with the stack
+-- status            last and next backup, degraded with the reason
+-- backup            one backup now
|   +-- list          the backups of this stack
+-- restore <id|latest> [--yes]
Service "backup" (only with a target, same image, no Docker socket)
+-- Schedule          daily at BACKUP_TIME, at once when overdue, hourly after a failure
+-- One backup        OFE data -> databases -> folder files -> OFC files -> manifest
+-- Retention         daily, weekly, monthly; then frees the space
+-- Steps of a restore, each run by the command in a short container of this service
Target
+-- a path on the host, or a bucket in an S3 store
```

## B) Data Model
**A backup** at the target consists of parts and a manifest. The parts are written in the order AC-7 needs:
1. the OFE's reports, then its publication records, evidence and key history
2. a dump of the database `ofc`, then of `ova`
3. the folder's files (`.env`, `compose.override.yml`, `accounts.yaml`, `packs.yaml`, `ofe-issuer.yaml`; the files of `secrets/` only with `BACKUP_SECRETS=on`, never the backup's own credentials)
4. the OFC's files, only with `OFC_BLOB_STORE=file`
5. the manifest: the time, the off-deploy release, the size, whether secrets are included, and the OFC's store

Everything carries the stack's name, so that several stacks can share one target. A backup without a manifest does not exist for the operator: it is never listed or restored, and a later successful backup removes it once it is older than 24 hours.

**The volume `backup-state`** keeps the time and result of the last attempt and the last success, the time of the next backup, restic's cache and a lock. It can be lost without harm: the target is then asked for the last backup.

**In the deployment folder**, only during or after a restore: `secrets/.restore-incomplete` (a restore has begun to replace data), and `<name>.restored` next to a file that differs from the backup's.

## C) Technical Decisions
- **restic and the PostgreSQL client in our own image**, pinned by version and checksum: the host needs only Docker (Technical Constraints, AC-5).
- **The schedule runs in our own program, not in cron**: running at once when overdue and retrying hourly need the last result, and a test clock can drive it (AC-8).
- **`off-deploy backup` runs in a second container of the same service** with its own 512 MB, so a command never pushes the permanent service over its limit (AC-5, AC-23). Both look at one lock in the backup's volume (EC-1).
- **Reports first, publication records two seconds later**: the OFE writes a report before the record that it is to be published. The other way round, a restored record could lack its report (AC-7). A record deleted meanwhile is not an error (EC-3).
- **Dumps go straight from the database into the backup**, without a file in between: no additional disk space, and a failing dump leaves nothing (AC-10).
- **Passwords only as files**: restic and the PostgreSQL client read theirs from files; the ones that need a special format are written to memory, not to disk (AC-13). The first start of PostgreSQL, which every restore runs, follows the same rule: `initdb` and `psql` read the passwords from their files, and the image's start script, which would export the superuser password, gets a placeholder.
- **Opening the target has a time limit of 30 seconds**: restic itself retries for up to a quarter of an hour, and the operator would wait that long for "host not reachable" (AC-10).
- **A repository is created only if there is none and this stack has not used this target before**: an unmounted disk or a wrong password must never lead to a new, empty repository (EC-5, EC-6, EC-7).
- **Restore checks everything before it changes anything**: running services, the backup, the release, the OFC's store, the signing key, free disk (AC-14, AC-15, AC-19, AC-21, EC-12).
- **The databases are loaded into a new, empty PostgreSQL volume**: nothing newer than the backup can survive, and a backup of an older PostgreSQL version fits too (AC-16, EC-11).
- **Installed check packs are published again by the next `up`** after a restore, because the restored OFC may not know them (AC-16).

## D) Dependencies
- `restic` 0.20.0 (program in the image, from its GitHub release, by checksum): encrypted backups to a path and S3 (AC-5)
- PostgreSQL client 19 with its library `libpq` (packages of the PostgreSQL project, by checksum) and the Ubuntu libraries it needs: dumps and their loading (AC-6)
- No new Java library

## E) Backend Needed?
No API. One permanent service without a port, in the existing image.

## F) Operations
- **New dependencies → health check:** none in `/health`. The target is shown by `off-deploy status` (AC-11); a failing backup must not make a service unready.
- **New state:** volume `backup-state` in section 3 of `docs/operations.md`, does not have to be backed up. `state` in `.factory/delivery.json` stays empty (operating mode delivered).
- **New secrets (names only):** `backup-password`, `backup-s3-secret-key`, provided by the operator
- **Feature flag:** none; without `BACKUP_TARGET` nothing changes
- **Changed limits:** whole stack 7168 MiB instead of 7 GB, backup service 512 MB (AC-4)

## G) Cost drivers
- **AC-16/AC-17** restore into the same stack and on a new host, tested for real: a second stack test of its own · listed in the spec
- **AC-23** 10,000 files with 1 GB within the limits: restic's memory is limited, and the test creates the data · listed in the spec
- **AC-7** consistent without stopping a service: several parts in a fixed order and a manifest instead of one snapshot · **not listed**, cheaper variant: stop the OFE and the OFC for the minutes of a backup
- **AC-18** a restore completes `.env` setting by setting and puts differing files next to the present ones · **not listed**, cheaper variant: write only files that are missing, with the complete old `.env` brought by the operator
- **AC-8/AC-11** at once when overdue, hourly retries, degraded state: a schedule with stored results · **not listed**, cheaper variant: a fixed daily time, and failures only in the log

## H) Consequences
At the load from the spec (one stack per host, up to 20 GB, some hundred new files a day):
- **Memory:** 512 MB for the service (measured before the build for 1 GB in 10,000 files: restic at most about 175 MB, plus about 100 MB for the program); the whole stack exactly 7168 MiB (limit 7168 MiB). `off-deploy backup` and the steps of a restore need up to 512 MB more while they run.
- **Response time:** the first backup reads everything, later ones only what is new; the limit of 10 minutes for 1 GB (AC-23) is measured in the stack test. A database dump puts a read load on PostgreSQL for its duration.
- **Storage growth:** at the target the first backup's size plus what is new each day; the image grows by about 45 MB; restic's cache holds only file lists.
- **Running cost:** none, or the operator's S3 storage and requests.

## I) Shared code
**off-core `0.3.0`** (read from: tag `v0.3.0` and the installed package)
- **Reused:** nothing new; the issuer record and the signing key are read with the classes that already use it (AC-19)
- **Candidate to move:** none. Backups of a Compose stack are a matter of off-deploy only.

## Decision Log
- **Decision:** a backup is several restic snapshots, completed by a small manifest that is written last | **Simpler alternative:** one snapshot of everything | **Why not enough:** the order OFE, databases, OFC (AC-7) cannot be guaranteed within one snapshot, the dumps would need disk space first, and restic also stores a snapshot when it could not read every file, which AC-10 forbids to offer (2026-12-28) → record docs/decisions/PROJ-10-a-manifest-completes-a-backup.md
- **Decision:** the backup service reads the data volumes and the folder read-only, has no Docker socket, and all work with restic happens in containers of this service; the CLI only starts them | **Simpler alternative:** the CLI's own container does the work | **Why not enough:** the schedule needs a permanent service, which must not have the socket (Technical Constraints); one place for both means one set of rules for credentials and one lock (2026-12-28) → record docs/decisions/PROJ-10-backup-service-has-no-docker-socket.md
- **Decision:** scheduled and manual backups are kept apart by a lock file in the volume `backup-state`, separate from the folder's lock, which `backup` and `restore` take as well | **Simpler alternative:** the folder's lock for everything | **Why not enough:** the service has the folder read-only, and `up` or `client add` would wait for a scheduled backup of a large stack; the second lock protects no file of the folder, so the record "One lock per deployment folder" is followed (EC-1) (2026-12-28) → part of record docs/decisions/PROJ-10-backup-service-has-no-docker-socket.md
- **Decision:** a restore leaves a note in the folder from the first replaced byte until it has finished, and every command that starts or saves the stack refuses while it exists | **Simpler alternative:** print a message when a restore fails | **Why not enough:** after a lost connection nobody sees the message, and `up` would start with half of the data (AC-20) (2026-12-28) → record docs/decisions/PROJ-10-restore-marks-the-folder-until-it-finishes.md
- **Decision:** the retention rules are computed by our own program | **Simpler alternative:** restic's own `forget --keep-daily` | **Why not enough:** restic would count unfinished backups and treat each part on its own, so parts of one backup could be removed at different times (AC-9, AC-10) (2026-12-28)
- **Decision:** S3 in the form `s3:https://<host>/<bucket>[/<path>]`, the access key id as a setting | **Simpler alternative:** separate settings for host, bucket and path | **Why not enough:** AC-1 lists one setting for the target (2026-12-28)
- **Decision:** if the target path does not exist, `up` starts the stack without the backup service and warns | **Simpler alternative:** let `up` fail | **Why not enough:** a missing backup disk would keep the whole stack down after a reboot; Docker would otherwise create the folder on the wrong disk (EC-5) (2026-12-28)

## Implementation
Notes from the build where it says more than the plan above:
- The parts of an unfinished backup are removed only once they are older than 24 hours, so that a backup of the same stack running from another folder is never disturbed.
- If a backup succeeds but old backups cannot be removed, the backup counts as successful and the command prints the warning `BACKUP_RETENTION_FAILED`; the next backup tries again.
- Two backups on the same UTC day leave only the newer one, because "7 daily" keeps the newest backup of each day (AC-9).
- After the repository of a used target was deleted on purpose, the service refuses to create a new one there (it cannot tell this from an unmounted disk). `docs/operations.md`, section 10, says how to start anew.
- `off-deploy status` reads the result from the volume with `docker compose exec`; it never opens the target, so it stays fast when the target is unreachable.
- A backup needs a running stack (`STACK_NOT_RUNNING`), because the databases of a stopped stack cannot be dumped.
