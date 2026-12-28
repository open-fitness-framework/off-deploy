# PROJ-5: The host wrapper only starts the release the folder names

**Status:** in force
**Date:** 2026-12-11
**Source:** [features/PROJ-5-deployment-folder/design.md](../../features/PROJ-5-deployment-folder/design.md), Decision Log

## Context
Operators install one `off-deploy` command per host (`docker run --rm <image> wrapper`). Each deployment folder names its release in `.env` (`OFF_DEPLOY_IMAGE`, tag and digest). Compose resolves bind mounts on the host, and secrets must be owned by `10001` while the other files belong to the operator.

## Decision
- `scripts/off-deploy` is a POSIX `sh` script, checked with `shellcheck` and shipped inside the CLI's JAR as `/wrapper/off-deploy`; `off-deploy wrapper` prints exactly this file.
- The wrapper reads only `OFF_DEPLOY_IMAGE` from the folder's `.env` (for `setup` in a folder without `.env`: `--image`) and starts exactly that image with `docker run --rm --user 0:0`, the host's Docker socket (or the unix socket in `DOCKER_HOST`) at `/var/run/docker.sock`, the folder bind-mounted at the same absolute path (for `setup` in a folder that does not exist yet: its parent) as working directory, and the variables `OFF_DEPLOY_DIR` (the folder's absolute path), `OFF_DEPLOY_HOST_UID` and `OFF_DEPLOY_HOST_GID` (the operator). It removes `--dir` from the arguments, passes all others, and exits with the command's exit code.
- Beyond starting the image it does only what a container cannot: report a missing Docker, an unreachable Engine or registry (exit 4), and a missing folder or release (exit 2).
- Commands that run in a folder take it from `--dir`, else `OFF_DEPLOY_DIR`, else the working directory; files they create outside `secrets/` get the owner from `OFF_DEPLOY_HOST_UID`/`OFF_DEPLOY_HOST_GID`.
- Every command that works on an existing folder refuses to run from another image than the folder's `OFF_DEPLOY_IMAGE` (`RELEASE_MISMATCH`); the command finds its own image through Docker (its container's host name), not through a variable.

## Alternatives considered
- Pass the folder as `--dir` argument: breaks top-level options such as `--help`.
- Let the wrapper pass the image reference for the release check: a plain `docker run` from another image would pass it.
- Download the wrapper from GitHub Releases, or a copy in every folder: rejected in the spec.

## Consequences
- Later commands (`up`, `down`, `status`, `upgrade`, …) read the folder and owner the same way and run the same release check; `upgrade` and `rollback` (PROJ-11) are the only commands that change `OFF_DEPLOY_IMAGE` (`rollback` added on 2026-12-28).
- The CLI container runs as root because it holds the Docker socket anyway and must set owners.

## Check
- `shellcheck scripts/off-deploy` passes (check `wrapper` in `.factory/setup.json`).
- `git grep -n 'OFF_DEPLOY_HOST_UID\|OFF_DEPLOY_DIR' -- '*/src/main/*.java'` finds them only in `FolderOptions`.
- `scripts/off-deploy` contains exactly one `docker run`.
