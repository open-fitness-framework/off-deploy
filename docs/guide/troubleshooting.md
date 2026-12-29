# Watch and troubleshoot

## In an incident

1. `off-deploy status` shows which service has a problem.
2. `off-deploy logs <service> --tail 100` shows why.
3. `off-deploy check` finds wrong settings, secrets and a host that is too small.
4. Look up the code in [Frequent errors](#frequent-errors).
5. After fixing the cause, run `off-deploy up`. It is safe at any time: it restarts only what changed or is not running, except that a stopped or changed engine loses its jobs.

If a service hangs, `docker restart <container>` helps for the moment; `docker ps` shows the names. If data is lost or damaged, stop the stack with `off-deploy down` and [restore](backup-and-restore.md). If a key or a secret leaked, see [Clients and tokens](clients-and-tokens.md). `off-deploy down` is always safe: it keeps all data.

For a [bug report](https://github.com/open-fitness-framework/off-deploy/issues), add `off-deploy version`, the command and its output. The output has no secrets; the logs may have names of clients and addresses.

## What status shows

```sh
off-deploy status
```

One line per service and one per component. A critical component that is down means the service does not work; without another one it works in part (`degraded`). The command exits with 0 if everything works at least in part, 1 if a critical component is down and 4 if a service does not answer.

| Service | Component | Critical | Down means |
|---|---|---|---|
| `ofe` | `signing-key` | yes | the key of the reports cannot be read |
| `ofe` | `storage` | yes | its volumes cannot be written, often a full disk |
| `ofe` | `runner` | yes | the runner, which executes the checks, does not answer |
| `ofe` | `gateway-jwks` | no | the token server's keys cannot be fetched; new jobs may be refused |
| `ofe` | `ofc` | no | reports cannot be published now; the engine tries again |
| `ofc` | `db` | yes | the database does not answer |
| `ofc` | `storage` | yes | its files or the bucket cannot be written |
| `ofc`, `ova` | `gateway-jwks` | no | as for the engine; requests with a token may be refused |
| `ova` | `db` | yes | the database does not answer |
| `ova` | `ofc` | no | the catalogue does not answer, so decisions that search it fail |
| `token-server` | `signing-key` | yes | `secrets/token-keys` cannot be read; no tokens |
| `token-server` | `accounts` | yes | `accounts.yaml` or `secrets/client-secrets` is wrong; run `off-deploy check` |
| `token-server` | `jwks-published` | no | its keys are not reachable at the public address, often DNS or certificates |
| `backup` | | no | the last backup failed; the line says why |

## Watch the stack

- **From outside:** let your monitoring fetch `/readyz` of the four addresses, e.g. `https://ofe.example.org/readyz`. It answers 200 when the service works, else 503.
- **On the host:** run `off-deploy status --json` regularly. Its `backup` part has the state of the backups, which no address shows.
- **Disk:** warn below 20 % free. A full disk stops the database.

## Logs

```sh
off-deploy logs ofe --tail 100
off-deploy logs --follow
```

The services are `proxy`, `postgres`, `ofe`, `runner`, `token-refresh`, `ofc`, `ova`, `token-server` and `backup`; without a name you see all. Docker keeps 5 files of 10 MB per service. Every answer of the stack has the header `X-Request-Id`; search the logs for it to follow one request.

## Metrics

Set `METRICS=on` in `.env` and run `off-deploy up`. The engine, the catalogue, the evaluator and the token server then offer metrics for Prometheus on port 9464, only inside the Docker network `<STACK_NAME>-metrics`. Nothing is published. Connect your Prometheus container to the network:

```sh
docker network connect my-stack-metrics prometheus
```

Its targets are `ofe:9464`, `ofc:9464`, `ova:9464` and `token-server:9464`, with the path `/metrics`. Disconnect it before `off-deploy down`, or Docker keeps the network.

## Large files

A check needs free disk for the data and its unpacked and prepared copies: about 12 GB for a file of 5 GB. The space is where Docker keeps its data, and is freed when the job ends. The runner takes one job after the other. For big files, 16 GB of memory in the host and more `RUNNER_MEMORY` help.

## A restart loses jobs

**Queued and running jobs exist only in the engine's memory.** They are lost whenever the engine restarts: `up` after a change of its settings, `pack install`, `pack remove`, `upgrade`, `down`, a reboot. A client then gets the answer 404 for its job and has to submit it again. Reports that were issued stay, and one that was not yet published is published after the restart. The engine forgets finished jobs after 24 hours; the reports are in the catalogue.

## A job fails

<!-- not-off-deploy: DOWNLOAD_BLOCKED, ORDER_INVALID, ARTIFACT_NOT_FOUND -->

Ask for the job at the address you got when submitting it. Its `status` and the message there say what happened.

| What you see | Why | What to do |
|---|---|---|
| answer 401 | the token is missing, expired (15 minutes) or for another service | get a new one with `audience=ofe` |
| answer 403 | the client lacks the role `ofe:submit` | see [Roles](clients-and-tokens.md#roles) |
| answer 503 | the engine has not reached the token server's keys yet | see `gateway-jwks` in `off-deploy status` |
| `ORDER_INVALID` | the request is wrong; `violations` names each place | correct it |
| `ARTIFACT_NOT_FOUND` | the engine does not have the profile or a check it names | install the [check pack](check-packs.md) that has it, in the version the request names |
| `DOWNLOAD_BLOCKED` | the data is at a private address or not on HTTPS | offer it at a public HTTPS address |
| the job succeeded, but the report is not in the catalogue | publishing failed; the job's `publication` says why | see the component `ofc` of the engine; it tries again by itself |

If the example data of the quick start cannot be downloaded, its repository may be unreachable; try again later.

## Frequent errors

Every error says what to do. Here are those that need more than one line.

| Code | Why | What to do |
|---|---|---|
| `DOCKER_MISSING`, `DOCKER_UNREACHABLE` | Docker is not installed or not running, or your user may not use it | start Docker; add the user to the group `docker`, then log in again |
| `HOST_UNSUPPORTED` | not Linux on amd64, or Docker older than 25.0 | use another host or renew Docker |
| `FOLDER_NOT_FOUND` | `--dir` names no folder | go to the deployment folder |
| `PORT_IN_USE` | another program uses `HTTP_PORT` or `HTTPS_PORT` | find it with `sudo ss -ltnp`. Stop it, or in local mode set other ports in `.env` |
| `STACK_NAME_IN_USE` | another folder on this host has the same `STACK_NAME` | set another name before the first start |
| `NOT_READY` | a service did not start in 5 minutes; the message names it | see its log. On a slow host, `off-deploy up --timeout 15m` |
| `DATABASE_NOT_READY`, `MIGRATION_FAILED` | the database did not start or could not be changed; nothing else was started | see `off-deploy logs postgres`; often the disk is full |
| `DISK_FULL` | no space for the images or a restore | `docker image prune` removes images nothing uses |
| `ACCOUNTS_SECRETS_DIFFER` | `accounts.yaml` was edited or restored without its secrets | give the client a new secret with `off-deploy client secret <id>` |
| `SECRET_MISSING` | a secret is not there | run `off-deploy setup`, or `off-deploy secret set` if the message says so |
| `SECRET_OWNER_WRONG`, `SECRET_MODE_WRONG` | the folder was copied without its owners | run the command in the message |
| `ISSUER_KEY_MISSING` | the key of your reports is gone | restore `secrets/ofe-signing-key`; do not delete `ofe-issuer.yaml` |
| `ISSUER_CHANGED` | the public address changed | see [The issuer's address is permanent](go-live.md#the-issuers-address-is-permanent) |
| `RELEASE_CHANGED` | `.env` names another release than the stack ran with | run `off-deploy upgrade` |
| `INTERNAL` | a bug in `off-deploy` | report it, see [above](#in-an-incident) |

Errors of check packs, backups and upgrades are on their own pages: [Check packs](check-packs.md#errors), [Back up and restore](backup-and-restore.md#errors), [Upgrade and roll back](upgrade-and-rollback.md#errors).
