# Design: PROJ-8 Local Mode for the OFE: Trusting Caddy's Internal CA

**Spec:** [spec.md](spec.md)

**Architecture impact:** Key flows: new flow "a job from token to published report" (it was planned for local mode); in "Start of the stack" the OFE also uses the internal root certificate for the token server's keys. Interfaces: the consumed OFE image is 0.4.0 instead of 0.3.0. Building blocks: `compose.local.yml` also gives the OFE the CA for the gateway. No new building block, dependency, stored state or decision record.

## A) Components
```
Compose bundle
+-- compose.yml             OFE image 0.4.0 (one shared reference for ofe and runner)
+-- compose.local.yml       + OFE_GATEWAY_CA_FILE for ofe: the file it already uses for the OFC

off-deploy CLI
+-- up                      local mode: the note "job API not available" is replaced by one line that
                            says that reports are for trying out only, naming the OFE's issuer

Checks and tests
+-- scripts/check-bundle    image, CA file per mode, no download settings (AC-1 to AC-3)
+-- unit tests              the output of up per mode, setup on a complete folder
+-- stack test (StackIT)    a real job: token, order, download, runner, signature, OFC
    +-- sample (test only)  a small HTTPS file server with one CSV file, in the test's own
                            compose.override.yml, with a certificate made at test time
```

## B) Data Model
Nothing new is stored. No new setting in `.env`, no new secret, no new volume (AC-4). The OFE reads the internal root certificate from the volume `caddy-ca`, which it has mounted read-only since PROJ-7. The CA's private key stays in `caddy-data`, which only the proxy and the export step see.

## C) Technical Decisions
- **The CA file is set in `compose.local.yml`** (AC-2): the CLI adds this file only in local mode, so in domain mode the setting does not exist at all, as with the OFE's CA file for the OFC.
- **One image reference for both modes and both services** (AC-1): `ofe` and `runner` already share it; only its tag and digest change. The CLI reads the OFE's version from it, so check packs that need the OFE 0.4.0 become installable.
- **No change to the start order** (AC-5, AC-10, EC-1, EC-2): `up` already starts the proxy, exports the root certificate and stops with `CA_NOT_EXPORTED` before the OFE starts. The OFE reads the file once at its start, after the token server is healthy; every `up` after a `down` creates its container again and so reads a new certificate.
- **The line about local reports names the issuer** (AC-9): the same URL as the OFE's issuer, with the port when it is not 443. It is printed in local mode only.
- **The bundle sets no download setting** (AC-3, EC-3): checked on the generated configuration, so a later change cannot add one unnoticed.
- **The stack test brings its own data server** (AC-5 to AC-7, Technical Constraints): CI has no public file of ours to depend on, so the test adds a file server to the stack through `compose.override.yml`, together with the OFE's allowlist and CA file for exactly this host. The certificate and its key are generated when the test runs. The override is removed after the test.
- **The stack without that override is tested first** (AC-10): `status` is checked on the bundle as shipped.

## D) Dependencies
- Image `ghcr.io/open-fitness-framework/off-engine:0.4.0`, pinned by the digest in the spec (AC-1).
- No new library.

## E) Backend Needed?
No. The released OFE has the setting; off-deploy only passes it.

## F) Operations
- **New dependencies → health check:** none. The OFE's component `gateway-jwks` now is up in local mode (AC-10).
- **New state → `state`:** none.
- **New secrets (names only):** none.
- **Feature flag:** none; the stack is not released yet.
- **Changed limits:** none.
- `docs/operations.md`: the sentences that describe the job API as unavailable in local mode are replaced.

## G) Cost drivers
- **AC-5 to AC-7 (a real job up to the report in the OFC):** the data server, its certificate and the check of the signature in the stack test · listed.
- **AC-10 (status fully up in local mode):** follows from the CA file, no extra work · **not listed**; cheaper variant: none needed.

## H) Consequences
At the load from the spec (one job at a time, a CSV file of at most 1 MB in the stack test):
- **Memory:** unchanged; the sum of the limits stays 6656 MiB (limit: 7 GB).
- **Response time:** `up` unchanged. The stack test measures the job (at most 2 minutes) and its publication (at most 1 minute).
- **Storage growth:** local stacks now store reports in `ofe-data` and the OFC, a few kilobytes each, as domain mode does.
- **Running cost:** none. The stack test takes about one minute longer in CI.

## I) Shared code
**off-core `0.3.0`** (read from: the installed package, as in PROJ-7)
- **Reused:** nothing new; the feature is configuration and one line of output.
- **Candidate to move:** none.

## Decision Log
- **Decision:** the CA file is a line in `compose.local.yml` | **Simpler alternative:** one line in `compose.yml` with an empty value in domain mode | **Why not enough:** AC-2 says it is not set at all in domain mode (2026-12-28)
- **Decision:** the stack test runs its own data server with a certificate made at test time | **Simpler alternative:** a public file on the internet, or the CSV file stored in the stack's OFC | **Why not enough:** a public file makes CI depend on another site; the OFC stores OFF artifacts, not job data, and the test would show an unusual path instead of an ordinary data server (2026-12-28)
- **Decision:** the data server comes in with a second `up`, after `status` was checked | **Simpler alternative:** the override from the first `up` on | **Why not enough:** then the stack as shipped would never be tested in local mode (2026-12-28)

## Implementation

- **Built as planned:** the OFE image 0.4.0 in `compose.yml`, `OFE_GATEWAY_CA_FILE` in `compose.local.yml`, the line about local reports in `up`, four checks of the generated configuration in `scripts/check-bundle`, the job in `StackIT` with the test's data server (`SampleServer`).
- **The bundle check asks for "0.4.0 or later, pinned by its digest"** instead of repeating the digest, so that later image updates do not have to be entered twice (PROJ-19).
- **The stack test also covers EC-1:** between `down` and `up` it removes `caddy-data`; the OFE must then trust the new internal CA, and its published issuer keys stay the same.
- **An order for a private address on another port than 443** is refused by the OFE at once (`422`), not only when the job runs; on port 443 the job fails with `DOWNLOAD_BLOCKED`. Both are the OFE's own rules.
- **Not run here:** `StackIT` needs Docker and runs in CI. The same path up to the signed report was tried without containers, see [qa-report.md](qa-report.md).
