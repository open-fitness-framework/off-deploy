# PROJ-11: Upgrade and Rollback of a Stack

**Status:** Planned
**Created:** 2026-12-28
**Revised:** 2026-12-28 (AC-8, EC-1 and EC-5 fit PROJ-9 and PROJ-10 as built)

## Dependencies
- PROJ-10 (Backup and restore): `backup`, `restore`, the backup target and its retention — merged
- PROJ-9 (Check packs): `packs.yaml`, the packs' minimum OFE version, the folder's lock — merged
- PROJ-7 and PROJ-6 (the stack): `up` with migrations and the wait for readiness, `status` — merged
- PROJ-5 (Deployment folder): the release line `OFF_DEPLOY_IMAGE` in `.env`, the settings registry, the host wrapper — merged

## User Stories
- As an operator I want to upgrade my stack with one command so that I get new versions of the services without knowing how they fit together.
- As an operator I want a backup before every upgrade so that I can get back when something goes wrong.
- As an operator I want to go back to the previous release with one command when the new one does not work for me.
- As an operator who keeps the deployment folder in git I want to merge a proposed release and apply it so that my repository stays the source of truth.
- As an operator I want my settings, accounts and overrides to keep working after an upgrade so that I never merge files by hand.

## Out of Scope
- Publishing releases of off-deploy, their release notes and Renovate for the pinned service images (PROJ-19)
- Finding out which releases exist, or telling the operator about a new one
- Upgrades to another major version; `upgrade` refuses them until a feature for the first such release defines the steps
- Converting PostgreSQL's data to another major version; within a major version of off-deploy the bundle keeps its PostgreSQL major version
- Going back further than one release
- Testing deployment folders older than the previous release; reading them stays the promise of the major version
- Upgrades without downtime; queued and running jobs are lost, as with every restart of the OFE
- Checking the attestation of the off-deploy image; it is pinned by digest, as in `setup`
- Changing the operator's Compose override

## Acceptance Criteria

**Choosing the release**
- [ ] AC-1: Given a running stack, when `off-deploy upgrade <version>` runs with a released version of the same major version, then the command prints the current and the new release, the versions of the OFE, OFC and OVA in both, and the address of the release notes; then it upgrades as in AC-6.
- [ ] AC-2: Given the release line in `.env` names another release than the stack last ran with (changed by hand or by git), when `off-deploy upgrade` runs without a version, then it upgrades to the release named in `.env` as in AC-6.
- [ ] AC-3: Given that situation, when `up`, `pack install` or `pack remove` runs, then it exits 2 with `ERROR RELEASE_CHANGED` naming both releases and `off-deploy upgrade`, and changes nothing; `status` still works and names both releases.
- [ ] AC-4: Given `.env` names the release the stack last ran with, when `off-deploy upgrade` runs without a version or with that version, then it says that the stack is on this release, changes nothing and exits 0.
- [ ] AC-5: Given a version that is older than the current one, has another major version, is not an exact version `X.Y.Z`, or does not exist, when `off-deploy upgrade <version>` runs, then it exits non-zero with an error of its own for each case and changes nothing; for an older version it names `off-deploy rollback`.

**Upgrading**
- [ ] AC-6: Given a stack with a backup target, when an upgrade runs, then it goes through these steps in this order: check the folder and the installed packs with the new release; pull all images; back up; set the release line; run the migrations; restart the services; wait until all are ready. It ends with exit 0 and the public URLs, as `up` does.
- [ ] AC-7: Given the upgrade of AC-6, then the stack keeps answering with the previous release until the backup is finished.
- [ ] AC-8: Given a stack with reports, evidence, definitions, policies, client accounts, a check pack and a `compose.override.yml`, when it is upgraded from the previous release, then all of them are there afterwards with the same bytes, the issuer key and token keys are the same, a client gets a token with its earlier secret, the override still applies, and in the folder's committed files only the release line has changed.
- [ ] AC-9: Given no backup target, when an upgrade runs without `--no-backup`, then it exits 2 with `ERROR BACKUP_OFF`, naming the setting and the option, and changes nothing; with `--no-backup` it upgrades without a backup and prints that `rollback` will not be possible. Both modes behave the same.
- [ ] AC-10: Given a backup target, when the backup of an upgrade fails, then the command exits non-zero with `ERROR BACKUP_FAILED`, the previous release keeps running, and `.env` names the release it named before the command; `--no-backup` skips the backup.
- [ ] AC-11: Given the new release refuses the folder or an installed pack, or an image cannot be pulled, when an upgrade runs, then it reports every problem with its fix, makes no backup, and the previous release keeps running unchanged.
- [ ] AC-12: Given a migration fails or a service is not ready within the wait (default 5 minutes, `--timeout`), when an upgrade runs, then it exits 1 with `ERROR UPGRADE_FAILED` naming the step or the service, the command that shows its log, and both ways on: `off-deploy upgrade` to try again, `off-deploy rollback --yes` to go back.
- [ ] AC-13: Given an upgrade failed or was interrupted after its backup, when `off-deploy upgrade` runs again, then it continues to the same release and makes no second backup, so that `rollback` still returns to the state before the first attempt.

**Going back**
- [ ] AC-14: Given an upgrade that succeeded or failed, when `off-deploy rollback` runs without `--yes`, then it prints the previous release, the time and age of the upgrade's backup, and that everything stored since then will be lost, exits 2 and changes nothing.
- [ ] AC-15: Given the same, when `off-deploy rollback --yes` runs, then it stops the stack, sets the previous release with its digest in `.env`, restores the upgrade's backup and starts the stack; it ends with exit 0 once all services are ready, and the stack holds exactly the reports, evidence, definitions and policies of the backup with the same bytes.
- [ ] AC-16: Given the upgrade ran with `--no-backup`, there was no upgrade, the last one was already rolled back, or its backup no longer exists, when `rollback` runs, then it exits 2 with an error naming the reason and changes nothing.
- [ ] AC-17: Given an upgrade's backup, then the retention of PROJ-10 (AC-9) does not remove it for 30 days, or until the next upgrade has succeeded; after that the normal rules apply.
- [ ] AC-18: Given `.env` or `packs.yaml` was changed since the upgrade so that the previous release cannot read it (e.g. a setting only the new release has), when `rollback --yes` runs, then it exits 2 naming each problem and its fix before it stops or changes anything.

**Compatibility of deployment folders**
- [ ] AC-19: Given a deployment folder written by the previous release of the same major version, when `check` of the current release runs, then it has no errors, and a new setting missing in `.env` has its default. The folder of the previous release is kept as test data without real secrets; until there is a release, it is a folder written by the state of `main` before this feature.
- [ ] AC-20: Given a setting that was renamed within the major version, when `.env` still has the old name, then its value applies, and `check` and `up` print a warning `SETTING_RENAMED` with the old and the new name; with both names set, they exit 2 naming both.
- [ ] AC-21: Given a setting that was removed within the major version, when `.env` still has it, then `check` and `up` print a warning `SETTING_REMOVED` with what to do, and the stack starts.
- [ ] AC-22: Given the new release needs a generated secret that the folder does not have, when an upgrade runs, then it creates the secret as `setup` does and overwrites none.

## Edge Cases
- EC-1: The stack is stopped when `upgrade` runs → it starts only the database of the release the stack last ran with, makes the backup, upgrades, and the stack runs afterwards. `off-deploy backup` itself still refuses a stopped stack (PROJ-10).
- EC-2: The release line was changed by git, so the new release makes the backup → the backup is recorded as one of the previous release, so that `rollback` can restore it (PROJ-10, AC-21).
- EC-3: Releases are skipped (e.g. 1.1.0 to 1.4.0) → one upgrade with one backup, as from the previous release; `check` of the new release reports what it cannot read before anything changes (AC-11).
- EC-4: A scheduled backup is running → `upgrade` exits 1 with `ERROR BACKUP_RUNNING` before it changes anything.
- EC-5: Another command holds the folder's lock → `upgrade` and `rollback` wait until it has finished, as every command that takes this lock does (PROJ-9).
- EC-6: A restore was interrupted before → `upgrade` exits 2 with `ERROR RESTORE_INCOMPLETE`.
- EC-7: `rollback --yes` is interrupted → `up` and `upgrade` refuse and name `off-deploy rollback --yes`; running it again starts from the beginning and finishes.
- EC-8: The previous release's image is no longer on the host → `rollback` pulls it by its digest before it stops the stack; if that fails, it exits 4 and changes nothing.
- EC-9: The operator sets the release line back by hand after a failed upgrade → `up` refuses as in AC-3 and names `off-deploy rollback`.
- EC-10: The deployment folder is a git repository → `upgrade <version>` and `rollback` say that `.env` has changed and should be committed; they never run git.
- EC-11: The stack is new and has never run → `up` starts the release named in `.env`; this is no upgrade.
- EC-12: The disk is too full for the new images → the pull fails and nothing changes; the error names the space needed or Docker's message.
- EC-13: `OFC_BLOB_STORE=s3` → `rollback` leaves the bucket as it is; objects newer than the backup stay there without an entry in the OFC.

## Load and limits
- **Expected load:** one stack per host; an upgrade every few weeks; data as in PROJ-10 (up to about 20 GB).
- **Limits:** none of its own. The backup takes as long as in PROJ-10, during which the stack keeps answering (AC-7); the services are ready within the wait of `up` (5 minutes, AC-12).

## Technical Constraints
- None

## Open Questions
- [ ] _none_

## Product Decisions
- **PROJ-11 is the upgrade only** (2026-12-28): it serves operators, while publishing releases and Renovate serve the maintainers and can be built and tested separately. They become PROJ-19, needed before the first release.
  - Rejected: publishing first, because the first release should already have `upgrade`, which is started by the installed release; everything in one feature, because a problem in one part would hold up the other.
- **No upgrade without a backup, unless the operator says so** (2026-12-28): migrations are not reversed, so the backup is the only way back.
  - Rejected: a warning only, because it comes too late to act on; a temporary backup in the deployment folder, because it needs a full copy's disk space and its password would lie next to it.
- **A failed upgrade stops, and `off-deploy rollback --yes` goes back** (2026-12-28): a retry is often enough, and a restore loses data, so the operator decides.
  - Rejected: going back automatically, because it would lose data without asking; printed steps only, because changing the release by hand and restoring in the right order is error-prone.
- **Going back always restores the backup** (2026-12-28): the services state that an older version works on a migrated database, but nothing tests it.
- **`up` refuses a changed release** (2026-12-28): otherwise a release merged in git would be migrated without a backup.
  - Rejected: running the whole upgrade within `up`, because a routine command would sometimes take much longer and need upgrade options; leaving it as it is, because the protection would be missing in the workflow the briefing recommends.
- **A renamed or removed setting is a warning within a major version** (2026-12-28): upgrades need no edit by hand, and nothing is ignored silently. All versions 0.x count as one major version.
- **Only the previous release's folder is tested** (2026-12-28, cost-driver review): the original criterion had one test folder per earlier release of the major version. Upgrades that skip releases stay allowed, but problems specific to them are not found by a test.
  - Rejected: a folder of every earlier release, because each release would add test data to maintain; the oldest and the previous folder, because it leaves gaps as well.
- **An exact version is required** (2026-12-28): as for check packs; an upgrade never picks a release by itself.
- **The upgrade's backup is kept for 30 days** (2026-12-28): otherwise the retention could remove it while the operator still tries the new release; without an end, deleted data would stay in it longer than documented.
- **`rollback` changes the release line too** (2026-12-28): `upgrade` and `rollback` are the only commands that change `OFF_DEPLOY_IMAGE`; the record `PROJ-5-wrapper-starts-the-folders-release` says so now.

## Accepted cost drivers
- AC-8/AC-15 "upgrade a stack with data and roll it back, for real, with two releases" (dominant): kept on every pull request that runs the stack test, because the PRD requires working upgrades, and a rollback is run rarely and only when something has already gone wrong (2026-12-28).
