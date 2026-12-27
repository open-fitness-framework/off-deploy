# QA Report: PROJ-9 Check Packs: Install, Remove, List (#29)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-27 · **Commit:** `8829b43`, and again after the first acceptance (B-2, B-3)

## Result
**Production-ready:** Yes, provided the stack test (`StackIT`) is green in CI
- Acceptance criteria: 26 of 28 passed in the factory container; AC-9 and AC-28 need running containers (Docker daemon) and are covered by `StackIT`, which runs only in CI and was **not run here**
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 open (three found and fixed, see below)

How it was tested without Docker: `PackCommandsTest` runs the real commands with the real download, attestation check and unpacking against a local HTTP server, and a simulated Compose, OFC and OVA. Where a line below says "simulated stack", `StackIT` repeats it in CI with real containers. In addition, the packaged JAR was run by hand, with a stand-in for the `docker` program.

## Acceptance Criteria
- ✅ AC-1: schema in the JAR, printed by `pack schema`, described in `docs/check-packs.md`; 34 descriptors give the same answer from schema and reader (`DescriptorTest`)
- ✅ AC-2: no descriptor, other format version, unknown member, other name, other version, missing file → `PACK_INVALID`. The real off-checks-inspire-tn 0.1.0 from GitHub passes the attestation check and is refused only for its missing descriptor
- ✅ AC-3: checked in this order with the real Sigstore verification; also against GitHub's real attestation of off-checks-inspire-tn 0.1.0 and Sigstore's public trust root
- ✅ AC-4: missing attestation, other repository, other signing workflow, other tag, branch instead of tag, other issuer, other certificate authority, exchanged signature → `PACK_NOT_ATTESTED`; unlisted, changed or doubly listed file → `PACK_CHECKSUM_MISMATCH`. No option, setting or variable reaches the check
- ✅ AC-5: refused with the owner and the setting, no request sent; owners compared without case
- ✅ AC-6: 0.10.0 against the bundle's 0.3.0, both named
- ✅ AC-7: 17 refusals, each with `packs.yaml`, pack files, OFC and services unchanged
- ✅ AC-8: output, order (publish, `runner` and `ova`, `ofe`), record (simulated stack)
- ⏳ AC-9: generated configuration: same read-only directories and allowlist for `ofe` and `runner`, hardening unchanged (`scripts/check-bundle`). The real OFE 0.3.0 runner, taken from its image, starts here with the installed files of the real pack. Containers and `GET /v1/definitions/supported`: `StackIT` (CI)
- ✅ AC-10: definitions, then profiles, byte-identical, publisher `STACK_ORG` in the token (simulated stack)
- ✅ AC-11: 403 and 400 answers with id and code; nothing restarted
- ✅ AC-12: nothing requested, restarted or changed; a waiting pack is applied
- ✅ AC-13: replaced by a higher and by a lower version
- ✅ AC-14: `runner` or `ofe`, stopping or not ready in time; previous set and `packs.yaml` restored (simulated stack). The real runner gives exit code 2 and `DUPLICATE_CHECK` for two packs with the same checks, which is the text the command reads
- ✅ AC-15: `PACK_ROLLBACK_FAILED` with `off-deploy logs runner`, exactly one attempt
- ✅ AC-16: two packs installed with `--no-restart`, applied by one `up` with one restart; same for a removal and a stopped stack
- ✅ AC-17: refused publication and a service that is not ready; the pack is named, nothing is rolled back; the files the services run with stay until an `up` succeeds
- ✅ AC-18, AC-19: confirmation, removal, kept definitions after replacement and removal
- ✅ AC-20: three states, text and JSON, no pack
- ✅ AC-21: file created by `setup` in new and existing folders; 15 invalid files; same error from `check`, `up` and the `pack` commands
- ✅ AC-22: `packs/` deleted: content and modes identical afterwards, kept definitions included; a changed or added file is noticed
- ✅ AC-23: attested, but another digest → `PACK_CHANGED`, nothing started
- ✅ AC-24: no request with unchanged files
- ✅ AC-25: 21 bad archives (absolute path in plain, pax and GNU headers, `..`, links, devices, unknown types, duplicates, damaged files), size limits below; no file left behind
- ✅ AC-26: warning with 3416M for two packs from `pack install`, `check` and `up`; none at 3416M
- ✅ AC-27: no token in output, `packs.yaml` or command lines; no service added to the bundle
- ⏳ AC-28: `StackIT` measures it (CI)

## Edge Cases
- ✅ EC-1: HTTP 403 and 502, refused connection, a transfer that never ends, no trust root → exit 4, nothing started
- ✅ EC-2 · ✅ EC-3 · ✅ EC-4 (real runner; the rollback on real containers is in `StackIT`)
- ✅ EC-5: profile sent again once the OFE has published (simulated stack)
- ✅ EC-6 · ✅ EC-7: interrupted before and after recording, and while a waiting pack is applied; restored by `pack list`, overtaken by `up`
- ✅ EC-8 · ✅ EC-9 · ✅ EC-10 · ✅ EC-11 · ✅ EC-12 · ✅ EC-13
- ✅ EC-14: in `docs/check-packs.md` and in the schema

## Measured Limits
- ✅ AC-25, unpacked: 1 GiB + 1 byte refused in 7.0 s, exactly 1 GiB installed in 10.9 s with a 768 MiB heap · Method: archives of zeros made by a program, packaged JAR, local HTTP server, one run each
- ✅ AC-25, downloads: a JAR of 257 MiB of random bytes refused, no file left · same method, one run. The unit tests use smaller limits, so they stay quick, and check the two constants
- ⏳ AC-28: limit 3 minutes, pack of 0.6 MB, one run in `StackIT` (CI), printed in its log. Measured here: download, verification and unpacking of the same files take 2 s, against GitHub itself the attestation check takes 6 s; the rest is the restart of the three services

## Bugs
- **B-1 (Medium, fixed):** the archive library removes the leading `/` from names over 100 characters, so such an absolute path was unpacked inside the pack's directory instead of being refused (AC-25). It could not leave the directory. The archive reader now sees these headers and refuses them (`PackStoreTest`)
- **B-2 (High, found by the acceptance, fixed):** `pack install` of a waiting pack, interrupted during the restart, was then shown as installed although the services ran without it (EC-7, AC-12, AC-20). It is now undone and shown as waiting (`anInterruptedInstallOfAWaitingPackIsUndone`)
- **B-3 (High, found by the acceptance, fixed):** after a failed `up`, a `pack` command with `--no-restart` deleted the files the running services mount (AC-16, AC-17). They now stay until the services are ready with other packs. In the same situation, going back to the version applied before was shown as installed although another one ran; it now waits for `up` (`aFailedUpKeepsTheFilesOfTheRunningServices`)

## Security
- A foreign or missing attestation cannot be bypassed; the test's way to use another trust root is only in test classes, which are not in the image
- Archive entries are written only below a new directory; links and special files are refused; extended headers are limited to 1 MiB
- The token for the OFC is valid for 5 minutes, is kept only in memory and is never printed or passed on a command line
- Log lines of the services are not repeated in messages, only their error code
- Pack files are mounted read-only
- No open findings

## Automated Tests
- Unit: 193 tests in `off-deploy-cli`, green; coverage gates (80 % lines, 70 % branches) met
- E2E: `StackIT`, one new test over the whole life of a pack (install, repeat, rollback, rebuild, removal); compiled here, runs in CI
- `scripts/check-bundle`, Spotless, Error Prone and NullAway: green
- The image's Maven build was repeated in a clean copy of the repository without the E2E sources: green

## Screenshots
None: off-deploy has no graphical interface.
