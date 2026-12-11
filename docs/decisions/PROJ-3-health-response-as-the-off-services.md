# PROJ-3: The token server's /health answers in the format of the OFF services

**Status:** in force
**Date:** 2026-12-11
**Source:** [features/PROJ-3-health-check/design.md](../../features/PROJ-3-health-check/design.md), Decision Log

## Context
The Software Factory's health convention shows `/health` with `status` `ok | degraded | down`. OFE, OFC and OVA, the services the stack runs, all answer `up | degraded | down`, with `checks` keyed by component name and each entry `up` or `down`. `off-deploy status` (planned) prints the `/health` of every service of the stack and of the token server side by side, and the pipeline's deploy gate only needs "not `down`" and the commit.

## Decision
- `/health` of the token server answers a JSON object with `status`, `version`, `commit` and `checks`.
- `status` is `up`, `degraded` (only a non-critical component is down; HTTP 200) or `down` (a critical component is down; HTTP 503).
- `checks` is an object keyed by component name, one entry per component of `health.components`, each with `status` (`up` or `down`), `critical` (boolean), and `latencyMs` when up or `error` when down.
- `error` is a short fixed text (`timeout`, `not configured`, `keys differ`, …), never a path, URL, secret or exception message.
- `/health` needs `Authorization: Bearer <token>` with the token from the file named by `HEALTH_TOKEN_FILE`; a `HEALTH_TOKEN` variable stops the start. Every refusal is the same 401 without details.

## Alternatives considered
- `ok` instead of `up`, as in the convention's example: one more vocabulary in `off-deploy status`, which reads the services' `/health` in the `up` form anyway.
- `checks` as a list with a `name` per entry: "exactly one entry per component" would no longer follow from the structure.

## Consequences
- `off-deploy status` (PROJ-5) reads the token server and the services with the same code.
- A new component of the token server is one more key in `checks` and an entry in `health.components`, nothing else.

## Check
- `git grep -n '"ok"' -- off-deploy-token/src/main` finds only the plain-text body of `/livez`.
- `git grep -n 'entry.put("status", check.up() ? "up" : "down")' -- off-deploy-token/src/main` finds the one place that writes a component's status.
- `git grep -n 'getenv("HEALTH_TOKEN")\|get("HEALTH_TOKEN")' -- '*/src/main/*'` finds nothing: the token is never read from a variable.
