# Check packs

A check pack is a release of a GitHub repository that adds checks to the stack: the checks themselves for the engine, their definitions for the evaluator and the catalogue, and often profiles, which say what data must meet for a purpose. To write one, see [Check packs for authors](../check-packs.md); `off-deploy pack schema` prints the format of the file that describes a pack.

## Install, list, remove

```sh
off-deploy pack install off-checks-inspire-tn@0.1.1
off-deploy pack list
off-deploy pack remove off-checks-inspire-tn --yes
```

Name the exact version. The same command with another version replaces the installed one. Commit `packs.yaml` afterwards; `up` downloads the files again from it if they are missing.

Do not edit `packs.yaml` to remove a pack. After `pack remove` the evaluator still supports the pack's definitions, so that earlier reports can be evaluated. What was published to the catalogue stays there.

## A restart ends running jobs

On a running stack, `install` and `remove` restart the engine, its runner and the evaluator. **Queued and running jobs are lost; submit them again.** Finished reports stay. If a service does not become ready within 5 minutes (`--timeout` changes that), the previous packs come back (`PACK_ROLLED_BACK`).

To choose the time yourself, add `--no-restart`. The next `off-deploy up` then applies all waiting changes at once.

## Allowed owners

**A pack is code that runs in your stack. Trust it as much as the key that signs your reports.** Only packs of the GitHub owners in `PACK_OWNERS` can be installed; at first that is `open-fitness-framework`. To allow another owner, add it in `.env`, separated by a comma, and name it in the command:

```sh
off-deploy pack install example-agency/off-checks-buildings@1.0.0
```

## What is checked

Before anything changes, `off-deploy` checks that

- the owner is allowed;
- the release was built by a workflow of the pack's own repository, for exactly this version. GitHub attests that, and the signature is verified;
- every file is the one that was attested;
- the pack describes itself correctly and runs with the engine of your release.

There is no option to skip a check. Nobody checks whether the pack's code is *good*: that is your decision when you allow its owner.

The host needs outgoing HTTPS to `api.github.com`, `github.com`, `release-assets.githubusercontent.com` and `tuf-repo-cdn.sigstore.dev`, only while a pack is installed or downloaded again. No GitHub account is needed.

## Memory

Each pack with checks needs memory in the runner: 662 MiB + (1 + number of such packs) × 918 MiB. The default fits one pack. For more you get the warning `RUNNER_MEMORY_LOW` with the value to set for `RUNNER_MEMORY`.

## Errors

| Code | What to do |
|---|---|
| `PACK_NAME_INVALID`, `PACK_VERSION_INVALID` | write `<name>@<version>` or `<owner>/<name>@<version>` with an exact version |
| `PACK_OWNER_NOT_ALLOWED` | add the owner to `PACK_OWNERS`, if you trust it |
| `PACK_NOT_FOUND` | look at the releases of the pack's repository; there is none with this version |
| `PACK_NOT_ATTESTED`, `PACK_CHECKSUM_MISMATCH` | do not use it: nobody can prove who built it, or a file was changed. Tell its author |
| `PACK_INVALID` | the pack breaks a rule. Tell its author |
| `PACK_NEEDS_NEWER_OFE` | [upgrade](upgrade-and-rollback.md) `off-deploy` first, or take an older version of the pack |
| `PACK_PUBLISH_REFUSED` | the catalogue refused a document, e.g. because other content has the same id and version. Nothing was restarted. Tell the pack's author |
| `OFC_UNREACHABLE` | see `off-deploy status`; nothing was restarted |
| `PACK_ROLLED_BACK` | the previous packs run again. The message says which service did not start; see its log |
| `PACK_ROLLBACK_FAILED` | the previous packs could not be started either. Fix the cause in the log, then run `off-deploy up` |
| `PACKS_INVALID` | `packs.yaml` was edited wrongly; take the last version from git |
| `PACK_CHANGED` | the files of a release were replaced after you installed it. Do not use it until its author explains why |
| `PACK_UNKNOWN` | the pack is not installed; see `off-deploy pack list` |
| `GITHUB_UNREACHABLE` | nothing was changed. Check the network and try again later |
