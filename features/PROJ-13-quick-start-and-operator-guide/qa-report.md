# QA Report: PROJ-13 Quick Start and Operator Guide (#63)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-29 · **Commit:** `a3943f5`

## Result
**Production-ready:** Yes, once the stack test of the pull request is green
- Acceptance criteria: 12 of 14 passed here; AC-2 and AC-6 need Docker and are decided by the stack test in CI
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 open (three found and fixed)

There is no Docker daemon in this environment. Steps 5 to 10 of the README ran against the real services (OFE 0.4.0 with check pack 0.1.1, OFC 0.1.1, OVA 0.1.0, the token server, Caddy, PostgreSQL) started without containers, with a stand-in for the `off-deploy` wrapper. Steps 1 to 4, stop and remove did not run here.

## Acceptance Criteria
- ✅ AC-1: the README lists the requirements without the Compose plugin, and commands from the installation to both decisions; no step edits a file. Steps 1 to 4 were checked by reading and by the check of commands and options, not run.
- ⏳ AC-2: the commands of steps 5 to 10 exit 0 and show `FIT` and `NOT_FIT` with bash and dash. The stack test that runs them on its own stack is written, compiles, and runs in CI.
- ✅ AC-3: the README downloads the four files of `examples/quick-start` from the release's tag; the stack test sends the files of its own checkout. The tag `v0.1.0` does not exist before the release.
- ✅ AC-4: each step says what to see and links a guide page; the links are checked.
- ✅ AC-5: the client secret and the tokens occur 0 times in the shell trace (every command line) and in the output; files have mode 0600.
- ⏳ AC-6: the README stops and removes the stack and says where to go on. That nothing is left is asserted by the last step of the stack test, in CI.
- ✅ AC-7: one line `release=`, which the release script sets (tested).
- ✅ AC-8: index and ten pages, compared with the spec's table.
- ✅ AC-9: the first paragraph of page 10 says so.
- ✅ AC-10: `docs/check-packs.md` has only the author part and links page 4.
- ✅ AC-11: tests for a release, a release candidate and a development build.
- ✅ AC-12: a wrong command, option, setting, code, secrets file, link and heading were added to a page in a scratch copy; the check named each with file and line.
- ✅ AC-13: after removing a setting and a command from the guide in a scratch copy, the check named both.
- ✅ AC-14: `docs.except` in `.factory/setup.json` makes the README, the guide and `docs/check-packs.md` count as code; `examples/` counts as code already. Checked against the pipeline's rules, not with a pull request.

## Edge Cases
- ✅ EC-1: the curl configuration connects every name to this host, so nothing is resolved.
- ✅ EC-2: the README names `PORT_IN_USE` and the settings.
- ✅ EC-3: seen in a run in which no report could be published: the command ended after 2 minutes and showed the job and where to look.
- ✅ EC-4: steps 5 to 10 repeated on the same folder, exit 0.
- ✅ EC-5: the addresses have the pack's exact version. A failing download was not provoked.
- ✅ EC-6: see AC-13.
- ✅ EC-7: marks in the page's source; a mark that is not needed fails.

## Measured Limits
- EC-3: 2 minutes for both reports together, observed once as described above. No other criterion states a limit.

## Bugs
- **B-1 (Low), fixed:** when the first job used up the two minutes, the second job was shown in the state of its submission (`queued`). Each job's state is now fetched at least once.
- **B-2 (Low), fixed:** the token example for a CI pipeline put the client secret on the command line. It now reads it from a file; the new command was run against the token server.
- **B-3 (Medium), fixed:** found by the acceptance (F-1): page 9 called a program `ova` that the evaluator's image does not have, so a client id was not erased there. The command now calls the JAR in the image.
- **B-4 (High), fixed:** found by the stack test in CI: a client added while the stack runs got `401` until the token server restarted, and the next `up` failed after 5 minutes. The container has `accounts.yaml` mounted as a single file and did not see the renamed one. The CLI now writes into the existing file; a test with a second link to the same file failed before the fix and passes now. The three other failures of that run followed from this one. In a real container the fix is proven only by the stack test in CI.

## Security
- No open findings. The secret scan before each commit is clean.

## Not run
- The commands of the guide pages on backup, restore, upgrade, going live and beyond the bundle were not executed. Their commands, options, settings and codes are checked against the release. The commands of page 8 (own trust policy) and the token request of page 3 were run.
- The three `docker exec` commands of page 9 (deletion and erasure) were not run in a container, and the documentation check does not cover them, because it knows only `off-deploy`'s own commands. The evaluator's `pseudonymise --sub` was run from the released `ova-0.1.0.jar` against PostgreSQL and replaced the client id; the path of the JAR is the one in the image's Dockerfile. The two `ofc` commands were compared with the catalogue's documentation only.
- The two walks by hand of the spec's prerequisites are for the human, before the release 0.1.0.

## Automated Tests
- `./mvnw -B spotless:check verify`: green (130 token server, 313 CLI, 21 stack test helpers) · Release scripts: 19, green · Stack test: CI only

## Screenshots
None: no visual change.
