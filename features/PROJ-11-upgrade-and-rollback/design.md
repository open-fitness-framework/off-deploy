# Design: PROJ-11 Upgrade and Rollback of a Stack

**Spec:** [spec.md](spec.md)

**Architecture impact:** Building blocks: CLI gets the commands `upgrade` and `rollback`; the Compose bundle gets `compose.database.yml`; Key flows: new flows "An upgrade" and "A rollback", changed "Start of the stack" and "A backup"; Data and state: new file `secrets/.release.json`; `OFF_DEPLOY_IMAGE` is now written by `upgrade` and `rollback`; Interfaces: the new commands, and the calls between two releases of off-deploy; Cross-cutting: concurrency (the folder's lock during a handover), configuration (renamed, removed and missing settings). Records: new `docs/decisions/PROJ-11-the-new-release-upgrades-and-the-previous-rolls-back.md`, `docs/decisions/PROJ-11-the-folder-remembers-the-release-that-ran.md`, `docs/decisions/PROJ-11-renamed-and-removed-settings-are-registered.md`

## A) Components
```
off-deploy commands
+-- upgrade [<version>] [--no-backup] [--timeout]
|   +-- Choice of the release     by the installed release: which version, does it exist, is it allowed
|   +-- Handover                  the rest runs in the image of the new release
|   +-- Check                     folder, installed packs, all images
|   +-- Backup                    of the previous release's data
|   +-- Switch                    missing secrets, release line, migrations, restart, wait
+-- rollback [--yes] [--timeout]
|   +-- What would be lost        previous release, backup, age
|   +-- Handover                  the rest runs in the image of the previous release
|   +-- Check, stop, release line, restore, start
+-- up, pack install, pack remove refuse a release the stack did not last run with
+-- status                        names both releases while they differ
+-- check, up                     warnings for renamed and removed settings, defaults for missing ones
Backup service
+-- Retention                     keeps the backup of an upgrade
```

## B) Data Model
**`secrets/.release.json`** in the deployment folder, never in git and never in a backup:
- the release the stack last ran with: image with digest, version, the versions of the OFE, OFC and OVA, and its PostgreSQL image
- the last upgrade: from which release to which, the id and the target of its backup (or that there is none), and whether it finished
- whether a rollback is under way, and which upgrade was rolled back last
- the backups the retention has to keep

**In `.env`** only the value of the line `OFF_DEPLOY_IMAGE` changes. Every other byte, mode and owner stay.

**In a backup** nothing new: the manifest's release is the one that ran, also when a newer release makes the backup.

## C) Technical Decisions
- **The new release does the upgrade** (AC-6, AC-11): only it knows its settings, packs and images. The installed release chooses the version, pulls the image and starts it; with a line changed in git the wrapper has started the new release already, so both ways run the same steps (AC-1, AC-2).
- **The previous release does the rollback** (AC-15, AC-18): it checks whether it can read the folder, restores and starts. After an interruption `.env` may name either release, and both can finish (EC-7).
- **A file remembers the release that ran** (AC-3): `.env` is changed by git, and a stopped stack has no containers to ask.
- **An unfinished upgrade is noted right after its backup** (AC-13), before anything changes. A second attempt finds the note and makes no second backup.
- **All images are pulled before the backup** (AC-6, AC-11), and missing files of check packs are downloaded and checked there too, so that nothing that can be known before is found after it.
- **The migrations and the start are those of `up`** (AC-6): one way to start a stack; only the messages differ (`UPGRADE_FAILED`, AC-12).
- **The database of a stopped stack is started from the previous release's image** (EC-1), so the new PostgreSQL image touches the data only after the backup.
- **The rollback reads the backup, compares the signing key and measures the disk before it stops the stack** (AC-18).
- **A missing setting has its default** (AC-19); only a setting without one is still an error. `setup` adds the lines as before.

## D) Dependencies
- No new packages

## E) Backend Needed?
No. Commands of the existing CLI and a rule in the existing backup service.

## F) Operations
- **New dependencies → health check:** none. The release's registry was needed before.
- **New state → `state`:** `secrets/.release.json` in section 3 of `docs/operations.md`, no backup needed. `state` in `.factory/delivery.json` stays empty (operating mode delivered).
- **New secrets (names only):** none
- **Feature flag:** none; nothing happens unless the operator runs the commands
- **Changed limits:** none
- `docs/operations.md` names the order "backup, pull"; it is corrected to the order of AC-6.

## G) Cost drivers
- **AC-8/AC-15** a stack with data upgraded and rolled back for real, with two releases: two more images and one more test in the stack test · listed in the spec
- **AC-13/EC-7** both commands can be repeated after an interruption at any point: the remembered state and its order · **not listed**, cheaper variant: a message with manual steps after an interruption
- **AC-11/AC-18** each release checks the folder itself: commands that run in another release's image · **not listed**, cheaper variant: check only with the installed release and find the rest after the backup
- **EC-1** upgrade of a stopped stack: the previous database is started alone · **not listed**, cheaper variant: refuse and ask for `off-deploy up` first
- **AC-17** protection of one backup from the retention · **not listed**, cheaper variant: tell the operator to raise `BACKUP_KEEP_DAILY`

## H) Consequences
At the load from the spec (one stack per host, an upgrade every few weeks, up to about 20 GB):
- **Memory:** unchanged for the stack; during a handover two short CLI containers instead of one.
- **Response time:** the stack answers until the backup is finished; then it is away for the migrations and the restart, as with `up`.
- **Storage growth:** the images of both releases (Docker keeps the old ones until the operator prunes them), and one more backup for up to 30 days, of which only the changed data takes space.
- **Running cost:** none, or the S3 storage of that backup.

## I) Shared code
**off-core `0.3.0`** (read from: tag `v0.3.0`)
- **Reused:** nothing new
- **Candidate to move:** none. Releases of a Compose stack are a matter of off-deploy only.

## Decision Log
- **Decision:** the upgrade runs in the new release's image and the rollback in the previous one's, started by the installed release with hidden options | **Simpler alternative:** the installed release does everything | **Why not enough:** it cannot check the folder with the new release (AC-6, AC-11) and does not know the new bundle (2026-12-28) → record docs/decisions/PROJ-11-the-new-release-upgrades-and-the-previous-rolls-back.md
- **Decision:** the folder's lock is released for the handover and taken again by the other release, which checks everything again | **Simpler alternative:** keep it and tell the other container | **Why not enough:** a container that believes it holds a lock it does not have is a second kind of lock; the record "One lock per deployment folder" stays true (2026-12-28)
- **Decision:** `secrets/.release.json` | **Simpler alternative:** read the image from the stack's containers | **Why not enough:** after `down` there are none, and an unfinished upgrade must be remembered (AC-13, EC-1) (2026-12-28) → record docs/decisions/PROJ-11-the-folder-remembers-the-release-that-ran.md
- **Decision:** renamed and removed settings are registered by the feature that owns them | **Simpler alternative:** a list in the check | **Why not enough:** the record "Settings are registered per feature" keeps feature names out of the generic code (AC-20, AC-21) (2026-12-28) → record docs/decisions/PROJ-11-renamed-and-removed-settings-are-registered.md
- **Decision:** the backups to keep are listed in `secrets/.release.json`, which the backup service reads | **Simpler alternative:** a mark on the backup itself | **Why not enough:** protection ends when the next upgrade has succeeded, which only the folder knows (AC-17) (2026-12-28)
- **Decision:** an unfinished upgrade may continue to a newer release than the one it began with | **Simpler alternative:** only the same release | **Why not enough:** if a release is broken, its fix is the next one; the backup stays the one before the first attempt (AC-13) (2026-12-28)


## Implementation
What the build decided beyond the plan:
- **`upgrade` on a stack that has never run** is refused (`STACK_NEVER_RAN`) and names `off-deploy up` (EC-11).
- **Without `secrets/.release.json`** (a folder from before this feature) the release is read from the stack's containers; the first `up` or `upgrade` writes the file.
- **A step that fails in an upgrade keeps its container** (`<STACK_NAME>-<step>`), so that the log command in the error works (AC-12); the next attempt removes it.
- **An interrupted terminal does not stop the other release:** its container finishes the upgrade or the rollback by itself.
- **The stack test** uses two images made from the built one that differ only in their version, because there is no release yet. The first release after this one can be tested against the real predecessor.
