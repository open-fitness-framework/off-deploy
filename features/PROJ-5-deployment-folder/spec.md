# PROJ-5: Deployment Folder: Wrapper, Setup and Check

**Status:** Planned
**Created:** 2026-12-11

## Dependencies
- PROJ-2 (CI and test environment): the image, the CLI and the token key file format ([decision](../../docs/decisions/PROJ-2-token-key-file-format.md))

## User Stories
- As an operator I want to install one small `off-deploy` command on my host so that every stack on it is run by the release its own folder names.
- As an operator I want `off-deploy setup` to create a deployment folder with commented settings and all secrets so that I can start without reading the services' operations documents.
- As an operator I want `off-deploy setup` to work in local mode without any edit so that I can try OFF on a laptop or a small server.
- As an operator I want `off-deploy check` to tell me exactly which setting or secret is wrong and how to fix it so that I never debug a stack that was misconfigured from the start.
- As an operator I want to commit my deployment folder to git without its secrets so that my configuration is versioned and reproducible.
- As a later feature (PROJ-6, PROJ-7, PROJ-10) I want to register my own settings and secrets so that `setup` and `check` handle them like PROJ-5's own.

## Out of Scope
- `status` across the stack's services (PROJ-6, where the services exist)
- `up`, `down`, `logs` and anything that starts the stack (PROJ-6)
- The settings and secrets of the services and of the bundle's own parts (operator details, sizes, database passwords, the OFE signing key, backup target): registered by PROJ-6, PROJ-7 and PROJ-10 through the mechanism built here
- Changing the release of an existing folder (`upgrade`, PROJ-11)
- Renamed or removed settings across releases (PROJ-11, see Product Decisions)
- `packs.yaml` and its format (PROJ-9); `compose.override.yml` (optional, read by PROJ-6)
- Account fields in `accounts.yaml` (PROJ-4); PROJ-5 writes only the empty frame PROJ-2 defined
- `git init` or any git operation in the deployment folder
- Hosts other than Linux on amd64

## Acceptance Criteria

**Host wrapper**
- [ ] AC-1: Given the image, when `docker run --rm <image> wrapper` runs, then stdout contains exactly the wrapper script (POSIX `sh`, passes `shellcheck`) and nothing else, and the exit code is 0.
- [ ] AC-2: Given the installed wrapper and a deployment folder whose `.env` names `OFF_DEPLOY_IMAGE`, when the operator runs `off-deploy <command> <args>` in that folder or with `--dir <folder>`, then the wrapper starts exactly that image (tag and digest) with the host's Docker socket and the folder mounted at the same absolute path, passes the arguments and the operator's uid and gid, and exits with the command's exit code.
- [ ] AC-3: Given a folder without `.env`, when the operator runs `off-deploy setup` without `--image`, then the wrapper exits 2 with `ERROR RELEASE_UNKNOWN` and says to run `off-deploy setup --image ghcr.io/open-fitness-framework/off-deploy:<version>`.

**`setup` in a new folder**
- [ ] AC-4: Given an empty folder, when `off-deploy setup --image ghcr.io/open-fitness-framework/off-deploy:X.Y.Z` runs, then it writes `.env` with `OFF_DEPLOY_IMAGE` pinned to that tag and the digest the registry reports, `STACK_NAME` set to the folder's name, `MODE=local`, the host name settings, and every other registered setting with its default; every setting has a comment above it saying what it does, its default and an example; settings are grouped under comment headings.
- [ ] AC-5: Given the same run, then it also writes `accounts.yaml` as an empty account list (the frame PROJ-2 checks) and `.gitignore` containing `secrets/`, and prints one line per file it created; exit code 0.
- [ ] AC-6: Given the same run, then `secrets/` exists with mode `0700` and owner `10001:10001`, and it contains the token signing key file (one P-256 key, format of the PROJ-2 decision), and the token server's health token (random, at least 256 bits), each with mode `0600` and owner `10001:10001`.
- [ ] AC-7: Given the same run, then every file outside `secrets/` (`.env`, `accounts.yaml`, `.gitignore`) is owned by the uid and gid of the operator who ran the wrapper.
- [ ] AC-8: Given `setup --image … --domain example.org`, then `.env` holds `MODE=domain` and `DOMAIN=example.org`, and `off-deploy check` reports the host names `ofe.example.org`, `ofc.example.org`, `ova.example.org` and `auth.example.org`.
- [ ] AC-9: Given `MODE=local`, when `off-deploy check` runs, then it reports the host names `ofe.localhost`, `ofc.localhost`, `ova.localhost` and `auth.localhost`, and a `DOMAIN` value, if set, is ignored with a warning.
- [ ] AC-10: Given `MODE=domain`, `DOMAIN=example.org` and `OFE_HOST=issuer.example.net`, when `off-deploy check` runs, then it reports `issuer.example.net` for the OFE and the derived names for the others.

**`setup` in an existing folder**
- [ ] AC-11: Given a folder that `setup` completed, when `setup` runs again, then no file changes in content, mode or owner, the output says that nothing was added, and the exit code is 0.
- [ ] AC-12: Given a folder where a registered setting is missing from `.env` and the token server's health token file was deleted, when `setup` runs, then it adds exactly that setting (with default and comment) and a new health token, changes no existing value, key or secret, and lists what it added.
- [ ] AC-13: Given a folder with `.env`, when `setup --image <any reference>` runs, then it exits 2 with `ERROR RELEASE_CHANGE_NOT_ALLOWED` and names `off-deploy upgrade`, and changes nothing.

**`check`**
- [ ] AC-14: Given a complete, valid folder, when `off-deploy check` runs, then it prints the release (tag and digest), the mode, the stack name and the host names, changes no file, and exits 0.
- [ ] AC-15: Given `.env` contains a key that no registered setting has, when `check` or `setup` runs, then it exits 2 with `ERROR SETTING_UNKNOWN` naming the key and, if a registered setting differs from it by at most two characters, suggesting that name.
- [ ] AC-16: Given an invalid value (`MODE` other than `local` or `domain`; `DOMAIN` or a host name that is not a valid DNS name; `OFF_DEPLOY_IMAGE` without a digest; `STACK_NAME` that is not a valid Compose project name), when `check` runs, then it exits 2 with `ERROR SETTING_INVALID` naming the setting and the rule it breaks; every invalid setting is reported, not only the first.
- [ ] AC-17: Given `MODE=domain` without `DOMAIN` and without all four host names, when `check` runs, then it exits 2 with `ERROR SETTING_MISSING` naming `DOMAIN`.
- [ ] AC-18: Given a registered secret that is missing, or has a mode other than `0600` or an owner other than `10001:10001`, or `secrets/` itself with a mode other than `0700`, when `check` runs, then it exits 2 naming the file and the fix (`off-deploy setup` for a missing secret, the exact `chmod`/`chown` command otherwise), and never reads or prints the secret's content beyond what the check needs.
- [ ] AC-19: Given a folder whose `OFF_DEPLOY_IMAGE` names a different digest than the image the command runs from, when any command other than `setup` in a new folder runs, then it exits 2 with `ERROR RELEASE_MISMATCH` naming both versions and saying to run it through the wrapper or to upgrade the folder.

**Host checks** (run by `setup` and `check`)
- [ ] AC-20: Given the Docker Engine is not reachable through the socket, then the command exits 4 with `ERROR DOCKER_UNREACHABLE`; given the Compose plugin is older than the minimum version the release states, or the host is not amd64, then it exits 2 with `ERROR HOST_UNSUPPORTED` naming what was found and what is needed.
- [ ] AC-21: Given the host has less than 8 GB RAM, fewer than 4 CPUs, less than 40 GB free disk where Docker stores its data, or `kernel.yama.ptrace_scope` below 1, then the command prints one `WARNING` line per finding with the value found and the recommended value, and still exits 0; with `--strict` the same findings exit 2.
- [ ] AC-22: Given another Compose project with the same `STACK_NAME` exists on the host and was started from a different folder, when `setup` or `check` runs, then it exits 2 with `ERROR STACK_NAME_IN_USE` naming the other folder.

**Output and safety**
- [ ] AC-23: Given `--json`, when `setup` or `check` runs, then stdout is one JSON document with the files created or added, the warnings and the errors (each with its code), and nothing else is written to stdout.
- [ ] AC-24: Given any run of `setup` or `check`, then no secret value appears on stdout, stderr or in the log, and `setup` writes every secret to a temporary file in `secrets/` that it renames into place, so an interrupted run never leaves a partly written secret.
- [ ] AC-25: Given a feature registers a new setting (name, default, validation, comment, group) or a new secret (file name, generator, mode, owner), then `setup` and `check` handle it as in AC-4 to AC-18 without changes to their own code; a test registers one of each and shows it.

## Edge Cases
- EC-1: The folder path contains spaces or non-ASCII characters → wrapper, mounts and messages work; paths are quoted in every suggested command.
- EC-2: `.env` uses CRLF line endings, has blank lines, comments, quoted values or `export ` prefixes → read the same as plain `KEY=value`; `setup` keeps the operator's lines and comments untouched when it appends.
- EC-3: A key appears twice in `.env` → `ERROR SETTING_DUPLICATE` naming both line numbers.
- EC-4: The registry cannot be reached when `setup --image` resolves the digest → exit 4 with `ERROR REGISTRY_UNREACHABLE`; nothing is written.
- EC-5: The folder or `secrets/` is not writable, or the Docker daemon runs rootless and owners cannot be set → exit 2 with a message naming the path and what to change; no partial folder is left that `setup` cannot complete later.
- EC-6: A file in `secrets/` is a symbolic link → `check` reports it as an error (`SECRET_NOT_A_FILE`) and `setup` does not follow it.
- EC-7: `--dir` names a folder that does not exist → `setup` creates it (one level only); `check` exits 2 with `ERROR FOLDER_NOT_FOUND`.
- EC-8: `STACK_NAME` defaulted from a folder name that is not a valid Compose project name (e.g. upper case, spaces) → `setup` writes a normalised name (lower case, invalid characters replaced by `-`) and says so.
- EC-9: The wrapper is run on a host without Docker → it prints that Docker Engine with the Compose plugin is required and exits 4, without a stack trace.

## Load and limits
- **Expected load:** a handful of small files per folder (a few KB); one folder per stack, a few stacks per host; commands run interactively or from CI.
- **Limits:** not relevant beyond normal CLI responsiveness; image pulls are outside off-deploy's control.

## Technical Constraints
- None beyond `docs/stack.md` (Java CLI in the image, POSIX `sh` wrapper that only starts the image, host requires only Docker).

## Open Questions
- [ ] _none_

## Product Decisions
- **`status` moves to PROJ-6** (2026-12-11): it reports the stack's services, which exist only with PROJ-6.
  - Rejected: `status` here for the token server only, because it would be built twice.
- **Settings and secrets are registered per feature** (2026-12-11): PROJ-5 builds the mechanism and registers only its own (token keys, token server health token; `OFF_DEPLOY_IMAGE`, `STACK_NAME`, `MODE`, `DOMAIN` and the host names). Later features register theirs, and `setup` fills in whatever is missing. The client-secrets file comes with PROJ-4, which defines its format (changed on 2026-12-11 before handover: the pre-check found its format undefined).
  - Rejected: all secrets of the planned stack now, because PROJ-5 would have to pin the OFE image and fix names that PROJ-6 and PROJ-7 own.
- **Secrets are owned by 10001, everything else by the operator** (2026-12-11): every OFF service runs as uid 10001 and the OFE refuses a key file not owned by it with mode `0600`. The operator reads secrets only with `sudo`. The CLI container therefore runs as root to set owners; it already holds the Docker socket, which is root-equivalent.
  - Rejected: everything owned by the operator with services running as the operator's uid, because the OFE runner needs its fixed second user 10002.
- **One `DOMAIN` with derived, overridable host names** (2026-12-11): `ofe.`, `ofc.`, `ova.` and `auth.` under `DOMAIN`; `OFE_HOST`, `OFC_HOST`, `OVA_HOST`, `AUTH_HOST` override single names. Local mode uses `*.localhost`.
  - Rejected: four explicit host names, because the quick start would need four edits.
- **The wrapper is printed by the image** (2026-12-11): installed once per host, it works for every release because it starts the image the folder names.
  - Rejected: download from GitHub Releases, because it needs `curl` and a checksum step on the host; a copy in each folder, because a folder must hold no copy of a release file.
- **Host checks: errors for what cannot work, warnings for sizes** (2026-12-11): Docker unreachable, old Compose and non-amd64 stop; RAM, CPUs, disk and `ptrace_scope` warn; `--strict` makes them errors for CI.
  - Rejected: everything an error, because trying OFF on a small laptop must work; everything a warning, because problems would only surface when the stack starts.
- **`setup` completes, never changes** (2026-12-11): a second run adds only what is missing; changing the release is `upgrade`.
  - Rejected: `setup` only in an empty folder, because new settings and secrets of later releases need a way in.
- **A release mismatch is refused** (2026-12-11): a command from another image than the folder's `OFF_DEPLOY_IMAGE` stops with a fix hint, so a newer release never rewrites a folder silently.
  - Rejected: a warning only.
- **Local mode is the default** (2026-12-11): the quick start needs no edit; `--domain` switches to domain mode.
  - Rejected: domain mode as default with a required `--domain`.
- **Renamed and removed settings are reported from PROJ-11 on** (2026-12-11): no setting can be renamed before there is a second release; PROJ-5 reports unknown settings (AC-15), PROJ-11 adds the list of renames and removals per release.
  - Rejected: building the rename mechanism here, because it would have nothing to test against yet.

## Accepted cost drivers
- AC-2 "the wrapper starts the folder's image with the socket and the folder at the same absolute path, with the operator's uid" (notable): kept, because Compose resolves bind mounts on the host and `--dir` is needed for scripts and CI (2026-12-11).
- AC-4 "`OFF_DEPLOY_IMAGE` pinned to tag and digest" (notable): kept, because a folder must run exactly the tested release even if a tag is pushed again (2026-12-11).
- AC-6/AC-7 "secrets owned by 10001 with 0600, other files by the operator" (notable): kept, because it is the only layout every OFF service accepts as built (2026-12-11).
- AC-22 "`STACK_NAME_IN_USE`" (notable): kept, because two folders managing the same containers and volumes would corrupt a stack (2026-12-11).
