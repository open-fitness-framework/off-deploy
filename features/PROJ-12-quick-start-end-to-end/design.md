# Design: PROJ-12 Quick Start End to End in CI

**Spec:** [spec.md](spec.md)

**Architecture impact:** Building blocks: the E2E tests cover the quick start (`BackupIT`) and the install of the real check pack (`StackIT`); Interfaces: new environment variable `OFF_DEPLOY_E2E_RELEASE_RUN` of the E2E tests, set by a release run; Cross-cutting: testing. Records: new `docs/decisions/PROJ-12-release-run-variable.md`

## A) Components
```
Stack tests (CI only, two stacks as before)
+-- BackupIT: the stack that is backed up and restored
|   +-- The quick start (new, first): empty folder -> clients -> up -> pack -> token
|   |     -> job -> report in the OFC -> decision, for "valid" and "dangling-node"
|   +-- Backup and restore into the same stack (as before)
|   +-- Restore onto a new host (as before)
|   |   +-- the same two decisions again (new)
|   +-- S3 store, 10,000 files (as before)
+-- StackIT: the bundle and the life of a check pack
|   +-- Check packs (as before, now with the unchanged files of 0.1.1)
|   +-- The real pack from GitHub in a folder without a stack (new)
Shared parts
+-- Check packs: the release's files, the road networks, the stand-in's image
+-- Quick start: orders, what a report and a decision must say, failure messages, durations
Unit tests of the shared parts, run by every build without Docker (new)
```

## B) Data Model
Nothing is stored in the product. The tests pin, in one place, the pack's version `0.1.1`, the SHA-256 of its `SHA256SUMS` (which lists the digests of all its files) and the SHA-256 of the two road networks. Downloads are kept under `target/` and checked by digest each time they are used.

## C) Technical Decisions
- **The quick start runs on the stack that is later restored**: the reports of AC-2 are the ones the restored stack decides on (AC-8). This needs exactly the two jobs and four decisions of the spec's load, and no further stack.
- **The stand-in serves the release as it is** (AC-1): every file of 0.1.1 including its own descriptor and `SHA256SUMS`. Only the attestation is made by the test, with keys generated when it runs.
- **The road networks come from the pack's repository at the tag `v0.1.1`** (EC-5) and are served to the OFE by the existing data server, each with an asset id of its own (EC-2).
- **The report is verified with Nimbus** and the keys the OFE publishes, as the existing tests do (AC-3). A result belongs to a requirement when definition, digest and parameters are equal, the same rule the OVA uses.
- **Images are downloaded before the clock starts** (AC-7): the spec leaves the download to the operator's other 20 minutes, and its duration says nothing about the change under test.
- **Every step runs in one frame** that measures it, prints the duration and puts the step's name in front of any failure (AC-7, AC-12).
- **Failure messages are built from chosen fields** (the job's status and error; the decision's result, errors and unmet requirements), never from a request. The tests' command runner no longer names request headers when a command hangs, because they can hold a token (AC-12).
- **The real pack is installed with the image under test** in a folder made by `setup` and never started (AC-9). The result is judged by the exit code and the finding's code: only exit 4 with `GITHUB_UNREACHABLE` can be a warning (AC-10, AC-11, EC-4).

## D) Dependencies
- No new packages. In CI the tests also read the two road networks from `raw.githubusercontent.com`; the pack's files were already downloaded from GitHub.

## E) Backend Needed?
No. Only tests change; the released image and the bundle stay the same.

## F) Operations
- **New dependencies → health check:** none
- **New state → `state`:** none
- **New secrets (names only):** none
- **Feature flag:** none
- **Changed limits:** none

## G) Cost drivers
- **AC-8** the same decisions on a restored stack: decided where the quick start runs · listed in the spec
- **AC-9/AC-10** the real pack from GitHub with a rule for outages: a second folder and a variable for release runs · listed in the spec
- **AC-7** the sum of all steps: the quick start starts from an empty folder of its own instead of an existing stack · **not listed**, cheaper variant: only limits per step

## H) Consequences
At the load from the spec (two jobs, four decisions, one more pack download per CI run):
- **Memory:** unchanged; never more than one stack at a time
- **Response time:** product unchanged. CI: one more `up` and one `pack install` in `BackupIT`, two jobs, four decisions and the real install; estimated at 2 minutes per run of the stack tests (the last run took 13.6 minutes for both classes)
- **Storage growth:** none; about 1 MB under `target/`
- **Running cost:** none. Two requests to GitHub's API without an account per run (limit: 60 per hour and address)

## I) Shared code
**off-core `0.3.0`** (installed package, as used by the project)
- **Reused:** nothing. AC-3 asks for a library that is independent of the stack, and off-core is part of it.
- **Candidate to move:** none

## Decision Log
- **Decision:** the quick start and the decisions after a restore are in `BackupIT` | **Simpler alternative:** the quick start in `StackIT`, next to the check-pack test | **Why not enough:** the restored stack is another one, so it would need two jobs and two decisions of its own, beyond the spec's load (AC-8) (2026-12-28)
- **Decision:** `BackupIT` runs from the image with the stand-in for GitHub from its `setup` on | **Simpler alternative:** switch to it only for `pack install` | **Why not enough:** the restored stack gets the pack again with `up` (EC-6), and a restore refuses another release than the backup's. The image adds only test classes and a start command; the backup service still starts the release's own program (2026-12-28)
- **Decision:** a release run sets `OFF_DEPLOY_E2E_RELEASE_RUN=true`; everything else is a normal run | **Simpler alternative:** recognise it by the tag or the event of the CI run | **Why not enough:** PROJ-19 decides how a release is started, and the test would silently treat it as a normal run (AC-10) (2026-12-28) → record docs/decisions/PROJ-12-release-run-variable.md
- **Decision:** the logic without Docker is in a class of its own with unit tests | **Simpler alternative:** everything inside the stack test | **Why not enough:** the cases of AC-10 to AC-12 occur only when something fails, so a green CI run would never execute them (2026-12-28)
- **Decision:** a file that cannot be downloaded for the stand-in fails the test, also in a normal run | **Simpler alternative:** the same warning as for the real install | **Why not enough:** AC-10 names only the install; without these files the quick start would not be tested at all. As before this feature (2026-12-28)

## Implementation
Built as planned. Notes:
- The quick start runs before a backup target is set, as an operator's would; the backup test then adds the target and runs `up` again.
- AC-7 counts the two clients the quick start needs (`submitter`, `evaluator`). The other two belong to the backup tests.
- The stand-in's image is now made in `CheckPacks`, because both stack tests use it; before, it was part of `StackIT`.
- While #42 is not merged, CI runs the end-to-end tests twice per run (once in the install step), so the added time counts twice.
