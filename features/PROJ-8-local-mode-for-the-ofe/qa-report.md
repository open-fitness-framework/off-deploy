# QA Report: PROJ-8 Local Mode for the OFE: Trusting Caddy's Internal CA (#36)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-28 · **Commit:** `7fd5885`

## Result
**Production-ready:** Yes, once the stack test is green in CI
- Acceptance criteria: 9 of 10 passed here; AC-7 needs the OFC in containers and is checked only by the stack test in CI
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

**How it was tested:** this container has no Docker daemon. The released OFE 0.4.0 (`serve` and `runner`, from the release JAR, checksum verified), the token server of this branch and Caddy 2.11.9 with the bundle's own Caddyfile and internal CA ran as processes (called "local run" below). OFC, OVA and the containers themselves were not part of it.

## Acceptance Criteria
- ✅ AC-1: `scripts/check-bundle` compares the image of `ofe` and `runner` in both modes; the digest is the one in the spec and in the release notes of off-engine 0.4.0
- ✅ AC-2: `scripts/check-bundle`: set in local mode with `caddy-ca` mounted read-only, absent in domain mode; removing it, or setting it empty in domain mode, fails the check
- ✅ AC-3: `scripts/check-bundle`: no `OFE_DOWNLOAD_…` setting in any service; adding one fails the check
- ✅ AC-4: no setting, secret or folder file is added by this feature (no registration changed); `aSecondSetupAndACheckChangeNothing` covers setup on a complete folder
- ✅ AC-5: local run: `202` with a `Location` under `https://ofe.localhost:8443/v1/jobs/`; in the stack: CI
- ✅ AC-6: local run: `succeeded`, the signature verifies with the OFE's key, issuer `https://ofe.localhost:8443/`; verification against the published JWKS in the stack: CI
- ⏳ AC-7: only in the stack test (`aJobRunsFromTheTokenToTheReportInTheCatalogue`), CI
- ✅ AC-8: local run: `401` without a token and with a token for the OFC, the job list stays empty
- ✅ AC-9: `StackCommandsTest`: the line with the issuer in local mode, neither line in domain mode
- ✅ AC-10: local run: `gateway-jwks` up, OFE `up` (without the OFC component); `off-deploy status` on the stack: CI

## Edge Cases
- ⏳ EC-1: in the stack test (CI): `caddy-data` removed between `down` and `up`
- ✅ EC-2: `aServiceThatDoesNotBecomeReadyIsNamed`: `CA_NOT_EXPORTED`, the services are not started
- ✅ EC-3: local run: a path `422` `LOCAL_PATH_NOT_ALLOWED`, an `http` URL `422`, a name with a private address: job `failed` with `DOWNLOAD_BLOCKED`
- ✅ EC-4: `up` still points to `off-deploy ca`; the TLS failure is the client's own behaviour
- ✅ EC-5: local run: after `token rotate --emergency` a new token is accepted without a restart of the OFE
- EC-6: not tried; it is the OFE's documented caching (5 minutes) and the same in both modes

## Measured Limits
- ✅ AC-6: 0.8 s with a CSV file of 990,000 bytes and 63,090 records (limit 2 minutes) · Method: generated file, one local run without container limits, `finishedAt` minus `createdAt` of the job. The stack test measures it in the stack with a small file and prints the value.
- ⏳ AC-7 (limit 1 minute): measured by the stack test in CI

## Bugs
- None open. Found and fixed before the first push, all in the new stack test: a wrong definition digest in the order, a wrong expectation for a private address on another port than 443, a wrong path to the result in the report.

## Security
- The OFE trusts the internal root only for the token server's keys and the OFC. The CA's key stays in `caddy-data`, which the OFE does not mount.
- Whoever controls the internal CA could have the OFE accept forged tokens (off-engine's operations guide). In local mode that is the operator's own proxy.
- The block of private addresses for job data is unchanged. Test certificate and key are made at test time.

## Automated Tests
- Unit: `StackCommandsTest`, `PackCommandsTest` (the pinned OFE version) · Bundle: `scripts/check-bundle` · Stack: `StackIT` (CI)

## Screenshots
None: no visible page changes.
