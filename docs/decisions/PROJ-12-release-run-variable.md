# PROJ-12: A release run tells the end-to-end tests that it is one

**Status:** in force
**Date:** 2026-12-28
**Source:** [features/PROJ-12-quick-start-end-to-end/design.md](../../features/PROJ-12-quick-start-end-to-end/design.md), Decision Log

## Context
Every CI run installs the real check pack from GitHub. An outage at GitHub says nothing about a change, so it is only a warning; before a release the check must have been made (spec AC-10).

## Decision
- A release run sets the environment variable `OFF_DEPLOY_E2E_RELEASE_RUN` to `true` for the `e2e` command. Any other value, or none, is a normal run.
- In a normal run `GITHUB_UNREACHABLE` is a warning in the run and the test passes; in a release run it fails. Every other failure of the install fails in both.

## Alternatives considered
- Recognising a release by the tag or event of the CI run: PROJ-19 decides how a release starts, and a wrong guess would silently count as a normal run.

## Consequences
- The release workflow (PROJ-19) has to set the variable; without it a release could be made without the real origin check.

## Check
- `git grep -n OFF_DEPLOY_E2E_RELEASE_RUN -- off-deploy-e2e` finds the constant in `QuickStart`, which `StackIT` reads.
- `git grep -n OFF_DEPLOY_E2E_RELEASE_RUN -- .github scripts/release` finds it in the release workflow's description and, exported, in `scripts/release/test-image` (PROJ-19).
