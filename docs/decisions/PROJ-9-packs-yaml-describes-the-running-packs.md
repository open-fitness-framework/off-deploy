# PROJ-9: packs.yaml describes the packs that run, and everything else is rebuilt from it

**Status:** in force
**Date:** 2026-12-27
**Source:** [features/PROJ-9-check-packs/design.md](../../features/PROJ-9-check-packs/design.md), Decision Log

## Context
The files of the packs are mounted into three services. A new pack can keep a service from starting, and a command can be interrupted at any point (spec AC-14, AC-16, AC-22, EC-7). After a restore only the committed files of the deployment folder are there.

## Decision
- `packs.yaml` lists the packs that run, or that run after the next `up`. `pack install` and `pack remove` write it last, once the services are ready; only with `--no-restart` or a stopped stack is it written without a restart.
- Everything in `packs/` is derived: `store/` from the releases, checked against the digest in `packs.yaml`; `sets/<id>/` from the store. The name of a set comes from its content. A set the services use is never changed; another combination of packs is another directory.
- `applied.yaml`, `started.yaml` and `switching.yaml` in `packs/` are notes, not state: without all of them everything counts as waiting for `up`, and publishing again is harmless.
- `packs.yaml` alone does not prove what runs: a waiting pack is in it before the services have it, and after a failed `up` they may run with it or not. `started.yaml` is therefore written before the services are started with other packs and removed once they are ready. While it exists, an interrupted change is undone, a pack counts as installed only if every combination in it has the pack, and the files of all of them are kept.
- Definitions of removed or replaced versions stay listed under `kept`, with the release they come from.

## Alternatives considered
- One directory changed in place: no way back after a failed start, and an interruption leaves files nobody recorded.

## Consequences
- A rollback only recreates the services on the previous set.
- Backup has to cover `packs.yaml`, not `packs/`. A restore needs GitHub, or a copy of `packs/store/`.
- Later features that restart the stack (upgrade, restore) must go through `up` and must not write into `packs/` themselves.

## Check
- `git grep -n 'PacksFile.FILE' -- off-deploy-cli/src/main` finds `PackManager` (the only writer), `PackRegistration` (the empty file and the check) and messages in `PackStore`.
- `git grep -nE '"(store|sets|applied\.yaml|started\.yaml|switching\.yaml)"' -- off-deploy-cli/src/main` finds only `PackStore.java` and `PackManager.java`.
