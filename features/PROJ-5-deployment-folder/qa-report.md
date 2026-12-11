# QA Report: PROJ-5 Deployment Folder: Wrapper, Setup and Check (#11)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-11 · **Commit:** `fe9406b`

## Result
**Production-ready:** Yes, with one limit of the test environment: the factory job has no Docker daemon and does not run as root, so the real chown to `10001` and a real Docker Engine are exercised only by the stack end-to-end test in CI later (PROJ-12). Here, owners are tested through a fake of the owner interface, and Docker through a fake of the Docker interface and a stand-in `docker` program.
- Acceptance criteria: 25 of 25 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (two found and fixed during QA, see below)

## How it was tested
- **Unit and component tests** (`./mvnw verify`): `DeploymentFolderTest` (setup and check against temporary folders, fake Docker and owners), `FolderCommandsTest` (the commands through picocli, text and `--json`), `WrapperScriptTest` (runs `scripts/off-deploy` with `/bin/sh` and a stub `docker` that records its calls), `DockerCliTest` (the Docker CLI adapter against recorded answers, the process runner for real), `NamesTest`.
- **End to end by hand:** the installed wrapper (`scripts/off-deploy` on `PATH`) with a stand-in `docker` program that answers like a linux/amd64 host and runs the built JAR (`off-deploy-cli-…-all.jar`) for `docker run`, in a folder named `My Stack`. Checked: `setup` without release, `setup --image` in a new folder (non-root: `OWNER_NOT_SETTABLE`, no `secrets/` left), `check` in domain mode with `OFE_HOST` override and CRLF `.env` (summary and `chown` fixes with quoted paths), release mismatch, arm64 and API 1.43, small host with and without `--strict`, stack name in use, offline registry (exit 4, nothing written), `--json` from the CLI and from the wrapper, `setup --image` on an existing folder.
- `shellcheck scripts/off-deploy`: clean.

## Acceptance Criteria
- ✅ AC-1: `wrapper` prints exactly `scripts/off-deploy` (byte-for-byte test against the file), nothing on stderr, exit 0; `shellcheck` clean (new check `wrapper`).
- ✅ AC-2: the wrapper runs exactly the `.env` image with `--user 0:0`, the socket (or the unix socket of `DOCKER_HOST`), the folder bind-mounted at the same absolute path as working directory, `OFF_DEPLOY_DIR`, `OFF_DEPLOY_HOST_UID`/`GID` from `id`, the arguments without `--dir`, and returns the command's exit code (`exec`; stub exit 3 → 3).
- ✅ AC-3: `setup` without `.env` and `--image` → exit 2, `ERROR RELEASE_UNKNOWN` naming `off-deploy setup --image ghcr.io/open-fitness-framework/off-deploy:<version>`; Docker is not called.
- ✅ AC-4: new `.env` with `OFF_DEPLOY_IMAGE` = tag + pulled digest, `STACK_NAME` = folder name, `MODE=local`, the host settings; every setting with description, `Default:` and `Example:` lines; headings Release, Identity, Hosts and TLS in that order.
- ✅ AC-5: `accounts.yaml` passes the PROJ-2 frame check with 0 accounts; `.gitignore` holds `secrets/`; one `created …` line per file; exit 0.
- ✅ AC-6: `secrets/` mode 0700 owner 10001:10001; `token-keys` (one P-256 key, read by `SigningKeys.read`) and `token-server-health-token` (43 base64url characters = 256 bits) mode 0600 owner 10001:10001 (owner through the fake).
- ✅ AC-7: `.env`, `accounts.yaml`, `.gitignore` (and a folder `setup` creates) get the operator's uid:gid from the wrapper's variables.
- ✅ AC-8: `--domain example.org` → `MODE=domain`, `DOMAIN=example.org`; `check` reports `ofe.`, `ofc.`, `ova.`, `auth.example.org`.
- ✅ AC-9: local mode reports `*.localhost`; a set `DOMAIN` gives `WARNING DOMAIN_IGNORED`, exit 0.
- ✅ AC-10: `OFE_HOST=issuer.example.net` replaces only the OFE's host name.
- ✅ AC-11: a second `setup` leaves content, mode and owner of every file unchanged (snapshot comparison) and says "Nothing was added".
- ✅ AC-12: with `OFE_HOST` removed and the health token deleted, `setup` appends exactly `OFE_HOST` with comment and default and creates a new token; the existing text and the key file are unchanged; both are listed.
- ✅ AC-13: `setup --image` on a folder with `.env` → exit 2, `RELEASE_CHANGE_NOT_ALLOWED` naming `off-deploy upgrade`; nothing changed.
- ✅ AC-14: `check` on a valid folder prints release, mode, stack name and host names, exit 0, no file changed (snapshot).
- ✅ AC-15: an unknown key → `SETTING_UNKNOWN` with the line number and, within two edits (swaps count as one), `did you mean OFC_HOST?`; far names get no suggestion; `setup` refuses the same way without writing.
- ✅ AC-16: invalid `MODE`, `DOMAIN`, `OFE_HOST`, `OFF_DEPLOY_IMAGE` without digest and `STACK_NAME` are all reported in one run, each with its rule.
- ✅ AC-17: `MODE=domain` without `DOMAIN` → `SETTING_MISSING` naming `DOMAIN`; with all four host names set it passes.
- ✅ AC-18: missing secret → `SECRET_MISSING` with `off-deploy setup`; wrong mode/owner of a secret or of `secrets/` → the exact `sudo chmod`/`sudo chown` command with the quoted path; the content is never read (only type, mode, owner, size).
- ✅ AC-19: another digest of the running image → `RELEASE_MISMATCH` naming both and the wrapper and `off-deploy upgrade`; also for a local image without digest and outside a container.
- ✅ AC-20: Engine not reachable → exit 4 `DOCKER_UNREACHABLE` (in the wrapper and in the CLI); arm64 or Engine API below 1.44 → exit 2 `HOST_UNSUPPORTED` with what was found and what is needed (answer A in the issue).
- ✅ AC-21: RAM < 8 GB, < 4 CPUs, < 40 GB free in Docker's data directory, `ptrace_scope` < 1 → one `WARNING` each with found and recommended value, exit 0; `--strict` → exit 2 (and `setup --strict` writes nothing).
- ✅ AC-22: a Compose project of the same name from another folder → `STACK_NAME_IN_USE` naming that folder; the folder's own containers are fine.
- ✅ AC-23: `--json` gives exactly one JSON line on stdout with `created`, `added`, `notes`, `warnings`, `errors` (each with `code`), plus release, mode, stack name and hosts for `check`; errors of the wrapper itself (no release, no Docker, …) follow the same shape.
- ✅ AC-24: no test or manual run shows a secret value (health token and `"d"` checked in stdout, stderr and JSON); every secret goes to a temporary file in `secrets/`, gets mode and owner, and is renamed; a failed owner leaves no file under the secret's name.
- ✅ AC-25: a test registration with one setting (group Resources) and one secret is created, appended, validated and checked by `setup` and `check` without changes to them.

## Edge Cases
- ✅ EC-1: folder `My Stack ü` / `My Stack`: mounts, `OFF_DEPLOY_DIR` and messages work; suggested commands quote the path.
- ✅ EC-2: CRLF, blank lines, comments, quotes, `export`, inline comments are read like plain values; `setup` appends in CRLF and keeps the operator's text byte-for-byte.
- ✅ EC-3: a repeated key → `SETTING_DUPLICATE` with both line numbers.
- ✅ EC-4: pull fails → exit 4 `REGISTRY_UNREACHABLE`, folder untouched (wrapper and CLI).
- ✅ EC-5: owner cannot be set or rootless Engine → exit 2 `OWNER_NOT_SETTABLE` naming the path; read-only folder → `FOLDER_NOT_WRITABLE`; nothing partial that a later `setup` cannot complete (tested).
- ✅ EC-6: a secret or `secrets/` as symbolic link → `SECRET_NOT_A_FILE` in `check` and `setup`; the link target stays unchanged.
- ✅ EC-7: `setup --dir` on a missing folder creates one level; parent missing → `FOLDER_NOT_FOUND`; `check` on a missing folder → exit 2 `FOLDER_NOT_FOUND`.
- ✅ EC-8: `My Stack ü` → `STACK_NAME=my-stack--` and a line saying so.
- ✅ EC-9: no `docker` on the host → exit 4 with "off-deploy needs Docker Engine", no stack trace (message without the Compose plugin, per answer A).

## Measured Limits
- No criterion states a limit ("Load and limits": normal CLI responsiveness). By hand with the stand-in Docker: `check` ≈ 0.5 s per run, dominated by the JVM start.

## Bugs
Found and fixed during QA:
- **B-1 (High, fixed):** the process runner set `Redirect.DISCARD` for the input of `docker`, which the JDK refuses; every real Docker call would have failed. Found by `DockerCliTest`; the runner now closes the input.
- **B-2 (Medium, fixed):** an `OFF_DEPLOY_IMAGE` value starting with `-` would have been taken by `docker run` as an option. The wrapper now refuses it (`SETTING_INVALID`).

## Security
- Secrets: never printed or logged; content is not read by `check`; written with 0600 before they get their name.
- Symbolic links in `secrets/` are never followed.
- The CLI container runs as root with the Docker socket, as the spec's decision says (root-equivalent anyway); the wrapper passes arguments without `eval` and refuses option-like image values.
- Messages echo setting values, which are not secrets (secrets are files).

## Automated Tests
- Unit/component: 60 tests in `off-deploy-cli` (line coverage ≈ 95 %, branch ≈ 90 %), 85 in `off-deploy-token` (one new for `SigningKeys.newKeyFile`). E2E: unchanged (`off-deploy-e2e` runs against the token server in CI).

## Screenshots
None: off-deploy has no web interface.
