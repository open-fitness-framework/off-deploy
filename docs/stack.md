# Stack

> Decided with `/init` on 2026-12-11. The Software Factory reads this file before every architecture, build and QA phase and follows it.

- **Language / runtime:** Java, minimum version 21 (`maven.compiler.release=21`); CI also tests on Java 25. The Compose bundle is YAML and Caddyfile, the host wrapper a short POSIX shell script. The release scripts (`scripts/release/`) are Python 3.12 with the standard library only; they run on a maintainer's machine and in the release workflow, never at an operator's.
- **Framework:** multi-module Maven build (parent `off-deploy-parent`); the token server's HTTP endpoints on **Javalin 7** (Jetty 12, virtual threads) with Jackson 3; the operator CLI on **picocli**.
- **UI:** none. An operator CLI (`off-deploy`), the token server's HTTP API (JWKS, client-credentials token endpoint, health) and the Compose bundle. The stack's only web pages are the OFC's own. All user-facing text is English, no i18n.
- **Data storage:** no database of its own. The token server reads files from the deployment folder: `accounts.yaml` (accounts, roles, `sub`/`org`, label) and, under `secrets/`, its signing keys and the SHA-256 hashes of client secrets; it reloads them on change. The stack's PostgreSQL instance belongs to the OFC and the OVA.
- **Migration tool:** none (no database). Changes to the deployment folder's format are migrations of their own kind: within a major version the CLI reads every older folder; a renamed or removed setting is reported by name, never ignored.
- **Login:** none for people. The token server implements the services' token contract: ES256 tokens with one `iss`, one `aud` per service, short `exp`, roles `ofe:submit`, `ofc:publish`, `ova:evaluate`, `ova:policy-admin`, `sub` (organisation for OFE and OFC; person or machine for the OVA, plus `org`) and an optional publisher label. Machine clients use the OAuth 2.0 client-credentials grant (client secret in the request body or HTTP Basic) for 15-minute tokens; the CLI mints tokens of at most 24 hours. `/health` uses a token read from `HEALTH_TOKEN_FILE`.
- **Libraries (runtime):**
  - `org.open-fitness-framework:off-core` (released versions from Maven Central only; 0.3.0 at `/init`): strict JSON, JCS, the ES256 `Signer` with the software P-256 JWK signer;
  - Jackson 3 (`tools.jackson`), the generation off-core uses, with its YAML module for `accounts.yaml`; no Jackson 2 on the classpath;
  - Javalin 7;
  - picocli;
  - SLF4J 2.0 with Logback, JSON lines through a small encoder of the project's own, as in the OFE;
  - Sigstore's Java library `dev.sigstore:sigstore-java` for verifying the attestations of check packs (CLI only, without its signing dependencies), and Apache Commons Compress for reading their archives (PROJ-9);
  - Prometheus Java client for `/metrics` on the management port;
  - JSpecify (`@Nullable`).
- **JWT / JWS:** the JDK's crypto plus off-core's strict JSON and `Signer`. No JOSE library at runtime; Nimbus JOSE+JWT in test scope only, to verify tokens the way a third party would.
- **Tools in the image:** the Docker CLI with the Compose plugin (the CLI drives `docker compose` through the host's Docker socket), restic and the PostgreSQL client for the backup service, all pinned by version and checksum.
- **Tests:**
  - JUnit 5 + AssertJ for unit tests in every module;
  - `off-deploy-e2e`: end-to-end tests against `BASE_URL` (the token server of the built image in the CI test environment);
  - the stack end-to-end test (the quick start in local mode: setup, check pack, token, job, report, evaluation, backup and restore) runs in CI with a Docker daemon, never in the factory job, which has none;
  - `docker compose config` checks of the bundle with every settings example.
- **Quality:** as the `java-maven` stack pack: Spotless with google-java-format, Error Prone + NullAway (JSpecify mode), `-Xlint:all -Werror`, JaCoCo gates (target ≥ 90 % line and ≥ 85 % branch for `off-deploy-token`, ≥ 80 % / 70 % for `off-deploy-cli`), reproducible JARs; actionlint; hadolint for the `Dockerfile` (from PROJ-2); shellcheck for the wrapper script.
- **Package manager / build:** Maven via the Maven Wrapper (`./mvnw`), versions of all libraries and plugins as properties in the parent POM. `.java-version` (`21`) equal to `maven.compiler.release`, enforced.
- **Image:** `Dockerfile` in the repo root: Eclipse Temurin 21 JRE pinned by digest, non-root user `off-deploy` 10001, build arguments `GIT_COMMIT` and `APP_VERSION`. Default command `off-deploy token serve`; every CLI command runs from the same image. Published as `ghcr.io/open-fitness-framework/off-deploy` for `linux/amd64` (tags `X.Y.Z` and `X.Y`, never `latest`). The image is the release: it carries the Compose bundle, so a deployment folder references one tag and digest.
- **Dependency updates:** Dependabot, weekly (Maven, GitHub Actions, Docker, and the images in the bundle and the test environment; `.github/dependabot.yml`, PROJ-19). A new service version must pass the stack end-to-end test before it becomes a release. Tools that the `Dockerfile` pins by checksum are updated by hand.
- **Hosting:** none in this project (see `docs/operations.md`). Delivered as the OCI image on GHCR, released with the release component of factory-pipelines (`.github/workflows/release.yml`, runbook in `docs/operations.md`).
- **License:** Apache License 2.0.
- **Stack packs:** `java-maven`.

## Conventions

**Coordinates and packages**
- groupId `org.open-fitness-framework`; artifactIds `off-deploy-parent`, `off-deploy-token`, `off-deploy-cli`, `off-deploy-e2e`. Nothing is published to Maven Central. Between releases `main` has the next `-SNAPSHOT` version.
- Base package `org.openfitnessframework.off.deploy`:
  - `…deploy.token` (`off-deploy-token`): accounts, client secrets, token minting, keys and rotation, JWKS, the Javalin routes of the token server, health and metrics;
  - `…deploy.cli` (`off-deploy-cli`): picocli commands, the deployment folder (release reference, settings, check-pack list), the Compose bundle and calls to `docker compose`; builds the runnable JAR.
- Implementation packages end in `.internal`. Layering is enforced with ArchUnit.
- Configuration of the token server: `OFF_DEPLOY_…` environment variables, secrets only as files (`…_FILE`).

**Layout**
```
pom.xml                         parent: versions, plugins, quality gates
off-deploy-token/               token server and token logic; no picocli, no Docker
off-deploy-cli/                 operator commands; runnable JAR
  src/main/resources/bundle/    the Compose bundle: compose files, Caddyfile, settings template
off-deploy-e2e/                 end-to-end tests against BASE_URL (not published)
examples/quick-start/           the requests of the README's quick start (PROJ-13)
docs/guide/                     operator guide, one page per task (PROJ-13)
scripts/off-deploy              host wrapper: docker run of the pinned image, nothing else
deploy/compose.test.yml         token server for CI (PROJ-2)
Dockerfile                      the release image (PROJ-2)
```

**Rules**
- **Deployments are folders, not forks.** Nothing an operator needs to change lives only in a file of the release: it is a setting, `accounts.yaml`, the check-pack list or a Compose override. Commands never write into the release, only into the deployment folder.
- **The services are configured only through their documented settings.** No patched images, entrypoint wrappers or copied config files of the services. A missing setting becomes an issue in the service's repository.
- **The token contract is fixed.** The token server issues exactly the claims the services check, nothing more.
- **Secrets are files.** Generated once with the modes and owners each service requires, never overwritten, never in environment variables, logs, command output or error messages. Client secrets are shown once at creation and stored only as hashes.
- **Every command is non-interactive and idempotent** where it can be: running `setup` or `pack install` twice changes nothing the second time. Destructive steps (restore, pack removal, key rotation) need `--yes`.
- **Host requirements stay Docker only.** The wrapper script does nothing but start the image; everything else happens in the container.
- **Images are pinned by tag and digest** in the bundle; the release notes list each service's version.
- Clock and randomness are injected, so that tests are deterministic.
- No test reads `docs/` or `features/`, except `docs/guide` and `docs/check-packs.md` (PROJ-13). Tests also read `README.md`; CI treats these three as code (`docs.except` in `.factory/setup.json`).
- **The guide names everything the release has** (PROJ-13): a new command or setting goes onto a page of `docs/guide` in the same pull request, or the check fails.

## Shared libraries

### off-core
- **Repo:** `open-fitness-framework/off-core`
- **Consumed as:** Maven `org.open-fitness-framework:off-core`, version in `pom.xml` (property `off-core.version`), released versions from Maven Central only
- **Placement rule:** off-deploy reuses off-core's strict JSON, JCS and ES256 signing; JWT claims, JWKS publishing and client credentials stay in off-deploy, because only a token issuer needs them. Something moves into off-core only when a second OFF component needs it.
- **Overview:** `README.md` of off-core (no `docs/architecture.md` yet)

## Commands

Defined in `.factory/setup.json`: `install`, `checks` (`format` and `verify`, plus the platform checks `delivery-config` and `workflows`; PROJ-2 adds `dockerfile` and `compose-test`) and `e2e` (from PROJ-2). No `dev` and no `preview`: off-deploy has no web interface.
