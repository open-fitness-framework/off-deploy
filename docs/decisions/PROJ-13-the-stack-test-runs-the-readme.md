# PROJ-13: The stack test runs the README's own commands

**Status:** in force
**Date:** 2026-12-29
**Source:** [features/PROJ-13-quick-start-and-operator-guide/design.md](../../features/PROJ-13-quick-start-and-operator-guide/design.md), Decision Log

## Context
The quick start decides whether someone looks at OFF again. The spec asks that CI runs its commands as they stand in the README (AC-2) and that the request files are those the stack test sends (AC-3).

## Decision
- The commands have one source: the `sh` blocks under the headings of the README's quick start. `ReadmeCommands` reads them and `BackupIT` runs them on its stack.
- The test replaces only the release, the ports, the source of the check pack and the address of the example data and the requests.
- A step that no test runs is listed in `ReadmeCommands.NOT_RUN`; a new heading with commands fails `ReadmeCommandsTest` until it is run or listed.
- The commands show no secret and no token; the test looks for them in what the shell executed and printed.

## Alternatives considered
- A script in the repository from which the README copies: the two could differ.

## Consequences
- Whoever changes a heading of the quick start changes `ReadmeCommands` too.
- The commands have to work in `bash` that stops at the first error, and when typed into a shell.
- A new version of the check pack changes the README, the four request files and `CheckPacks` together.

## Check
- `git grep -n 'ReadmeCommands\.' -- off-deploy-e2e/src/test/java/org/openfitnessframework/off/deploy/e2e/BackupIT.java` finds the steps to the decisions and the removal.
- `./mvnw -B -pl off-deploy-e2e -am test -Dtest=ReadmeCommandsTest -Dsurefire.failIfNoSpecifiedTests=false` passes.
