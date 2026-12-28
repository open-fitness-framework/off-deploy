# PROJ-10: A manifest completes a backup

**Status:** in force
**Date:** 2026-12-28
**Source:** [features/PROJ-10-backup-and-restore/design.md](../../features/PROJ-10-backup-and-restore/design.md), Decision Log

## Context
A backup has to be consistent without stopping a service: the OFE's data is read first, the databases next, the OFC's files last (spec AC-7). Restic writes one snapshot per call, and it also stores a snapshot when it could not read every file.

## Decision
- A backup is several restic snapshots, one per part, written in this order: `ofe-reports`, `ofe-data`, `database-ofc`, `database-ova`, `folder`, `ofc-blobs` (only with `OFC_BLOB_STORE=file`), `manifest`.
- Every snapshot has the tags of its stack (`STACK_NAME`), its backup and its part. The manifest names the time, the off-deploy release, the size, whether secrets are included and the OFC's store.
- A backup exists only if its manifest and all its parts do. Nothing else is listed or offered for a restore.
- The retention keeps and removes whole backups of the own stack. Parts without a manifest are removed once they are older than 24 hours.

## Alternatives considered
- One snapshot of everything: the order cannot be guaranteed, the database dumps would need disk space first, and an incomplete snapshot looks like a complete one.
- Restic's `forget --keep-daily`: it counts unfinished backups and could remove the parts of one backup at different times.

## Consequences
- A new kind of state in the stack becomes a part of its own, written before the manifest, with its place in the order explained.
- `restic snapshots` shows several entries per backup; operators use `off-deploy backup list`.

## Check
- `git grep -n 'MANIFEST' -- off-deploy-cli/src/main` finds the manifest written last in `BackupJob` and required in `Restic.complete`.
- The unit tests of `BackupServiceTest` check the order and that a backup with a failed part is not listed.
