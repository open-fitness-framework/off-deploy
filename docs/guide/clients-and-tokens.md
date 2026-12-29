# Clients and tokens

Programs use the stack as clients. A client has an id and a secret, and exchanges them for a token that is valid for 15 minutes. There are no user accounts.

Reading the catalogue needs no token.

## Roles

| Role | Allows | Service |
|---|---|---|
| `ofe:submit` | submit jobs and read their reports | engine |
| `ofc:publish` | publish reports, profiles, definitions and evidence | catalogue |
| `ova:evaluate` | ask for decisions | evaluator |
| `ova:policy-admin` | publish and retire trust policies | evaluator |

Give each program a client of its own with only the roles it needs. The engine has its own client, `ofe`, which `off-deploy` manages; the commands refuse to change it (`CLIENT_RESERVED`).

## Add a client for a CI pipeline

```sh
umask 077
off-deploy client add ci-roads --roles ofe:submit,ova:evaluate > client.txt
```

The last line of `client.txt` is the client secret. It is shown only this once: put it into the secret store of your CI and delete the file. Commit `accounts.yaml`, which has the client's id and roles, never its secret.

Options: `--org` for a client of another organisation than `STACK_ORG`, which then sees only its own trust policies; `--label` for a public name of a client with `ofc:publish`. The catalogue shows the label to everyone. For scripts, `--json` prints one JSON document.

In the pipeline, write the secret into a file `client-secret` with the one line `client_secret=<the secret>`. Then it is on no command line:

```sh
curl -sS --fail-with-body -d grant_type=client_credentials -d client_id=ci-roads \
  -d audience=ofe -d @client-secret https://auth.example.org/token
```

The answer has the token in `access_token`. `audience` is the service the token is for: `ofe`, `ofc` or `ova`; get one token for each. Send the token as `Authorization: Bearer <token>`.

The steps from a job to a decision are those of the quick start, from [submitting a job](../../README.md#7-submit-the-two-jobs) on.

## See and change clients

```sh
off-deploy client list
off-deploy client secret ci-roads
off-deploy client remove ci-roads --yes
```

- **A new secret** replaces the old one at once. Tokens the client already has stay valid until they expire, at most 15 minutes.
- **A removed client** gets no new token. Its id stays in `accounts.yaml` and can never be used again (`CLIENT_ID_RETIRED`), because the services keep ids for good. Its reports and other entries stay.
- **Other roles:** edit the client's `roles` in `accounts.yaml` and run `off-deploy check`. The token server reads the file by itself if your editor writes into it, as `nano` does. If the file was replaced, as `git pull` and some editors do, restart the token server: `docker restart my-stack-token-server-1`, with your `STACK_NAME` in place of `my-stack`.

If a secret leaked, give the client a new one. Then see what it did: `off-deploy logs token-server` names the client of every token.

## A token by hand

To try the API yourself, sign a token without a secret, for an existing client:

```sh
umask 077
off-deploy token mint --account ci-roads --audience ofe --lifetime PT2H > ofe.token
```

It is valid for one hour, or for the `--lifetime` you give, at most 24 hours. It cannot be taken back, except by the emergency rotation below.

## Rotate the token keys

The token server signs tokens with the keys in `secrets/token-keys`. Your reports are signed by another key and are not affected.

**Planned**, e.g. once a year:

```sh
off-deploy token rotate --yes
```

The new key is published at once and signs 10 minutes later. Nothing stops working. The old key stays published for the tokens it signed; the next rotation more than a day later removes it.

**Emergency**, if the key leaked:

```sh
off-deploy token rotate --emergency --yes
```

One new key signs at once and all others are gone. Tokens signed before stop working as soon as the services have fetched the new keys, within minutes; clients have to get new ones. Run `off-deploy down` and `off-deploy up` if it has to be immediate. If the whole folder `secrets/` leaked, give every client a new secret too.

## The key that signs reports

The engine's signing key, `secrets/ofe-signing-key`, **cannot be changed yet**. A command for it is planned (PROJ-15). `off-deploy` refuses another key, because it would leave the earlier reports unverifiable. Do not replace the file by hand.

If this key leaked, others can sign reports in your name:

1. Stop the engine's stack: `off-deploy down`.
2. Tell those who rely on your reports, so that they take your issuer out of their trust policies.
3. Start again under a new issuer: a new folder with another `OFE_HOST`, see [Go live](go-live.md).

## What runs inside the stack

Two more commands exist for the stack itself. You do not need to run them: `off-deploy token serve` is the token server, and `off-deploy token refresh` keeps the engine's own token for the catalogue fresh.
