# PROJ-2: CI and Test Environment

**Status:** Planned
**Type:** Platform
**Created:** 2026-12-11

## Dependencies
- PROJ-1 (Conventions check)

## Prerequisites (human)
- [x] GitHub Actions is allowed in the repo, including reusable workflows from `thorsten-reitz/factory-pipelines` (Settings → Actions → General)
- [x] GitHub Packages (GHCR) is not blocked for the repo or organization

## User Stories
- As the project owner I want every pull request to run checks, the image build and E2E tests against exactly the built image automatically so that I only merge tested changes.
- As the factory I want CI to run the same checks as `factory-verify` so that green locally and green in CI mean the same.

## Out of Scope
- The full health standard with `/health` and components (PROJ-3); only a minimal `/livez` and `/readyz` here, because the test environment checks them
- Deploy, staging and production (up to each operator's deployment)
- The stack end-to-end test with all services (a product feature)
- Pipeline logic of its own in the project: the logic lives in `factory-pipelines`

## Acceptance Criteria
- [ ] AC-1: Given a pull request is opened or updated, when GitHub starts the workflows, then `.github/workflows/delivery.yml` runs automatically with config validation, all checks from `.factory/setup.json`, the image build and the test environment, and the run on this spec's PR is green.
- [ ] AC-2: Given `.factory/delivery.json` contains an unknown key, when the check `delivery-config` runs, then it fails and the message names the key.
- [ ] AC-3: Given the repo, when `hadolint --failure-threshold error Dockerfile` runs, then it reports no error; the image runs as a non-root user and accepts the build arguments `GIT_COMMIT` and `APP_VERSION`.
- [ ] AC-4: Given the test environment from `deploy/compose.test.yml` runs the token server from the built image, when `/livez` and `/readyz` are requested, then both answer with HTTP 200.
- [ ] AC-5: Given the token server runs but a critical input (its signing key or `accounts.yaml`) is missing or unreadable, when `/livez` and `/readyz` are requested, then `/livez` answers 200 and `/readyz` answers 503.
- [ ] AC-6: Given the test environment runs, when CI runs the `e2e` command from `.factory/setup.json` with `BASE_URL`, then at least one E2E test passes: the JWKS at `/.well-known/jwks.json` loads and holds one EC P-256 key.
- [ ] AC-7: Given `factory-verify` runs, then `.factory/setup.json` contains the checks `delivery-config`, `workflows`, `dockerfile` and `compose-test` and all of them are green.
- [ ] AC-8: Given a push to `main`, when the workflow runs, then it builds the image and deploys nothing, because `.factory/delivery.json` has only the `test` environment. _(after merge)_
- [ ] AC-9: Given the repo, then neither the workflow nor `deploy/compose.test.yml` nor the `Dockerfile` contain secrets other than recognizable test values (e.g. `test-health-token`); test signing keys are generated at test time, never committed.

## Edge Cases
- EC-1: off-deploy has no database → `deploy/compose.test.yml` only starts the token server, `/readyz` checks its signing key and accounts.
- EC-2: The stack is Java → `e2e` uses Maven (`./mvnw -B -pl off-deploy-e2e verify`), the image is built following the stack pack `java-maven`.
- EC-3: A check is red → CI shows every check with its result in the summary, not just the first red one.

## Technical Requirements (optional)
- Caller workflow from `factory-pipelines/templates/delivery.yml` at the version the caller workflow already pins (v0.5.0): enable the triggers `pull_request` and `push` (branch `main`), change nothing else apart from `java_versions: "21 25"`.
- `deploy/compose.test.yml` from `factory-pipelines/templates/compose.test.yml`, `.dockerignore` from `templates/dockerignore`. In the test environment the token server is reachable at `environments.test.url` (`http://localhost:8080`).
- The image already contains what later features need to be the release image (the CLI's runnable JAR, the Docker CLI with the Compose plugin), so its layout is fixed early; the bundle may still be empty.

## Open Questions
- [ ] _none_

## Product Decisions
- A minimal `/livez` and `/readyz` are built here already, because the pipeline's test environment checks them. PROJ-3 builds the full standard (2026-12-11).
