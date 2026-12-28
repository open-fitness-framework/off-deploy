# QA Report: PROJ-12 Quick Start End to End in CI (#46)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-28 · **Commit:** `0ceac60`

## Result
**Production-ready:** Yes, once `BackupIT` and `StackIT` are green in CI on this pull request
- Acceptance criteria: 3 of 12 seen passing here (AC-10, AC-11, AC-12). The other 9 need a running stack or the image. This container has no Docker daemon, so the changed stack tests have been compiled but **not run**
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

**How it was tested here:** *unit* = `QuickStartTest`, run by every build. *Trial* = the tests' own helper code with the real programs outside a container: OFE 0.4.0 with the plug-in of pack 0.1.1 (`ofe assess`), OVA 0.1.0 (`ova evaluate` with a trust policy naming the OFE's key, not open trust), and the CLI's pack verification against the stand-in's files and against GitHub.

## Acceptance Criteria
✅ seen here · ⏳ decided by the stack tests in CI

- ⏳ AC-1: trial: the stand-in's release has all 9 files with the digests of 0.1.1, and the CLI's verification accepts it. The install on a stack and the profile in the OFC: CI
- ⏳ AC-2: trial: the OFE makes a report for each network with the example profile. The job API, token and listing: CI
- ⏳ AC-3: trial: both reports have exactly one result per requirement. The signature check with Nimbus: CI
- ⏳ AC-4: trial: 5 evidence files per report, digests match, and the file for `references` names `RoadNode_99` for `dangling-node` only. Fetching from the OFC: CI
- ⏳ AC-5: trial: `FIT`, completed, no errors. Open trust and the time: CI
- ⏳ AC-6: trial: `NOT_FIT`, completed, no errors, only `references` unmet. Open trust and the time: CI
- ⏳ AC-7: durations and sum are printed (unit); the values: CI
- ⏳ AC-8: CI only
- ⏳ AC-9: trial: the CLI's verification accepts pack 0.1.1 from GitHub with its real attestation; `SHA256SUMS` has the pinned digest. The command from the image, `packs.yaml` and the absence of containers and volumes: CI
- ✅ AC-10: a warning and success in a normal run, a failure in a release run (unit)
- ✅ AC-11: `PACK_NOT_ATTESTED`, `PACK_CHECKSUM_MISMATCH`, `PACK_NOT_FOUND` and exit 4 with another code fail in both kinds of run (unit)
- ✅ AC-12: messages name the step and show status and error, or result, errors and unmet requirements (unit, and trial with real decisions); they are made of chosen fields, and a command that hangs is reported without its token header (by reading the code)

## Edge Cases
- ✅ EC-1: the OVA is asked only after the listing (by reading the code)
- ✅ EC-2: asset ids of their own (unit); a decision that uses other or more reports is refused (unit)
- ✅ EC-3: another result, evaluation error or unmet requirement fails with the message of AC-12 (unit)
- ✅ EC-4: the CLI reports a refused request as `GITHUB_UNREACHABLE` (existing code), handled as in AC-10 (unit)
- ✅ EC-5: version and digests are in one place, `CheckPacks`
- ⏳ EC-6: `BackupIT` checks that the restored folder has no pack files before `up`: CI

## Measured Limits
Not measured here, because all of them need the stack: job 2 minutes, listing 1 minute (AC-2), decision 30 seconds (AC-5, AC-6), all steps 10 minutes (AC-7). `BackupIT` measures each once per run with the two road networks of about 50 KB, prints the values (`PROJ-12 AC-7: …`) and fails above a limit.

## Bugs
None open.

## Security
- No findings. The keys of the stand-in's attestation are made when the test runs; nothing key-like is committed. The stand-ins are only in test code and in an image the test derives; the released image is unchanged. All downloads are checked against pinned digests.

## Automated Tests
- Unit: `./mvnw -B verify` green, including 10 new tests in `QuickStartTest`
- E2E: `BackupIT` (new: the quick start; decisions after the restore onto a new host) and `StackIT` (pack 0.1.1; new: the real pack from GitHub), CI only

## Screenshots
None, there is no user interface.
