# Design: PROJ-9 Check Packs: Install, Remove, List

**Spec:** [spec.md](spec.md)

**Architecture impact:** Building blocks: `off-deploy-e2e` also uses the CLI's test classes; the CLI gets the package `…cli.pack` and the commands `pack install`, `pack remove`, `pack list`; the bundle gets four optional files (`compose.packs.yml`, `compose.plugins.yml`, `compose.artifacts.yml`, `compose.definitions.yml`). Key flows: new flow "a check pack is installed"; "start of the stack" gets a step before and a step after the start. Data and state: `packs.yaml` (was planned) and the folder `packs/`. Interfaces: provided: the pack descriptor format and its schema (`off-deploy pack schema`), the `pack` commands (were planned); consumed: the OFC write API by the CLI and the GitHub releases of packs (were planned), new: GitHub's attestations API and Sigstore's trust root. Records: new `docs/decisions/PROJ-9-pack-descriptor.md`, `docs/decisions/PROJ-9-packs-yaml-describes-the-running-packs.md`, `docs/decisions/PROJ-9-packs-need-an-attestation-of-their-own-repository.md`, `docs/decisions/PROJ-9-one-lock-per-deployment-folder.md`

## A) Components
```
off-deploy-cli
+-- commands
|   +-- pack install <name>@<version> [--no-restart] [--timeout]
|   +-- pack remove <name> --yes [--no-restart] [--timeout]
|   +-- pack list [--json]
|   +-- pack schema          prints the descriptor's JSON Schema
|   +-- up                   + rebuilds missing pack files before the start,
|                              + publishes waiting packs after the start
+-- pack (new)
|   +-- packs file           reads, checks and writes packs.yaml
|   +-- descriptor           reads and checks a pack's descriptor (off-deploy-pack.json)
|   +-- release source       downloads from GitHub with the limits of AC-25
|   +-- attestation check    who built SHA256SUMS
|   +-- archive reader       unpacks only plain files and directories
|   +-- store and sets       verified release files; directories the services mount
|   +-- publisher            sends definitions, then profiles, to the OFC
|   +-- switch               restart, wait, record, or roll back
+-- folder
|   +-- registration         PACK_OWNERS, packs.yaml in setup, the pack checks of check and up
+-- stack
|   +-- start with packs     adds the optional bundle files and their variables

Compose bundle
+-- compose.packs.yml        ofe, runner and ova are recreated together
+-- compose.plugins.yml      ofe and runner: plug-in directory and allowlist (only with a JAR)
+-- compose.artifacts.yml    ofe and runner: artifact directories (only with an archive)
+-- compose.definitions.yml  ova: definitions directory (only with definitions)
```

## B) Data Model
**`packs.yaml`** (deployment folder, belongs to the operator, meant to be committed) has two lists:
- `packs`: per installed pack its full name `owner/name`, its version and the SHA-256 of the release's `SHA256SUMS`.
- `kept`: per removed or replaced pack version the same three values and the id and SHA-256 of each definition the OVA still has to support.

**`packs/`** (deployment folder, git-ignored, can always be rebuilt from `packs.yaml`):
- the *store*: the release files of every listed pack exactly as downloaded: `SHA256SUMS`, descriptor, JAR, archive, definitions;
- the *sets*: one directory per combination of packs, with the plug-in, artifact and definition directories the services mount. A set is never changed once it is in use; its name is derived from its content;
- the note *applied*: which packs the services were last ready and published with, so that `pack list` can say "waiting for `up`". If it is missing (restore), everything counts as waiting; publishing again is harmless;
- the note *started*: every combination the services were started with since then, written before the start and removed once they are ready. While it exists, any of them may be running: their files are kept, and an interrupted change is undone;
- the note *switching*: exists only while a command changes the running packs, so that an interrupted change is noticed. Without *started*, the services were ready and only the recording is missing: the change is finished.

**Descriptor** `off-deploy-pack.json` in each pack release: format version, name, version, minimum OFE version, plug-in JAR (at most one), artifacts archive (at most one), definition documents, profile paths in the archive.

The chain of trust on disk: `packs.yaml` holds the digest of `SHA256SUMS`, which holds the digest of every release file; the sets are compared with those files. So `up` can tell without GitHub whether the files are the right ones.

## C) Technical Decisions
- **The attestation is checked with Sigstore's Java library** inside the CLI: it checks the signature, the certificate, and both transparency logs against Sigstore's public trust root. On top, the CLI requires that the certificate names GitHub Actions as issuer, the pack's own repository as source *and* as the home of the workflow that signed, and the tag `v<version>` (AC-3, AC-4).
- **Owner check first, then downloads into a folder of their own**, attestation, checksums, descriptor, and only then unpacking. Any refusal deletes that folder, so nothing is left (AC-5, AC-7, AC-25).
- **Immutable sets instead of changing one directory:** the services keep their old files until the switch, and a rollback only starts them with the previous set, which is still there (AC-14, EC-7).
- **`packs.yaml` is written last.** Until the services are ready it describes the previous packs, so whatever interrupts the command, the recorded state is one that worked; the next command puts it back (AC-8, AC-14, AC-15, EC-7).
- **Publish before the restart in `pack install`, after the start in `up`.** With a running OFC, a refusal is noticed before anything is touched (AC-11). In `up` the OFC may not exist yet, and a profile may need the OFE's own definitions, which the OFE publishes after its start; `up` waits for them (AC-16, AC-17, EC-5).
- **Publishing over the private network with a token made for this command:** the CLI signs a short-lived `ofc:publish` token for `STACK_ORG` with the token server's key, as `token mint` does; no account is added and the token is never written anywhere (AC-10, AC-27).
- **The three services are recreated together** when the set or its files change, including files that were rebuilt under the same name (AC-8, AC-16, AC-22).
- **A definition that several packs share is given to the OVA once,** because the OVA refuses to start with duplicates (AC-9, AC-19).
- **One lock for every command that changes the folder or the stack's packs** (EC-8).
- **Limits are counted while reading,** not taken from headers: 256 MiB of downloads, 1 GiB unpacked, 1 MiB per document (AC-25).

## D) Dependencies
- `dev.sigstore:sigstore-java`: checks attestations: certificate chain, signature, transparency logs, trust root updates (AC-3, AC-4)
- `org.apache.commons:commons-compress`: reads `.tar.gz` archives with their entry types (AC-25)

## E) Backend Needed?
No. Everything runs in the operator's CLI call; the services get files and settings they already support. No long-running service is added (AC-27).

## F) Operations
- **New dependencies → health check:** none. GitHub and Sigstore are needed only while a pack is installed or rebuilt; no running service uses them.
- **New state → `state`:** `packs.yaml` in the deployment folder: must be backed up by the operator's project (part of the folder). `packs/` need not be. Section 3 of `docs/operations.md` says so; `.factory/delivery.json` stays unchanged (operating mode "delivered").
- **New secrets (names only):** none
- **Outgoing connections, documented for operators:** `api.github.com`, `github.com`, `release-assets.githubusercontent.com`, `tuf-repo-cdn.sigstore.dev`
- **Feature flag:** none; a stack without packs starts exactly as before.
- **Changed limits:** none. `RUNNER_MEMORY` keeps its default; the sizing rule is a warning (AC-26).

## G) Cost drivers
- **AC-14/AC-15 (automatic rollback):** needs sets side by side, the switching note and the late recording · listed in the spec
- **AC-3/AC-4 (attestation required):** brings the largest dependency, and a test signing service made at test time · listed in the spec
- **AC-16/AC-17 (`--no-restart`):** `up` has to know what still waits · listed in the spec
- **AC-19/AC-22 (kept definitions are rebuilt):** `packs.yaml` lists removed versions too · listed in the spec
- **EC-7 (interrupted command):** the switching note and its handling at every `pack` command and `up` · **not listed**, cheaper variant: only `up` repairs an interrupted change, and `pack` commands ask for it
- **EC-5 (profile that uses the OFE's own definitions):** `up` watches the OFE's publishing state before it sends profiles again · **not listed**, cheaper variant: `up` fails once and a second `up` publishes the profile

## H) Consequences
At the load from the spec (one to three packs, changed a few times a year, about 0.6 MB each):
- **Memory:** running services unchanged with one pack; each further pack with a JAR needs 918 MiB more for the runner (3416 MiB for two), reported by a warning. The CLI's own container streams files and does not hold them in memory.
- **Response time:** install of a small pack: seconds for download and check, then the restart of three services; limit 3 minutes (AC-28), measured in the stack test. `up` with unchanged packs: the archives are unpacked once into a temporary folder and compared, about a second, no request to GitHub.
- **Storage growth:** about three times a pack's size in `packs/` (downloaded and unpacked), at most a little over 1.5 GiB per pack at the limits; unused sets and versions are deleted after a successful change. The image grows by the size of the Sigstore library.
- **Running cost:** none. GitHub allows 60 anonymous API requests per hour and address; an install needs one or two.

## I) Shared code
**off-core `0.3.0`** (read from: tag `v0.3.0` and the installed package)
- **Reused:** the strict JSON reader, for descriptors, definitions and profiles (AC-2, AC-10)
- **Candidate to move:** none. The descriptor is a matter of off-deploy only.

## Decision Log
- **Decision:** a descriptor file `off-deploy-pack.json` with a format version and strict rules, its schema printed by `off-deploy pack schema` | **Simpler alternative:** only document the format | **Why not enough:** AC-1 makes the schema part of the release, and authors must be able to get the one that fits it (2026-12-27) → record docs/decisions/PROJ-9-pack-descriptor.md
- **Decision:** `packs.yaml` describes the packs that run or will run after the next `up`, is written last, and everything in `packs/` can be rebuilt from it | **Simpler alternative:** one directory changed in place | **Why not enough:** no way back after a failed start (AC-14), and an interruption leaves files nobody recorded (EC-7) (2026-12-27) → record docs/decisions/PROJ-9-packs-yaml-describes-the-running-packs.md
- **Decision:** Sigstore's Java library and fixed rules on the certificate, without a setting to relax them | **Simpler alternative:** the `gh` or `cosign` program in the image, or checksums only | **Why not enough:** `gh` needs a GitHub account for this; another program would have to be pinned, scanned and updated, and its trust root could only be replaced in tests by an option that must not exist (AC-4); checksums were rejected in the spec (2026-12-27) → record docs/decisions/PROJ-9-packs-need-an-attestation-of-their-own-repository.md
- **Decision:** `up` and the `pack` commands hold the lock the account commands already use for their whole run | **Simpler alternative:** a second lock only for packs | **Why not enough:** `up` also writes secrets under the first lock; two locks taken in different order can block each other (EC-8) (2026-12-27) → record docs/decisions/PROJ-9-one-lock-per-deployment-folder.md
- **Decision:** small optional bundle files, added only when a pack needs them | **Simpler alternative:** always mount the directories, empty if there is no pack | **Why not enough:** the OFE refuses an empty allowlist (EC-6) and an artifact directory without artifacts (2026-12-27)
- **Decision:** `commons-compress` for the archive | **Simpler alternative:** a small reader of our own | **Why not enough:** long names and extended headers are easy to get wrong, and mistakes there are security holes (AC-25) (2026-12-27)
- **Decision:** the test trust root and test GitHub address are given to the code by tests, never by a setting; the stack test builds a test image on top of the release image | **Simpler alternative:** a hidden setting | **Why not enough:** AC-4: nothing may skip the checks (2026-12-27)

## Implementation
Built as planned: package `…cli.pack`, the commands `pack install|remove|list|schema`, the steps in `up`, four bundle files, `packs.yaml` and `PACK_OWNERS` through the registry, the page `docs/check-packs.md` for operators and pack authors, and the four decision records.

Additions and deviations:
- **A fourth bundle file, `compose.packs.yml`**, carries the label that recreates `ofe`, `runner` and `ova` together (AC-8, AC-16, AC-22); it is also needed when no pack has a JAR.
- **The restart stops `ofe` first**, then starts `runner` and `ova`, then `ofe`, so that the OFE never works with a runner that has another set of packs (AC-9).
- **Two warnings the spec does not name:** `PACK_DEFINITIONS_MISSING` when the release of a *removed* pack no longer exists and its definitions cannot be rebuilt (the stack starts without them; for an *installed* pack `up` still refuses, EC-10), and `PACK_FILES_MISSING` in `config`, which only shows what `up` would do and downloads nothing.
- **Absolute paths in long tar names:** Commons Compress removes the leading `/` from names in extended headers without saying so. The archive reader looks at those headers itself and refuses them, and limits them to 1 MiB (AC-25).
- **Sigstore's library without its signing parts:** the OpenID login and gRPC clients are excluded; the image contains no Jackson 2. A few of its transitive versions are pinned in the parent POM because its modules ask for different ones.
- **Tests:** unit tests run the real download, attestation check and unpacking against a local HTTP server with keys made at test time. The stack test uses the real files of off-checks-inspire-tn 0.1.0, checked by their SHA-256, with a descriptor and an attestation made by the test, in an image derived from the built one. The release image has no option or setting for this.
- **The note *started* (after the first acceptance):** the first version concluded from `packs.yaml` alone that an interrupted change had finished, which is wrong for a waiting pack (EC-7), and did not know what runs after a failed `up`, so its files could be deleted (AC-16, AC-17).
