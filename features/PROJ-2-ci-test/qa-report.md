# QA Report: PROJ-2 CI and Test Environment (#4)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-11 · **Commit:** `cbca88b` (code state; this report is committed on top)

## Result
**Production-ready:** Yes, with one caveat: the factory job has no Docker daemon, so the image build, the test environment and the E2E run against the built image are first proven by the CI run of this PR (AC-1, AC-4, AC-6 in the image).
- Acceptance criteria: 8 of 8 testable now passed locally as far as the container allows (AC-1, AC-4 and AC-6 in the image itself: CI of this PR); AC-8 after merge
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: `.github/workflows/delivery.yml` now triggers on `pull_request` and `push` to `main` and still only calls `factory-pipelines/.github/workflows/delivery.yml@v0.5.0` with `java_versions: "21 25"`; `actionlint` green. The run itself (config, checks, image, test environment) is the CI run of this PR.
- ✅ AC-2: a copy of `.factory/delivery.json` with the extra key `unknownSwitch` fails the `delivery-config` command (exit 1) with "Additional properties are not allowed ('unknownSwitch' was unexpected)"; the real file passes.
- ✅ AC-3: `hadolint --failure-threshold error Dockerfile` reports nothing (also nothing without the threshold). The runtime stage ends with `USER 10001` (user `off-deploy`), and declares `ARG GIT_COMMIT` and `ARG APP_VERSION`, written to OCI labels and environment variables. Running the image: CI.
- ✅ AC-4: locally, `off-deploy token rotate --yes` followed by `off-deploy token serve` from the runnable JAR answers 200 on `/livez` and `/readyz` (curl and the E2E tests). `deploy/compose.test.yml` runs the same two commands from the built image; CI's test environment checks both endpoints.
- ✅ AC-5: unit/integration tests (`TokenServerTest`) start the server with the key file missing, the key file mode `000`, `accounts.yaml` missing, mode `000` and not parsing: `/livez` 200 and `/readyz` 503 in every case. Manually: deleting `accounts.yaml` under the running JAR turned `/readyz` to 503 with the body "not ready".
- ✅ AC-6: `BASE_URL=http://localhost:8080 ./mvnw -B -pl off-deploy-e2e verify` against the running JAR: 2 tests, 0 failures; the JWKS parses with Nimbus as one EC P-256 key, public only, `kid` = thumbprint, `alg` ES256. In CI the same command runs against the image.
- ✅ AC-7: `.factory/setup.json` has `delivery-config`, `workflows`, `dockerfile`, `compose-test` (plus `format`, `verify`); all green locally (`IMAGE=check docker compose -f deploy/compose.test.yml config -q` exit 0).
- ⏳ AC-8 _(after merge)_: `.factory/delivery.json` is unchanged with only the `test` environment, so the push run on `main` builds the image and has no deploy target. Visible in the first `delivery` run on `main`.
- ✅ AC-9: no key, token or password in the workflow, `deploy/compose.test.yml` (only `IMAGE` and a volume) or the `Dockerfile`; `deploy/test/accounts.yaml` holds only `accounts: []`. Every test key is generated at test time (seeded `SecureRandom`); gitleaks on every commit: no leaks.

## Edge Cases
- ✅ EC-1: `deploy/compose.test.yml` starts only the token server (plus its one-shot key generation); `/readyz` checks exactly the signing key and the accounts.
- ✅ EC-2: `e2e` is `./mvnw -B -pl off-deploy-e2e verify`; the image follows the `java-maven` stack pack (Maven in a JDK stage on `$BUILDPLATFORM`, JRE runtime, `WGETRC`, `-XX:MaxRAMPercentage`).
- ✅ EC-3: handled by factory-pipelines (`run-checks.sh` runs every check and lists each result); nothing project-specific stops it early.

## Measured Limits
- No criterion states a limit.

## Bugs
- None found.

## Security
- No findings. The JWKS never contains `d` (unit test and E2E). Messages for invalid key files name the file and the rule, never key material (test with a key whose `d` is known). `/readyz` answers without details; the reason is only logged, as a path and rule. The key file is written `0600` in a `0700` folder and replaced atomically; an invalid file is never overwritten. The image runs as uid 10001.

## Automated Tests
- Unit/integration: `off-deploy-token` 33 tests (line coverage 98 %, branch 97 %; gates 90 %/85 %), `off-deploy-cli` 8 tests (gates 80 %/70 % met).
- E2E: `off-deploy-e2e` `TokenServerIT` (JWKS with one EC P-256 key; `/livez` and `/readyz` 200), run only when `BASE_URL` is set.

## Screenshots
- None: no user interface.
