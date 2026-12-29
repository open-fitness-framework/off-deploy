# PROJ-13: Quick Start and Operator Guide

**Status:** Planned
**Created:** 2026-12-28
**Revised:** 2026-12-29 (AC-1: the host needs no Compose plugin; the rehearsal image of the walks; dependencies merged)

## Dependencies
- PROJ-4 to PROJ-9 (Token server, deployment folder, stack, local mode, check packs): everything the quick start uses — merged
- PROJ-10 (Backup and restore): guide page 5 — merged
- PROJ-11 (Upgrade and rollback): guide page 6 — merged
- PROJ-12 (Quick start end to end in CI): the stand-ins and the example road networks in the stack test — merged
- `open-fitness-framework/off-checks-inspire-tn` 0.1.1: the check pack, and its public example road networks — released

## Prerequisites (human)
Needed before the release 0.1.0, not for building this feature. Both use a rehearsal image of the release (PROJ-19, AC-10) on a rented amd64 server with 8 GB RAM, if possible done by someone who does not know the project. The GHCR package `off-deploy-rehearsal` is public for this; in the README's commands only the release and the image name are replaced:
- [x] **Local mode:** following only the README on a fresh server, both decisions are reached within 30 minutes, measured from the first command and including all downloads, with the real check pack and the public example data. Done on 2026-12-29 in about 20 minutes, by the maintainer; the README alone was not enough, some steps needed help ([results](https://github.com/open-fitness-framework/off-deploy/issues/63#issuecomment-8190484863))
- [x] **Domain mode:** following guide page 1 with a real domain, the four host names have trusted certificates; from another machine a report verifies with the issuer's public keys, and only the ports 80 and 443 of the stack are reachable. Done on 2026-12-29 ([results](https://github.com/open-fitness-framework/off-deploy/issues/63#issuecomment-8190484863))
- [x] What was unclear or wrong is corrected in the text (#66), and the time and the result of both are noted in the issue of this feature (#63)

## User Stories
- As someone evaluating OFF I want to get from an empty server to a first fitness decision by copying commands, so that I can judge OFF in half an hour
- As an operator I want one page per task, so that I find what I need without reading everything
- As an operator going live I want to know what cannot be changed later, so that I choose the right addresses at the start
- As an operator in trouble I want a message to lead me to the right page for my release
- As a maintainer I want CI to notice when the documentation no longer matches the product, so that I do not have to check it by hand

## Out of Scope
- A demo command, or any other new command
- A documentation website
- Running the commands of the guide pages in CI; only those of the quick start are run
- Changing the OFE's signing key by hand; the guide says that this comes with PROJ-15
- The quick start on Docker Desktop, macOS or Windows
- Documentation for authors of check packs beyond what `docs/check-packs.md` has today
- The services' own API documentation; the guide links to it
- Translations

## Acceptance Criteria

**Quick start (README)**
- [ ] AC-1: Given a Linux amd64 server with Docker Engine 25.0 or later and curl, then the README lists these requirements, says that the host needs no Compose plugin, and has the commands from installing the host wrapper to the OVA's decisions for the two example road networks `valid` and `dangling-node`, in local mode, without editing a file. The steps are the PRD's: set up, install the check pack, add a client and get a token from the client-credentials endpoint, submit a job, see the report in the OFC, ask the OVA.
- [ ] AC-2: Given the commands as they stand in the README, when the stack test runs them in their order on its running stack, from installing the check pack to the decisions, then every command exits 0, and the last ones show `FIT` for `valid` and `NOT_FIT` for `dangling-node`. The test replaces only the release, the ports, the source of the check pack and the address of the example data. It does not run the commands before that (installing the host wrapper, `setup`, `up`); AC-12 checks their names and options.
- [ ] AC-3: Given the request files the quick start uses, then they are in the repository under `examples/quick-start`, the README downloads them from the tag of its release, and the stack test sends exactly these files, apart from the addresses it has to replace.
- [ ] AC-4: Given a step of the quick start, then the README says below its commands what the operator should see, and links the guide page that helps when it looks different.
- [ ] AC-5: Given the quick start's commands, then no client secret and no token appears in a command line, in the shell's history or in the output; they are passed in files that only the operator can read.
- [ ] AC-6: Given the end of the quick start, then it shows how to stop the stack, how to remove it with all its data, and where to go on (guide page 1); after the commands for removing, which the stack test runs as its last step on this stack, no container, volume or network of the stack is left.
- [ ] AC-7: Given the README, then it names the release in one place, which the script that prepares a release sets (PROJ-19, AC-5), and it no longer says that the project is not implemented.

**Operator guide (`docs/guide`)**
- [ ] AC-8: Given `docs/guide`, then it has an index and one page for each of these tasks, and each page answers the points listed:

| Page | Task | Answers at least |
|---|---|---|
| 1 | Go live on your own domain | host size and disk space; the four DNS records; ports and firewall; what happens while DNS is not ready; from a local trial to domain mode; why the issuer's address is permanent, and when `ofe-issuer.yaml` may be deleted |
| 2 | Settings and the deployment folder in git | every setting; what is committed and what never is; every file in `secrets/` with its purpose and what its loss means; `compose.override.yml`; S3 storage; which services read a changed secret after which command |
| 3 | Clients and tokens | roles; a client for a CI pipeline; a new client secret; removing a client; rotating the token keys, planned and in an emergency; that the OFE's signing key cannot be changed yet (PROJ-15) |
| 4 | Check packs | install, list, remove; allowed owners; what is checked; what a restart means for running jobs |
| 5 | Back up and restore | choosing a target; the copy of the backup password outside the host; including `secrets/` or not; restoring into the same stack and onto a new host |
| 6 | Upgrade and roll back | both commands; the release line in git; what a rollback loses |
| 7 | Watch and troubleshoot | `status` and its health components; logs; the metrics profile; disk space for large files; that a restart loses queued and running jobs; the most frequent errors with their fix; what to do in an incident |
| 8 | Decide with your own trust policy | what open trust means; when a policy of one's own is better; publishing one and evaluating with it |
| 9 | Data protection | what each service stores about people; what must not be in evidence, because it is public; how long backups keep it; the operator's role as controller and the EU considerations |
| 10 | Beyond the bundle | another identity provider instead of the token server; publishing to the public OFF catalogue |

- [ ] AC-9: Given page 10, then its first paragraph says that these setups are possible but not tested by this project.
- [ ] AC-10: Given `docs/check-packs.md`, then it keeps the part for pack authors and links page 4 for operators; no instruction stands in both.
- [ ] AC-11: Given the messages of the CLI and the comments in generated files that refer to the operator guide, then each names the address of the matching page for the installed release (tag `v<version>`; for a snapshot the branch `main`).

**Keeping the documentation correct**
- [ ] AC-12: Given the README, `docs/guide` and `docs/check-packs.md`, when the checks run, then a check fails and names the file and the line for every `off-deploy` command, option, setting, error code or file in `secrets/` that the release does not have, and for every link to a file or heading of this repository that does not exist.
- [ ] AC-13: Given a command or a setting of the release that no page of the guide mentions, when the checks run, then the same check fails and names it.
- [ ] AC-14: Given a pull request that changes only the README, a guide page or a request file, then these checks and the stack test run, although other changes to documentation skip them.

## Edge Cases
- EC-1: The operator's curl does not resolve `*.localhost` to the own host → the quick start's commands work anyway, or the requirement names the curl version that does.
- EC-2: Ports 80 or 443 are in use on the server → the quick start names the message `PORT_IN_USE` and the settings that change the ports.
- EC-3: A job has not ended when the operator asks for it → the quick start's command waits for the end, for at most 2 minutes, and then says how to look further.
- EC-4: The quick start is interrupted and started again → repeated commands do no harm, or the README says what to skip.
- EC-5: The public example data or the check pack is gone or has changed → the job or the installation fails with the service's message; the addresses contain the pack's exact version, so later releases of the pack change nothing.
- EC-6: A later feature adds a setting or a command → its pull request has to add it to the guide, otherwise the check of AC-13 fails.
- EC-7: A setting or code is mentioned as an example of something wrong (e.g. `OFC_HOSTNAME`) → the check has a way to mark it in the text, visible in the page's source.

## Load and limits
- **Expected load:** not relevant for the text. In CI, the quick start's commands run on the stack that the stack test has already started and take about 1 minute (estimated); no additional stack is started.
- **Limits:** the first decision within 30 minutes on a fresh server, measured by hand (see Prerequisites); CI measures the same steps without reading and typing (PROJ-12, AC-7).

## Technical Constraints
- The guide is Markdown in this repository, readable on GitHub without a build step.
- The language follows `docs/design-system.md`: English, short sentences, one task per section, the words of `off-design`.
- `README.md`, `docs/guide` and `docs/check-packs.md` are the exceptions to the rule that no test reads `docs/`; in `.factory/setup.json` they count as code. The rule in `docs/stack.md` and `CLAUDE.md` is changed with this spec.

## Open Questions
- [ ] _none_

## Product Decisions
- **The quick start uses the real API with curl and ready-made request files** (2026-12-28): operators need the same calls for their own pipelines, and it needs no new code.
  - Rejected: a demo command, because it hides the API and would have to keep working through every upgrade; both, because it adds up the costs.
- **CI runs the quick start's commands and checks the names in the guide** (2026-12-28): the quick start decides whether someone looks at OFF again.
  - They run on the stack test's running stack (cost-driver review): `setup` and `up` are tested elsewhere, and the walk by hand before 0.1.0 covers them as the README shows them.
  - Rejected: running them from an empty folder, because it needs one more start of the stack in every CI run; checking names only, because it does not notice a missing step or a refused request; checking by hand only, because it happens rarely; running the guide's commands too, because every page would need a scenario of its own.
- **The guide is one Markdown page per task in the repository** (2026-12-28): each release has the guide that matches it, and it costs nothing to run.
  - Rejected: one long page, because it is hard to use in an incident and links to headings break; a website, because it needs a build, hosting and versions, and would suit the whole framework better than one project.
- **The guide waits for PROJ-11** (2026-12-28): the first release has `upgrade` and `rollback`, and its guide is complete.
  - Rejected: releasing 0.1.0 without them, because operators would have to edit the release line by hand for their first upgrade.
- **Ten pages, one of them for setups that are not tested** (2026-12-28): it answers what the other specs, the PRD and the briefing leave to the guide.
  - Rejected: leaving out the untested setups, because the PRD promises them; only the essentials, because operators are responsible for the personal data in their stack.
- **The OFE's signing key is not changed by hand** (2026-12-28): PROJ-7 wanted the guide to show `ofe keys rotate`, but the issuer record now refuses a replaced key, so the way by hand would mean editing a protected file.
- **A walk by hand in local and in domain mode before 0.1.0** (2026-12-28): CI can prove neither the public download nor real certificates.
  - Rejected: local mode only, because DNS and certificates would first be tried by an operator; nothing by hand.

## Accepted cost drivers
- AC-2 "CI runs the quick start's commands" (notable, after the change to the running stack): kept, because a missing step or a refused request shows only when the commands are run (2026-12-28).
- AC-8 "ten pages" (notable): kept, because every page answers something another document promises (2026-12-28).
- AC-12/AC-13 "a check of all names, in both directions" (notable): kept, because it makes every later feature update the guide (2026-12-28).
