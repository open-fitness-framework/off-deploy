# Check packs

A check pack is one release of a public GitHub repository. `off-deploy pack install` brings its checks to the OFE, its definitions to the OVA and its definitions and profiles to the OFC. This page tells operators how to use the commands and pack authors what a release needs.

## For operators

```sh
off-deploy pack install off-checks-inspire-tn@1.0.0
off-deploy pack list
off-deploy pack remove off-checks-inspire-tn --yes
```

- A name without an owner belongs to `open-fitness-framework`. Packs of other owners need their owner in `PACK_OWNERS` in `.env` first. **A pack's JAR is code that runs in your stack and is as trusted as the OFE's signing key.**
- On a running stack, `install` and `remove` restart `ofe`, `runner` and `ova`; queued and running jobs end. If a service does not become ready, the previous packs are restored (`PACK_ROLLED_BACK`). With `--no-restart`, or while the stack is stopped, the next `off-deploy up` applies every waiting change at once.
- `packs.yaml` records what is installed. Commit it. The folder `packs/` holds the files, stays out of git and is rebuilt from `packs.yaml` by `up`. Do not mark a pack as removed by editing the file; use `pack remove`, which keeps its definitions supported.
- After a removal or replacement, the OVA keeps supporting the old definitions (`kept` in `packs.yaml`), so that earlier reports can still be evaluated. What was published to the OFC stays there.
- The host needs outgoing HTTPS to `api.github.com`, `github.com`, `release-assets.githubusercontent.com` and `tuf-repo-cdn.sigstore.dev` while a pack is installed or rebuilt. No GitHub account is needed.
- Each pack with a JAR needs memory in the runner: 662 MiB + (1 + number of packs with a JAR) × 918 MiB. Below that you get the warning `RUNNER_MEMORY_LOW` with the value to set.

| Code | Meaning |
|---|---|
| `PACK_NAME_INVALID`, `PACK_VERSION_INVALID` | write `<name>@<version>` or `<owner>/<name>@<version>`, with an exact version |
| `PACK_OWNER_NOT_ALLOWED` | the owner is not in `PACK_OWNERS` |
| `PACK_NOT_FOUND` | no public release with the tag `v<version>` |
| `PACK_NOT_ATTESTED`, `PACK_CHECKSUM_MISMATCH` | nobody can prove who built the release, or a file differs from what was attested. Do not use it |
| `PACK_INVALID` | the descriptor, archive or a document breaks a rule below |
| `PACK_NEEDS_NEWER_OFE` | the pack needs a later OFE than this off-deploy release has |
| `PACK_PUBLISH_REFUSED`, `OFC_UNREACHABLE` | the OFC refused a document, or did not answer; nothing was restarted |
| `PACK_ROLLED_BACK`, `PACK_ROLLBACK_FAILED` | a service did not become ready; the previous packs run again, or could not be restored either |
| `PACKS_INVALID`, `PACK_CHANGED` | `packs.yaml` breaks a rule, or a release's files were replaced after it was installed |
| `GITHUB_UNREACHABLE` | GitHub or Sigstore's trust root did not answer; nothing was changed |

## For pack authors

A release with the tag `v<version>` needs these files:

1. **`off-deploy-pack.json`**, the descriptor.
2. **The files the descriptor names:** at most one plug-in JAR, at most one artifacts archive (`.tar.gz`), any number of definition documents. A pack needs the JAR, the archive or both.
3. **`SHA256SUMS`** with the SHA-256 of each of those files *and of the descriptor*, one `<digest>  <file name>` per line, as `sha256sum` writes it.
4. **An artifact attestation of `SHA256SUMS`**, made by a workflow of the pack's own repository that runs for the tag, e.g. with `actions/attest-build-provenance` and `subject-path: SHA256SUMS`. A reusable workflow of another repository does not count: the signing workflow itself has to be in the pack's repository.

### The descriptor

`off-deploy pack schema` prints the JSON Schema of the format your off-deploy release reads (in this repository: `off-deploy-cli/src/main/resources/pack/off-deploy-pack-1.schema.json`). An example:

```json
{
  "formatVersion": 1,
  "name": "open-fitness-framework/off-checks-inspire-tn",
  "version": "1.0.0",
  "minimumOfeVersion": "0.3.0",
  "plugin": "off-checks-inspire-tn-1.0.0.jar",
  "artifacts": "off-checks-inspire-tn-artifacts-1.0.0.tar.gz",
  "definitions": ["xml-schema-conformity-1.0.json"],
  "profiles": ["off-checks-inspire-tn-artifacts-1.0.0/profiles/inspire-tn-road-routing-1.json"]
}
```

- `name` is the repository, `version` the tag without `v`. Both must be those of the release.
- `minimumOfeVersion` is the lowest released OFE the pack runs with.
- `definitions` are files of the release. Every definition a check in the JAR uses should be listed, otherwise the OVA cannot evaluate its reports.
- `profiles` are paths **inside the archive, with its top-level directory**. Only listed profiles are published.
- Unknown members are errors. A later format gets another `formatVersion`; this release then refuses it.

### Rules for the files

- The archive holds `artifacts.json` or `sha-256/` at its top or in its only top-level directory. Only plain files and directories are allowed: no links, devices, absolute paths or `..`, and no file twice.
- All downloads together are at most 256 MiB, the unpacked archive at most 1 GiB, each definition and profile at most 1 MiB.
- Definitions and profiles are JSON objects with an `id`. They are published byte for byte, first the definitions, then the profiles, each in the order of the descriptor, as the stack's own organisation (`STACK_ORG`).
- An `id` and version at the OFC never changes its content. A changed document needs a new version, or installing fails with `PACK_PUBLISH_REFUSED`.
- Two installed packs must not contain the same check: the OFE's runner refuses to start with duplicates, and the installation is rolled back.
- A new version of a profile with the same purpose does not replace the earlier one at the OFC. The evaluator then answers `PROFILE_AMBIGUOUS` to a request that searches by purpose; users name the profile by `id` and digest.
