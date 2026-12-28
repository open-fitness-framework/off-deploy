# PROJ-9: One lock per deployment folder

**Status:** in force
**Date:** 2026-12-27
**Source:** [features/PROJ-9-check-packs/design.md](../../features/PROJ-9-check-packs/design.md), Decision Log

## Context
Account commands already lock `secrets/.lock` while they rewrite files. The `pack` commands and `up` run for minutes, change files and restart services; two of them at the same time would undo each other's work (spec EC-8).

## Decision
- `up` and the `pack` commands hold `secrets/.lock` (`FolderAccess.lock`) for their whole run; the commands that write accounts, keys or secrets hold it while they write. A second command waits.
- `down` and commands that only read do not take it, so a stack can always be stopped.
- The lock may be taken again by the thread that holds it, so `up` can write secrets under it.
- There is no second lock.

## Alternatives considered
- A lock only for packs: `up` also writes secrets under the first lock, and two locks taken in different order can block each other.

## Consequences
- While `up` or `pack install` waits for the services, `client add` waits too.
- Later commands that change the folder or the stack (backup, restore, upgrade) take the same lock.

## Check
- `git grep -nE 'tryLock|FileLock|\.lock\(\)' -- off-deploy-cli/src/main` finds file locks only in `FolderAccess.java`.
- `git grep -n 'boolean locks()' -- off-deploy-cli/src/main` finds `StackCommand` (no lock), `UpCommand`, `PackChangeCommand`, `PackListCommand`, `BackupCommand` and `RestoreCommand`; `ReleaseCommand` (PROJ-11) takes the lock itself, because it frees it before it starts the other release.
