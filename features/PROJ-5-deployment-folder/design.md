# Design: PROJ-5 Deployment Folder: Wrapper, Setup and Check

**Spec:** [spec.md](spec.md)

**Architecture impact:** Building blocks: the host wrapper `scripts/off-deploy` is built (no longer planned) and shipped inside the CLI's JAR; the CLI gets the deployment folder (`…cli.folder`: settings and secrets registry, `.env` reader and writer, host checks through the Docker CLI); Key flows: new flow "setup and check of a deployment folder"; Data and state: `.env`, `accounts.yaml`, `.gitignore`, `secrets/token-keys` and `secrets/token-server-health-token` are written by `setup` (no longer planned); Interfaces: new commands `setup`, `check`, `wrapper`, the deployment folder format and the registration point for settings and secrets; the CLI now consumes the Docker Engine (version, info, containers, pull) through the socket; Cross-cutting: the error code list of the CLI grows. Records: new `docs/decisions/PROJ-5-settings-and-secrets-are-registered.md`, new `docs/decisions/PROJ-5-wrapper-starts-the-folders-release.md`; `docs/decisions/PROJ-2-token-key-file-format.md` stays in force with one sentence added (`setup` creates the first key file, never replaces one).

## A) Components
```
scripts/off-deploy                  POSIX sh wrapper, installed once per host. Finds the folder (--dir or the
|                                   current directory), reads OFF_DEPLOY_IMAGE from its .env (or --image for a
|                                   new folder), and runs exactly that image with the Docker socket, the folder
|                                   at the same absolute path and the operator's uid and gid; exits with the
|                                   command's exit code. Shipped inside the JAR; `off-deploy wrapper` prints it.

off-deploy-cli
+-- wrapper                         prints the wrapper script, nothing else (AC-1)
+-- setup [--image] [--domain] [--strict] [--json] [--dir]
+-- check [--strict] [--json] [--dir]
+-- folder (package …cli.folder)
    +-- registration point          Setting (name, group, description, default, example, rule),
    |                               Secret (file name, generator, mode, owner), cross-setting rules;
    |                               each feature adds one registration class, found through the Java
    |                               ServiceLoader (AC-25)
    +-- core registration           PROJ-5's own: OFF_DEPLOY_IMAGE, STACK_NAME, MODE, DOMAIN,
    |                               OFE_HOST, OFC_HOST, OVA_HOST, AUTH_HOST; secrets token-keys and
    |                               token-server-health-token; the host-name rule
    +-- settings file               reads .env (CRLF, comments, quotes, export, duplicates), writes a
    |                               new one grouped and commented, appends missing settings in the
    |                               file's own line endings without touching existing lines
    +-- host names                  local: *.localhost; domain: ofe./ofc./ova./auth. under DOMAIN,
    |                               each overridable
    +-- host checks                 Docker reachable, linux/amd64, Engine API version, rootless,
    |                               RAM, CPUs, free disk, ptrace_scope, stack name in use
    +-- release check               the folder's digest against the image the command runs from
    +-- secrets                     write (temp file in secrets/, owner and mode set, then rename)
    |                               and check (lstat only: type, mode, owner, not empty)
    +-- report                      created/added files, notes, warnings, errors; text or one JSON
    +-- Docker access               the image's Docker CLI through the socket; replaced by a fake in tests

off-deploy-token
+-- SigningKeys.newKeyFile          the content of a new key file with one key (format of the PROJ-2 record)
```

## B) Data Model
The deployment folder (everything an operator edits lives here, never in the release):
- `.env`: one `KEY=value` per line, grouped under comment headings (Release, Identity, Hosts and TLS, then the groups later features register). Every setting has three comment lines above it: what it does, its default, an example. Owner: the operator's uid and gid.
- `accounts.yaml`: `accounts: []` with a short comment (the frame PROJ-2 checks). Owner: the operator.
- `.gitignore`: `secrets/`. Owner: the operator.
- `secrets/` (mode `0700`, owner `10001:10001`):
  - `token-keys`: one P-256 key in the format of the PROJ-2 record, mode `0600`, owner `10001:10001`;
  - `token-server-health-token`: 32 random bytes as base64url (256 bits), mode `0600`, owner `10001:10001`.

PROJ-5's settings:

| Setting | Default | Rule |
|---|---|---|
| `OFF_DEPLOY_IMAGE` | written by `setup --image` (tag and digest) | `<repository>:<tag>@sha256:<64 hex>` |
| `STACK_NAME` | the folder's name, normalised (lower case, other characters → `-`) | Compose project name: `[a-z0-9][a-z0-9_-]*` |
| `MODE` | `local` (`domain` with `--domain`) | `local` or `domain` |
| `DOMAIN` | empty (the `--domain` value) | DNS name |
| `OFE_HOST`, `OFC_HOST`, `OVA_HOST`, `AUTH_HOST` | empty (derived) | DNS name |

The minimum Docker Engine of this release is stated in the CLI (`HostRequirements`): Engine API 1.44 (Docker Engine 25.0), which the image's Docker CLI 29 and Compose 5 need; plus `linux/amd64`.

Nothing else is stored. The folder is read on every command; nothing is cached.

## C) Technical Decisions
- **The wrapper is a resource of the CLI's JAR** (AC-1): `scripts/off-deploy` is copied into the JAR at build time, so the image prints exactly the file that `shellcheck` checked; no second copy.
- **The wrapper starts the image and does only what a container cannot** (AC-2, AC-3, EC-1, EC-7, EC-9): it needs to know the image before a container exists, so it reads `OFF_DEPLOY_IMAGE` from `.env` (or takes `--image` for a new folder) and reports `RELEASE_UNKNOWN`, `FOLDER_NOT_FOUND`, a missing Docker or an unreachable Docker Engine itself. Everything else happens in the container. It mounts the folder (or, for `setup` in a folder that does not exist yet, its parent) at the same absolute path, because Compose resolves bind mounts on the host; it runs the container as root, as the spec's decision on owners says, and passes the operator's uid and gid as `OFF_DEPLOY_HOST_UID` and `OFF_DEPLOY_HOST_GID` and the folder as `OFF_DEPLOY_DIR`.
- **Registration through the Java ServiceLoader** (AC-25): a later feature adds one class with its settings, secrets and rules and lists it in `META-INF/services`; `setup` and `check` only loop over the registry. The test builds a registry with one extra setting and secret and runs both commands with it.
- **The Docker Engine is reached with the image's own Docker CLI** (AC-19 to AC-22, EC-4): `docker version`, `docker info`, `docker inspect`, `docker ps` with the Compose project label, `docker pull` and one short helper container for the free disk. No Docker library: the CLI is already in the image and pinned; its JSON output is read with Jackson. In tests a fake answers instead.
- **Free disk where Docker stores its data** (AC-21): the container cannot see the host's file systems, so the CLI runs its own image once, with Docker's data directory mounted read-only and no network, and reads `df`. If that fails, a warning says the disk could not be measured.
- **The release check compares digests** (AC-19): the command finds its own container (its host name), asks Docker for the image and its registry digests and compares them with the digest in `OFF_DEPLOY_IMAGE`. It runs in `check` and in `setup` on an existing folder, the commands this feature builds; later commands call the same check.
- **Digest from the registry** (AC-4, EC-4): `setup --image` pulls the reference through the Engine and takes the registry digest the Engine reports; a failed pull is `REGISTRY_UNREACHABLE` (exit 4) before anything is written.
- **Validate everything, then write** (EC-4, EC-5): `setup` checks the folder, the settings file, the host and the release first, and writes only when no error was found. Secrets go to a temporary file in `secrets/`, get their mode and owner, and are renamed into place (AC-24); a temporary file that cannot get its owner is removed, so no secret with a wrong owner remains. `.env` is written last, so an interrupted `setup` is completed by the next one.
- **Owners through one small interface** (AC-6, AC-7): setting and reading uid and gid go through one interface, so tests (which do not run as root) can check owners without root rights. Modes are set and read with the JDK's POSIX attributes for real.
- **`setup` on an existing folder refuses only what would make the result unclear** (AC-12, AC-15): unreadable lines, duplicate and unknown keys and an invalid `OFF_DEPLOY_IMAGE` stop it; invalid values of other settings are left to `check`, which `setup` names at the end.
- **Host overrides in local mode** (AC-9): like `DOMAIN`, a set `OFE_HOST` etc. is ignored in local mode with a warning, so local mode always gives `*.localhost`.
- **Strict applies to the host size findings** (AC-21): `--strict` turns the RAM, CPU, disk and `ptrace_scope` warnings into exit 2; the warnings about ignored settings stay warnings.
- **Exit codes and messages** follow `docs/design-system.md`: `ERROR <CODE>: <what>. <what to do>.` on stderr, results on stdout, exit 4 for an unreachable Docker Engine or registry, 2 for everything else the operator fixes. Paths in suggested commands are single-quoted (EC-1).

## D) Dependencies
- `tools.jackson.core:jackson-databind` declared in `off-deploy-cli` (already on its classpath through `off-deploy-token`, same version): reads Docker's JSON and writes `--json` (AC-20 to AC-23).
- `shellcheck` for the new check `wrapper` in `.factory/setup.json` (AC-1); `.factory/Dockerfile` installs it for the factory job, GitHub's runners have it.

## E) Backend Needed?
No server. The commands run in a short-lived container and read and write the deployment folder.

## F) Operations
- **New dependencies → health check:** none. The Docker Engine and the registry are used only by short-lived CLI runs (exit 4 when unreachable), as `docs/operations.md` section 4 already lists.
- **New state → `state`:** none in `.factory/delivery.json` (operating mode delivered). `docs/operations.md` section 3 gets `secrets/token-server-health-token` and says that `setup` writes the files.
- **New secrets (names only):** none for this repository. In an operator's folder: `secrets/token-server-health-token` (the file the bundle will name in `HEALTH_TOKEN_FILE`, PROJ-6), listed in section 6.
- **Feature flag:** none.
- **Changed limits:** none. `docs/operations.md` section 8: the host needs Docker Engine 25.0 (API 1.44) or later, no Compose plugin (the answer to the check's question).
- **Checks:** new check `wrapper` (`shellcheck scripts/off-deploy`); `Dockerfile` copies `scripts/` into the build stage.

## G) Cost drivers
- **AC-2 (same absolute path, operator's uid):** the wrapper resolves the absolute path and mounts it; for a new folder it mounts the parent · listed.
- **AC-4 (tag and digest):** a pull through the Engine at `setup` · listed.
- **AC-6/AC-7 (owners):** the CLI runs as root in the container and sets owners; the owner interface in tests · listed.
- **AC-22 (`STACK_NAME_IN_USE`):** one `docker ps` per run · listed.
- **AC-21 (free disk):** one short helper container per run, about a second · **not listed**; cheaper variant: drop the disk measurement and only document the 40 GB.
- **AC-19 (release check):** two `docker inspect` calls per run · **not listed**; cheaper variant: trust an image reference the wrapper passes in.

## H) Consequences
At the load from the spec (a handful of small files per folder, commands run interactively or from CI):
- **Memory:** a short-lived JVM, as for `token rotate`; nothing stays running.
- **Response time:** `check` takes about one to three seconds (JVM start, a few Docker calls, the helper container); `setup` in a new folder additionally the pull.
- **Storage growth:** a few KB per folder.
- **Running cost:** none.

## I) Shared code
**off-core `0.3.0`** (read from: the installed package, as in PROJ-2 and PROJ-3)
- **Reused:** the strict JSON and `SoftwareSigner` behind `SigningKeys` (the new key file is written with the same code as `token rotate`) (needed by AC-6).
- **Candidate to move:** none. The settings registry, `.env` handling and host checks are off-deploy's own (placement rule: only what a second OFF component needs).

## Decision Log
- **Settings and secrets are registered per feature through one registration point; `setup` adds what is missing, `check` checks what is registered** | **Simpler alternative:** one fixed list in the `setup` and `check` code | **Why not enough:** AC-25 demands that later features add theirs without changing `setup` and `check`; PROJ-6, PROJ-7 and PROJ-10 need it (2026-12-11) → record docs/decisions/PROJ-5-settings-and-secrets-are-registered.md
- **The wrapper reads only `OFF_DEPLOY_IMAGE` and starts exactly that image as root with the socket, the folder at the same path and `OFF_DEPLOY_HOST_UID/GID`, `OFF_DEPLOY_DIR`; everything else runs in the container** | **Simpler alternative:** the wrapper passes `--dir` as an argument | **Why not enough:** `--dir` would break top-level options such as `--help`; an environment variable works for every command, and every later command must know these variables (2026-12-11) → record docs/decisions/PROJ-5-wrapper-starts-the-folders-release.md
- **HOST_UNSUPPORTED checks the Engine API version the daemon reports (minimum 1.44) and linux/amd64** | **Simpler alternative:** the host's Compose plugin | **Why not enough:** the container cannot see the host's plugin; answer A of the human in issue #11 (2026-12-11)
- **The release check finds its own image through Docker** | **Simpler alternative:** the wrapper passes the image reference in a variable | **Why not enough:** a command run with plain `docker run` from another image would pass the check; asking Docker cannot be fooled by a missing variable (2026-12-11)
- **`setup` writes the first key file with `SigningKeys.newKeyFile` through the generic secret writer** | **Simpler alternative:** `setup` calls `SigningKeys.rotate` | **Why not enough:** `rotate` writes without owner `10001`, and the secret writer must set mode and owner before the rename for every secret alike (2026-12-11)
- **The Docker CLI of the image instead of a Docker Java library** | **Simpler alternative:** none simpler | **Why:** the CLI is already pinned in the image, and a library would add a dependency the stack does not list (2026-12-11)
- **Host-name overrides are ignored in local mode with a warning** | **Simpler alternative:** let them apply in local mode | **Why not enough:** the spec's decision says local mode uses `*.localhost`; applying overrides there would need DNS the laptop does not have (2026-12-11)

## Implementation
- Built as planned: `scripts/off-deploy` (copied into the JAR as `/wrapper/off-deploy` by the CLI's POM; the `Dockerfile` copies `scripts/` into the build stage), the commands `setup`, `check` and `wrapper`, the package `…cli.folder` with `FolderRegistration`, `Registry`, `CoreRegistration`, the `.env` reader and writer, host checks, secret files, `DockerCli` and the report, and `SigningKeys.newKeyFile` in the token module.
- Error codes beyond the spec's (all `ERROR <CODE>: …`, exit 2 unless noted): `SETTING_LINE_INVALID` (a line that is no `KEY=value`), `SETTING_CHANGE_NOT_ALLOWED` (`--domain` on an existing folder), `FOLDER_NOT_WRITABLE`, `FOLDER_NOT_READABLE`, `OWNER_NOT_SETTABLE` (rootless Engine or an owner that cannot be set, EC-5), `SECRET_MISSING`, `SECRET_MODE_WRONG`, `SECRET_OWNER_WRONG`, `SECRET_EMPTY`, `ACCOUNTS_MISSING`, `ACCOUNTS_INVALID`, `DOCKER_FAILED`, and in the wrapper `DOCKER_MISSING` (exit 4, EC-9) and `USAGE`. Warnings: `DOMAIN_IGNORED`, `HOST_IGNORED`, `HOST_MEMORY_LOW`, `HOST_CPUS_LOW`, `HOST_DISK_LOW`, `HOST_DISK_UNKNOWN`, `PTRACE_SCOPE_LOW` (the last four fail with `--strict`).
- `check` also reports a registered setting missing from `.env` (`SETTING_MISSING`, fix: `off-deploy setup`) and checks the frame of `accounts.yaml`.
- With `--strict`, `setup` stops before writing anything when a host warning is found.
- The health token is 32 random bytes as base64url without padding and without a line break.
- Found while testing: `ProcessBuilder.Redirect.DISCARD` is not valid for a process's input; the runner closes the input instead.
- New check `wrapper` (`shellcheck scripts/off-deploy`) in `.factory/setup.json`; `.factory/Dockerfile` installs `shellcheck` for the factory job.
