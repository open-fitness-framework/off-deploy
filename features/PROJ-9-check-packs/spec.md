# PROJ-9: Check Packs: Install, Remove, List

**Status:** Planned
**Created:** 2026-12-27

## Dependencies
- PROJ-7 (OFE and runner in the stack): `ofe`, `runner` and their recreation together, the reserved account `ofe`, `RUNNER_MEMORY` and its sizing rule — merged
- PROJ-6 (Compose stack): `up`, `status`, the readiness wait, the CLI's access to the services on the private network — merged
- PROJ-5 (Deployment folder): settings registry, `setup`, `check`, the folder's lock — merged
- The released images pinned in the bundle: OFE 0.3.0 (`OFE_PLUGIN_DIR`, `OFE_PLUGIN_ALLOWLIST`, `OFE_ARTIFACT_DIRS`), OFC 0.1.1 (`POST /v1/definitions`, `POST /v1/profiles`), OVA 0.1.0 (`OVA_DEFINITIONS_DIR`)
- Not needed to build this feature, but needed to install the first real pack (and by PROJ-12): a release of `open-fitness-framework/off-checks-inspire-tn` with a pack descriptor (0.1.1)

## User Stories
- As an operator I want to install a released check pack with one command so that the OFE can run its checks, the OVA can evaluate its reports and the OFC holds its definitions.
- As an operator I want a pack refused unless its own repository's release workflow built it, because its JAR is as trusted as the OFE's signing key.
- As an operator I want my stack to return to its previous packs when a new one does not work so that a bad pack does not leave me without an OFE.
- As an operator I want to choose when the services restart so that an install does not end running jobs at a bad time.
- As an operator I want `packs.yaml` alone to bring back the same packs after a restore or on a new host.
- As an issuer I want to remove or replace a pack without losing the ability to evaluate the reports I issued with it.
- As a pack author I want one documented descriptor format so that my pack installs without off-deploy knowing it.
- As an issuer I want to ship my own fitness profiles as a pack, also without any check of my own.

## Out of Scope
- Packs from private GitHub repositories (PROJ-16), from other hosts, or from a local file
- Another way than packs for an operator's own fitness profiles; not planned
- External checks (`OFE_EXTERNAL_CHECKS_DIR`) and the OFE's check configuration (`OFE_CHECK_CONFIGURATION_FILE`)
- Publishing schemas, schema bundles, codelists or any other artifact of a pack to the OFC, and publishing to another catalogue than the stack's own
- Removing or withdrawing definitions and profiles from the OFC; removing kept definitions from the OVA
- Finding newer versions of installed packs, "latest" versions, automatic updates
- Waiting for running jobs before a restart
- Testing a pack before the switch (`ofe checks list --verify` in a container of its own)
- Adding the descriptor to `off-checks-inspire-tn` (that repository)
- A job that runs a pack's checks in the stack test (PROJ-12, needs PROJ-8), and the operator guide (PROJ-13)

## Acceptance Criteria

**Pack descriptor**
- [ ] AC-1: Given the off-deploy release, then a versioned JSON Schema of the pack descriptor is part of it and documented for pack authors: format version, pack name and version, minimum OFE version, and the release's files by name: at most one plug-in JAR, at most one artifacts archive, the definition documents, and the profiles to publish by their path in the archive; a pack has a JAR, an artifacts archive or both.
- [ ] AC-2: Given a release without a descriptor, or with one that has an unknown format version, an unknown member, a name or version other than the requested one, or a file that is not in the release, when `pack install` runs, then it exits 1 with `ERROR PACK_INVALID` naming the problem.

**Verification**
- [ ] AC-3: Given a pack release, when `off-deploy pack install <name>@<version>` runs, then before anything is unpacked it has checked that the attestation of `SHA256SUMS` is valid, was made by a GitHub Actions workflow of the pack's own repository running for the tag `v<version>`, and that the descriptor and every file it names match `SHA256SUMS`.
- [ ] AC-4: Given a missing, invalid or foreign attestation (another repository, another tag, another signer), when `pack install` runs, then it exits 1 with `ERROR PACK_NOT_ATTESTED`; given a file that is missing from `SHA256SUMS` or differs from it, then it exits 1 with `ERROR PACK_CHECKSUM_MISMATCH` naming the file. No option or setting skips these checks.
- [ ] AC-5: Given the setting `PACK_OWNERS` (a comma-separated list of GitHub owners, default `open-fitness-framework`, registered with PROJ-5's registry), when a pack of another owner is installed, then the command exits 1 with `ERROR PACK_OWNER_NOT_ALLOWED` naming the owner and the setting, and requests nothing from GitHub. A name without an owner means `open-fitness-framework`; `packs.yaml` always holds `owner/name`.
- [ ] AC-6: Given a pack whose minimum OFE version is higher than the bundle's OFE, when `pack install` runs, then it exits 1 with `ERROR PACK_NEEDS_NEWER_OFE` naming both versions.
- [ ] AC-7: Given any refusal of AC-2 to AC-6, then `packs.yaml`, the pack files, the OFC and the running services are unchanged.

**Install on a running stack**
- [ ] AC-8: Given a running stack, when a valid pack is installed, then the command prints the pack's full source, a line saying that a plug-in JAR is as trusted as the OFE's signing key, and a line saying that queued and running jobs end; publishes to the OFC; restarts `ofe`, `runner` and `ova`; waits until all three are ready; records the pack in `packs.yaml`; and exits 0.
- [ ] AC-9: Given the stack from AC-8, then `ofe` and `runner` see the same plug-in and artifact directories read-only, both have an `OFE_PLUGIN_ALLOWLIST` with exactly the SHA-256 of the installed packs' JARs, the runner's hardening of PROJ-7 AC-6 is unchanged, and the OVA's `GET /v1/definitions/supported` lists every definition of the pack.
- [ ] AC-10: Given a pack with definitions and profiles, when it is published, then the OFC holds every definition of the descriptor and then every profile the descriptor lists, byte-identical, with `STACK_ORG` as publisher; artifacts already held with the same bytes count as published; nothing else of the pack is sent.
- [ ] AC-11: Given the OFC refuses a definition or profile (e.g. `ID_OWNED_BY_ANOTHER_PUBLISHER`, `VERSION_TAKEN`), when the pack is installed on a running stack, then the command exits 1 with `ERROR PACK_PUBLISH_REFUSED` naming the id and the OFC's code, and no service was restarted and `packs.yaml` is unchanged.
- [ ] AC-12: Given the same pack and version is installed and applied already, when `pack install` runs again, then it changes nothing, restarts nothing and exits 0; if it still waits for `up` (AC-16) and the stack runs, then it is applied now as in AC-8.
- [ ] AC-13: Given another version of the pack is installed, when `pack install` runs, then the new version replaces it, higher or lower; two versions of one pack are never installed together.

**Rollback**
- [ ] AC-14: Given a running stack and a valid pack with which `ofe`, `runner` or `ova` does not become ready within the wait of `up` (default 5 minutes, `--timeout`), or stops with an error before that, when the command notices it, then it restores the previous packs and `packs.yaml`, restarts the three services, waits until they are ready, and exits 1 with `ERROR PACK_ROLLED_BACK` naming the service and its last error code.
- [ ] AC-15: Given the services do not become ready after the rollback either, then the command exits 1 with `ERROR PACK_ROLLBACK_FAILED` naming the service and the command that shows its log, and does not try again; `packs.yaml` holds the previous packs.

**Apply later**
- [ ] AC-16: Given `--no-restart`, or a stack that is not running, when a pack is installed or removed, then it is verified, unpacked and recorded, nothing is published or restarted, and the command says that `off-deploy up` applies it; the next `up` publishes and restarts `ofe`, `runner` and `ova` once, for all pending changes together.
- [ ] AC-17: Given `up` applies a pack and a service does not become ready, or the OFC refuses a publication, then `up` exits 1 naming the pack and the reason; it does not roll back.

**Remove and list**
- [ ] AC-18: Given an installed pack, when `pack remove <name>` runs without `--yes`, then it changes nothing, says what it would do and exits 2 with `ERROR CONFIRMATION_REQUIRED`; with `--yes` the OFE and runner lose the pack's JAR, allowlist entry and artifacts, with the restart and rollback of AC-8 and AC-14.
- [ ] AC-19: Given a pack was removed or replaced by a version without some of its definitions, then `packs.yaml` records them as kept, the OVA still supports them, and the OFC still holds them.
- [ ] AC-20: Given installed and removed packs, when `pack list` runs, then it prints per pack the full name, version, state (installed, waiting for `up`, or removed with definitions kept) and the ids of its definitions; `--json` gives the same as one JSON document; with no pack it says so and exits 0.

**`packs.yaml` and rebuilding**
- [ ] AC-21: Given `setup` in a new or existing folder, then a missing `packs.yaml` is created with comments and no pack; given an unknown key, an invalid name or version, or a pack listed twice, then `check`, `up` and the `pack` commands exit 2 with `ERROR PACKS_INVALID` naming the entry.
- [ ] AC-22: Given a folder with `packs.yaml` but without the pack files (a restore or a new host), when `up` runs, then it downloads and verifies every listed pack as in AC-3 and AC-4, and the plug-in, artifact and definition directories are byte-identical to those before, kept definitions of removed packs included.
- [ ] AC-23: Given `packs.yaml` holds the digest of each release's `SHA256SUMS`, when a rebuild finds another digest, then `up` exits 1 with `ERROR PACK_CHANGED` naming the pack and starts nothing, even if the new files are attested.
- [ ] AC-24: Given the pack files are present and match `packs.yaml`, when `up` runs, then it makes no request to GitHub.

**Safety and limits**
- [ ] AC-25: Given an artifacts archive with an absolute path, a path leading out of its directory, a link or a device file, or a pack whose downloads exceed 256 MiB or whose unpacked files exceed 1 GiB, when it is installed, then the command exits 1 with `ERROR PACK_INVALID` and leaves no file of the pack behind.
- [ ] AC-26: Given `RUNNER_MEMORY` is below the OFE's sizing rule for the installed packs, 662 MiB + (1 + number of packs with a JAR) × 918 MiB, when `pack install`, `check` or `up` runs, then it warns with `RUNNER_MEMORY_LOW` naming the value needed and goes on (3416 MiB for two packs). PROJ-7's minimum of 2498 MiB stays an error.
- [ ] AC-27: Given a pack is installed, then no token or secret appears in output, logs or `packs.yaml`, and the bundle has no additional long-running service.
- [ ] AC-28: Given a pack of at most 1 MiB and a running stack in the CI test environment, when `pack install` runs, then it exits 0 within 3 minutes (measured from its start to its exit, one run).

## Edge Cases
- EC-1: GitHub cannot be reached or limits the requests → `pack install` exits 4 with `ERROR GITHUB_UNREACHABLE` and changes nothing, and `up`, when it has to rebuild (AC-22), exits 4 the same way and starts nothing; the same for the service that holds the signature's trust root.
- EC-2: The repository or the version does not exist, or the repository is private → exit 1 with `ERROR PACK_NOT_FOUND`, saying that private repositories are not supported.
- EC-3: The stack runs but the OFC does not answer → exit 4, nothing changed; `--no-restart` still works.
- EC-4: Two packs declare the same check or definition → the runner refuses to start; the install is rolled back (AC-14).
- EC-5: A profile of the pack uses a definition of the OFE itself and the stack starts for the first time → `up` publishes the profile only after the OFC holds the OFE's own definitions, and exits 0.
- EC-6: A pack without a JAR → no allowlist entry, no additional worker in the sizing rule; with no JAR at all in the stack, `OFE_PLUGIN_ALLOWLIST` is not set, because the OFE refuses an empty one.
- EC-7: The command is interrupted between switching and recording → the next `pack` command or `up` finishes or undoes the change; the stack never stays with files that `packs.yaml` does not describe.
- EC-8: Two `pack` commands, or a `pack` command and `up`, run at the same time → the second waits for the folder's lock.
- EC-9: The definitions or profiles were published before a rollback → they stay in the OFC; installing the pack again finds them there.
- EC-10: The release of an installed pack no longer exists when `up` has to rebuild → exit 1 naming the pack, nothing started. For a removed pack with kept definitions `up` warns, naming the definitions the OVA no longer supports, and goes on.
- EC-11: `PACK_OWNERS` no longer lists the owner of an installed pack → `check` and `up` exit 2 naming the pack and the setting.
- EC-12: An upgrade of off-deploy brings an OFE below a pack's minimum version (a rollback to an older release) → `check` and `up` exit 2 naming the pack and both versions.
- EC-13: `pack remove` of a pack that is not installed → exit 2 with `ERROR PACK_UNKNOWN`.
- EC-14: A new pack version brings a new version of a published profile for the same purpose → both stay in the OFC; the OVA answers `PROFILE_AMBIGUOUS` to a search by purpose, and users name the profile by id and digest. The pack documentation says so.

## Load and limits
- **Expected load:** one to three packs per stack, changed a few times a year; the first real pack is about 0.6 MB with 4 definitions and 17 files in its artifacts archive.
- **Limits:** 256 MiB of downloads and 1 GiB unpacked per pack (AC-25); definitions and profiles at most 1 MiB each (the OFC's limit); install within 3 minutes for a small pack (AC-28); no additional long-running service (AC-27), so PROJ-7's 7 GB total for the defaults stays valid; a second pack with a JAR needs `RUNNER_MEMORY` of 3416 MiB and therefore more than the 8 GB minimum host.

## Technical Constraints
- None beyond `docs/stack.md`: the services are configured only through their documented settings, and no GitHub account is needed on the host.

## Open Questions
- [ ] _none_

## Product Decisions
- **Checksums and an attestation are required** (2026-12-27): a pack's JAR is as trusted as the OFE's signing key. The attestation checked is the one of `SHA256SUMS`, which the pack's own workflow signs; the other files may be signed by a shared release workflow (as in `off-checks-inspire-tn` 0.1.0) and are covered by the checksums.
  - Rejected: checksums only, because a release tampered with before the first install would go unnoticed; a list of packs in the off-deploy release, because every pack version would need an off-deploy release.
- **Each pack release ships a descriptor** (2026-12-27): it names the pack's files, the minimum OFE version and what is published.
  - Rejected: deriving everything from file names, because the minimum OFE version could not be checked; extending the OFE's plug-in manifest, because it needs an off-engine release and still would not name the artifacts archive.
- **Pack changes apply at once, `--no-restart` leaves them to the next `up`** (2026-12-27).
  - Rejected: applying only at `up` (one more command than the briefing asks for); always at once (the operator could not choose when running jobs end).
- **Automatic rollback for `pack install` and `pack remove`** (2026-12-27).
  - Rejected: a test in a container of its own before the switch, alone or together with the rollback.
- **Only allowlisted owners** (2026-12-27): `PACK_OWNERS`, default `open-fitness-framework`.
  - Rejected: any public repository, with or without a short form for OFF packs, because a mistyped or unwanted owner would be accepted.
- **The OVA keeps the definitions of removed and replaced packs** (2026-12-27): earlier reports can still be evaluated. This differs from the briefing, where removing is the reverse of installing.
  - Rejected: removing them, because requirements using them would become `UNKNOWN`; a `--purge` option.
- **Too little runner memory is a warning** (2026-12-27): a job may never use all packs.
  - Rejected: refusing the install; allowing only one pack.
- **Own fitness profiles come only through packs** (2026-12-27); a pack may therefore consist of artifacts only.
  - Rejected: a feature of its own; a folder for profiles in PROJ-9.
- **Public repositories now, private ones later as PROJ-16** (2026-12-27).
  - Rejected: private repositories in PROJ-9, because of a long-lived GitHub token on the host and a second way to verify attestations.
- **Profiles are published when the descriptor lists them** (2026-12-27): the OVA finds a profile by purpose only in the OFC. The briefing names only definitions.
  - Rejected: definitions only; every profile of the pack, because its author may not intend that.
- **Published as `STACK_ORG`** (2026-12-27): like the OFE's own definitions, with a short-lived token and no additional account.

## Accepted cost drivers
- AC-14/AC-15 "automatic rollback of a failed install or removal" (dominant): kept in full, because a pack that does not work would otherwise leave the stack without an OFE until someone repairs it (2026-12-27).
- AC-3/AC-4 "the attestation is required" (dominant): kept, because checksums alone do not prove who built a JAR that is as trusted as the signing key (2026-12-27).
- AC-16/AC-17 "`--no-restart`, applied by the next `up`" (notable): kept, because the operator must be able to choose when running jobs end; `up` needs the logic anyway for a stack that is not running (2026-12-27).
- AC-19/AC-22 "a rebuild brings back kept definitions of removed packs too" (notable): kept, because earlier reports must stay evaluable after a restore (2026-12-27).
