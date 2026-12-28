# QA Report: PROJ-11 Upgrade and Rollback of a Stack (#50)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-28 · **Commit:** the commit before this report on the branch `factory/50`

## Result
**Production-ready:** Yes, provided the stack tests are green in CI on the final commit
- Acceptance criteria: 22 of 22 passed: 19 here; AC-7, AC-8 and AC-15 need a real stack and passed in `BackupIT` in CI on commit `f63cb89` (run 52352057725), since when only tests and this report have changed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 open (three Low found and fixed)

**How it was tested:** this environment has no Docker daemon. The commands ran in full, including the handover from one release to the other, against a simulated Docker (`UpgradeCommandsTest`), which records every Docker call and the release `.env` named at that moment. The folder rules ran on a folder written by `main` before this feature (`CompatibilityTest`). Refusals that need no Docker were also tried by hand with the built JAR.

## Acceptance Criteria
- ✅ AC-1: both releases with the versions of the OFE, OFC and OVA and the address of the release notes are printed before the upgrade
- ✅ AC-2: `upgrade` without a version applies the release line of `.env`
- ✅ AC-3: `up`, `pack install` and `pack remove` exit 2 with `RELEASE_CHANGED` and change nothing; `status` names both releases
- ✅ AC-4: on the same release nothing changes, exit 0
- ✅ AC-5: `RELEASE_OLDER` (names `rollback`), `MAJOR_VERSION_DIFFERS`, `VERSION_INVALID`, `RELEASE_NOT_FOUND`
- ✅ AC-6: the order of the Docker calls is check, pull, backup, release line, migrations, restart, wait
- ✅ AC-7: the order is right (no call changes a running service before the backup is finished); that a real stack answers meanwhile is measured by `BackupIT` in CI
- ✅ AC-8: the folder's files keep every byte but the release line, and no secret changes; reports, evidence, definitions, policies, client tokens, pack and override are compared by `BackupIT` in CI
- ✅ AC-9: `BACKUP_OFF` with the setting and the option; `--no-backup` upgrades and says that there is no way back
- ✅ AC-10: `BACKUP_FAILED`, no service touched, `.env` unchanged
- ✅ AC-11: several wrong settings, a wrong pack list, a missing pack and an image that cannot be pulled are reported before the backup, together where they occur together
- ✅ AC-12: `UPGRADE_FAILED`, exit 1, with the step or service, the log command and both ways on
- ✅ AC-13: the second `upgrade` continues without another backup; `rollback` still goes to the first one
- ✅ AC-14: release, time and age of the backup and the loss are printed, exit 2, nothing changed
- ✅ AC-15: the steps, the release line and the final state are right; the same bytes in a real stack are compared by `BackupIT` in CI
- ✅ AC-16: no upgrade, `--no-backup`, already rolled back, backup gone: each with its reason
- ✅ AC-17: the retention keeps the backup for 30 days or until the next upgrade has succeeded
- ✅ AC-18: a setting the previous release does not know is named before the stack stops
- ✅ AC-19: the folder of `main` before this feature passes `check`; a missing setting has its default
- ✅ AC-20: the old name applies with `SETTING_RENAMED`; both names exit 2
- ✅ AC-21: `SETTING_REMOVED` is a warning
- ✅ AC-22: a missing generated secret is created, an existing one is never overwritten

AC-20 and AC-21 were tested with settings registered in the test, because no setting has been renamed or removed yet.

## Edge Cases
- ✅ EC-1: only the previous release's database starts for the backup of a stopped stack (also in `BackupIT`)
- ✅ EC-2: the backup carries the previous release's version (also in `BackupIT`)
- ✅ EC-3: a skipped release is one upgrade with one backup
- ✅ EC-4: `BACKUP_RUNNING`, exit 1, nothing changed
- ✅ EC-5: both commands take the lock of PROJ-9, which waits; checked by reading the code
- ✅ EC-6: `RESTORE_INCOMPLETE`
- ✅ EC-7: `up`, `upgrade` and others refuse with `ROLLBACK_INCOMPLETE`; running `rollback --yes` again finishes
- ✅ EC-8: a missing previous image is pulled by its digest first; exit 4 if that fails, both when the registry is unreachable (`REGISTRY_UNREACHABLE`) and when it no longer has the image (`IMAGE_NOT_FOUND`, names the image with its digest)
- ✅ EC-9: `up` refuses and names `rollback`
- ✅ EC-10: "commit it" is printed in a git repository; git is never run
- ✅ EC-11: the first `up` is no upgrade
- ✅ EC-12: `DISK_FULL` with Docker's message for the stack's images; for the release's own image Docker's message is in the error
- ✅ EC-13: nothing in a rollback writes to the bucket; checked by reading the code

## Measured Limits
- No criterion states a limit that can be measured here. The wait of 5 minutes (AC-12) is tested with a simulated clock.

## Bugs
- **B-1 (Low, fixed):** with an unusable check pack and an image that could not be pulled, only the first was reported (AC-11) · now both are, with a test
- **B-2 (Low, fixed):** found by the acceptance (F-1): when the registry no longer had the previous release's image, `rollback` exited 2 with the advice for a mistyped version (EC-8) · now exit 4 with `IMAGE_NOT_FOUND`, with a test; `upgrade` still exits 2 with `RELEASE_NOT_FOUND` (AC-5)
- **B-3 (Low, test only, fixed):** found by CI: `StackIT` (PROJ-9) changed the release line in `.env` by hand and ran `up`, which AC-3 now refuses (`RELEASE_CHANGED`); three later tests failed only because the line stayed changed · the test now switches with `upgrade --no-backup`, and `UpgradeCommandsTest` covers the same switch between two builds whose tags are no versions

## Security
- No open findings.
- The version is accepted only as `X.Y.Z`, so nothing else reaches a Docker command; commands are started without a shell.
- An upgrade pulls only from the repository `.env` already names and records the digest; the rollback uses the recorded digest, so a moved tag changes nothing.
- The other release gets the same mounts and rights as the one that starts it, no more. No secret is passed in arguments or variables.
- `secrets/.release.json` holds no secret, has mode `0600`, is not in git and not in a backup. A damaged one is refused, never guessed.

## Automated Tests
- Unit and integration tests of the CLI: 271, all green; new: `UpgradeCommandsTest` (16), `CompatibilityTest` (7), additions to `BackupServiceTest` and `DockerCliTest`. Coverage checks met.
- E2E: `BackupIT` with two releases and `StackIT`, compiled here, run in CI. `BackupIT` was green in CI on commit `f63cb89` (7 of 7, run 52352057725); the correction of `StackIT` has not run against a real stack yet.

## Screenshots
None, off-deploy has no graphical interface.
