# PROJ-7: The account `ofe` belongs to the stack and is not the operator's to change

**Status:** in force
**Date:** 2026-12-12
**Source:** [features/PROJ-7-ofe-in-the-stack/design.md](../../features/PROJ-7-ofe-in-the-stack/design.md), Decision Log

## Context
The OFE publishes its reports, evidence and artifact set to the OFC with an `ofc:publish` token. The stack's `token-refresh` service gets that token from the token server with the client-credentials grant, so it needs an account and a client secret of its own (spec AC-12, AC-13, AC-17). An ordinary account made with `client add` could be removed, rotated or given other roles by mistake, and the OFE's publications would stop or run under another identity.

## Decision
- The id `ofe` is reserved (`ReservedAccount`). `setup` adds the account `ofe` with the role `ofc:publish` and no `org` (so the token server uses `STACK_ORG`), generates `secrets/ofe-client-secret` (mode `0600`, owner `10001:10001`) and writes its hash to `secrets/client-secrets`, in a new and in an existing folder; a deleted secret is generated again and its hash replaced.
- `client add|secret|remove ofe` exit 2 with `CLIENT_RESERVED` and change nothing.
- `check` and `setup` exit 2 with `ACCOUNT_RESERVED` when `accounts.yaml` has the account `ofe` with other roles, another org or `removed: true` (also an operator's account made before PROJ-7: rename it); `check` reports a missing account as `RESERVED_ACCOUNT_MISSING`.
- Only `token-refresh` mounts `secrets/ofe-client-secret`; the OFE itself sees only the short-lived token.

## Alternatives considered
- An ordinary account created by the operator: one more manual step, and nothing keeps it intact.
- Let the token server sign the OFE's tokens directly from its keys: the signing keys would have to be mounted into another service.

## Consequences
- Later features that need an identity of the stack itself (e.g. publishing check-pack definitions) reserve their id the same way: added by `setup`, refused by the `client` commands, checked by `check`.
- `client list` shows the account `ofe`.

## Check
- `git grep -n 'CLIENT_RESERVED' -- off-deploy-cli/src/main` finds it only in `ClientFolderCommand`, and `ClientAddCommand`, `ClientSecretCommand` and `ClientRemoveCommand` call `refuseReserved` first.
- `git grep -n 'ofe-client-secret' -- off-deploy-cli/src/main/resources/bundle` finds it only under the service `token-refresh` and the top-level `secrets`.
