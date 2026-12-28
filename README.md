# off-deploy

`off-deploy` runs the [Open Fitness Framework (OFF)](https://github.com/open-fitness-framework/off-specification) reference implementation as one stack on a single host with Docker Compose:

- the [OFF Engine](https://github.com/open-fitness-framework/off-engine) (OFE), which runs fitness checks and issues signed reports;
- the [OFF Catalogue](https://github.com/open-fitness-framework/off-catalogue) (OFC), which makes reports, profiles and definitions findable;
- the [OFF Evaluator](https://github.com/open-fitness-framework/off-evaluator) (OVA), which decides fitness from those reports.

It is meant to be simple enough for anyone to replicate: issuers running their own OFE, organisations that need a private catalogue, communities trying OFF out and developers testing against a full stack.

The stack comes with:

- **a minimal token tool:** it signs the short-lived tokens the services require for writes and job submission, without user management;
- **TLS:** automatic certificates for real domains, and a local mode for trying it out;
- **check packs:** one command installs a check pack, such as INSPIRE TN, into the OFE, the OFC and the OVA ([check packs](docs/check-packs.md), also for pack authors);
- **operations:** backups with restic, restore, upgrade and rollback commands.

A concrete deployment is not a fork. It is a small folder of its own that names an `off-deploy` release and holds its settings, its check-pack list and its secrets.

## Install

Needed: a `linux/amd64` host with the Docker Engine and its Compose plugin. The only file to install is the host wrapper `off-deploy`; everything else is in the image. The [releases](https://github.com/open-fitness-framework/off-deploy/releases) list what is available and which versions of the services each release has.

```sh
release=0.1.0
url=https://github.com/open-fitness-framework/off-deploy/releases/download/v$release
curl -fsSLO "$url/off-deploy" && curl -fsSLO "$url/SHA256SUMS"
sha256sum --check --ignore-missing SHA256SUMS
sudo install -m 0755 off-deploy /usr/local/bin/off-deploy
```

The image is built, tested and attested by this repository's release workflow. Check that with the [GitHub CLI](https://cli.github.com/) before you use it, in the same shell:

```sh
gh attestation verify "oci://ghcr.io/open-fitness-framework/off-deploy:$release" \
  --repo open-fitness-framework/off-deploy --signer-repo thorsten-reitz/factory-pipelines
```

Then create a deployment folder and start the stack in it:

```sh
off-deploy setup --image "ghcr.io/open-fitness-framework/off-deploy:$release" --dir my-stack
off-deploy up --dir my-stack
```

What changes between releases, and what to do by hand for an upgrade, is in the [changelog](CHANGELOG.md).

## License

[Apache License 2.0](LICENSE)
