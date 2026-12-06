# Operator mechanics: the tooling facts that cost time

> Part of the [release skill](../SKILL.md).

Nothing here changes what a step requires; it records how the tools behave, so a step is not lost to a
quirk that has been met before. Every item was met while cutting 0.2.5 and 0.2.6.

## Builds go through the executor

Maven is invoked only through the plan-marshall executor, never as `mvn` or `./mvnw` (`CLAUDE.md` § Build
Commands). For the release that means:

- **A long build is daemon-routed and returns `status: running` with a job id after about 300 seconds.**
  That is *not* a verdict, and neither is an exit code of `0` next to it. Re-attach with a foreground,
  bounded wait and read the terminal status from the job log:
  `python3 .plan/execute-script.py plan-marshall:build-server-client:build_server wait --job-id <id> --bound 570`
  Never `run_in_background` a daemon-routed build, and never `sleep` a wait.
- **Raise the timeout** for the gate and for `-Pintegration-tests` (`--timeout 1800`, and several times
  that for the integration run); the learned default is shorter than a cold build.
- **A worktree under `.plan/local/worktrees/` has no `.plan/execute-script.py`** (it is untracked): copy
  it in, or build with `--project-dir`.
- **Stopping a build:** use `TaskStop` on the background task, then look for stray `surefire` JVMs by
  their specific PIDs. A `pgrep -f '<pattern>'` kill loop run from the same shell matches the shell's own
  command line and kills it (exit 144). Never `kill` a PID that belongs to another project's session.

## The merge queue

`main` is merge-queue gated.

- `gh pr merge <n> --repo cuioss/API-Sheriff --squash` **enqueues**. The queue squashes with the PR body,
  so a bot-generated block pasted into the body ends up in the commit message.
- **Never pass `--delete-branch`.** It removes the head ref under the queued entry and closes the PR
  unmerged while the command still reports success.
- **Learn the outcome from the PR state**, not from the command: poll `gh pr view <n> --json state` until
  `MERGED` (or `CLOSED`), then `git fetch origin main`. A queue entry can wait a long time behind another;
  check `mergeQueue(branch: "main")` through GraphQL if a PR neither merges nor leaves.
- A PR with merge conflicts gets no CI and never enters the queue.

## Review bots and threads

Every PR the release produces except the version-bump PR is reviewed by CodeRabbit (which gates the
merge) and Sourcery (which does not). The rules of `CLAUDE.md` § Git Workflow apply: **every comment gets a
reply, every resolvable thread is resolved, nothing is merged over an unanswered one.**

- List what is open: `python3 .plan/execute-script.py plan-marshall:tools-integration-ci:ci pr comments --pr-number <n> --unresolved-only`.
  **Only rows with a non-empty `thread_id` (`PRRT_…`) are resolvable threads.** `review_body`, `review` and
  `issue_comment` rows have an empty `thread_id`, are reported unresolved for ever, and cannot be
  resolved — read them, reply where one is warranted, and do not treat them as a work list.
- Reply and resolve through GraphQL: `addPullRequestReviewThreadReply(input:{pullRequestReviewThreadId:$t, body:$b})`
  then `resolveReviewThread(input:{threadId:$t})`. Verify the claim a comment makes against the code
  before answering — a correct comment is fixed and the reply names the commit; a wrong one is answered
  with the evidence.
- **`skip-bot-review` does not silence Sourcery.** It commented on the version-bump PRs of both cuts
  (the force-push race in the release job, the missing concurrency group). Those are the accepted
  residual risks ADR-0035 records; answer with that, resolve, and do not change the workflow inside a
  release.
- **CodeRabbit's free-review limit.** A PR can get a `Review limit reached … next included review
  available in N minutes` comment and a `CodeRabbit` check that reports `skipping`. That is not a pass.
  Wait out the stated window, then comment `@coderabbitai review` and wait for the check to report
  `pass`. Merge without it only if the user says so.
- A bot's summary comment can reopen after a push; re-list before enqueueing.

## `gh` and `docker` quirks

- **`docker buildx imagetools inspect --format '{{.Manifest.Digest}}'` can ignore the format** on the
  local buildx and print the whole description, which makes two different tags look like they disagree.
  Take the digest from the `Digest:` line instead:
  `docker buildx imagetools inspect "$REF" | awk '/^Digest:/{print $2; exit}'`.
- **An anonymous view of the registry must not touch the operator's credentials.** `docker logout` deletes
  them. Use an empty config directory for the anonymous commands:
  `DOCKER_CONFIG="$(mktemp -d)" docker pull …`.
- **`gh api /orgs/cuioss/packages/container/api-sheriff` needs `read:packages`.** A token without it gets
  HTTP 403 and the `visibility` field cannot be read; Step 9 says what to do instead. Adding the scope is
  the user's decision (`gh auth refresh -h github.com -s read:packages`).
- **`gh pr …` commands may append `hint:` lines** suggesting `gh event listen`. They are the tool's own
  tips, not output of the command being run and not part of any procedure here; filter them out of a
  captured result (`grep -v '^hint:'`) rather than acting on them.
- **Cosign must be v3.** v2 cannot see the Sigstore bundle format the workflow signs with and reports
  `no signatures found`, which reads exactly like a supply-chain failure. Step 8 4d gives the
  digest-pinned verifier image.
- **A freshly pushed tag starts `benchmark.yml`.** Ignore it (Critical rules).

## Waiting

- A wait longer than one Bash call (`gh run watch` on a release or a dry run) goes to the background
  (`run_in_background`) and is read when it completes. Do not poll, do not `sleep` in the foreground.
- A background watcher that outlives its purpose (a run that already completed, a PR that merged) is
  stopped with `TaskStop`, not left to run.
- A watcher that waits for a state it computes itself must handle the state it never reaches — a
  `CLOSED` PR, a run that was cancelled — or it waits for ever.
