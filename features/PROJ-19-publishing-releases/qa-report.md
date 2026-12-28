# QA Report: PROJ-19 Publishing Releases and Dependency Updates (#55)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-28 · **Commit:** `65feb51`

## Result
**Production-ready:** Yes, once CI has shown the stack test and the dry run green
- Acceptance criteria: built for 22 of 22. Seen here: AC-5, AC-6, AC-13, AC-18, AC-21. Shown by the CI of the pull request (it needs a Docker daemon): AC-8, AC-12, AC-14, AC-16, AC-22. Visible only after the merge: AC-1 to AC-4, AC-7, AC-9 to AC-11, AC-15, AC-17, AC-19, AC-20
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 open; 1 found and fixed

## Acceptance Criteria
- ⏳ AC-1: configured (`linux/amd64`, tags by the release component, no `latest`); visible with the first release
- ⏳ AC-2: `off-deploy version` is new and unit-tested; `test-image` compares `version`, `/health` and the component the labels in every release run; the attestation exists only after a release
- ⏳ AC-3: the wrapper is copied to the release's files; `test-image` compares it byte by byte with what the image prints
- ⏳ AC-4: the changelog section with table and "Manual steps" was made in a scratch clone; the image with its digest comes from the component
- ✅ AC-5: run in a scratch clone for 0.1.0 and 0.2.0 (29 s): POMs, `README.md`, dated section, table, steps. Refused without a changed file: `0.2`, a released version, nothing changed. Unit tests for a higher patch, a prepared changelog, and a write that fails half-way
- ✅ AC-6: with only the OFE's image changed the script prepares 0.2.0 and names OFE 0.5.0 next to 0.4.0
- ⏳ AC-7: every tag starts the run; the component's first job checks form, `main` and version
- ⏳ AC-8: `test-image` runs the `e2e` command with the image by digest and `OFF_DEPLOY_E2E_RELEASE_RUN=true`; its steps were checked here with stand-ins for Docker and curl, the real run is the dry run of the pull request
- ⏳ AC-9, AC-10, AC-11: done by the component's publish stage; visible with the first rehearsal and release
- ⏳ AC-12: this pull request changes the release setup and so starts a dry run; the `Dockerfile` and POMs are not among the paths
- ✅ AC-13: `prepare.py` writes the folder; a build with the prepared 0.2.0 passes `CompatibilityTest`; no `secrets/`
- ⏳ AC-14: `scan.py` run here with Trivy 0.70.0 against the five real images: PostgreSQL 1 critical (with a fix), the others none. The run's summary is visible in the dry run
- ⏳ AC-15: `add_findings.py` is unit-tested; running it twice replaces the section
- ⏳ AC-16: done by the component (`image.scan`); the dry run shows it
- ⏳ AC-17, AC-20: the file is valid against Dependabot's schema; the pull requests come after the merge
- ✅ AC-18: `scripts/check-bundle` refuses a missing tag or digest, a default in a variable, quotes, an anchor, `latest` and two versions of one image (each tried)
- ⏳ AC-19: the normal CI has the stack test and no automatic merge; visible with the first Dependabot pull request
- ✅ AC-21: runbook in `docs/operations.md`, section 10; install and verify in `README.md`
- ⏳ AC-22: finding the release is unit-tested against a local server; the live registry answers "no release" today, so the CI upgrades between two images of the build. The path from a published release first runs after the first release

## Edge Cases
- ⏳ EC-1: the component recognises what is published; the job with the findings can run again
- ✅ EC-2: a failing Trivy, a missing, empty or foreign report, and an unknown system all fail; no list is written
- ⏳ EC-3, EC-4, EC-5: a failing pull or migration fails the stack test
- ✅ EC-6: one image in two versions fails `check-bundle`; the OFE stands literally at both services
- ✅ EC-7: the previous release of 0.1.4 is 0.1.3 even after 0.2.0 (unit test); the tag `0.1` is moved by the component
- ✅ EC-8: in the runbook
- ✅ EC-9: the table of the first release has only the new versions

## Measured Limits
- _no criterion states a limit_

## Bugs
- **B-1 (Medium, fixed):** if a write failed half-way in `prepare.py`, undoing it could stop with an error of its own and leave files changed. Found by the unit test, which now covers it.

## Security
- No findings. The workflow passes two named secrets to the publish stage only; write permissions exist only in the jobs that publish. Actions are pinned by commit. Tags and versions reach shell steps through environment variables. Text from scan reports is escaped before it goes into the notes.

## Automated Tests
- Unit: `./mvnw -B verify` green, with new tests for `version`, the release's folder and the published release; 18 Python tests of the release scripts (check `release-scripts`)
- E2E: `BackupIT` changed (upgrade on a stack of its own); it runs only in CI

## Screenshots
_none, no visible change_
