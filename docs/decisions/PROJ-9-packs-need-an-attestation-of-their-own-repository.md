# PROJ-9: A pack is used only with an attestation of its own repository

**Status:** in force
**Date:** 2026-12-27
**Source:** [features/PROJ-9-check-packs/design.md](../../features/PROJ-9-check-packs/design.md), Decision Log

## Context
A pack's JAR runs next to the OFE's signing key. A checksum file only proves that the files fit together, not who made them (spec AC-3 to AC-5).

## Decision
- Before anything of a pack is unpacked or used, `SHA256SUMS` must have a GitHub artifact attestation that is valid under Sigstore's public trust root, and its certificate must name GitHub Actions as issuer, the pack's repository as source and as home of the signing workflow, and the tag `v<version>`.
- The check runs in the CLI with Sigstore's Java library, for `pack install` and again whenever `up` downloads a pack.
- No option, setting or environment variable skips the check or replaces GitHub's address or the trust root. Tests pass others in code (`PackTools`); the stack test does it in an image of its own.

## Alternatives considered
- The `gh` or `cosign` program in the image: `gh` needs an account, another program has to be pinned, scanned and updated, and its trust root could only be replaced in tests by an option that must not exist.
- Checksums only: rejected in the spec.

## Consequences
- Packs from private repositories, from other forges or signed by a shared workflow of another repository cannot be installed.
- Every download needs `tuf-repo-cdn.sigstore.dev`; without it the command ends with exit code 4.

## Check
- `git grep -n 'new PackTools(' -- off-deploy-cli/src/main` finds only `PackTools.java` itself.
- `git grep -nE 'getenv|environment\(\)' -- off-deploy-cli/src/main/java/org/openfitnessframework/off/deploy/cli/pack/PackTools.java off-deploy-cli/src/main/java/org/openfitnessframework/off/deploy/cli/pack/PackSource.java off-deploy-cli/src/main/java/org/openfitnessframework/off/deploy/cli/pack/AttestationVerifier.java` finds nothing.
