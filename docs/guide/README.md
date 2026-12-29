# Operator guide

One page per task, for people who run an `off-deploy` stack. The guide belongs to the release it is tagged with: choose the tag of your release (`off-deploy version` shows it) in GitHub's branch menu.

New here? Start with the [quick start](../../README.md#quick-start).

| Page | When you need it |
|---|---|
| 1. [Go live on your own domain](go-live.md) | others should reach the stack, with trusted certificates |
| 2. [Settings and the deployment folder](settings.md) | you change something, or put the folder into git |
| 3. [Clients and tokens](clients-and-tokens.md) | a program, such as a CI pipeline, should use the stack |
| 4. [Check packs](check-packs.md) | the engine should run more checks |
| 5. [Back up and restore](backup-and-restore.md) | before anything important is in the stack; after a loss |
| 6. [Upgrade and roll back](upgrade-and-rollback.md) | there is a new release |
| 7. [Watch and troubleshoot](troubleshooting.md) | something does not work, or you want to notice when it does not |
| 8. [Decide with your own trust policy](trust-policy.md) | you choose whose reports count |
| 9. [Data protection](data-protection.md) | the stack may hold data about people |
| 10. [Beyond the bundle](beyond-the-bundle.md) | another identity provider, or publishing to another catalogue |

## How to read it

- Run every `off-deploy` command in the deployment folder, or add `--dir <folder>`. `off-deploy <command> --help` explains each one.
- `X.Y.Z`, `example.org` and names in angle brackets stand for your own values.
- Commands that delete or replace something say so and need `--yes`.
- Short names: OFE is the engine, which checks data and signs reports; OFC is the catalogue, which stores them; OVA is the evaluator, which decides.
