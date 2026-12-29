# Upgrade and roll back

A release of `off-deploy` brings the versions of all services that belong together. Your folder names the release; nothing changes until you upgrade.

## Before an upgrade

- Read the notes of the [release](https://github.com/open-fitness-framework/off-deploy/releases), above all "Manual steps". The [changelog](../../CHANGELOG.md) has them too.
- Have [backups](backup-and-restore.md) turned on. The upgrade makes one, and only with it is there a way back.
- Choose a quiet time: queued and running jobs are lost, and the stack does not answer for a few minutes.

`off-deploy version` shows the release of the folder.

## Upgrade

```sh
off-deploy upgrade X.Y.Z
```

The new release first checks the folder and downloads everything; if something is wrong, nothing changes. Then it makes a backup, migrates the data, restarts the services and waits until they are ready. You should see `The stack is ready.`

You may skip releases, but only go up within a major version; all versions `0.x` count as one. For another major version (`MAJOR_VERSION_DIFFERS`), follow its release notes.

Without a backup target the command stops with `BACKUP_OFF`. With `--no-backup` it goes on, and there is no way back. `--timeout 10m` waits longer for the services.

## The release line and git

The release is the line `OFF_DEPLOY_IMAGE` in `.env`, with a tag and a digest. The upgrade changes it; commit the file afterwards.

It also works the other way round. If the line was changed in git, pull it on the host and run:

```sh
off-deploy upgrade
```

Until then `up` and the `pack` commands refuse with `RELEASE_CHANGED`, so that a new release never starts without a backup.

## If an upgrade fails

- **Before the backup:** the previous release still runs. Fix what the message names and try again.
- **After it** (`UPGRADE_FAILED`): the message names the step or the service. See `off-deploy logs <service>`. Fix the cause and run `off-deploy upgrade` again, which continues with the same backup, or roll back.

## Roll back

```sh
off-deploy rollback
```

This only says to which release and to which backup it would go. **A rollback loses everything stored since that backup**: reports, catalogue entries, trust policies. Clients you added since then stay in `accounts.yaml`. With the catalogue in S3, newer files stay in the bucket, without an entry in the catalogue. To do it:

```sh
off-deploy rollback --yes
```

Commit `.env` afterwards. If the rollback is interrupted, run it again; until then the other commands refuse with `ROLLBACK_INCOMPLETE`.

You can go back one upgrade, as long as its backup exists: 30 days, or until the next upgrade has succeeded. Otherwise you see `ROLLBACK_NOT_POSSIBLE`. Do not write an older release into `.env` instead: data that was migrated is never converted back (`RELEASE_OLDER`).

## Errors

| Code | What to do |
|---|---|
| `VERSION_INVALID` | write an exact version, e.g. `1.2.3` |
| `RELEASE_NOT_FOUND` | look at the list of releases |
| `REGISTRY_UNREACHABLE` | check the network; nothing was changed |
| `STACK_NEVER_RAN` | run `off-deploy up`; there is nothing to upgrade yet |
| `RELEASE_MISMATCH` | run commands only through the installed command `off-deploy`, not with an image of your choice |
| `RELEASE_UNKNOWN` | the folder has no release line; run the command in the deployment folder |

## The command on the host

The command `off-deploy` is a small script that starts the release of the folder. It rarely changes. The release notes say when to renew it; each release can print its own:

```sh
off-deploy wrapper > off-deploy.new
sudo install -m 0755 off-deploy.new /usr/local/bin/off-deploy
```
