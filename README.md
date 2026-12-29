# off-deploy

`off-deploy` runs the [Open Fitness Framework (OFF)](https://github.com/open-fitness-framework/off-specification) reference implementation as one stack on a single host with Docker:

- the [OFF Engine](https://github.com/open-fitness-framework/off-engine) (OFE), which runs fitness checks and issues signed reports;
- the [OFF Catalogue](https://github.com/open-fitness-framework/off-catalogue) (OFC), which makes reports, profiles and definitions findable;
- the [OFF Evaluator](https://github.com/open-fitness-framework/off-evaluator) (OVA), which decides fitness from those reports.

It is for issuers who run their own OFE, organisations that need a private catalogue, communities that try OFF out, and developers who test against a full stack.

The stack comes with a small token server for machine clients, TLS certificates, check packs that one command installs, encrypted backups, and commands to upgrade and roll back. A deployment is not a fork: it is a small folder of its own that names an `off-deploy` release and holds its settings, its check packs and its secrets.

- **Try it out:** the quick start below goes from an empty server to two fitness decisions.
- **Run it:** the [operator guide](docs/guide/README.md) has one page per task.
- **Write checks:** [check packs](docs/check-packs.md) for pack authors.

## Quick start

You start a stack in local mode, let it check two small road networks, and ask whether each is fit for road routing. One is; in the other, a road ends at a node that does not exist. Copy the commands of each step; no file needs editing. Most of the time goes into downloads.

### What you need

All commands run on the Linux host itself. If it is a server, log in there first, e.g. with `ssh`; they do not work in a terminal on Windows or macOS. You need:

- a Linux server or PC with an amd64 (x86-64) processor, best with 8 GB of memory, 4 CPUs and 40 GB of free disk;
- [Docker Engine](https://docs.docker.com/engine/install/) 25.0 or later, and a user who may use it. On a current Ubuntu, `sudo apt install docker.io` is enough. If you do not work as `root`, run `sudo usermod -aG docker "$USER"` and log in again; members of the group `docker` have the rights of `root`. The host needs no Compose plugin: `off-deploy` brings its own;
- `curl` 7.76 or later, and `sudo`;
- outgoing HTTPS to GitHub and its container registry.

Check it:

```sh
uname -sm
docker version --format '{{.Server.Version}}'
curl --version | head -n 1
```

You should see `Linux x86_64` and the two versions.

Use one `bash` or `sh` shell for all steps. If you go on in a new one, change to the folder `~/off-trial/my-stack`, run `umask 077` and set `release` again as in step 1.

### 1. Install the command

The only file to install is the command `off-deploy`, a small script; everything else is in the image it starts. The quick start gets a folder of its own, `off-trial`.

```sh
mkdir -p ~/off-trial && cd ~/off-trial
release=0.1.0
url=https://github.com/open-fitness-framework/off-deploy/releases/download/v$release
curl -fsSLO "$url/off-deploy" && curl -fsSLO "$url/SHA256SUMS" &&
  sha256sum --check --ignore-missing SHA256SUMS &&
  sudo install -m 0755 off-deploy /usr/local/bin/off-deploy
```

You should see `off-deploy: OK`. After an error nothing is installed. If the file is not found, look at the [releases](https://github.com/open-fitness-framework/off-deploy/releases) for one that exists. More: [Upgrade and roll back](docs/guide/upgrade-and-rollback.md).

The image is built, tested and attested by this repository's release workflow. You can check that with the [GitHub CLI](https://cli.github.com/); the quick start does not need it:

```sh
gh attestation verify "oci://ghcr.io/open-fitness-framework/off-deploy:$release" \
  --repo open-fitness-framework/off-deploy --signer-repo thorsten-reitz/factory-pipelines
```

### 2. Create the deployment folder

```sh
off-deploy setup --image "ghcr.io/open-fitness-framework/off-deploy:$release" --dir my-stack
cd my-stack
```

You should see one `created` line per file, among them `.env` with every setting. Warnings about the size of the host do not stop you. For an error, see [Settings and the deployment folder](docs/guide/settings.md).

### 3. Start the stack

```sh
off-deploy up
```

The first start downloads about ten images. You should see `The stack is ready.` and the addresses of the services.

If it says `PORT_IN_USE`, another program uses port 80 or 443. Set `HTTP_PORT` and `HTTPS_PORT` in `.env` to free ports, e.g. 8080 and 8443, and run `off-deploy up` again; the steps below find the port themselves. Change them before the first successful start, because the port is part of the engine's identity. Anything else: [Watch and troubleshoot](docs/guide/troubleshooting.md).

### 4. Install the check pack

```sh
off-deploy pack install off-checks-inspire-tn@0.1.1
```

The pack has checks for road networks in the INSPIRE format and a profile that says which of them road routing needs. `off-deploy` first verifies who built it, then restarts the services that use it. You should see that the pack is installed. More: [Check packs](docs/guide/check-packs.md).

### 5. Get the requests

The requests are ready-made. They go into a folder next to `my-stack` that only you can read, together with what the next steps write.

```sh
umask 077
mkdir -p ../quick-start
examples=https://raw.githubusercontent.com/open-fitness-framework/off-deploy/v$release/examples/quick-start
for request in job-valid job-dangling-node decision-valid decision-dangling-node; do
  curl -fsSL -o "../quick-start/$request.json" "$examples/$request.json"
done
off-deploy ca > ../quick-start/ca.pem
port=$(sed -n 's/^HTTPS_PORT=//p' .env)
printf '%s\n' silent show-error fail-with-body 'noproxy = "*"' 'cacert = "../quick-start/ca.pem"' \
  "connect-to = \"::127.0.0.1:$port\"" > ../quick-start/curl.conf
ls ../quick-start
```

You should see the four requests, `ca.pem` and `curl.conf`. In local mode the stack signs its own certificates; `ca.pem` lets `curl` trust them. `curl.conf` also sends every request to the stack on this host, so the names `*.localhost` need not resolve. More: [Settings and the deployment folder](docs/guide/settings.md#local-mode).

### 6. Add a client and get tokens

A client with a secret gets short-lived tokens, as your own programs will. The secret and the tokens go only into files.

```sh
off-deploy client add quick-start --roles ofe:submit,ova:evaluate > ../quick-start/client.txt ||
  off-deploy client secret quick-start > ../quick-start/client.txt
sed -n '$s/^/client_secret=/p' ../quick-start/client.txt > ../quick-start/client-secret
for service in ofe ova; do
  curl -K ../quick-start/curl.conf -d grant_type=client_credentials -d client_id=quick-start \
    -d "audience=$service" -d @../quick-start/client-secret https://auth.localhost/token |
    sed -n 's/.*"access_token":"\([^"]*\)".*/Authorization: Bearer \1/p' > "../quick-start/$service.token"
done
wc -c ../quick-start/*.token
```

You should see the size of the two token files, some hundred bytes each. With 0 there is no token: the message of `curl` above says why, and the next steps cannot work. If you repeat the step, `CLIENT_ID_EXISTS` is no problem: the client gets a new secret. The tokens are valid for 15 minutes; repeat the step when a later one answers `401`. More: [Clients and tokens](docs/guide/clients-and-tokens.md).

### 7. Submit the two jobs

```sh
for network in valid dangling-node; do
  curl -K ../quick-start/curl.conf -H @../quick-start/ofe.token -H 'Content-Type: application/json' \
    -d "@../quick-start/job-$network.json" -o "../quick-start/$network.job" https://ofe.localhost/v1/jobs &&
    echo "$network: submitted"
done
```

You should see `submitted` twice. The engine downloads the road networks from the check pack's repository and checks them. After an error, the file `../quick-start/valid.job` has the engine's answer. More: [Watch and troubleshoot](docs/guide/troubleshooting.md#a-job-fails).

### 8. Wait for the reports

```sh
end=$(($(date +%s) + 120))
for network in valid dangling-node; do
  job=../quick-start/$network.job
  url=$(sed -n 's/.*"self":"\([^"]*\)".*/\1/p' "$job")
  while [ -n "$url" ]; do
    curl -K ../quick-start/curl.conf -H @../quick-start/ofe.token -o "$job" "$url"
    grep -Eq '"status":"(published|failed|cancelled)"' "$job" && break
    [ "$(date +%s)" -lt "$end" ] || break
    sleep 2
  done
  if grep -q '"status":"published"' "$job"; then
    echo "$network: report published"
  else
    echo "$network: no report yet; look further (off-deploy logs ofe). The job:"
    cat "$job"
    echo
  fi
done
```

You should see `report published` twice, after a few seconds. The command waits for at most two minutes. If a report is missing, it shows the job with the engine's message; you can run the step again. More: [Watch and troubleshoot](docs/guide/troubleshooting.md#a-job-fails).

### 9. See a report in the catalogue

```sh
curl -K ../quick-start/curl.conf \
  'https://ofc.localhost/v1/reports?assetId=https://example.org/quick-start/valid'
echo
```

You should see a JSON document that lists the report under `items`, with its issuer and, under `statements`, what was checked. The results are in the report itself, a signed document at the address in `href`. Reading the catalogue needs no token. To browse it at `https://ofc.localhost/` on this machine, see [local mode](docs/guide/settings.md#local-mode).

### 10. Ask for the decisions

<!-- not-off-deploy: NOT_FIT, FAIL -->

The question to the evaluator: is this road network fit for road routing, judging by the reports in the catalogue?

```sh
for network in valid dangling-node; do
  curl -K ../quick-start/curl.conf -H @../quick-start/ova.token -H 'Content-Type: application/json' \
    -d "@../quick-start/decision-$network.json" -o "../quick-start/$network.decision" \
    https://ova.localhost/v1/evaluations:build
  echo "$network: $(grep -Eo '"result":"[A-Z_]+"' "../quick-start/$network.decision")"
done
```

You should see:

```text
valid: "result":"FIT"
dangling-node: "result":"NOT_FIT"
```

The files `../quick-start/valid.decision` and `../quick-start/dangling-node.decision` have the whole answers: in the second one, the requirement `references` has the outcome `FAIL`. The request trusts every issuer in this catalogue; what that means and how to decide by your own rules is in [Decide with your own trust policy](docs/guide/trust-policy.md).

### Stop the stack

```sh
off-deploy down
```

This stops the services and keeps all data; `off-deploy up` starts them again. More: [Watch and troubleshoot](docs/guide/troubleshooting.md).

### Remove the stack

This deletes the stopped stack for good: its data, its keys, its folder and the files of the quick start.

```sh
docker volume rm $(docker volume ls -q --filter "label=com.docker.compose.project=$(sed -n 's/^STACK_NAME=//p' .env)") &&
  cd .. && sudo rm -rf my-stack quick-start
```

You should see the names of the removed volumes. It needs `sudo`, because the secrets belong to the services' user. The images, the command `off-deploy` and the folder `off-trial` with the two downloads stay. If Docker says that a volume is in use, stop the stack first. More: [Settings and the deployment folder](docs/guide/settings.md).

### Where to go on

[Go live on your own domain](docs/guide/go-live.md) leads from here to a stack that others can reach. The [operator guide](docs/guide/README.md) lists all pages. What changes between releases is in the [changelog](CHANGELOG.md).

## License

[Apache License 2.0](LICENSE)
