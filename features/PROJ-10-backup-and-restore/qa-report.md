# QA Report: PROJ-10 Backup and Restore with restic (#40)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-28 · **Commit:** `8f8086a`, updated after the first CI run (on `7839f58`) and after the first acceptance (on `f815bb8`)

## Result
**Production-ready:** Yes, once the stack test `BackupIT` is green in CI on the reworked commit
- Acceptance criteria: 23 of 23 seen passing. AC-16, AC-17 and AC-22 need a Docker daemon, which this container does not have: they passed in CI (`BackupIT` on `f815bb8`) and in the first acceptance, before the change to PostgreSQL's first start; AC-13 was fixed after it
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 open

**How it was tested here:** *unit* = the commands and the service with fake Docker and fake programs; *trial* = the service's own code with the real restic 0.20.0, PostgreSQL 19 and an S3 store over TLS, outside a container; *bundle* = `scripts/check-bundle` with the real `docker compose config`. *BackupIT* is the stack test in CI.

**First CI run of BackupIT:** 2 of 5 tests passed (backup to a folder; 10,000 files). The other three (same stack, new host, S3) failed on a wrong expectation of the test: after the restore it asked the OFE's job API for the report. The OFE keeps jobs in memory and forgets them at every restart, as its `docs/operations.md`, section 3, says; the reports stay in its data volume. The test now compares the report files in that volume, for the reports that must be there and for those that must be gone. The product code did not change. With that change all five passed (on `f815bb8`).

**After the first acceptance** (on `f815bb8`; `BackupIT` was green there, 5 of 5): two findings, both fixed.
- *EC-3:* a record that vanished while it was read made the backup fail, because the output of a program with an exit code other than 0 was dropped, and with it the id of the snapshot. Tested with the real restic 0.20.0 while 4,000 files were deleted one by one: when restic ends with 3, the snapshot is now named; the old code fails there with the reported error. The fake restic of the unit tests now ends with 3 through a real process.
- *AC-13:* PostgreSQL's first start, which every restore runs, showed the database passwords on `psql`'s command line and in the environment. `initdb` and `psql` now read them from their files. Tested with the start script and programs of the pinned PostgreSQL image, run as processes without a container, while all processes were watched: the old bundle shows all three passwords, the new one none. The three roles log in with their passwords, `ofc` cannot open `ova`, and the placeholder is no valid password.

The changed first start inside a container has not run yet; `BackupIT` does that in CI and now also searches the container's processes for the passwords.

## Acceptance Criteria
- ✅ AC-1: settings and defaults in new and existing folders (unit)
- ✅ AC-2: no service without a target; `BACKUP_OFF` only in domain mode, exit code unchanged (unit, bundle)
- ✅ AC-3: path and S3 over HTTPS accepted, others and missing secrets refused with the command (unit)
- ✅ AC-4: 7168 MiB in all with the default settings (bundle)
- ✅ AC-5: one encrypted backup, repository created the first time, id, time, size and secrets printed (unit, trial); that no service restarts is checked by BackupIT
- ✅ AC-6: contents, `secrets/` only when turned on, never the backup's own credentials (unit, trial)
- ✅ AC-7: the order of the parts (unit); BackupIT also publishes during a backup and restores it
- ✅ AC-8: daily, at once when overdue, hourly after a failure (unit with a test clock)
- ✅ AC-9: 7, 4, 12; other stacks' backups untouched (unit, trial for one day)
- ✅ AC-10: unreachable target, wrong password and failed dump named; earlier backups kept, the unfinished one not listed (unit, trial)
- ✅ AC-11: last and next backup, degraded after a failure or 36 hours, exit code 0 (unit)
- ✅ AC-12: table and `--json`, newest first, with a stopped stack (unit)
- ✅ AC-13: credentials reach restic and the PostgreSQL client only as files; not in arguments, environment or output (unit); PostgreSQL's first start shows no password (trial, bundle); BackupIT searches every command's output and the processes of PostgreSQL's first start
- ✅ AC-14: `STACK_RUNNING` (unit)
- ✅ AC-15: says what would be lost, exits 2, changes nothing (unit)
- ✅ AC-16: files, modes, owners and databases come back exactly, newer ones are gone (unit, trial); with the real services only in BackupIT (green on `f815bb8`)
- ✅ AC-17: a minimal `.env` is completed, files and secrets are written (unit); with the real services only in BackupIT (green on `f815bb8`)
- ✅ AC-18: missing files written, none overwritten, `<name>.restored`, `.env` setting by setting (unit)
- ✅ AC-19: `ISSUER_KEY_CHANGED` with both key ids before any change (unit)
- ✅ AC-20: `RESTORE_INCOMPLETE` for `up` and `backup` until a restore finishes (unit)
- ✅ AC-21: newer release and another store refused (unit); the migration of an older backup is what every `up` does
- ✅ AC-22: backup and list with a folder and S3 over TLS, restore from a folder (trial); in the stack only in BackupIT (green on `f815bb8`)
- ✅ AC-23: backup 21.9 s, restore 33.0 s in the CI test environment with `BACKUP_MEMORY=512M`, checksums identical (BackupIT)

## Edge Cases
- ✅ EC-1: `BACKUP_RUNNING` (unit)
- ✅ EC-2: unfinished parts are not listed; a dead container's lock is removed (unit, trial)
- ✅ EC-3: a file that vanishes while it is read is no error (unit, trial)
- ✅ EC-4: behaviour of the OFE, nothing to build; not tested
- ✅ EC-5: missing folder named and never created; full disk named (unit, missing folder also in the trial)
- ✅ EC-6: a new repository at a new target (unit)
- ✅ EC-7: "wrong password", no new repository (unit, trial)
- ✅ EC-8: the missing `ofe-signing-key` is named (unit)
- ✅ EC-9: said for every restore (unit)
- ✅ EC-10: `accounts.yaml` is kept (unit)
- ✅ EC-11: dumps are loaded into a new database of the bundle's version; not tested with an older major version, because there is none yet
- ✅ EC-12: `DISK_FULL` with the space needed and free, before any change (unit)

## Measured Limits
- AC-23, in the CI test environment: backup 21.9 s, restore 33.0 s, limit 10 minutes each · Method: BackupIT, 10,000 files of random bytes, 1,073,750,000 bytes in all, in the OFC's store of a running stack, target a folder on the host, enforced memory limit 512 MB; from the start of the command to its exit; one run
- AC-23, in the trial: backup 16.0 s, restore of the files 10.2 s (fetch 2.8 s, replace 7.4 s), limit 10 minutes each; peak memory 195 MB (backup) and 180 MB (restore), limit 512 MB · Method: 10,000 files of random bytes, 1,073,750,000 bytes in all, plus small databases; the service's own code with `BACKUP_MEMORY=512M` and a folder on the local disk; wall time and the anonymous memory of all its processes sampled every 50 ms; one run; checksums identical afterwards. No memory limit was enforced, and starting containers and PostgreSQL is not included
- AC-4: 7168 MiB (limit 7168 MiB) · Method: sum of `mem_limit` in the rendered configuration

## Bugs
- None open. Found by the acceptance and fixed: EC-3 and AC-13, see above. Found and fixed while testing: a wait of up to a minute for an unreachable S3 store (now 30 s), and restic's internal prefixes in error causes.

## Security
- No findings. The service has no Docker socket and no port, a read-only root and read-only data; its only capability is `DAC_OVERRIDE`. `restore <id>` passes on only an id that it found in the list. Values from `.env` are never run through a shell.
- To know: with `BACKUP_SECRETS=on`, whoever has the backup and its password can sign reports in the issuer's name (accepted in the spec, written in `docs/operations.md`).
- Not checked here: the vulnerability scan of the image with restic; it runs in CI.

## Automated Tests
- Unit: 245 in the CLI, all green, coverage limits met · E2E: `BackupIT` (5 ordered tests: backup, restore into the same stack, new host, S3, 10,000 files), compiled here, runs in CI (5 of 5 green on `f815bb8`)

## Screenshots
None; the feature has no web interface.
