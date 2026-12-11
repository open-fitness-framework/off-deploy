# Design: PROJ-2 CI and Test Environment

**Spec:** [spec.md](spec.md)

**Architecture impact:** Building blocks: the token server (`off-deploy-token`) gets its first HTTP endpoints (`/livez`, `/readyz`, `/.well-known/jwks.json`) and the signing-key file; the CLI (`off-deploy-cli`) gets its first commands `token serve` and `token rotate` and builds the runnable JAR; new test module `off-deploy-e2e`; Data and state: the signing-key file `secrets/token-keys` and `accounts.yaml` are read (keys also written by `token rotate`); Interfaces: JWKS, `/livez`, `/readyz` and the image are no longer only planned; Deployment: `Dockerfile`, `.dockerignore`, `deploy/compose.test.yml`, CI on every PR; Known debt: plain-text log lines instead of the planned JSON lines. Records: new `docs/decisions/PROJ-2-token-key-file-format.md`.

## A) Components
```
Repository
+-- .github/workflows/delivery.yml        call of factory-pipelines v0.5.0, now also on pull_request and push to main
+-- .factory/setup.json                   + checks dockerfile, compose-test; + e2e command
+-- Dockerfile                            build stage (Temurin 21 JDK, Maven) -> runtime stage (Temurin 21 JRE)
|   +-- /opt/off-deploy/off-deploy.jar    the CLI's runnable JAR (token server included)
|   +-- /usr/local/bin/docker             Docker CLI, pinned version and checksum
|   +-- /usr/local/lib/docker/cli-plugins/docker-compose   Compose plugin, pinned version and checksum
|   +-- /deployment                       working directory = the deployment folder mount point, owned by user 10001
+-- .dockerignore                         from the template, plus Maven build output
+-- deploy/compose.test.yml               test environment in CI
|   +-- keygen (one-shot)                 the built image: `off-deploy token rotate --yes` writes a fresh key into a throw-away volume
|   +-- token-server                      the built image, default command `token serve`, port 8080
|   +-- deploy/test/accounts.yaml         recognisable test accounts file (no secrets)
+-- off-deploy-token/                     token logic and HTTP routes (no picocli, no Docker)
|   +-- TokenServer                       Javalin app: /livez, /readyz, /.well-known/jwks.json
|   +-- SigningKeys                       reads and writes the key file (private JWKs), derives the public JWKS
|   +-- Accounts                          checks that accounts.yaml is readable and well formed
+-- off-deploy-cli/                       picocli commands, runnable (shaded) JAR
|   +-- off-deploy token serve            starts the token server from settings
|   +-- off-deploy token rotate --yes     creates the first signing key, or a new one keeping the previous
+-- off-deploy-e2e/                       end-to-end tests against BASE_URL (runs only when BASE_URL is set)
```

## B) Data Model
**Signing-key file** (`secrets/token-keys` in the deployment folder, path overridable with `OFF_DEPLOY_TOKEN_KEYS_FILE`):
- a JSON object with one member `keys`: a list of private EC P-256 JWKs (`kty`, `crv`, `x`, `y`, `d`, `kid`, `alg` `ES256`, `use` `sig`);
- the first key is the current one, an optional second one the previous key during a rotation; never more than two;
- `kid` is the RFC 7638 thumbprint of the public key, so it is stable and needs no counter;
- written only by `token rotate`, with file mode `0600` in a `0700` folder, replaced atomically; read by the token server.

**`accounts.yaml`** (deployment folder, path overridable with `OFF_DEPLOY_ACCOUNTS_FILE`):
- for now only the frame: a mapping with exactly the key `accounts`, holding a list of mappings. Other top-level keys are errors (design system: unknown keys are errors). The fields of an account (`sub`, `org`, roles, label, client) are defined by PROJ-4, which extends this check.

**Public JWKS** (`/.well-known/jwks.json`): derived on each request from the key file: `{"keys": [public JWK, …]}` with `kty`, `crv`, `x`, `y`, `kid`, `alg`, `use`; never `d`.

Stored in: files in the deployment folder only; nothing in the image, nothing in the repository. In the CI test environment the key lives in a throw-away Docker volume and is gone after the run.

## C) Technical Decisions
- **Templates from factory-pipelines v0.5.0** for `delivery.yml`, `compose.test.yml` and `.dockerignore`, changed only where off-deploy differs (no database, Java instead of Node). Needed by AC-1, AC-7, Technical Requirements.
- **Image built from source in a multi-stage Dockerfile** (stack pack `java-maven`): Maven runs in a Temurin 21 JDK stage on the build platform, the runtime is the Temurin 21 JRE, both pinned by digest. Tests do not run in the image build; CI runs them in the checks job. Needed by AC-3, EC-2.
- **Non-root user `off-deploy` (uid 10001)**, `GIT_COMMIT` and `APP_VERSION` as build arguments, recorded as OCI labels and as environment variables the server can report later (PROJ-3). Needed by AC-3.
- **Docker CLI and Compose plugin in the image now**, downloaded in the build stage and checked against a fixed SHA-256, so the release image's layout is fixed early. Needed by Technical Requirements (image layout).
- **Default command `token serve`**: the image starts the token server unless another CLI command is given, exactly as `docs/stack.md` says. Needed by AC-4.
- **The test key is generated at test time by the built image itself** (a one-shot `keygen` service running `off-deploy token rotate --yes`), never committed. The server waits for it (`service_completed_successfully`). Needed by AC-4, AC-6, AC-9.
- **Readiness = both critical inputs load**: `/readyz` reads the key file (at least one valid P-256 key) and `accounts.yaml` on each request and answers 200 or 503 with no details; `/livez` always answers 200 while the process runs. No caching or timeouts yet: PROJ-3 adds the full health standard. Needed by AC-4, AC-5, EC-1.
- **JWKS from the key file on each request**, so a rotated key appears without a restart. Needed by AC-6.
- **E2E tests in their own module, run only when `BASE_URL` is set** (a Maven profile switches Failsafe on), so `./mvnw verify` in the factory and the CI checks stays independent of a running server, while CI's `e2e` command runs them. Needed by AC-6, EC-2.
- **`token rotate` refuses without `--yes`** (design system: destructive steps need `--yes`) and keeps the previous key, so outstanding tokens stay valid during a rotation.

## D) Dependencies
- `io.javalin:javalin` (already planned in the parent POM): HTTP endpoints of the token server (AC-4, AC-5, AC-6).
- `tools.jackson.dataformat:jackson-dataformat-yaml` (Jackson 3, planned in `docs/stack.md`): reads `accounts.yaml` (AC-5).
- `org.open-fitness-framework:off-core` 0.3.0 (planned): strict JSON, JCS output, P-256 key validation (AC-6).
- `info.picocli:picocli` (planned): the CLI commands `token serve` and `token rotate` (AC-4).
- `org.slf4j:slf4j-api`, `ch.qos.logback:logback-classic` (planned): Javalin's and the server's log output.
- Test scope: `com.nimbusds:nimbus-jose-jwt` (planned, test only) to read the JWKS the way a third party would (AC-6).
- Build: `maven-shade-plugin` (already in the parent POM) for the runnable JAR; `maven-failsafe-plugin` (already declared) for the E2E tests.
- In the image: Docker CLI 29.10.2 and Compose 5.8.1, pinned by checksum.

## E) Backend Needed?
Yes, a minimal one: the token server must answer `/livez`, `/readyz` and the JWKS in the test environment (AC-4 to AC-6). No database.

## F) Operations
- **New dependencies → health check:** none. `/readyz` checks the two critical inputs already listed as components `signing-key` and `accounts`; the full `/health` with `jwks-published` is PROJ-3.
- **New state → `state`:** none in `.factory/delivery.json` (delivered mode). The key file and `accounts.yaml` are already in `docs/operations.md`, section 3; only the format and the override variables are added to the documents.
- **New secrets (names only):** none new. `OFF_DEPLOY_TOKEN_KEYS_FILE` is already listed in `docs/operations.md`.
- **Feature flag:** none (platform spec).
- **Changed limits:** none. The test environment sets the token server's limit from `docs/operations.md` (256 MB, 0.25 vCPU is not enforced in CI).
- **Pipeline:** `.github/workflows/delivery.yml` gets the triggers `pull_request` and `push` (branch `main`); `.factory/delivery.json` stays unchanged (only `test`), so a push to `main` builds and deploys nothing (AC-8).

## G) Cost drivers
- **AC-1 (image build and test environment on every PR):** each PR builds the image with Maven inside Docker and starts the test environment, a few minutes of runner time · **not listed** (spec has no such section), cheaper variant: build the image only on `main`; rejected by the spec's goal "only tested changes are merged".
- **Technical Requirements (Docker CLI and Compose in the image):** about 80 MB more image size and two downloads per uncached build · **not listed**, cheaper variant: add them with the first CLI feature that drives Compose (PROJ-6).

## H) Consequences
Assumed load: one CI run per PR update; in the test environment a handful of requests.
- **Memory:** token server JVM idle well under the 256 MB limit of `docs/operations.md` (`-XX:MaxRAMPercentage` so the limit of the environment applies).
- **Response time:** `/livez` immediate; `/readyz` and the JWKS read two small files per request, a few milliseconds.
- **Storage growth:** none; the image grows to about 350 MB (JRE plus Docker CLI and Compose).
- **Running cost:** none beyond GitHub Actions minutes.

## I) Shared code
**off-core `0.3.0`** (read from: the released sources JAR on Maven Central, the version in `pom.xml`)
- **Reused:** `SoftwareSigner.fromJwk` to validate each private key (P-256, `d` matches `x`/`y`, only allowed members) and give its public key; `P256PublicKey` for the public coordinates; `OffJson` for strict parsing of the key file; `Jcs` for writing the key file and the JWKS (AC-5, AC-6).
- **Candidate to move:** none. Writing a private JWK and the RFC 7638 thumbprint are key handling only a token issuer needs (placement rule).

## Decision Log
- **Decision:** the signing-key file is one JSON object `{"keys": [...]}` of private P-256 JWKs, current key first, at most two, `kid` = RFC 7638 thumbprint, mode 0600; written only by `token rotate`. | **Simpler alternative:** a PEM file with one key. | **Why not enough:** rotation needs the previous key next to the current one, and `docs/operations.md` already describes the keys as private JWKs; off-core reads JWKs directly. (2026-12-11) → record docs/decisions/PROJ-2-token-key-file-format.md
- **Decision:** the test key is made by the built image in a one-shot Compose service. | **Simpler alternative:** commit a test key, or generate it with `openssl` in the workflow. | **Why not enough:** a committed key breaks AC-9 and the secret scan; the workflow is the factory-pipelines template and gets no own steps; the one-shot also tests the real key generation. (2026-12-11)
- **Decision:** a minimal `token rotate` (create the first key or rotate keeping the previous) instead of a hidden test-only command. | **Simpler alternative:** a dedicated `keygen` command. | **Why not enough:** the design system already names `token rotate`; a second command for the same job would widen the surface. PROJ-4 extends it (JWKS file, logging). (2026-12-11)
- **Decision:** `accounts.yaml` is checked only for its frame (`accounts:` list). | **Simpler alternative:** only check that the file exists. | **Why not enough:** AC-5 says "missing or unreadable"; a file that does not parse is unreadable for the server. The account fields belong to PROJ-4. (2026-12-11)
- **Decision:** E2E tests run only when `BASE_URL` is set (Maven profile). | **Simpler alternative:** skip each test with an assumption. | **Why not enough:** skipped tests in `verify` look like coverage that is not there; the profile keeps the module out of the normal run completely. (2026-12-11)
- **Decision:** plain log lines from Logback for now. | **Simpler alternative:** the JSON-lines encoder from `docs/stack.md` right away. | **Why not enough:** not needed by any criterion here; recorded as known debt for PROJ-4, which adds the named events. (2026-12-11)

## Implementation
- **Built as planned:** `Dockerfile` (multi-stage, Temurin 21 JDK/JRE by digest, user 10001, `GIT_COMMIT`/`APP_VERSION` as labels and environment variables, Docker CLI 29.10.2 and Compose 5.8.1 by checksum, `ENTRYPOINT java -XX:MaxRAMPercentage=75 -jar …`, default command `token serve`), `.dockerignore`, `deploy/compose.test.yml` with the one-shot `keygen` and `deploy/test/accounts.yaml`, the triggers in `delivery.yml` (`java_versions: "21 25"` was already there), the checks `dockerfile` and `compose-test` and the `e2e` command in `.factory/setup.json`.
- **Token server** (`off-deploy-token`): `SigningKeys` (read, rotate, JWKS), `Accounts` (frame check), `TokenServerSettings` (files from the deployment folder or `OFF_DEPLOY_TOKEN_KEYS_FILE` / `OFF_DEPLOY_ACCOUNTS_FILE`), `TokenServer` (Javalin on virtual threads). The JWKS on a missing key file answers 503 problem details.
- **CLI** (`off-deploy-cli`): `token serve`, `token rotate [--yes] [--dir]`, messages `ERROR <CODE>: …` and exit codes 0/2/3 from the design system; the shaded JAR `off-deploy-cli-<version>-all.jar`; Logback writes to stderr so stdout carries only results.
- **Added beyond the plan:** the setting `OFF_DEPLOY_ACCOUNTS_FILE` next to the already documented `OFF_DEPLOY_TOKEN_KEYS_FILE`, so both inputs can be moved the same way (needed by AC-5 tests and the test environment's mounts); a parent-POM version for `jakarta.annotation-api` to settle the enforcer's dependency convergence for Jetty (needed by AC-4, Javalin).
- **Not testable in the factory:** the factory job has no Docker daemon, so the image build, the test environment and the E2E run against the image happen first in CI on this PR. The same E2E tests passed locally against the runnable JAR started with `token rotate` and `token serve`.
