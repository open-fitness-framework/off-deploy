# PROJ-12: Quick Start End to End in CI

**Status:** Planned
**Created:** 2026-12-28

## Dependencies
- PROJ-4 to PROJ-7 (Token server, deployment folder and stack): clients, tokens, the stack and the stack test this feature extends — merged
- PROJ-8 (Local mode for the OFE): a job from token to published report in local mode — merged
- PROJ-9 (Check packs): `pack install`, and the stack test's stand-in for GitHub — merged
- PROJ-10 (Backup and restore): the restore onto a new host in the stack test (AC-8) — handed over (#40), needed before this feature is built
- `open-fitness-framework/off-checks-inspire-tn` 0.1.1: the check pack with its descriptor and example profile, and the example road networks in its repository — released

## User Stories
- As a maintainer I want every change and every new service version to go through the quick start, from an empty folder to a fitness decision, so that I notice when it breaks before an operator does
- As a maintainer I want this test to decide whether the first release can be made, so that 0.1.0 does what the PRD promises
- As an operator I want a restored stack to reach the same decisions as before, so that a restore is worth more than a copy of files
- As a maintainer I want the real check pack to be installed from GitHub in CI, so that a change at GitHub or Sigstore shows up here first

## Out of Scope
- A second, separate test that uses only real sources (see Product Decisions)
- The OFE downloading sample data from a public address; this is checked by hand when the quick start is written (PROJ-13), before 0.1.0
- Evaluating with a trust policy of the stack's own; the operator guide explains it (PROJ-13)
- Repeating the decisions after an upgrade or a rollback; PROJ-11 compares the stored data there
- Domain mode with real certificates; CI cannot obtain them
- A key rotation while real services check tokens: a new key signs only after 10 minutes, and the token server's own tests cover the rotation
- The text of the quick start and of the operator guide (PROJ-13)
- New commands, settings or changes to the bundle; this feature adds tests only

## Acceptance Criteria

**From the pack to the reports**
- [ ] AC-1: Given the stack test's stand-in for GitHub, then it serves the files of `off-checks-inspire-tn` 0.1.1 unchanged, including its own descriptor and `SHA256SUMS`; when `off-deploy pack install` installs it on the running stack, then the pack's example profile can be fetched from the OFC with the bytes of the release.
- [ ] AC-2: Given a client added with `off-deploy client add` and its token from the client-credentials endpoint, when it submits one job with the example profile for each of the pack's example road networks `valid` and `dangling-node`, then both jobs succeed within 2 minutes each (measured from the submission) and the OFC lists both reports without a token within 1 minute after that.
- [ ] AC-3: Given both reports, then each verifies with the OFE's published keys using a library that is independent of the stack, and has one result for each of the profile's five requirements.
- [ ] AC-4: Given both reports, then every evidence file they name has an address at the stack's OFC, can be fetched there without a token, and has the SHA-256 digest that the report names; the evidence for the requirement `references` of `dangling-node` names the reference that does not resolve.

**The decisions**
- [ ] AC-5: Given the report on `valid`, when a client whose only role is `ova:evaluate` asks the OVA for a decision for the profile's purpose with open trust (`"trust": "open"`), then the answer is `FIT`, completed and without errors, within 30 seconds (measured from the request to the answer).
- [ ] AC-6: Given the report on `dangling-node`, when the same client asks in the same way, then the answer is `NOT_FIT`, completed and without errors, within 30 seconds, and `references` is the only requirement that is not met.
- [ ] AC-7: Given one CI run, when the durations of the quick start's steps are added up (`setup`, `up`, `pack install`, adding the clients, and for `valid` the token, the job, the listing in the OFC and the decision), then the sum is at most 10 minutes; the test prints the duration of each step and the sum.
- [ ] AC-8: Given a backup of a stack that holds both reports and the pack, when it has been restored onto a new host and `up` has finished, then the OVA gives the same decisions for the same two reports as in AC-5 and AC-6, without a new job.

**The real pack**
- [ ] AC-9: Given a deployment folder of its own whose stack has never been started, when `off-deploy pack install off-checks-inspire-tn@0.1.1` runs with the image under test and no stand-in, then it gets the pack from GitHub, checks its real attestation, exits 0 and lists the pack in `packs.yaml` with the digest of the release's `SHA256SUMS`; no container or volume of that folder's stack exists afterwards.
- [ ] AC-10: Given this install exits 4 with `GITHUB_UNREACHABLE`, then a normal CI run shows a warning in the run that says the real origin check was not made, and the test passes; in a release run the test fails.
- [ ] AC-11: Given this install fails in any other way, e.g. with `PACK_NOT_ATTESTED`, `PACK_CHECKSUM_MISMATCH` or `PACK_NOT_FOUND`, then the test fails in every run.

**When it fails**
- [ ] AC-12: Given a job that does not succeed or a decision other than the expected one, when the test fails, then its message names the step and shows the job's status with its error, or the OVA's result with its errors and the requirements that are not met; it shows no token, client secret or key.

## Edge Cases
- EC-1: The OVA is asked before the OFC lists the report → cannot happen in the test: it asks only after the listing (AC-2), so the result does not depend on timing.
- EC-2: Other reports in the OFC, left by other tests on the same stack → both road networks have asset ids of their own, so a decision uses only its own report.
- EC-3: A new version of the OFE, OFC or OVA changes an outcome or a decision → the test fails on the pull request that brings the version, with the message of AC-12.
- EC-4: GitHub limits the requests of the CI machine → the same as unreachable (AC-10).
- EC-5: The example road networks change in a later release of the pack → the test uses those of 0.1.1; a newer pack version is a deliberate change in one place.
- EC-6: The restored stack has none of the pack's files → `up` gets them again from `packs.yaml` (PROJ-9, AC-22), here from the stand-in, before the OVA is asked.

## Load and limits
- **Expected load:** two jobs with about 50 KB of data each, two decisions, two more after the restore, and one more download of the pack (about 0.6 MB) per CI run. No additional stack is started.
- **Limits:** a job within 2 minutes (AC-2), a decision within 30 seconds (AC-5, AC-6), all quick-start steps within 10 minutes (AC-7). That leaves an operator 20 of the PRD's 30 minutes for reading, typing and downloading images.

## Technical Constraints
- The existing stack tests are extended; there is no separate quick-start test and no additional stack (see Product Decisions).
- The stand-ins for GitHub and for the data server exist only in the tests, never in the bundle or the released image (as in PROJ-8 and PROJ-9).
- The release run of PROJ-19 tells the test that it is a release run (AC-10). Whichever of the two features is built later connects them.

## Open Questions
- [ ] _none_

## Product Decisions
- **The existing stack test is extended, and its stand-ins stay** (2026-12-28): this is the smallest change and adds the least time to every CI run.
  - Rejected: a separate test with the real pack, public data and no override, because every pull request would start one more stack and depend on GitHub for the whole path; the real path only before a release, because two variants would have to be maintained.
- **Both `FIT` and `NOT_FIT`** (2026-12-28): `FIT` alone does not prove that a defect in the data changes the decision.
  - Rejected: only `FIT`.
- **The real pack is installed from GitHub in every CI run, without a stack** (2026-12-28): the stand-in's packs are attested with keys made by the test, so nothing else in CI checks a signature that GitHub issued. An outage at GitHub is a warning in normal runs, because it says nothing about the change under test.
  - Rejected: a check by hand before each release, because it is easily forgotten; leaving it out, because operators would be the first to notice a change at GitHub or Sigstore.
- **Open trust** (2026-12-28): it is the shortest way to a first decision and needs no policy; in a new stack the only issuer is its own OFE.
  - Rejected: a trust policy of the stack's own, because it adds steps and a role to the quick start; the stack test already drafts such a policy with the OFE's keys, and evaluating with one is tested in the OVA's repository.
- **The decisions are repeated after a restore onto a new host** (2026-12-28): there, addresses, keys and data have to fit together again. PROJ-12 therefore needs PROJ-10 but not PROJ-11.
  - Rejected: also after an upgrade and a rollback, because PROJ-11 compares the data there and there is no earlier release yet; not at all, because equal bytes do not prove that the stack can still decide.

## Accepted cost drivers
- AC-8 "the same decisions on a restored stack" (notable): kept, because it is the purpose of a restore (2026-12-28).
- AC-9/AC-10 "the real pack from GitHub, with a rule for outages" (notable): kept, because it is the only check of a real attestation in CI (2026-12-28).
