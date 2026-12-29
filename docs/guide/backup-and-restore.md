# Back up and restore

A backup holds everything the stack stores: reports, evidence, the catalogue, the trust policies and the files of the deployment folder. It is encrypted, and made every day while the stack runs.

## Turn backups on

1. **Choose a target** that survives the loss of the host. In `.env`, set `BACKUP_TARGET` to
   - a folder on another disk, e.g. `/mnt/backup/off`. It has to exist; `off-deploy` never creates it; or
   - an S3 store, e.g. `s3:https://s3.example.org/my-bucket/off`, with `BACKUP_S3_ACCESS_KEY_ID`.
2. **Set the password**, and for S3 the secret key:

   ```sh
   your-password-store get off/backup | off-deploy secret set backup-password
   your-password-store get off/backup-s3 | off-deploy secret set backup-s3-secret-key
   ```

3. **Keep a copy of the password outside the host.** Without it no backup can be read, by nobody.
4. Decide about [the secrets](#are-the-secrets-in-the-backup), then run `off-deploy up`.

The first backup starts at once. Later ones run at `BACKUP_TIME`. A failed one is tried again every hour. `off-deploy status` shows the last and the next backup; look at it from time to time, or [watch it](troubleshooting.md#watch-the-stack).

```sh
off-deploy backup
off-deploy backup list
```

The first command makes a backup now, e.g. before a risky change; the second lists them all. By default the last 7 daily, 4 weekly and 12 monthly backups are kept (`BACKUP_KEEP_DAILY`, `BACKUP_KEEP_WEEKLY`, `BACKUP_KEEP_MONTHLY`).

Not in a backup: queued and running jobs, the files of the check packs (`up` downloads them again), the backup's own password, and the bucket if the catalogue uses S3.

## Are the secrets in the backup?

`BACKUP_SECRETS` decides whether `secrets/` is in the backup. It is `off` at first.

| | `on` | `off` |
|---|---|---|
| After a loss of the host | everything comes back, clients keep their secrets | you put `secrets/ofe-signing-key` and `secrets/client-secrets` back by hand from your own copy |
| Whoever has the backup and its password | **can sign reports in your name** | can read the data only |
| You have to | guard the password like the signing key | keep a copy of `secrets/` yourself, in a safe place outside the host |

For `off`, copy the folder now, and again after `client add` or `client secret`:

```sh
umask 077
sudo tar -czf off-secrets.tar.gz secrets
```

Then move the file to its safe place. Never put it next to the backups.

## Restore into the same stack

**Everything stored since the backup is lost.**

```sh
off-deploy down
off-deploy backup list
off-deploy restore latest
```

The last command only says which backup it would restore. Instead of `latest` you can name an id from the list. If it is the right one:

```sh
off-deploy restore latest --yes
off-deploy up
```

If the restore is interrupted, run it again. Until it has finished, `up` and `backup` refuse with `RESTORE_INCOMPLETE`.

The restore replaces the data, never your files: a file in the folder that differs from the backup stays, and the backup's version is put next to it with the ending `.restored`. Compare them and delete the one you do not need.

## Restore onto a new host

You need the target of the backups, the backup password and the release that made the backup. The stack must no longer run on the old host.

1. Install Docker and the command `off-deploy` as in the [quick start](../../README.md#1-install-the-command).
2. Create the folder. If you have it in git, clone it. Otherwise make a folder with a file `.env` that has the lines `OFF_DEPLOY_IMAGE`, `STACK_NAME` (the same name as before), `BACKUP_TARGET` and, for S3, `BACKUP_S3_ACCESS_KEY_ID`.
3. In the folder, set `backup-password`, and for S3 `backup-s3-secret-key`, as [above](#turn-backups-on).
4. Restore the data:

   ```sh
   off-deploy restore latest --yes
   ```

5. Only if the backup has no secrets: put the engine's key back from your own copy, here unpacked in `/safe`.

   ```sh
   sudo install -m 0600 -o 10001 -g 10001 /safe/secrets/ofe-signing-key secrets/ofe-signing-key
   ```

   Put `secrets/client-secrets` back the same way, so that your clients keep their secrets. Without a copy of it, run `off-deploy setup` and then `off-deploy client secret <id>` for each client in `accounts.yaml` except `ofe`; until then the start is refused with `ACCOUNTS_SECRETS_DIFFER`.

6. Start the stack:

   ```sh
   off-deploy setup
   off-deploy up
   ```

7. In domain mode, let the four DNS records point at the new host.

**Try this once before you need it**, on another machine and with `BACKUP_SECRETS` as you use it. The names stay those of the old host, so try it while that machine is not reachable from outside.

## The backup password

The password of an existing set of backups cannot be changed. With another one, backups fail with "wrong password". For a new password, start at a new, empty target.

If you emptied the target on purpose, the service refuses to start anew there, because a disk that is not mounted looks the same. Run `off-deploy down`, remove the volume `<STACK_NAME>_backup-state` with `docker volume rm`, then run `off-deploy up`.

## Errors

| Code | What to do |
|---|---|
| `BACKUP_TARGET_MISSING` | the folder does not exist; mount the disk, then run `off-deploy up` |
| `BACKUP_TARGET_UNREACHABLE` | the message says why; check the network, the key and the password |
| `BACKUP_FAILED` | the message names the step. Earlier backups are fine |
| `BACKUP_RUNNING` | another backup runs; wait for it |
| `BACKUP_NOT_FOUND` | see `off-deploy backup list`; the name of the stack has to be the same |
| `BACKUP_NEWER_RELEASE` | let the folder name the release that made the backup, then restore |
| `BLOB_STORE_DIFFERS` | set `OFC_BLOB_STORE` as it was when the backup was made |
| `STACK_RUNNING` | run `off-deploy down` before a restore |
| `STACK_NOT_RUNNING` | run `off-deploy up` before a backup |
| `RESTORE_FAILED` | fix the cause in the message and run the restore again |
| `DISK_FULL` | nothing was changed; free the space the message names |
