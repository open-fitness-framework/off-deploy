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

**Status:** not yet implemented. See the [briefing](docs/briefing.md) for the planned scope.

## License

[Apache License 2.0](LICENSE)
