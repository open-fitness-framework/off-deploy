# PROJ-13: The guide names everything the release has, and nothing else

**Status:** in force
**Date:** 2026-12-29
**Source:** [features/PROJ-13-quick-start-and-operator-guide/design.md](../../features/PROJ-13-quick-start-and-operator-guide/design.md), Decision Log

## Context
Documentation goes stale unnoticed. The spec asks for a check in both directions (AC-12, AC-13): no name the release does not have, and no command or setting without a place in the guide.

## Decision
- Every command an operator can run and every setting is on a page of `docs/guide`. A feature that adds one adds it there in the same pull request.
- `README.md`, `docs/guide` and `docs/check-packs.md` name only commands, options, settings, error codes, files in `secrets/` and links into this repository that exist.
- The test `DocumentationTest` checks both. It takes the names from the code: the picocli commands, the registry of settings and secrets, and error codes from the source, so a code has to stand as a literal where the error is made.
- Names that belong to something else, or are examples of wrong ones, are listed in a comment on the page: `<!-- not-off-deploy: NAME, NAME -->`. One that is not needed fails the check.
- These files count as code in CI (`docs.except` in `.factory/setup.json`).

## Alternatives considered
- A list of names kept by hand: a second source that goes stale itself.
- A register of error codes in the CLI: it would change every place that reports an error, only for the documentation.

## Consequences
- A changed sentence in the guide runs the whole CI, the stack test included.
- An error code that is put together at run time would be unknown to the check.

## Check
- `./mvnw -B -pl off-deploy-cli -am test -Dtest=DocumentationTest -Dsurefire.failIfNoSpecifiedTests=false` passes.
- `git grep -n '"docs/guide/\*\*"' -- .factory/setup.json` finds the exception.
