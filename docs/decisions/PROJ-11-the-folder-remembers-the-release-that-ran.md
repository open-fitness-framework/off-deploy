# PROJ-11: The folder remembers the release that ran

**Status:** in force
**Date:** 2026-12-28
**Source:** [features/PROJ-11-upgrade-and-rollback/design.md](../../features/PROJ-11-upgrade-and-rollback/design.md), Decision Log

## Context
`.env` is changed by hand or by git, so it says which release is wanted, not which one migrated the data. A stopped stack has no containers to ask, and an upgrade that was interrupted must find its backup again (spec AC-3, AC-13, EC-1).

## Decision
- `secrets/.release.json` holds the release the stack last ran with, the last upgrade with its backup and its state, and the backups the retention keeps. `up` writes it before its first step, `upgrade` right after the backup and before it changes anything, `rollback` before it stops the stack.
- A release is identified by its digest, not by its tag.
- Only `upgrade` and `rollback` start another release than the recorded one. `up`, `pack install` and `pack remove` compare first and refuse (`RELEASE_CHANGED`); `backup` records the release whose data it saves, not the one in `.env`.
- The file is never committed and never part of a backup: it describes the volumes of this host. Without it the release is read from the stack's containers.

## Alternatives considered
- Reading the release from the containers only: nothing is left after `down`, and an unfinished upgrade is forgotten.
- A mark on the backup that protects it: when the protection ends is known only to the folder.

## Consequences
- Whoever deletes the file loses the way back through `rollback`; `off-deploy restore` with the backup still works from the release that made the data.
- Later commands that start or migrate the stack call `StackCommand.refuseChangedRelease`.

## Check
- `git grep -n 'refuseChangedRelease' -- off-deploy-cli/src/main` finds `UpCommand` and `PackChangeCommand`.
- `git grep -n 'writeRelease(' -- off-deploy-cli/src/main` finds one caller, `ReleaseCommand`.
