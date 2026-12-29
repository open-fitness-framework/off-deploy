# Check packs

A check pack is one release of a public GitHub repository. `off-deploy pack install` brings its checks to the OFE, its definitions to the OVA and its definitions and profiles to the OFC. This page tells pack authors what a release needs. Operators find the commands, and what is checked before a pack runs, in the operator guide: [Check packs](guide/check-packs.md).

<!-- not-off-deploy: SHA256SUMS, PROFILE_AMBIGUOUS -->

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
