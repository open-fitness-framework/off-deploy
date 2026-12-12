# PROJ-6: The CLI reaches the stack's services on the stack's private network

**Status:** in force
**Date:** 2026-12-12
**Source:** [features/PROJ-6-compose-stack/design.md](../../features/PROJ-6-compose-stack/design.md), Decision Log

## Context
`off-deploy up` waits until every service's `/readyz` answers 200 (AC-1), and `off-deploy status` reads every service's `/health` with its health token (AC-22). The proxy answers `/health` with 404 (AC-11), and the host publishes only `HTTP_PORT` and `HTTPS_PORT`. The CLI runs in its own container, started by the host wrapper with the Docker socket.

## Decision
- Before it probes, the CLI connects its own container (its host name, as Docker sets it) to the Compose project's default network `<STACK_NAME>_default` with `docker network connect`, and requests `http://<service>:8080/readyz` and `/health` there. The container ends with the command, so the connection ends with it.
- Containers of the stack publish no ports except the proxy's two; no service is made reachable on the host for the CLI. Other commands that need a service directly (e.g. `pack install` of PROJ-7, backup) use the same way.
- Outside a container (no host name) the stack commands that probe exit 4 with `STACK_UNREACHABLE`.

## Alternatives considered
- Probing through the proxy: `/health` must stay 404 there, and in local mode the CLI would have to trust the internal CA.
- `docker compose exec <service> …`: the service images have no common HTTP client (the token server has none), and it would start a process inside each service.
- Publishing the services' ports on `127.0.0.1`: against AC-11, and the ports would collide between stacks on one host.

## Consequences
- The CLI needs the network name, which follows from `STACK_NAME`; a stack started by hand under another project name is not reached.
- The probes see exactly what the proxy sees, without TLS.

## Check
- `git grep -n 'network", "connect' -- off-deploy-cli/src/main` finds only `Stack`.
- `docker compose config` of the bundle shows `ports` only for the service `proxy`.
