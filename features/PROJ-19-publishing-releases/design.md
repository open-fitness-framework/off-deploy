# Design: PROJ-19 Publishing Releases and Dependency Updates

**Spec:** [spec.md](spec.md)

**Architecture impact:** Building blocks: new "Release scripts" (`scripts/release/`), CLI gets the command `version`; Key flows: new flow "A release", changed "CI on a pull request" (the upgrade test starts from the published release); Data and state: `CHANGELOG.md`, and the test data `previous-release/` is written by every release; Interfaces: published image, GitHub release with the host wrapper, `OFF_DEPLOY_E2E_RELEASE_RUN` is now set by the release run; Cross-cutting: testing; Deployment: release workflow and Dependabot. Records: new `docs/decisions/PROJ-19-pinned-images-stand-literally-in-the-compose-files.md`, `docs/decisions/PROJ-19-every-release-leaves-its-folder-as-test-data.md`

## A) Components
```
Release
+-- Preparation script            versions, README, changelog section, test folder; all or nothing
+-- Release workflow
|   +-- Build and test            release component: tag, checks, image, whole stack test, scan of the image
|   +-- Scan                      every image the bundle pins; findings in the run's summary
|   +-- Publish                   release component: approval, image, attestation, GitHub release, next version
|   +-- Findings                  adds the same findings to the release notes
Dependency updates
+-- Dependabot configuration      weekly; one pull request per service, one per other kind
+-- Check "compose-bundle"        every pinned image stands where Dependabot reads it
Command off-deploy version        version and commit
Stack test
+-- Upgrade and rollback          from the highest published release to the version under test
Documentation                     runbook "Release", README: install the wrapper, verify the image
```

## B) Data Model
- **Changelog:** one section per release with the changes, "Service versions" (OFE, OFC, OVA, Caddy, PostgreSQL; this release and the one before) and "Manual steps". It is the source of the release notes.
- **Findings:** per pinned image the critical vulnerabilities with package, installed and fixed version, and the date of the scan. Kept as a file of the run, then as a section of the release notes.
- **Folder of the previous release:** `.env`, `accounts.yaml`, `.gitignore` and `packs.yaml` as the prepared release writes them, among the CLI's test data. Never a secret.
- **Nothing new at run time** for operators.

## C) Technical Decisions
- **The release component of factory-pipelines builds and publishes** (AC-1, AC-2, AC-7, AC-9 to AC-12, AC-16; Technical Constraint). Its two stages are called one by one, so that the scan stands between them; the component documents this for a project's own gates.
- **The whole stack test runs in the component's image job** (AC-8), against the image by its digest. That job already has a registry on port 5000, so the test environment starts without its own. The component then publishes the image by that digest; tags the test pushes to the job's registry do not matter.
- **The scan is a job of its own between build and publish** (AC-14): the approval is asked for only when its summary is there. An image without a complete report fails it (EC-2).
- **The findings reach the notes in a last job** (AC-15), because the component has no setting for more text. It replaces its own section, so it can run again (EC-1).
- **The preparation script does all its work on copies and writes at the end** (AC-5). The component's own command sets versions and date; the script adds what is special here: service versions from the tag of the previous release, "Manual steps", `README.md`, the test folder.
- **A changed service image is a change** (AC-6): the script compares the pinned images with those of the highest release below the new version.
- **PostgreSQL is pinned as `19.0-alpine`** instead of `19-alpine`, with the same digest (AC-4): the table then names a version. If only a digest changes, the table says "new build".
- **The preparation writes the test folder** (AC-13) with the CLI's own `setup` code and test stand-ins for Docker. Merging the release leaves it on `main`.
- **The upgrade test has one path** (AC-22): a fresh stack on the older release, then upgrade and rollback. With a published release the older one is that image, unchanged, with the real check pack; without one both are made from the build. So every pull request proves the path before there is a release.
- **The published release is found in the image registry** (AC-22). If the registry refuses, GitHub's page of the latest release tells "nothing published" from "published but not public"; the second fails and says so.
- **Dependabot** (AC-17 to AC-20): services excluded from the group of the other images; major versions of Java and PostgreSQL ignored; `tf-*` files excluded. factory-pipelines is excluded too, because the factory raises it with its own pull request, together with the schema addresses.
- **`off-deploy version`** is in the CLI guide but was not built; AC-2 needs it.

## D) Dependencies
- No new packages in the product
- `aquasecurity/setup-trivy` (GitHub Action, pinned by commit): the scanner, in the version the release component uses (needed by AC-14)
- Python 3, standard library only, for the release scripts, as in the release component they call and in the sibling repositories (needed by AC-5, AC-14, AC-15)

## E) Backend Needed?
No. Workflows, scripts, configuration and one small command.

## F) Operations
- **New dependencies → health check:** none
- **New state → `state`:** none
- **New secrets (names only):** none to create here. The organisation's `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY` are passed to the publish stage by name.
- **Feature flag:** none; a release starts only from a tag and needs an approval
- **Changed limits:** none
- **Checks:** new `release-config`, `dependabot` and `release-scripts`

## G) Cost drivers
- **AC-8** the whole stack test with exactly the published image · listed in the spec
- **AC-14/AC-15** scan of all pinned images, findings in run and notes: two more jobs and a script · listed in the spec
- **AC-22** upgrade from the published release: a second stack start in every stack test, a few minutes · **not listed**, cheaper variant: only in release runs, so that an update's pull request would not show a broken migration
- **AC-13** a folder of every release without a step by hand · **not listed**, cheaper variant: only when the folder's format changes, as PROJ-11 had it
- **AC-5** "fails without changing a file" · **not listed**, cheaper variant: the maintainer discards the changes with git

## H) Consequences
At the load from the spec (a release every few weeks, a handful of update pull requests a week):
- **Memory:** unchanged for operators; in CI one stack at a time, as before.
- **Response time:** unchanged. A release run takes about the stack test plus the checks and the scans, estimated 30 to 40 minutes before the approval; the stack test grows by a few minutes.
- **Storage growth:** one image per release in GHCR; workflow files are kept 7 to 14 days.
- **Running cost:** none (public repository).

## I) Shared code
**off-core `0.3.0`** (read from: tag `v0.3.0`, for PROJ-11)
- **Reused:** nothing new
- **Candidate to move:** none in off-core. Additional text for release notes would fit the release component of factory-pipelines; the spec keeps changes there out of scope.

## Decision Log
- **Decision:** every pinned image stands literally as `image: name:version@digest` at its service, repeated where two services share it | **Simpler alternative:** the YAML anchor for the OFE stays | **Why not enough:** Dependabot replaces only literal lines, so the OFE would never be updated (AC-18, EC-6) (2026-12-28) → record docs/decisions/PROJ-19-pinned-images-stand-literally-in-the-compose-files.md
- **Decision:** preparing a release replaces the stored folder of the previous release with its own | **Simpler alternative:** only when the format changes (PROJ-11) | **Why not enough:** AC-13 asks for every release and no step by hand (2026-12-28) → record docs/decisions/PROJ-19-every-release-leaves-its-folder-as-test-data.md
- **Decision:** the test environment starts without its registry in the release job | **Simpler alternative:** another port for the registry everywhere | **Why not enough:** it is not simpler: tests and Compose file would need a setting; the job's registry does the same (AC-8) (2026-12-28)
- **Decision:** the published image is tested unchanged, with the real check pack from GitHub | **Simpler alternative:** add the test's stand-in for GitHub to it | **Why not enough:** the stand-in is compiled against today's code and would break with an older release. If GitHub cannot be reached, a normal run goes on without the pack and warns, a release run fails, as PROJ-12 decided (2026-12-28)
- **Decision:** release scripts in Python | **Simpler alternative:** shell, as the host wrapper | **Why not enough:** editing a changelog and reading scan reports in shell is hard to test; the component needs Python on the same machines anyway (2026-12-28)
- **Decision:** the scan runs after the build stage, not beside it | **Simpler alternative:** both at once, some minutes faster | **Why not enough:** a wrong tag has to stop everything (AC-7) (2026-12-28)

## Implementation
- `scripts/check-bundle` also refuses the tag `latest`, which has the right form but no version.
- `prepare.py` takes the release component from GitHub, in the version `release.yml` calls, so both use the same rules for versions and changelog.
- The upgrade test starts a stack of its own on the older release with a new backup target; the tests of the S3 target and of 10,000 files go on with that stack.
- If the registry refuses anonymous access although there is a GitHub release, the upgrade test fails and asks to make the package public, instead of quietly testing with two images of the build.
- `off-deploy version` prints `off-deploy X.Y.Z (commit <sha>)` from the image's own variables.
