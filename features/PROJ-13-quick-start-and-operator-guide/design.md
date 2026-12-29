# Design: PROJ-13 Quick Start and Operator Guide

**Spec:** [spec.md](spec.md)

**Architecture impact:** Building blocks: new "Documentation" (`README.md`, `docs/guide`, `examples/quick-start`), CLI names guide pages; Interfaces: the addresses of the guide pages, the quick start's request files; Cross-cutting: testing (a check compares the documentation with the CLI, the stack test runs the README's commands). Records: new `docs/decisions/PROJ-13-the-guide-names-everything-the-release-has.md`, `docs/decisions/PROJ-13-the-stack-test-runs-the-readme.md`

## A) Components
```
README.md
+-- Requirements, install and verify the wrapper
+-- Quick start: set up, start, pack, client and tokens, job, report, decision
+-- Stop, remove, where to go on
examples/quick-start          two job requests, two decision requests
docs/guide
+-- Index
+-- Ten task pages            go live, settings, clients, check packs, backup, upgrade,
                              troubleshooting, trust policy, data protection, beyond the bundle
docs/check-packs.md           pack authors only
CLI
+-- Guide addresses           one place that knows the pages and the installed release
Checks
+-- Documentation check       names and links in both directions, part of "verify"
+-- Stack test                runs the README's commands on its running stack
```

## B) Data Model
- **Request files:** two jobs and two decisions, each fixed to the check pack 0.1.1 by version and digests. They hold no personal data.
- **Files of the quick start on the operator's machine:** a folder next to the deployment folder with the curl settings, the client secret, the tokens and the answers. Only the operator can read it. It is outside the deployment folder, so it never gets into git or a backup.
- **Nothing new at run time.**

## C) Technical Decisions
- **After `setup` the operator works inside the deployment folder** (AC-1): no command has to repeat the folder's name.
- **One curl settings file sends every request to the stack on this host** (AC-1, EC-1, EC-2): it names the local certificate and the port from the folder's settings. So the names need not resolve, and changed ports need no edit. It needs curl 7.76 or later, which the requirements say.
- **Secrets and tokens go through files** (AC-5): written with rights for the operator only and passed to curl by file name.
- **The wait for the jobs ends after two minutes** (EC-3) and then names the command for the log. It waits until the reports are published, because the decision needs them in the OFC.
- **Repeating is allowed** (EC-4): an existing client gets a new secret; a second report for the same data leaves the decision unchanged.
- **Removing uses Docker's own commands for the volumes** (AC-6): `down` keeps the data on purpose, and new commands are out of scope.
- **The stack test takes the commands out of the README** (AC-2, AC-3, AC-6): in their order, with only the replacements the spec allows. This is the stack of the backup test, which already goes from an empty folder to a decision; no other stack is started.
- **The test reads what the shell executed** (AC-5): the trace of the commands and their output must hold neither the secret nor a token.
- **The documentation check knows the release from the code** (AC-12, AC-13): commands and options from the command line's own definition, settings and secrets from their register, error codes from the source.
- **Foreign names are marked in a comment on the page** (EC-7): it lists the exact names, e.g. a code of one of the services. A mark nothing needs fails too.
- **The CLI has one place for guide addresses** (AC-11): a release points to its own tag, everything else to `main`. A test makes sure that every page it names exists.

## D) Dependencies
- No new packages. The check uses the command line library the CLI already has.

## E) Backend Needed?
No. Text, request files, four changed messages or comments, and tests.

## F) Operations
- **New dependencies → health check:** none
- **New state → `state`:** none
- **New secrets (names only):** none
- **Feature flag:** none
- **Changed limits:** none
- **Pipeline configuration:** `.factory/setup.json` gets `docs.except` for the README, the guide and `docs/check-packs.md`, so a change of only these runs all checks (AC-14). No workflow changes.

## G) Cost drivers
- **AC-2:** the README's commands have to run unattended as well as read well · listed in the spec
- **AC-8:** most of the work is text that has to agree with nine features and three services · listed in the spec
- **AC-12/AC-13:** a check of its own, with tests for the check · listed in the spec
- **AC-14:** a change of one sentence runs the stack test · **not listed**, cheaper variant: run only the documentation check for guide pages and the stack test only for the README and the request files

## H) Consequences
At the load from the spec:
- **Memory:** unchanged
- **Response time:** unchanged. CI: about 1 minute more in the stack test (estimated; two jobs instead of none)
- **Storage growth:** unchanged
- **Running cost:** none

## I) Shared code
**off-core `0.3.0`** (read from: installed package)
- **Reused:** nothing; it has nothing for documentation or shell commands
- **Candidate to move:** none

## Decision Log
- **Decision:** the documentation check is a test in the CLI module | **Simpler alternative:** a script that searches the text for names from a list | **Why not enough:** a list would be a second source next to the code and would go stale unnoticed (2026-12-29) → record docs/decisions/PROJ-13-the-guide-names-everything-the-release-has.md
- **Decision:** the stack test extracts the README's code blocks | **Simpler alternative:** a script in the repository that the README copies | **Why not enough:** the two could differ, and AC-2 asks for the commands as they stand in the README (2026-12-29) → record docs/decisions/PROJ-13-the-stack-test-runs-the-readme.md
- **Decision:** marks for foreign names are one comment per page | **Simpler alternative:** a central list of exceptions | **Why not enough:** EC-7 wants the mark visible in the page's source (2026-12-29)
- **Decision:** a curl settings file | **Simpler alternative:** options in every command | **Why not enough:** certificate, port and address in each of about ten calls hide what the call does (2026-12-29)
- **Decision:** error codes are read from the source text | **Simpler alternative:** a register of codes in the CLI | **Why not enough:** it would change every place that reports a finding, for documentation only (2026-12-29)
- **Decision:** the backup test's stack runs the README | **Simpler alternative:** the first stack test's stack | **Why not enough:** that one has no check pack from an attested release and shares its folder with other tests (2026-12-29)
- **Decision:** the CLI writes `accounts.yaml` into the existing file | **Simpler alternative:** keep the rename and restart the token server | **Why not enough:** a change has to apply without a restart (PROJ-4, AC-8) (2026-12-29) → record docs/decisions/PROJ-13-accounts-are-written-into-the-existing-file.md

## Implementation

Built as planned: the README with ten steps from the installation to the decisions, then stop, remove and where to go on; four request files in `examples/quick-start`; the index and ten pages in `docs/guide`; the author part in `docs/check-packs.md`; guide addresses in the CLI's output; the documentation check; the README's commands as steps of the stack test.

What the build added or decided on the way:
- **The token server's default header no longer mentions the guide.** The token server's built-in header for `accounts.yaml` has no address, because the token module does not know the release. The CLI writes that file with its own header, which has the address.
- **Marks for names that are not off-deploy's.** A page lists them in a comment (`not-off-deploy: NAME`). A mark nobody needs fails the check, so the list cannot hide a later mistake.
- **curl 7.76 or later.** The quick start uses `--fail-with-body`, so an error shows the service's answer. Some older distributions that Docker Engine 25 supports, such as Ubuntu 20.04 and Debian 11, ship an older curl; the README therefore lists the version as a requirement.
- **One deadline for both reports.** Each job's state is fetched at least once, also when the first job used up the time, so the output never shows an outdated state.
- **`docs/stack.md`** has the rule for the documentation check, so later features add their settings and commands to the guide in the same pull request.
- **CI:** `.factory/setup.json` lists the README, the guide and `docs/check-packs.md` as code (AC-14). `examples/` counts as code already. No workflow changed.
- **A fix in the product.** The stack test's first run of the README showed that a client added to a running stack got `401`: the token server's container kept the old `accounts.yaml`. The CLI now writes into the existing file, and page 3 says when an edit by hand needs a restart of the token server.
