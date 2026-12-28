# Compose bundle

The Compose files of the stack. The CLI copies them into a temporary folder of its container, passes the variables it derives from the deployment folder's `.env` and adds the folder's `compose.override.yml` last. Operators never edit these files; they change settings or write an override.

- `compose.yml`: the proxy (Caddy, its Caddyfile inline as a Compose config), PostgreSQL with the databases `ofc` and `ova`, the OFE (`ofe`) and its check runner (`runner`), `token-refresh` (the OFE's OFC token), the OFC, the OVA, the token server, and the one-shot steps of profile `steps` that `off-deploy up` runs before it starts the services (`ofc-blobs-init`, `ofe-init`, `ofc-migrate`, `ova-migrate`, and in local mode `ca-export` once the proxy runs).
- `compose.local.yml`: added in local mode: the services trust the proxy's internal root certificate (volume `caddy-ca`): the OFE for the OFC (`OFE_OFC_CA_FILE`), the OFC and the OVA for the OFE's issuer keys (`OFC_FETCH_CA_FILE`, `OVA_FETCH_CA_FILE`).
- `compose.s3.yml`: added with `OFC_BLOB_STORE=s3`: the OFC's S3 settings and the secret `s3-secret-key`.
- `compose.metrics.yml`: added with `METRICS=on`: metrics on port 9464 of the OFE, the OFC, the OVA and the token server on the internal network `<STACK_NAME>-metrics`.
- `compose.packs.yml`: added when a check pack is installed or its definitions are kept: a label with the revision of the packs, so that `ofe`, `runner` and `ova` are recreated together.
- `compose.plugins.yml`: added when an installed pack has a JAR: the plug-in directory and its exact allowlist for `ofe` and `runner`.
- `compose.artifacts.yml`: added when an installed pack has an artifacts archive: the artifact directories for `ofe` and `runner`.
- `compose.definitions.yml`: added when there are pack definitions: the definitions directory of the OVA.
- `compose.backup.yml`: added when `BACKUP_TARGET` is set: the service `backup` (daily backups with restic) and its volume `backup-state`.
- `compose.backup-folder.yml`: added when the target is a folder on the host: its mount.
- `compose.restore.yml`: added only for the steps of `off-deploy restore`: the data volumes and the folder writable for them.
- `compose.database.yml`: added only while `off-deploy upgrade` backs up a stopped stack: PostgreSQL from the image of the release the stack last ran with.

`scripts/check-bundle` renders them with every variable the CLI sets (check `compose-bundle`).
