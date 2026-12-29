# Go live on your own domain

In domain mode the stack answers at public names under your domain, with certificates every browser trusts.

## What you need

- **Host:** Linux on amd64 with Docker Engine 25.0 or later. The host needs no Compose plugin.
- **Size:** at least 8 GB of memory, 4 CPUs and 40 GB of free disk where Docker keeps its data. Better 16 GB of memory. A check of a 5 GB file needs about 12 GB of free disk while it runs. `setup` and `check` warn below the minimum (`HOST_MEMORY_LOW`, `HOST_CPUS_LOW`, `HOST_DISK_LOW`).
- **Kernel:** `kernel.yama.ptrace_scope` 1 or higher, so that one process cannot inspect another. Most distributions have it; otherwise `check` warns with `PTRACE_SCOPE_LOW` and shows the command.
- **A domain** where you can add DNS records.

Rootless Docker does not work, because the secrets need the owner the services run as (`OWNER_NOT_SETTABLE`).

## Create the DNS records

Add four records that point at the host, here for the domain `off.example.org`:

| Name | Service |
|---|---|
| `ofe.off.example.org` | engine |
| `ofc.off.example.org` | catalogue |
| `ova.off.example.org` | evaluator |
| `auth.off.example.org` | token server |

<!-- not-off-deploy: AAAA, FIT, NOT_FIT -->

Use `A` records with the IPv4 address. Add `AAAA` records only if the host answers on that IPv6 address. For other names, set `OFE_HOST`, `OFC_HOST`, `OVA_HOST` or `AUTH_HOST` before the first start.

Check on the host that it finds all four names itself, because the services and your test below use them there:

```sh
for name in ofe ofc ova auth; do
  echo "$name: $(getent ahostsv4 "$name.off.example.org" | head -n 1)"
done
```

You should see the host's address after each name. If one is missing although the record exists, the host may remember an earlier "not found", for up to an hour or so. Wait, or clear it with `resolvectl flush-caches` where the host uses `systemd-resolved`, as Ubuntu does.

## Open the ports

| Direction | Port | What for |
|---|---|---|
| in | 80 (TCP) | certificates, and the redirect to HTTPS |
| in | 443 (TCP) | everything else |
| out | 443 (TCP) | images, certificates, check packs, data to be checked, keys of other issuers |

Keep 80 open: certificates are renewed over it. The stack publishes no other port. Docker opens published ports past host firewalls such as `ufw`, so filter in front of the host if you have to.

## Create the folder and start

Install the command `off-deploy` as in the [quick start](../../README.md#1-install-the-command). Then:

```sh
off-deploy setup --image ghcr.io/open-fitness-framework/off-deploy:X.Y.Z --domain off.example.org --dir off-production
cd off-production
```

Before the first start, set in `.env`:

- `OPERATOR_NAME`, `LEGAL_NOTICE_URL` and `PRIVACY_URL`, and if you like `OPERATOR_URL`: the catalogue shows them in its page footer. While one of the first three is empty, `check` warns with `OPERATOR_DETAILS_MISSING`;
- `CONTACT_EMAIL`: shown there too, and the certificate authority writes to it;
- `STACK_ORG`, the organisation that owns what your clients store: never change it later;
- the [backup](backup-and-restore.md).

```sh
off-deploy check
off-deploy up
off-deploy status
```

Then [install your check packs](check-packs.md), [add your clients](clients-and-tokens.md) and [put the folder into git](settings.md#put-the-folder-into-git).

## Try it with a test job

This sends the two jobs of the quick start to your stack, over its public names. Everyone who reads the catalogue sees the two reports, and they stay there. If you do not want that, try it first with a stack under another domain that you remove afterwards, e.g. `off-test.example.org`.

Install the check pack as in [step 4 of the quick start](../../README.md#4-install-the-check-pack). Then, in the deployment folder, with your release and your domain:

```sh
release=X.Y.Z
domain=off.example.org
umask 077
mkdir -p ../quick-start
examples=https://raw.githubusercontent.com/open-fitness-framework/off-deploy/v$release/examples/quick-start
for request in job-valid job-dangling-node decision-valid decision-dangling-node; do
  curl -fsSL -o "../quick-start/$request.json" "$examples/$request.json"
done
printf '%s\n' silent show-error fail-with-body > ../quick-start/curl.conf
off-deploy client add quick-start --roles ofe:submit,ova:evaluate > ../quick-start/client.txt ||
  off-deploy client secret quick-start > ../quick-start/client.txt
sed -n '$s/^/client_secret=/p' ../quick-start/client.txt > ../quick-start/client-secret
for service in ofe ova; do
  curl -K ../quick-start/curl.conf -d grant_type=client_credentials -d client_id=quick-start \
    -d "audience=$service" -d @../quick-start/client-secret "https://auth.$domain/token" |
    sed -n 's/.*"access_token":"\([^"]*\)".*/Authorization: Bearer \1/p' > "../quick-start/$service.token"
done
for network in valid dangling-node; do
  curl -K ../quick-start/curl.conf -H @../quick-start/ofe.token -H 'Content-Type: application/json' \
    -d "@../quick-start/job-$network.json" -o "../quick-start/$network.job" "https://ofe.$domain/v1/jobs" &&
    echo "$network: submitted"
done
```

You should see `submitted` twice. Wait for the reports with the command of [step 8](../../README.md#8-wait-for-the-reports); it works here unchanged. Then ask for the decisions:

```sh
for network in valid dangling-node; do
  curl -K ../quick-start/curl.conf -H @../quick-start/ova.token -H 'Content-Type: application/json' \
    -d "@../quick-start/decision-$network.json" -o "../quick-start/$network.decision" \
    "https://ova.$domain/v1/evaluations:build"
  echo "$network: $(grep -Eo '"result":"[A-Z_]+"' "../quick-start/$network.decision")"
done
```

You should see `FIT` for `valid` and `NOT_FIT` for `dangling-node`. Afterwards remove the client and the files:

```sh
off-deploy client remove quick-start --yes
rm -r ../quick-start
```

## While DNS is not ready

The stack starts anyway, and `off-deploy status` works, because it asks the services inside the stack. Without records there are no certificates, so browsers and clients get a TLS error. Parts that reach another service by its public name are down too: `jwks-published` of the token server, `gateway-jwks` and `ofc` of the engine.

Nothing has to be restarted. The proxy tries again by itself, with growing pauses. See what it says with:

```sh
off-deploy logs proxy --tail 50
```

If it stays that way, check that all four names point at this host and that port 80 is open from outside. After many failed attempts the certificate authority may refuse new ones for some hours.

## From a local trial to your domain

**Best: start a new folder** as above and [remove the trial](../../README.md#remove-the-stack). Stop the trial first (`off-deploy down`), because both use the ports 80 and 443. Reports from local mode are for trying out only: their issuer is a `localhost` address that nobody else can reach.

To keep the folder instead, with its clients and check packs:

1. Run `off-deploy down`.
2. In `.env`, set `MODE=domain`, `DOMAIN` and the ports 80 and 443. `STACK_ORG` stays as it is.
3. Delete `ofe-issuer.yaml`. Read the next section first.
4. Run `off-deploy check`, then `off-deploy up`. It moves the old signing key aside and creates one for the new address.

`check` warns with `PUBLIC_URL_CHANGED`, because links the catalogue handed out before keep the old address.

## The issuer's address is permanent

The engine signs every report as an issuer. The issuer is the engine's public address, such as `https://ofe.off.example.org/`, and readers fetch the keys to verify a report from there. If the address changes, nobody can verify the earlier reports any more. So choose the name with care, and keep the domain as long as the reports matter.

The first `off-deploy up` writes the issuer and its key to `ofe-issuer.yaml`. From then on `check` and `up` refuse another address (`ISSUER_CHANGED`) or another key (`ISSUER_KEY_CHANGED`, `ISSUER_KEY_MISSING`). The address comes from `MODE`, `DOMAIN`, `OFE_HOST` and `HTTPS_PORT`; change these settings back if you see the error.

**Delete `ofe-issuer.yaml` only if no report was issued under this issuer, or none that anybody needs**, e.g. after a local trial. Never delete it because a key is missing: restore the key from your [backup](backup-and-restore.md) instead.
