# QA Report: PROJ-7 OFE and Runner in the Stack (#24)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-12 · **Commit:** `d13b934` (plus this report)

## Result
**Production-ready:** Yes, provided the stack test (`StackIT`) is green in CI
- Acceptance criteria: 15 of 24 verified in the factory container; 9 depend on a running stack (Docker daemon) and are covered by `StackIT`, which runs only in CI and was **not run here**
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (one design problem found and fixed during the build, see below)

## Acceptance Criteria
- ⏳ AC-1: `up` order, readiness of `ofe` (`/readyz`), `runner` and `token-refresh`, the Engine URL and the local-mode note are checked with a faked Docker in `StackCommandsTest`; the real start is in `StackIT` (CI)
- ⏳ AC-2: JWKS = public part of `secrets/ofe-signing-key`, `/openapi.json`, `/livez` 200, `/health` 404 through the proxy: `StackIT` (CI). The key format was checked here with the real OFE 0.3.0 JAR (`ofe keys show` accepts a key from `OfeSigningKey.generate`)
- ✅ AC-3: generated domain configuration: the proxy has the alias `ofe.example.org` and a site `ofe.example.org` (public certificate), and `http://ofe.example.org` redirects
- ✅ AC-4: `OFE_ISSUER`, `OFE_PUBLIC_BASE_URL`, `OFE_REPORT_ID_BASE`, gateway issuer/audience/JWKS URL, `OFE_OFC_BASE_URL`, `OFE_EVIDENCE_BASE_URL` in the generated configuration; `OFE_OFC_CA_FILE` only in local mode (`scripts/check-bundle`)
- ⏳ AC-5: job submission answered `503 GATEWAY_JWKS_UNAVAILABLE`: `StackIT` (CI)
- ✅ AC-6: generated configuration (`scripts/check-bundle`, with a negative test: a changed runner user fails it); `docker inspect` of the running containers in `StackIT` (CI)
- ⏳ AC-7: one revision label from `docker compose config --hash ofe,runner`, changing with either (`StackCommandsTest`); real recreation in `StackIT` (CI)
- ✅ AC-8: P-256 JWK, mode `0600`, owner `10001:10001`, byte-identical after a second `setup`, health token (`OfeRegistrationTest`)
- ✅ AC-9: record written right before the first start, unchanged by a later `up` (`StackCommandsTest`)
- ✅ AC-10: `ISSUER_KEY_MISSING` in `setup` and `check` with no key generated, `ISSUER_KEY_CHANGED`, no record → `setup` generates (`OfeRegistrationTest`)
- ✅ AC-11: `ISSUER_CHANGED` naming both issuers and when the record may be deleted; `up` starts nothing (`OfeRegistrationTest`, `StackCommandsTest`)
- ✅ AC-12: account `ofe` (`ofc:publish`, org `STACK_ORG`), secret `0600`/`10001`, matching hash, new and existing folder (`OfeRegistrationTest`)
- ⏳ AC-13: only `ofe` (read-only) and `token-refresh` mount the token volume (`scripts/check-bundle`), write through temporary file and rename with mode `0600` (`TokenRefreshTest`); owner and logs of a running stack in `StackIT` (CI)
- ✅ AC-14: test clock: a new token after 5 minutes (`TokenRefreshTest`)
- ⏳ AC-15: OFE `ofc` up, artifacts `published`, definitions listed, `v1/publisher` with `sub` = `STACK_ORG`: `StackIT` (CI); the token's claims (`aud`, `sub`, `roles`) checked against a real token server in `TokenRefreshTest`
- ✅ AC-16: unreachable token server: last file kept, one log line per attempt without the secret, retry every 30 s, new token at the first success (`TokenRefreshTest`)
- ✅ AC-17: `CLIENT_RESERVED` for add, secret, remove with nothing changed (`ClientCommandsTest`); `ACCOUNT_RESERVED` for other roles, another org, `removed: true` (`OfeRegistrationTest`)
- ⏳ AC-18: OFE components in `status`, `degraded` keeps exit 0 (`StackCommandsTest` with a faked `/health`); the real OFE in `StackIT` (CI)
- ✅ AC-19: defaults `1G`, `2.5G`, `2`, added to an existing folder; runner heap 512 MiB, worker heap 768 MiB, OFE heap half of `OFE_MEMORY` in the generated configuration
- ✅ AC-20: `2497M` and `2.4G` refused naming `RUNNER_MEMORY` and `2498M`, `2498M` accepted (`OfeRegistrationTest`)
- ✅ AC-21: with `METRICS=on` the OFE on 9464 in the metrics network, the runner on no network; with `off` no metrics (`scripts/check-bundle`)
- ⏳ AC-22: only the proxy publishes ports and `/metrics` is 404 in the Caddyfile (`scripts/check-bundle`); through the running proxy in `StackIT` (CI)
- ⏳ AC-23: `up` within 5 minutes: measured by `StackIT` in CI (it prints the time)
- ✅ AC-24: 6656 MiB ≈ 6.98 GB ≤ 7 GB (see Measured Limits)

## Edge Cases
- ✅ EC-1: an operator's account `ofe` → `setup` and `check` exit 2 with `ACCOUNT_RESERVED` (`OfeRegistrationTest`)
- ✅ EC-2: deleted `ofe-client-secret` → new secret, hash replaced, old secret no longer matches (`OfeRegistrationTest`)
- ⏳ EC-3, EC-4, EC-5, EC-7: behaviour of the OFE and Docker; not tested here (EC-3 follows from the 5-minute refresh, AC-14)
- ✅ EC-6: a mode or port change after the first `up` → `ISSUER_CHANGED`; after the operator deletes the record (or before the first `up`), `up` and `setup` move the key of the old issuer to `secrets/ofe-signing-key.replaced-<UTC time>` (same mode and owner) and generate one for the new issuer, so the stack starts (`StackCommandsTest.afterAModeChangeDeletingTheRecordIsEnoughToStartAgain`, `OfeRegistrationTest`); with a record the key is never replaced; `check` only warns (`ISSUER_KEY_MISMATCH`)
- ✅ EC-8: `OFE_HOST` sets issuer, alias and site (`OfeRegistrationTest`, generated configuration)
- ✅ EC-9: without the record a missing key is generated (`OfeRegistrationTest`)

## Measured Limits
- ✅ AC-24: 6656 MiB = 6,979,321,856 bytes at the bundle's defaults (limit 7 GB) · Method: `docker compose config --format json` of the bundle with the default settings, sum of `mem_limit` of every service without a profile (proxy 128M, postgres 1G, runner 2.5G, token-refresh 128M, ofe 1G, ofc 512M, ova 1G, token-server 256M); `scripts/check-bundle` fails above 7,000,000,000 bytes
- ⏳ AC-23: not measured here (no Docker daemon in the factory container); `StackIT` measures from the start of `up` to its exit with the images pulled first and fails above 5 minutes
- ✅ AC-14, AC-16: 300 s and 30 s with a test clock (`TokenRefreshTest`), no wall-clock threshold

## Bugs
- none open. Round 2 after the acceptance (finding F-1, EC-6): the earlier refusal of a key of another issuer was replaced by the human's decision (option B with the move-aside rule): without an issuer record, `setup` and `up` move the old key aside and generate a new one; the stack test no longer deletes the key by hand. The help text of `status` now names the OFE, and that of `logs` the services `ofe`, `runner` and `token-refresh`. Security: the moved-aside key keeps mode `0600` and owner `10001:10001` (a rename in `secrets/`), and the printed line holds issuers and the file name only, never key material (asserted in `StackCommandsTest`).

## Security
- No findings. Checked: the token and the client secret never appear in logs or output (`TokenRefreshTest`; `StackIT` greps the stack's logs); form values are URL-encoded and the token response is validated before it is written; the token file is written `0600` through a temporary file; `token-refresh` runs read-only with only its own secret; the runner has no network, no secrets, no capabilities, a read-only root and only the check settings; the reserved account cannot be taken over, rotated or removed through the CLI; `/health` and `/metrics` are 404 through the proxy; keys in tests are generated at test time

## Automated Tests
- Unit: `./mvnw -B verify` green: token 130 tests, CLI 110 tests (new: `OfeRegistrationTest`, `TokenRefreshTest`, reserved-account, token-refresh and up/status tests), coverage gates met; `spotless:check`, `scripts/check-bundle` (now with jq checks of the generated configuration), `shellcheck`, `hadolint`, `actionlint`, compose-test green
- E2E: `StackIT` extended for AC-1, 2, 5, 6, 7, 9, 13, 15, 18, 21, 22, 23; runs only in CI with Docker

## Screenshots
- none: no UI
