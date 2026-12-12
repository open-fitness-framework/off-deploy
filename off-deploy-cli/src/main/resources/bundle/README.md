# Compose bundle

The Compose files of the stack. The CLI copies them into a temporary folder of its container, passes the variables it derives from the deployment folder's `.env` and adds the folder's `compose.override.yml` last. Operators never edit these files; they change settings or write an override.

- `compose.yml`: the proxy (Caddy, its Caddyfile inline as a Compose config), PostgreSQL with the databases `ofc` and `ova`, the OFC, the OVA, the token server, and the one-shot steps of profile `steps` that `off-deploy up` runs before it starts the services (`ofc-blobs-init`, `ofc-migrate`, `ova-migrate`) and after it (`ca-export`, local mode).
- `compose.s3.yml`: added with `OFC_BLOB_STORE=s3`: the OFC's S3 settings and the secret `s3-secret-key`.
- `compose.metrics.yml`: added with `METRICS=on`: metrics on port 9464 of the OFC, the OVA and the token server on the internal network `<STACK_NAME>-metrics`.

`scripts/check-bundle` renders them with every variable the CLI sets (check `compose-bundle`).
