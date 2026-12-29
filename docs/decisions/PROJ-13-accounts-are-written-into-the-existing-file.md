# PROJ-13: The CLI writes accounts.yaml into the existing file

**Status:** in force
**Date:** 2026-12-29
**Source:** [features/PROJ-13-quick-start-and-operator-guide/design.md](../../features/PROJ-13-quick-start-and-operator-guide/design.md), Decision Log

## Context
A change of `accounts.yaml` has to apply without a restart (PROJ-4, AC-8). In the stack, the token server's container has the file mounted as a single file. Such a mount follows the file, not its name: after a rename into place the container still has the old file. A client added to a running stack got `401`, and the next `up` waited in vain, because old accounts and new hashes differ. The stack test found this when it ran the quick start.

## Decision
- `client add`, `client remove` and `setup` write `accounts.yaml` into the existing file, under the folder's lock: the new content over the old, then the rest is cut off. If writing fails, the old content is put back.
- `secrets/client-secrets` is still renamed into place, because its folder is mounted.

## Alternatives considered
- Mounting the whole deployment folder: the token server runs as user 10001 and cannot enter a folder that only the operator can open.
- Restarting the token server after each change: it breaks PROJ-4, AC-8, and interrupts the token endpoint for all clients.

## Consequences
- If the host stops during the write, the file can be incomplete; it is in the deployment repository's git.
- A request during the write can fail once with `503`.
- An editor or `git pull` that replaces the file needs a restart of the token server; guide page 3 says so.

## Check
- `git grep -n 'writeOperatorFile(' -- off-deploy-cli/src/main` finds no call for `accounts.yaml`.
- `./mvnw -B -pl off-deploy-cli -am test -Dtest=ClientCommandsTest -Dsurefire.failIfNoSpecifiedTests=false` passes.
