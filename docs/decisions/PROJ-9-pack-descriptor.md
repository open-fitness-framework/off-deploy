# PROJ-9: Every check pack describes itself in a versioned descriptor

**Status:** in force
**Date:** 2026-12-27
**Source:** [features/PROJ-9-check-packs/design.md](../../features/PROJ-9-check-packs/design.md), Decision Log

## Context
A pack release is a set of files. off-deploy has to know which file is the plug-in JAR, which archive holds the artifacts, which documents are definitions and which profiles the operator's catalogue should get (spec AC-1, AC-2). Packs are made in other repositories, by other people, and released independently of off-deploy.

## Decision
- Each release has the file `off-deploy-pack.json` with `formatVersion`, `name`, `version`, `minimumOfeVersion`, and `plugin`, `artifacts` or both; optional `definitions` and `profiles`. It names every other file; nothing is guessed from file names.
- The JSON Schema of the format is a resource of the release (`pack/off-deploy-pack-1.schema.json`) and is printed by `off-deploy pack schema`. The reader accepts and refuses the same documents; unknown members are errors.
- A change that an existing reader would refuse or misunderstand gets a new `formatVersion` and a schema file of its own; format 1 stays readable within a major version.

## Alternatives considered
- Only documenting the format: the schema is part of the release, and authors need the one that fits it.
- Recognising files by name: a renamed file would silently be ignored.

## Consequences
- off-checks-inspire-tn 0.1.0 has no descriptor and cannot be installed; its next release has to add one.
- A new member needs a new format version, because readers refuse unknown members.

## Check
- `git grep -n 'formatVersion' -- off-deploy-cli/src/main` finds only the schema and `Descriptor.java`.
- `DescriptorTest` runs every example through the schema and the reader.
