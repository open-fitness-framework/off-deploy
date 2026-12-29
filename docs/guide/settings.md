# Settings and the deployment folder

A deployment is a folder. `off-deploy setup` creates it; everything you may change is in it.

| File | What it is | In git |
|---|---|---|
| `.env` | all settings, with a comment for each | yes |
| `accounts.yaml` | the clients; no secrets | yes |
| `packs.yaml` | the installed check packs | yes |
| `ofe-issuer.yaml` | the engine's issuer, written by the first start | yes |
| `compose.override.yml` | your own additions, if any | yes |
| `.gitignore` | keeps `secrets/` and `packs/` out of git | yes |
| `secrets/` | keys, passwords, tokens | **never** |
| `packs/` | downloaded files of the check packs, rebuilt by `up` | never |

## Change a setting

Edit `.env`, then:

```sh
off-deploy check
off-deploy up
```

`check` names every wrong value and how to fix it, and changes nothing. `up` restarts only the services the change concerns; if that is the engine, queued and running jobs are lost. `off-deploy config` prints the configuration that results, without secrets.

`setup` adds settings that are missing and never changes one. A setting this release does not know is an error (`SETTING_UNKNOWN`), so typing errors do not go unnoticed. A setting that was renamed or removed since your folder was made is a warning with what to do (`SETTING_RENAMED`, `SETTING_REMOVED`).

## All settings

### Release and identity

| Setting | Default | Meaning |
|---|---|---|
| `OFF_DEPLOY_IMAGE` | from `setup --image` | the release, with tag and digest. Change it only through an [upgrade](upgrade-and-rollback.md) |
| `STACK_NAME` | the folder's name | name of the stack on this host; containers and volumes carry it. A new name means a new, empty stack |
| `STACK_ORG` | the domain, or `local` | organisation of clients that name none. Never change it once clients use the stack |

### Addresses

| Setting | Default | Meaning |
|---|---|---|
| `MODE` | `local` | `local` for trying out on one machine, `domain` for public names |
| `DOMAIN` | empty | the domain in domain mode |
| `OFE_HOST`, `OFC_HOST`, `OVA_HOST`, `AUTH_HOST` | `ofe.`, `ofc.`, `ova.` and `auth.` under the domain | other names in domain mode |
| `HTTP_PORT` | 80 | port for HTTP; domain mode needs 80 |
| `HTTPS_PORT` | 443 | port for HTTPS; domain mode needs 443 |

`MODE`, `DOMAIN`, `OFE_HOST` and `HTTPS_PORT` make up the issuer of your reports: [the issuer's address is permanent](go-live.md#the-issuers-address-is-permanent).

### Operator details

Shown in the footer of the catalogue's pages; an empty one is left out.

| Setting | Meaning |
|---|---|
| `OPERATOR_NAME` | who operates the stack |
| `OPERATOR_URL` | your web site |
| `LEGAL_NOTICE_URL` | your legal notice |
| `PRIVACY_URL` | your privacy statement |
| `CONTACT_EMAIL` | a public address; the certificate authority uses it too |

### Storage of the catalogue

| Setting | Default | Meaning |
|---|---|---|
| `OFC_BLOB_STORE` | `file` | `file` for a volume on the host, `s3` for a bucket |
| `S3_ENDPOINT` | empty | address of the store; empty for AWS |
| `S3_REGION` | `us-east-1` | region |
| `S3_BUCKET` | empty | bucket |
| `S3_ACCESS_KEY_ID` | empty | access key id; its secret is `secrets/s3-secret-key` |
| `S3_PATH_STYLE` | `false` | `true` for most stores other than AWS |

### Memory and CPUs

| Setting | Default | Service |
|---|---|---|
| `PROXY_MEMORY` | `128M` | proxy |
| `OFC_MEMORY` | `512M` | catalogue |
| `OVA_MEMORY` | `1G` | evaluator |
| `POSTGRES_MEMORY` | `1G` | database |
| `TOKEN_SERVER_MEMORY` | `256M` | token server |
| `OFE_MEMORY` | `1G` | engine |
| `RUNNER_MEMORY` | `2.5G` | runs the checks; more with [several check packs](check-packs.md#memory) |
| `RUNNER_CPUS` | `2` | CPUs of the runner; it runs that many checks at once |

### Metrics and check packs

| Setting | Default | Meaning |
|---|---|---|
| `METRICS` | `off` | `on` offers [metrics](troubleshooting.md#metrics) inside the host |
| `PACK_OWNERS` | `open-fitness-framework` | GitHub owners whose [check packs](check-packs.md#allowed-owners) may be installed, separated by commas |

### Backup

How to use them is in [Back up and restore](backup-and-restore.md).

| Setting | Default | Meaning |
|---|---|---|
| `BACKUP_TARGET` | empty | a folder on another disk or an S3 address; empty for no backups |
| `BACKUP_TIME` | `03:00` | time of the daily backup, in UTC |
| `BACKUP_KEEP_DAILY`, `BACKUP_KEEP_WEEKLY`, `BACKUP_KEEP_MONTHLY` | 7, 4, 12 | how many backups are kept |
| `BACKUP_SECRETS` | `off` | `on` puts `secrets/` into the backup |
| `BACKUP_MEMORY` | `512M` | memory of the backup service |
| `BACKUP_S3_ACCESS_KEY_ID` | empty | access key id of an S3 target |

## Local mode

Local mode is for trying out on one machine. The stack answers at `https://ofe.localhost/`, `https://ofc.localhost/`, `https://ova.localhost/` and `https://auth.localhost/`, with `HTTPS_PORT` in the address if it is not 443. Reports are signed for a `localhost` address that nobody else can reach.

The stack signs its certificates itself. To trust them, get its root certificate:

```sh
off-deploy ca > ca.pem
```

- **curl:** `curl --cacert ca.pem https://ofc.localhost/readyz`. If curl does not find the host, add `--connect-to ::127.0.0.1:443`, with your `HTTPS_PORT` for 443.
- **Browser:** import `ca.pem` as an authority for web sites, then open `https://ofc.localhost/`. Remove it when you remove the stack: whoever has the stack's data can issue certificates your browser trusts.

The engine downloads data only from public HTTPS addresses, in local mode too. It refuses files of the host and private addresses.

<!-- not-off-deploy: OFE_DOWNLOAD_ALLOWLIST, OFC_LOG_LEVEL, OFC_HOSTNAME, --connect-to -->

## Put the folder into git

Git is the history of your deployment and the backup of its settings. In the folder:

```sh
git init
git add .
git status
git commit -m "Deployment folder of our stack"
```

`git status` must not list `secrets/`; the `.gitignore` that `setup` writes keeps it out. Commit after every command that changes a file: `client add`, `client remove`, `pack install`, `pack remove`, `upgrade`, `rollback`, and the first `up`. Use a private repository, because the files show your clients.

To bring a change from git to the host, pull it there, then run `off-deploy check` and `off-deploy up`. If the change is a new release in `OFF_DEPLOY_IMAGE`, run `off-deploy upgrade` instead.

**If `accounts.yaml` changed, also restart the token server:** `docker restart my-stack-token-server-1`, with your `STACK_NAME` in place of `my-stack`. `git pull` replaces the file, and the running token server keeps the old one; `off-deploy up` does not change that. Until the restart, a client you removed or gave fewer roles still gets tokens as before.

If a secret ever got into git, removing the file does not help: replace the secret.

## The files in secrets

`setup` generates them once and never overwrites one. They belong to user 10001, mode `0600`; `check` tells you if one does not (`SECRET_OWNER_WRONG`, `SECRET_MODE_WRONG`).

| File | What for | If you lose it |
|---|---|---|
| `secrets/ofe-signing-key` | signs the reports | **every earlier report becomes unverifiable.** `up` refuses to go on without it. Keep a copy |
| `secrets/token-keys` | signs the tokens | a new key is made; clients fetch new tokens |
| `secrets/client-secrets` | hashes of the client secrets | every client needs a new secret |
| `secrets/postgres-password` | administrator of the database | the database keeps the old one; keep a copy |
| `secrets/ofc-db-password`, `secrets/ova-db-password` | the services' access to the database | the services no longer reach their data; keep a copy |
| `secrets/ofe-health-token`, `secrets/ofc-health-token`, `secrets/ova-health-token`, `secrets/token-server-health-token` | let `status` read the services' health | nothing; can be made again |
| `secrets/ofe-client-secret` | the engine's own client, for publishing | nothing; can be made again |
| `secrets/s3-secret-key` | access to the catalogue's bucket; you provide it | set it again |
| `secrets/backup-password` | encrypts the backups; you provide it | **no backup can be read any more.** Keep a copy outside the host |
| `secrets/backup-s3-secret-key` | access to the backup's bucket; you provide it | set it again |
| `secrets/.release.json` | which release ran last, and the backup of the last upgrade | `rollback` is no longer possible |

You may also see `secrets/ofe-signing-key.replaced-<time>`, an old key moved aside when the address changed before the first report, `secrets/.lock`, which keeps two commands apart, and `secrets/.restore-incomplete` during a restore. Leave them alone.

To make a lost file of the kind "can be made again": run `off-deploy setup`, `off-deploy down` and `off-deploy up`.

### Secrets you provide

`secret set` reads the value from another command or a file, never from the command line, where others could see it:

```sh
your-password-store get off/s3 | off-deploy secret set s3-secret-key
```

It takes `s3-secret-key`, `backup-password` and `backup-s3-secret-key`.

### Which service reads a changed secret when

| Changed | Read by | After |
|---|---|---|
| `secrets/client-secrets`, `secrets/token-keys` and `accounts.yaml`, by the `client` and `token` commands | token server | at once |
| `s3-secret-key` | catalogue | `off-deploy up` |
| `backup-s3-secret-key` | backup service | `off-deploy down`, then `off-deploy up` |
| `backup-password` | backup service | [not possible](backup-and-restore.md#the-backup-password) for existing backups |
| a file made again by `setup` | the services that use it | `off-deploy down`, then `off-deploy up` |

## Your own Compose override

What no setting covers goes into `compose.override.yml` in the folder. `off-deploy` applies it last. An example: more detailed logs of the catalogue, and longer log files of the proxy.

```yaml
services:
  ofc:
    environment:
      OFC_LOG_LEVEL: DEBUG
  proxy:
    logging:
      options:
        max-size: 50m
```

The settings of each service are in its own repository: [engine](https://github.com/open-fitness-framework/off-engine/blob/main/docs/operations.md), [catalogue](https://github.com/open-fitness-framework/off-catalogue/blob/main/docs/operations.md), [evaluator](https://github.com/open-fitness-framework/off-evaluator/blob/main/docs/operations.md). Their names do not belong into `.env`: `OFC_HOSTNAME` there, for example, is an error. Look at the result with `off-deploy config` before you run `off-deploy up`.

You are on your own with an override: a later release may change what it builds on. Three things to avoid:

- publishing ports of the services; everything goes through the proxy;
- secrets as environment variables; use files;
- `OFE_DOWNLOAD_ALLOWLIST`, unless you mean it: everyone who may submit jobs then reaches those private addresses.

## Use an S3 store for the catalogue

By default the catalogue keeps its files in a volume. To keep them in a bucket, decide **before the first start**; existing files are not moved.

1. Create the bucket with versioning and object lock in governance mode, and an access key that may read and write it. Compliance mode would make a deletion required by law impossible.
2. In `.env`, set `OFC_BLOB_STORE=s3`, `S3_BUCKET`, `S3_REGION`, `S3_ACCESS_KEY_ID`, and for stores other than AWS `S3_ENDPOINT` and usually `S3_PATH_STYLE=true`.
3. Set the secret key as shown above, then run `off-deploy check` and `off-deploy up`.

`off-deploy` does not back the bucket up; that is up to you and your provider.
