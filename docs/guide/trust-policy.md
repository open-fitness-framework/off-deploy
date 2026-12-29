# Decide with your own trust policy

The evaluator decides from reports. Whose reports count is up to you: that is a trust policy.

## What open trust means

The quick start asks with `"trust": "open"`. The evaluator then trusts **every issuer whose reports are in the catalogue it searches**, for every check of the profile. It does verify the signatures, but it does not ask who the issuers are.

That is fine when you control who publishes to the catalogue: in this stack, only your engine and the clients with the role `ofc:publish`. Use a policy of your own when

- others may publish to the catalogue, or you read a public one;
- some issuers should count only for some checks;
- a decision has consequences and you must be able to say, later, whom you trusted and why. A policy is a fixed document: the decision names it by its digest.

## Publish a policy

You need a client that may publish policies, and `jq`:

```sh
umask 077
off-deploy client add policy-admin --roles ova:policy-admin,ova:evaluate > client.txt
```

Get a token with `audience=ova` for it, as in [Clients and tokens](clients-and-tokens.md#add-a-client-for-a-ci-pipeline), and write the line `Authorization: Bearer <token>` into a file `ova.token`. In local mode, add `-K ../quick-start/curl.conf` to every `curl` below and use the address `https://ova.localhost`.

**1. Write down whom you trust for what.** This trusts one issuer, your own engine, for every check the evaluator supports. Remove the definitions you do not want.

```sh
ova=https://ova.example.org
curl -sS --fail-with-body "$ova/v1/definitions/supported" |
  jq '{id: "https://example.org/policies/roads", version: "1", trustedIssuers: [
        {issuer: "https://ofe.example.org/", keys: {from: "jwks"},
         allowedDefinitions: [.definitions[] | {id, digest}]}]}' > draft.json
```

`issuer` has to be exactly the issuer in the reports, with the slash at the end and, in local mode, with the port if it is not 443. Add one entry per issuer.

**2. Let the evaluator fill in the keys.** It fetches each issuer's public keys and returns the finished policy. Check that they are the right ones: from now on, only they count.

```sh
curl -sS --fail-with-body -H @ova.token -H 'Content-Type: application/json' \
  -d @draft.json "$ova/v1/policies/drafts" | jq .policy > policy.json
```

**3. Publish it:**

```sh
curl -sS --fail-with-body -H @ova.token -H 'Content-Type: application/json' \
  --data-binary @policy.json "$ova/v1/policies" | tee published.json
```

The answer has the `digest` of the policy. A published version never changes. For a change, publish a new `version`, e.g. when an issuer has a new key.

## Evaluate with it

Take a request like `decision-valid.json` of the [quick start](../../README.md#10-ask-for-the-decisions) and replace `trust` by the policy:

```sh
jq --slurpfile policy published.json \
  'del(.trust) + {trustPolicy: ($policy[0] | {id, digest})}' decision-valid.json > decision.json
curl -sS --fail-with-body -H @ova.token -H 'Content-Type: application/json' \
  -d @decision.json "$ova/v1/evaluations:build" | jq .decision
```

`result` is `FIT`, `NOT_FIT` or says that it cannot be decided, e.g. because no trusted issuer has a report for a requirement. Keep the whole answer: the evaluator does not store decisions, and with the answer anyone can repeat it.

<!-- not-off-deploy: FIT, NOT_FIT -->

A policy belongs to the organisation of the client that published it (`STACK_ORG`, or the client's `--org`); other organisations neither see nor use it. The evaluator's [API description](https://github.com/open-fitness-framework/off-evaluator) has everything else a policy can say, such as the greatest age of a report.
