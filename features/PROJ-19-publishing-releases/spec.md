# PROJ-19: Publishing Releases and Dependency Updates

**Status:** Planned
**Type:** Platform
**Created:** 2026-12-28
**Revised:** 2026-12-28 (AC-5, AC-8 and the dependencies fit PROJ-10 to PROJ-13; AC-22 and EC-5: upgrades from the published release)

## Dependencies
- PROJ-2 (CI and test environment): `Dockerfile`, delivery pipeline, image scan — merged
- PROJ-5 to PROJ-7 (Deployment folder and stack): the host wrapper, the bundle with its pinned images, the stack test — merged
- PROJ-10 (Backup and restore) and PROJ-12 (Quick start end to end): the stack test and its variable for release runs, `OFF_DEPLOY_E2E_RELEASE_RUN` — merged
- PROJ-11 (Upgrade and rollback): the check of the previous release's deployment folder (its AC-19), for which AC-13 supplies the test data, and the upgrade and rollback test (its AC-8 and AC-15), which AC-22 extends — merged
- The Java release component of factory-pipelines (`java-release`, v0.5.0 or later), as used by off-engine, off-catalogue and off-evaluator

## Prerequisites (human)
Needed before the first rehearsal or release, not for building this feature (the dry run needs none of them):
- [x] GitHub environment `release` with the maintainer as required reviewer, limited to tags `v*`
- [x] A repository ruleset for tags `v*` with "Restrict updates" and "Restrict deletions", without bypass (separate from the `[tf]` rulesets)
- [x] The organisation's release app installed for off-deploy (its secrets `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY` already reach this repository)
- [x] After the first release: the GHCR package `off-deploy` made public

## User Stories
- As a maintainer I want a release to be one pull request, one tag and one approval so that releases are safe and repeatable.
- As a maintainer I want pull requests for new versions of the services and libraries, tested with the whole stack, so that a release is always a combination that works.
- As an operator I want the release notes to say which service versions a release has and what is known about their security so that I can decide about an upgrade.
- As a security-conscious operator I want to verify that the image was built from this repository so that I run exactly what was tested.

## Out of Scope
- Making the first release (0.1.0); the maintainer does it when the quick-start test passes (PROJ-12) and the walks by hand of PROJ-13 are done
- The `upgrade` and `rollback` commands (PROJ-11)
- Renovate, and update proposals in operators' own deployment repositories
- Merging update pull requests automatically
- Updating the tools that the `Dockerfile` pins by checksum (Docker CLI, Compose, restic and the PostgreSQL client); they are updated by hand
- Regular scans of releases that are already published
- A `latest` tag, nightly images, `linux/arm64`, Maven Central
- Attaching the runnable JAR; it needs the tools in the image
- Changes to the release component in factory-pipelines

## Acceptance Criteria

**What a release contains**
- [ ] AC-1: Given a release `X.Y.Z`, then `ghcr.io/open-fitness-framework/off-deploy` has the tags `X.Y.Z` and `X.Y` for one `linux/amd64` image; `X.Y.Z` never moves, `X.Y` names the highest released patch of its line, and there is no `latest`.
- [ ] AC-2: Given a released image, then `off-deploy version`, the token server's `/health` and the image labels show `X.Y.Z` and the tagged commit, and `gh attestation verify` succeeds with the command in the release notes.
- [ ] AC-3: Given the GitHub release of `vX.Y.Z`, then it has the host wrapper as the file `off-deploy` and a `SHA256SUMS` that covers every attached file; the wrapper is byte-identical to what `off-deploy wrapper` prints.
- [ ] AC-4: Given the release notes, then they contain the section of `CHANGELOG.md`, a table with the version of the OFE, OFC, OVA, Caddy and PostgreSQL in this release and in the previous one, the section "Manual steps" ("None" if there are none), and the image with its digest.

**Making a release**
- [ ] AC-5: Given a branch, when the release is prepared for `X.Y.Z` with one script, then it sets the version in all POMs and in the one place where `README.md` names the release, turns `## [Unreleased]` in `CHANGELOG.md` into the dated section and writes the version table and the section "Manual steps" into it; an invalid version, or nothing changed since the last release, makes it fail without changing a file.
- [ ] AC-6: Given only service images have changed since the last release, when the script runs, then this counts as a change, and the section names the new service versions.
- [ ] AC-7: Given a tag `vX.Y.Z` on a commit of `main`, then the release run starts; another tag form, a commit that is not on `main`, or a version that is already released stops it before anything is built.
- [ ] AC-8: Given a release run, then the whole stack test runs with exactly the image that will be published; if a test fails, nothing is published. For this test, every run of the release workflow (release, rehearsal and dry run) sets `OFF_DEPLOY_E2E_RELEASE_RUN=true` (PROJ-12, AC-10).
- [ ] AC-9: Given the checks have passed, then the run waits for the approval in the environment `release`; without it nothing is published. After it, exactly the tested image is published, without a new build.
- [ ] AC-10: Given a tag `vX.Y.Z-rc.N`, then the same run is a rehearsal: the image goes to `off-deploy-rehearsal`, and the GitHub release is marked as a pre-release.
- [ ] AC-11: Given a release has been published, then a pull request sets the next `-SNAPSHOT` version, and its checks start by themselves.
- [ ] AC-12: Given a pull request that changes the release workflow, its configuration or its scripts, or a dry run started by hand, then it does everything up to the approval, and nothing is pushed or published; a pull request that changes only the `Dockerfile` or a `pom.xml` starts none.
- [ ] AC-13: Given a release `X.Y.Z`, then a deployment folder written by it is available as test data for the next release (PROJ-11, AC-19), without real secrets and without a step by hand.

**Security of the pinned images**
- [ ] AC-14: Given a release run, then every image the bundle pins is scanned, and the run's summary lists the critical vulnerabilities per image, with and without a fix, before the approval is requested; findings do not stop the run.
- [ ] AC-15: Given a published release, then its notes list the same findings per image with the date of the scan, or say that there are none.
- [ ] AC-16: Given the off-deploy image itself has a critical vulnerability with a fix, then the run stops, as in the sibling repositories.

**Dependency updates**
- [ ] AC-17: Given the Dependabot configuration, then it covers Maven, the GitHub Actions, the `Dockerfile`, the bundle's Compose files and the test environment's, once a week; OFE, OFC and OVA get a pull request each, all other updates one pull request per kind.
- [ ] AC-18: Given the bundle, then every pinned image stands in a form that Dependabot reads and updates, with tag and digest; the check `compose-bundle` fails otherwise.
- [ ] AC-19: Given a pull request by Dependabot that changes the bundle, then the stack test runs with the new version, and nothing is merged automatically.
- [ ] AC-20: Given a new major version of Java or PostgreSQL, then Dependabot proposes nothing for it, and the organisation's `tf-*` workflows are left out.
- [ ] AC-22: Given a published release of the same major version that is lower than the version under test, when the stack test runs, then its upgrade and rollback test (PROJ-11, AC-8 and AC-15) uses the image of the highest such release as the previous one, so that the data passes through the real migrations; without such a release it uses two images made from the build.

**Documentation**
- [ ] AC-21: Given `docs/operations.md`, then its release runbook covers preparing, tagging, approving, the rehearsal, a failed run and the prerequisites above; for the general flow it refers to the component's guide. `README.md` shows how to install the wrapper from a release and how to verify the image.

## Edge Cases
- EC-1: The image is published but the GitHub release fails → running the failed jobs again finishes the release without pushing the image again.
- EC-2: A scan cannot run (registry or vulnerability database unreachable) → the run fails; it never reports "no findings" for an image it did not scan.
- EC-3: A service image was replaced or removed in its registry → pulling it by digest fails in the stack test, and nothing is published.
- EC-4: A new service version needs a changed setting in the bundle → the stack test of its pull request fails; the maintainer adds the change to the pull request or closes it.
- EC-5: A service releases a new version with an incompatible migration → as EC-4 for a new stack; for an existing one, the upgrade test fails once there is a published release to start from (AC-22).
- EC-6: The same image is pinned in several places of the bundle (e.g. for the OFE and its runner) → an update changes all of them.
- EC-7: A patch release for an older line (0.1.4 after 0.2.0) → `0.1` names 0.1.4, `0.2` stays.
- EC-8: A bad release was published → a fixed patch release follows, and the notes of the bad one say so; tags are never moved or deleted.
- EC-9: The first release has no previous one → the version table has only the new versions.

## Load and limits
- **Expected load:** a release every few weeks; a handful of update pull requests a week.
- **Limits:** not relevant for operators. In CI a release run contains the stack test (about 15 minutes, measured on the pull request of PROJ-9) and the scans of the pinned images.

## Technical Constraints
- The release component of factory-pipelines does the publishing, as in the sibling repositories, so that fixes made there reach every OFF project (`docs/stack.md`). Its v0.5.0 has no setting for additional text in the release notes; what AC-15 needs beyond it stays in this repository.
- Dependabot, not Renovate (see Product Decisions).

## Open Questions
- [ ] _none_

## Product Decisions
- **Dependabot proposes all updates** (2026-12-28): the sibling repositories use it, it needs no token, workflow or app, and its pull requests run the same stack test. This changes the plan of the briefing and of `docs/stack.md`.
  - Rejected: Renovate for everything, because it needs a scheduled workflow and a token with write access; both tools, because their configurations must not overlap.
- **All pinned images are scanned, and findings are listed but do not stop a release** (2026-12-28): a finding says nothing about whether the stack is affected, so the maintainer decides at the approval.
  - Rejected: stopping the release, because a finding in a third-party image could block an urgent fix; scanning only the off-deploy image, because nobody would notice a problem in Caddy, the part reachable from the internet.
- **One pull request per service, the others grouped** (2026-12-28): a failing stack test then names the service, while library updates do not flood the list; in off-engine ten of them were combined by hand.
- **The release has the image and the host wrapper, not the JAR** (2026-12-28): the image is the release; the wrapper is the only file an operator installs on the host.
- **Only changes to the release setup start a dry run in pull requests** (2026-12-28, cost-driver review): the original criterion also had the `Dockerfile` and every `pom.xml`, as in the sibling repositories. The normal CI already runs the stack test on those changes; a problem that affects only releases then shows up in the release run, before anything is published.
  - Rejected: the siblings' triggers, because most library updates would run the stack test twice; a dry run without the stack test, because it would differ from the real release.
- **This feature builds the mechanism only** (2026-12-28): the first release follows when the quick-start test passes, as the PRD says.
- **Rehearsals and dry runs count as release runs for the stack test** (2026-12-28): they test the same as a release, so an unreachable GitHub fails them too.
  - Rejected: only real releases, because a missing origin check would first show up at the release.
- **The upgrade test starts from the published release** (2026-12-28): PROJ-11 built it with two images from the same build, because there is no release yet. Both have the same service versions, so no migration between versions runs, and an update could pass every test and still break existing stacks.
  - Rejected: naming the gap in EC-5 only, because operators would be the first to run such a migration.

## Accepted cost drivers
- AC-8 "the whole stack test with exactly the image that is published" (dominant): kept, because operators run this image, and a release cannot be taken back (2026-12-28).
- AC-14/AC-15 "scan all pinned images and list the findings" (notable): kept, because a release decides which versions of all services operators run (2026-12-28).
