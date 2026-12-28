# PROJ-10: A restore marks the folder until it finishes

**Status:** in force
**Date:** 2026-12-28
**Source:** [features/PROJ-10-backup-and-restore/design.md](../../features/PROJ-10-backup-and-restore/design.md), Decision Log

## Context
A restore replaces files in volumes, databases and the folder. If it is interrupted, half of the data is old and half is new; after a lost connection nobody sees an error message (spec AC-20).

## Decision
- Before a restore replaces the first byte it writes `secrets/.restore-incomplete` with the backup's id; it deletes the file after its last step.
- While the file exists, `check`, `up` and `backup` exit 2 with `RESTORE_INCOMPLETE` and name the command to run.
- A new `off-deploy restore <id> --yes` starts from the beginning. Everything that can refuse a restore is checked before the file is written.

## Alternatives considered
- Only a message when a restore fails: `up` would start with half of the data.
- Setting the old data aside and switching at the end: needs twice the disk space (rejected in the spec).

## Consequences
- Commands added later that start, save or migrate the stack (e.g. `upgrade`) check the marker first.
- There is no way back to the data from before an interrupted restore; only another restore ends the state.

## Check
- `git grep -nE 'RestoreMarker\.(write|delete)' -- off-deploy-cli/src/main` finds writing and deleting only in `BackupManager`; `git grep -n 'RestoreMarker\.finding' -- off-deploy-cli/src/main` finds the check in `BackupRegistration`, `BackupManager` and, since PROJ-11, `UpgradeCommand` and `RollbackCommand`.
