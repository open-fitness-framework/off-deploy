# PROJ-10: The backup service has no Docker socket and a lock of its own

**Status:** in force
**Date:** 2026-12-28
**Source:** [features/PROJ-10-backup-and-restore/design.md](../../features/PROJ-10-backup-and-restore/design.md), Decision Log

## Context
The backup service runs permanently and reads all data of the stack. The Docker socket would give it full control of the host (Technical Constraints). `off-deploy backup`, `backup list` and `restore` need the same access to the volumes and the target.

## Decision
- All work with restic, the database dumps and the data volumes happens in containers of the Compose service `backup`. The CLI only starts them (`docker compose run`) and reads one JSON line from each.
- The service never gets the Docker socket. It mounts the data volumes and the deployment folder read-only; only the one-off steps of a restore get them writable, through `compose.restore.yml`.
- Backups of one stack are kept apart by a lock file in the volume `backup-state`: the second one does not start (`BACKUP_RUNNING`). It protects no file of the deployment folder.
- `backup` and `restore` also hold the folder's lock ([PROJ-9](PROJ-9-one-lock-per-deployment-folder.md)), which stays the only lock for the folder.

## Alternatives considered
- The CLI's own container does the work: the schedule needs a permanent service anyway, and there would be two sets of rules for credentials.
- The folder's lock for scheduled backups too: the service has the folder read-only, and `up` or `client add` would wait for the backup of a large stack.

## Consequences
- The service cannot start or stop anything; whatever needs that (a restore) is a command of the operator.
- The check of the PROJ-9 record now also finds `BackupJob.java`, which locks the file in `backup-state` through `FolderAccess.tryLock`.

## Check
- `scripts/check-bundle` renders the service and fails if it mounts the Docker socket or a writable data volume.
- `git grep -nE 'tryLock|FileLock' -- off-deploy-cli/src/main` finds only `FolderAccess.java` and the call in `BackupJob.java`.
