# PROJ-11: The new release upgrades and the previous one rolls back

**Status:** in force
**Date:** 2026-12-28
**Source:** [features/PROJ-11-upgrade-and-rollback/design.md](../../features/PROJ-11-upgrade-and-rollback/design.md), Decision Log

## Context
A release knows only its own settings, packs format, images and migrations. Whether a folder fits another release, only that release can say, and it has to say so before the backup or before anything is stopped (spec AC-6, AC-11, AC-18).

## Decision
- The steps of an upgrade run in the image of the new release, the steps of a rollback in the image of the previous one.
- The release the wrapper starts only chooses: it pulls the other image, frees the folder's lock and runs `docker run … <image with digest> upgrade|rollback --yes --handed-over=<image with digest>` with its own mounts, `OFF_DEPLOY_DIR` and the operator's uid and gid. The other release takes the lock and checks everything again.
- This command line, its exit codes and the format of `secrets/.release.json` stay compatible within a major version. New options need a default for releases that do not pass them.

## Alternatives considered
- The installed release does everything: it cannot check the folder for the new release, and does not know the new bundle.
- Keeping the lock during the handover: the other container would have to believe in a lock it does not hold, a second kind of lock.

## Consequences
- A mistake in the choice of a version can only be corrected in later upgrades; a mistake in the steps of an upgrade is corrected by the new release.
- A rollback runs the code of the previous release, also when the new one is broken.
- Between the two releases another command may get the lock; the other release then finds what it left and decides again.

## Check
- `git grep -n 'HANDED_OVER' -- off-deploy-cli/src/main` finds the option only in `ReleaseCommand`.
- `UpgradeCommandsTest` runs both commands through the handover, and `BackupIT` does so between two images.
