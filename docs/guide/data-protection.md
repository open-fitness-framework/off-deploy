# Data protection

You run the stack, so you decide what it is used for, and you answer for the personal data in it. Under the GDPR you are the controller. The project and its authors never receive data from your stack. This page tells you what is stored where; it is not legal advice.

## What the services store about people

The stack has no user accounts. What it stores about people comes in through client ids, labels and the data you check.

| Where | What | How long |
|---|---|---|
| `accounts.yaml` | client ids, organisations, labels; also of removed clients | until you delete the folder; it is in your git history too |
| Token server | nothing beyond that; its log names the client of every token | the log, see below |
| Catalogue | for each entry the id of the client that published it, not public; **its label, public** | as long as the entry |
| Catalogue | reports, profiles, definitions and **evidence: all public** | for good, until you delete them |
| Evaluator | for each trust policy, who published or used it (client id) and when; no decisions | for good |
| Engine | the data to be checked, only while a job runs; the client id of a job for 24 hours; its reports and evidence | reports and evidence for good |
| Logs | client ids, addresses of requests; no tokens and no contents | 5 files of 10 MB per service, then overwritten |
| Backups | all of the above except the logs and the data being checked | see [below](#how-long-backups-keep-it) |

So **do not use names or e-mail addresses of people as client ids or labels.** Name the program or the team, e.g. `ci-roads`. Also, `CONTACT_EMAIL` is shown publicly: use a role address.

## What must not be in evidence

Everyone who reaches the catalogue can read evidence, without a token, and others may copy it. Nothing in the stack looks into it for personal data.

- Do not check data with personal data unless you know what the checks write into their evidence. Checks often quote the records that failed.
- Ask the author of a [check pack](check-packs.md), or try it with invented data and read the evidence.
- The same goes for the ids of your data and for the addresses in a job: they are in the public report. Never put a password or a personal link into an address.
- Tell everyone to whom you give the role `ofc:publish`.

## When somebody asks for erasure

**Published content with personal data.** Delete it in the catalogue by its digest, the last part of its address. Categories are `personal-data`, `copyright`, `illegal-content`, `court-order` and `other`:

```sh
docker exec my-stack-ofc-1 ofc artifact delete --digest <digest> --reason personal-data
```

The catalogue then answers that the content was deleted, and refuses the same content for good. With an S3 store under object lock, this needs a stronger access key; see the [catalogue's runbook](https://github.com/open-fitness-framework/off-catalogue/blob/main/docs/operations.md). The engine keeps its own copy of reports and evidence in the volume `<STACK_NAME>_ofe-data`: not public through the catalogue, but in your backups. There is no command to delete a single one there.

**A client id that identifies a person.** Replace it by a random name in the catalogue and in the evaluator:

```sh
docker exec my-stack-ofc-1 ofc publisher pseudonymise --sub <client id>
docker exec my-stack-ova-1 java -jar /opt/ova/ova.jar pseudonymise --sub <client id>
```

Remove the client first, with `off-deploy client remove <client id> --yes`. The id stays in `accounts.yaml` as removed, so that nobody gets it again, and in your git history.

`my-stack` stands for your `STACK_NAME`. These commands belong to the services, not to `off-deploy`; try them on a copy of your stack first. Note what you did and when, without the erased data.

## How long backups keep it

What you delete stays in earlier backups until they are removed: by default 7 daily, 4 weekly and 12 monthly ones, so **up to about a year**. The backup of an upgrade is kept for up to 30 days besides. A restore brings deleted content back; so keep a list of deletions and repeat them after a restore.

For a shorter time, set `BACKUP_KEEP_MONTHLY` and `BACKUP_KEEP_WEEKLY` lower. They count from the next backup on. Backups are encrypted, but whoever has the password can read all of it.

## You as the controller, and the EU

`off-deploy` prescribes no place for the data. If the GDPR applies to you, think of these points before others use the stack:

- **Place:** host, backup target and S3 store in the EU or in a country with an adequacy decision. Otherwise you need further safeguards for the transfer. Public reports and evidence can be read from anywhere.
- **Processors:** a contract with each provider that holds the data: hosting, S3 store, backup.
- **Outgoing connections:** the stack contacts GitHub (images and check packs), Sigstore, the certificate authority, the hosts you download data from and the issuers whose reports are published. They see the address of your host.
- **Information:** a privacy statement and a legal notice; set `PRIVACY_URL`, `LEGAL_NOTICE_URL` and `OPERATOR_NAME`. The catalogue's pages use no cookies.
- **Records:** the stack in your record of processing activities, with the retention from above.
- **Rights:** who answers a request, and how, within a month.
