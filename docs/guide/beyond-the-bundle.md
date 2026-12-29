# Beyond the bundle

**The setups on this page are possible, but this project does not test them.** They use documented settings of the services through your own [Compose override](settings.md#your-own-compose-override). Try them on a separate stack, and check them again after every upgrade.

<!-- not-off-deploy: OFE_GATEWAY_ISSUER, OFE_GATEWAY_AUDIENCE, OFE_GATEWAY_JWKS_URL, OFE_GATEWAY_ROLE_CLAIM, OVA_GATEWAY_ISSUER, OVA_GATEWAY_AUDIENCE, OVA_GATEWAY_JWKS_URL, OVA_GATEWAY_ROLE_CLAIM, OVA_GATEWAY_ORG_CLAIM, OFE_OFC_BASE_URL, OFE_OFC_TOKEN_FILE, OFE_EVIDENCE_BASE_URL -->

## Another identity provider

Instead of the stack's token server, your own identity provider can issue the tokens for the engine and the evaluator, e.g. so that people sign in. Leave the catalogue with the token server: the engine and `off-deploy pack install` publish to it with the stack's own tokens.

The provider's tokens have to be JWTs that

- are signed with ES256 or RS256 by a key it publishes as a JWKS at an HTTPS address, with the key's `kid` in the header;
- have `iss`, `aud`, `exp` and `sub`. `sub` must stay the same for a user, because jobs belong to it;
- have the roles in a claim, as a list: `ofe:submit` for the engine, `ova:evaluate` and `ova:policy-admin` for the evaluator;
- have the organisation in a claim, for the evaluator.

In `compose.override.yml`:

```yaml
services:
  ofe:
    environment:
      OFE_GATEWAY_ISSUER: https://login.example.org/
      OFE_GATEWAY_AUDIENCE: https://ofe.example.org/
      OFE_GATEWAY_JWKS_URL: https://login.example.org/jwks.json
      OFE_GATEWAY_ROLE_CLAIM: roles
  ova:
    environment:
      OVA_GATEWAY_ISSUER: https://login.example.org/
      OVA_GATEWAY_AUDIENCE: https://ova.example.org/
      OVA_GATEWAY_JWKS_URL: https://login.example.org/jwks.json
      OVA_GATEWAY_ROLE_CLAIM: roles
      OVA_GATEWAY_ORG_CLAIM: org
```

Issuer and audience have to match the tokens character by character. After `off-deploy up`, `off-deploy status` shows `gateway-jwks` as up for both services if the keys can be fetched. Clients of `off-deploy client` then no longer work for these two services. The names in `sub` are now people: read [Data protection](data-protection.md) again.

## Publish to another catalogue

The engine can publish its reports to another catalogue, e.g. the public OFF catalogue, instead of the stack's own. Think first: **what is published there is public, and only its operator can delete it.**

You need

- domain mode: the other catalogue fetches your engine's public keys at its address, and readers do too;
- an account at the other catalogue. Ask its operator for a token with the role `ofc:publish` and how to renew it;
- a program of yours that renews the token in a file. The engine reads the file before every publication. It has to belong to user 10001, with mode `0600`.

In `compose.override.yml`, with the token in the folder `/srv/off/catalogue-token` on the host:

```yaml
services:
  ofe:
    environment:
      OFE_OFC_BASE_URL: https://catalogue.example.org/
      OFE_OFC_TOKEN_FILE: /run/catalogue-token/token
      OFE_EVIDENCE_BASE_URL: https://catalogue.example.org/artifacts/sha256/
    volumes:
      - /srv/off/catalogue-token:/run/catalogue-token:ro
```

Mount the folder, not the file, so that the engine sees a renewed file. Never put the token itself into the override.

After `off-deploy up`, the component `ofc` of the engine in `off-deploy status` shows whether the other catalogue accepts the token. New reports then go only there. The stack's evaluator still searches the stack's own catalogue, so it does not find them; ask an evaluator that searches the other one. Reports issued before stay where they are.
