# Project Map

This project runs through the **Software Factory**. off-deploy runs the OFF reference implementation (OFE, OFC, OVA) as one Docker Compose stack on one host. It delivers one image with the Compose bundle, an operator CLI and a minimal token server; operators run stacks from deployment folders of their own that name a release. Nothing is deployed from this repo.

## Workflow
1. `/init`: once at the start (done). Briefing → vision (`docs/PRD.md`), stack (`docs/stack.md`), CLI, settings and API guide (`docs/design-system.md`), operations (`docs/operations.md`), feature map (`features/INDEX.md`), architecture (`docs/architecture.md`), skeleton.
2. `/write-spec PROJ-X`: write the spec for a feature in an interview → `features/PROJ-X-name/spec.md`. The spec is the contract.
3. `/to-factory PROJ-X`: hand over to the factory. The factory builds, tests and opens a pull request.
4. Review and merge the pull request.

## Where things are
- `docs/briefing.md`: starting point and scope
- `docs/PRD.md`: vision, goals, constraints and the decisions from `/init`
- `docs/stack.md`: technical decisions and conventions (binding for the factory)
- `docs/design-system.md`: no visual design; CLI, settings-file and token API conventions
- `docs/operations.md`: what this project delivers, the state, secrets and health components an operator's deployment needs
- `docs/architecture.md`: building blocks, data, interfaces (maintained with `/document-architecture`)
- `features/`: feature map and per feature `spec.md` (you), `design.md` + `qa-report.md` (factory)
- `.factory/setup.json`: how to install and check; `.factory/Dockerfile`: adds the JDK to the factory job image
- The services' own requirements: `docs/operations.md` of off-engine, off-catalogue and off-evaluator; shared library: https://github.com/open-fitness-framework/off-core

## Rules
- Spec first, then implementation. No feature without `spec.md`.
- `./mvnw -B spotless:check` and `./mvnw -B verify` must be green (enforcer, Error Prone + NullAway, tests, coverage).
- Deployments are folders, not forks: anything an operator changes is a setting, `accounts.yaml`, the pack list or a Compose override; commands never write into the release.
- The services are configured only through their documented settings; a missing setting becomes an issue in the service's repo.
- The token contract is fixed; the token server issues exactly the claims the services check.
- Secrets are files, generated once, never overwritten, never in environment variables, logs or output. No test reads `docs/` or `features/`, except `docs/guide` and `docs/check-packs.md` (PROJ-13).
- Commits: `type(PROJ-X): description`, in English.
