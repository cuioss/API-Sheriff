---
name: land-spec
description: Implement one staged orchestrator spec in a single session and carry it to a merged pull request, with no merge confirmation and a landing message at the end. A short runbook for a capable model. Started by the user only, with the spec path.
user-invocable: true
disable-model-invocation: true
allowed-tools: Bash, Read, Edit, Write, Agent, Skill, AskUserQuestion
---

# Land Spec

Implement one staged spec until it has landed. For a capable model working in one session. The call names the spec and
the effort: `/land-spec <spec> effort=<level>`. `<spec>` is the path of the spec file. These are outcomes and gates; the
way there is yours. `CLAUDE.md` and `AGENTS.md` apply. Do not load `/plan-marshall` or the runbook lane skill; the
runbook-lane scripts named below are tools, not a workflow to follow.

Started by the user only. The spec is `plans/PLAN-NN-<slug>.md` of an orchestrator epic: objective, numbered
deliverables with `Skills:` and `Persona:` lines, "Done when", claim labels and an expected surface.

## Run on your own

Work until the pull request is merged and the landing message is filed. Do not ask for confirmation, not before
merging either: a `/land-spec` run merges as plan-marshall work does (`CLAUDE.md`, _Git Workflow_, Scope), not
under the ad-hoc approval of its step 7. An approval the
spec records counts; do not ask for it again. Decide what you can, and put each such decision in the landing.

Pause and ask the user only for a real problem:

- a "Done when" you cannot meet as written;
- a rule that would have to bend;
- a decision that is the user's: a new dependency, a version or release setting the spec does not approve, dismissing a
  Sonar finding, the in-code suppression `CLAUDE.md`, _Sonar / Quality Gate_ allows included;
- a required review you cannot obtain;
- a failure you cannot fix;
- an active release hold (_Gates_ 6).

## Tooling

Every script call is `python3 .plan/execute-script.py <notation> …`, from the main checkout. A verb's flags: `--help`.
Start every command with an explicit `cd`: the working directory of the shell moves between the main checkout and the
worktree from one call to the next. A note of the harness that the working directory is now the worktree changes nothing
of this: `resolve` and the cleanup of _After the merge_ run in the main checkout (`resolve`, run in the worktree, has
answered `spec_outside_orchestrator`). The call that removes the worktree can end with an error about its directory
although every step succeeded, and the command after it is then not run: read the output and issue that command again.

- CI and pull requests: `plan-marshall:tools-integration-ci:ci`, not the `gh` commands `CLAUDE.md` shows (same merge
  queue). Bodies: `ci pr prepare-body` (`--for create|edit`) / `prepare-comment` (`--for reply|thread-reply`) with
  `--plan-id NO_PLAN --slot <body_slot>`, write the file it returns, then the consuming verb with the same flags. The
  consuming verb removes the file. An update of the body starts from the body `ci pr view` returns right before you
  prepare it, not from a copy you kept: a reviewer may have appended a section of its own (CodeRabbit's summary), which
  an older copy deletes.
- The one read `ci` cannot do is a workflow run that is not a pull-request check (the Release run): read it with
  `gh run list` and `gh run view`, read-only.
- Builds: only as under _Builds_, never `./mvnw`. Never `install`: a compile check uses `compile`, so `~/.m2` receives
  no SNAPSHOT of this branch.
- Sonar: `plan-marshall:workflow-integration-sonar:sonar read_open_issues` for the open findings and
  `plan-marshall:workflow-integration-sonar:sonar_rest gate-status --project <key> --pr <N>` for the conditions of the
  quality gate.
- Edit, commit and push only in the worktree. Never `git stash`. Never edit the spec or anything under
  `.plan/orchestrator/`. Never read a token or credential file.

## Setup

1. Read `<spec>` fully. Ignore its Hand-Off Command; translate "verify-at-outline" to "before you build on it". Count
   the files its surface and citations touch: a reviewer refuses a pull request above 100 files, so when the estimate
   passes it, plan the split now (code, tests and every document with new text first; the files whose only change is a
   version or a citation second). A split runs like this:
   - Do the whole work on the first branch. Then one commit returns the files of the second part to the state of
     `main`; keep their list and their diff in the progress directory.
   - The first pull request passes every gate and merges. Its body says which "Done when" waits for the second.
   - The second part is a new branch from `origin/main` in the same worktree, with the same body slot: apply the kept
     diff, pass every gate, merge.
   - The landing is filed once, after the last part. _After the merge_ prunes every branch of the plan.
2. `plan-marshall:runbook-lane:runbook_lane executor-skew`. `skew` means the executor is behind the lane. When
   `executor_version` and `lane_version` differ in their last number only, by at most 10, continue and name both
   versions in the landing (owner's decision of 2026-12-22). A larger distance, or a difference in another number:
   stop and tell the user.
3. `plan-marshall:runbook-lane:runbook_lane resolve --spec <spec>`. Take every value from it: plan id, worktree, body
   slot, progress file, landing file, reviewers and trigger comments, commit trailer, inbox commands, Sonar project key
   and wait budget. Its build timeout is not passed on (_Builds_). Stop if it does not report `sonar: configured`.
   `spec_differ: true` says that the copy you were given and the one `spec_source` names differ: compare them, and
   name in the landing a difference that is more than wording.
4. The main checkout must be clean. `git fetch origin main`, then
   `plan-marshall:workflow-integration-git:git-workflow worktree-create --plan-id <plan> --branch <feature|fix|chore>/<plan> --base origin/main`,
   and push the branch.
5. Run the inbox read command, now and again before merging. Answer every item.

## Builds

`plan-marshall:build-maven:maven run --command-args "<goals>" --project-dir <worktree>`, with a Bash timeout of 600000.

- Before the first build, record both:
  `plan-marshall:build-server-client:build_server preflight --project-path <worktree>` (`ready|disabled|down`) and
  `plan-marshall:runbook-lane:runbook_lane build-routing --worktree <worktree>`.
- Pass no `--execution-mode`: the default sends the build to the build server when it is `ready`, else runs it
  in-process. Only if `build-routing` answers `in_process`, pass `--execution-mode in_process`.
- Pass no `--timeout`. The build then runs under the bound the project has learned for that command (the measured
  duration with a margin, kept for all worktrees in the run configuration of the main checkout), which fits the long
  `verify -Ppre-commit` as well as a short one. An explicit `--timeout` replaces the learned bound, also with a lower
  one: the one number `resolve` gives is below the duration of `verify -Ppre-commit` and ends it as `timeout`.
- `running` or `queued` with a `job_id` is the normal answer for a build longer than 300 s, not a failure: the call is
  a bounded wait. Re-attach with `plan-marshall:build-server-client:build_server wait --job-id <id> --bound 540`, again
  until the status is terminal. Never background a routed build and never start it a second time.
- A terminal `timeout` means the build ran past its bound. That happens for a command the project has not measured (the
  default is 300 s), for a measured one the plan has made longer, as a new module does, and for any command while other
  builds load the machine, as a second session does: the bound comes from a measured duration, which a loaded machine
  exceeds. Run it once more with an explicit higher `--timeout`; the end of the log says whether a test had failed by
  then: a failed test is a failure to fix before the retry, never one a green retry passes over. Never blindly retry a
  `killed` one.
- A run of the tests of one module is the one build that takes a `--timeout` from the start:
  `"test -pl <module> -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=<pattern>" --timeout 900`. Without `-am` the
  modules below come from `~/.m2`, stale or missing, and the build does not compile; with it, the surefire flag lets
  their tests pass without a match. `-Dtest` applies to every module of the reactor: name the classes of this module by
  its package (`<package as path>/**/*Test`), not by a bare class name a module below may match too. The flag also lets
  the module itself pass without a match: read the test count at the end of the log, and a run that ran no test of the
  module tested nothing. The command is not measured, so the default bound of 300 s ends it as `timeout`. In-process,
  the Bash timeout of 600000 ends it first: give it `--timeout 540` there.
- Read `status`, `errors` and `log_file` of every result. The answer of `build_server wait` holds no test count: it
  is at the end of the log `log_file` names.

## Rules

- Meet every "Done when" as written. Do not merge, narrow or reword one.
- Confirm or refute every HYPOTHESIS by reading code, and record `file:line`. A premise of the spec that is false is
  corrected in your work and named in the landing; it is not a reason to stop.
- Evidence is something you ran and read. Where a fix needs a test, see the test fail without it first: write the test
  and run it before the fix. When the fix is there already and you disable it for that run, note in the progress file
  which files you are about to put in that state before you change them, and remove the note when they are restored:
  after a compaction or a restart nothing else says that the sources are not the ones to commit. A restart that finds
  the note restores those files before anything is committed.
- Evidence holds for the pull request body and for every reply too: check a commit id against `git log` and a statement
  about behaviour against the code before you post it, one about a tool outside the repository against a run of that
  tool, and bring the body up to date after every push.
- A defect you fix, your own find or a reviewer's, is searched for in the rest of the spec's modules. Fix every place
  with the same pattern in the same pull request; leave one as residue only when it would break the file limit.
- Keep the progress file current: decisions, evidence, what is done. After a restart or a compaction, read it.
- Before a deliverable, load the skills and the persona its `Skills:` and `Persona:` lines name
  (`plan-marshall:persona-<name>`).

## Gates

1. Build with `"verify -Ppre-commit"` (the canonical `quality-gate` of `resolve` is the same command). It can exit 0 and
   still rewrite files, hundreds of them unrelated to the branch: run `git status --porcelain`, attribute the dirty
   tree, revert the churn and keep the rewrite only for files the branch authored (`CLAUDE.md`, _Pre-Commit Process_;
   `doc/development/build-gate-discipline.adoc`). Fix every OpenRewrite marker as `CLAUDE.md`, _OpenRewrite Markers_
   says; a marker is never committed. Run the gate again until it leaves the tree as it is. When that last green run
   rewrote nothing and you commit the tree it left, it stands for the full verify of `CLAUDE.md`, _Pre-Commit Process_
   2: the profile adds the license headers, OpenRewrite and a Javadoc check to `verify` and skips no test, so it
   compiled and tested that tree. When the tree you commit is not the one it left, as after a reverted churn, build it
   with `"verify"`: the run compiled and tested another tree. Both green on what you commit. Commit your change before
   each run, so that `git status` shows only what the gate rewrote. Whether a run rewrote a file is read from
   `git status` in the worktree, after every run of this gate and before the push: a green run has reindented a single
   wrapped line of a test, and a head pushed without that rewrite costs one more push and one more run of the checks. A
   compiler warning fails the build (`-Werror`): migrate off the construct, never `@SuppressWarnings` it. Before every
   run of this gate, `git fetch origin main` and merge it when it moved as gate 6 says, so that one run of the builds
   covers your change and the merge.
2. Have one fresh agent, with `plan-marshall:persona-code-reviewer` loaded, check the diff against every "Done when" and
   against the Sonar rules gate 5 lists as shown by no local build. When the change adds state that is kept from one
   call to the next, ask it also for every place that state is dropped or rebuilt, and for what each leaves behind when
   a call ends early. It reports and does not edit. Fix what holds.
3. Open the pull request (`ci pr create`). The body lists each "Done when" with its evidence. Wait for the checks
   (`ci checks wait --timeout 540`; an answer of `deadline_exceeded` with `last_status: pending` is no failure, the
   checks take longer than one wait: call it again). A check that failed for a reason outside the change, as a download
   from Maven Central did on an HTTP 429, is run again once (`ci checks rerun --run-id <id>`) and named in the landing;
   a second failure has a cause to find. A required reviewer may start on its own when the pull request opens: post its
   trigger comment (`ci pr reply`) only when neither `ci pr reviews` nor its status comment shows a review by the time
   the checks are done and the fixes of the first Sonar read (below) are pushed. A trigger on top of a review that had
   already started was answered with the rate limit. Make the first Sonar read of gate 5 as soon as the checks are done
   and fix what it lists before you trigger a reviewer: the first analysis has listed findings on a head whose local
   builds were clean, and a review of a head that then changes is spent.
4. Reviews: read `ci pr comments` and `ci pr reviews` after every push. Fix or answer, then resolve, every comment
   (`ci pr thread-reply` before `ci pr resolve-thread`). **Read every review body yourself**: `review-gate` counts
   inline threads and some findings, not every kind; it has reported 0 for review bodies that held findings. A body is
   the entry of the kind `review_body` in `ci pr comments`; `ci pr reviews` lists reviewer, state and time only. Answer
   each body finding in a comment on the pull request (`ci pr reply`). Take the landing's `review_body_findings_total`
   from your own count, and say in the landing where the gate's figure differs. A `--disposition` of `review-gate`
   (`"{reviewer} {section} {id} — {sha|reason}"`) attaches to a finding the gate parsed; for one it did not parse, the
   comment is the record. The `unresolved` of `ci pr comments` is no count of threads: it counts the review bodies and
   the comments on the pull request too, and has read 6 with every thread resolved. The open threads are
   `unresolved_review_threads` of `review-gate`.
   - After a push, trigger a required reviewer again if its last review predates the head, unless `resolve` marks it
     `review_complete_after_handling` and its review is on record. When you merge on such a review, name in the
     landing the commits no reviewer saw.
   - `ci pr wait-for-comments` (never `sleep`) returns as soon as a reviewer changes anything, its status comment
     included: whether a review arrived is read from the times of the reviewer's own entries in `ci pr reviews`. Your
     replies in a thread are listed there too, as reviews of the account that posted them.
   - Rate limit: wait as long as the reviewer's message says, or 90 minutes when it names no time. `wait-for-comments`
     lists the reviewer under `rate_limited_bots`: the wait is `eta_seconds` from `written_at`, the last edit of its
     status comment and not its creation, and `stale: true` says that it has passed. Trigger again only once it reports
     `stale: true`: a trigger two minutes before the end of the wait was refused again. Never merge without the required
     review; after three tries, ask the user.
   - A required reviewer that refuses the size: split the pull request (Setup 1). An optional one that refuses it
     (Sourcery, by changed lines) is named in the landing and is no reason to split.
5. At the final head, with all checks green:
   - `runbook_lane review-gate --pr-number <N> --required-reviewer <bot>` (once per required bot, one `--disposition`
     per review-body finding) reports `merge_allowed: true`.
   - `plan-marshall:workflow-integration-sonar:sonar read_open_issues --project <key> --pr <N> --ce-wait-timeout
     <seconds>` answers `0` open (issues and hotspots). Fix every finding; you never dismiss one. `undecidable` or a
     failed read is `unknown`, never `0`, and blocks the merge.
   - **The Sonar quality gate can fail with 0 open findings**: new code must meet its conditions, coverage above all
     (`sonar_rest gate-status`; the check `build / sonar-build` fails with it). The ratings are conditions too: one
     open finding of the type bug fails `new_reliability_rating`, also at a coverage of 100 %. Meet a failing
     condition with tests that assert a result of the branch they cover; list the branches you could not reach with
     an input in the pull request body. Do not dismiss, narrow or lower anything.
   - Sonar can report a rule on a line the pull request did not change, in any file it touches, and it counts a
     renamed line as new code. So look before you push, not after:
     - An unused `catch` parameter, try-with-resources variable, pattern variable or lambda parameter is `java:S7467`
       or `java:S1481` and is fixed with the unnamed variable `_` (the owner's decision of 2026-12-21; no question
       needed). The fix has follow-on rules: an unnamed resource is declared with `var` (`java:S7466`; a method
       reference then takes its type from a cast), and an unnamed record component names no type (`java:S7475`). Fix
       all of them in the touched files before the first push.
     - Each `catch` clause renamed this way is a new line to cover. Predict the condition locally: build with
       `"verify -Pcoverage"` and compare the changed lines of the main sources with the report
       `target/site/jacoco/jacoco.xml` of each module.
     - A file you touch later, a test file for the coverage included, brings its own findings into the pull request.
     - No local build shows these:
       - `java:S5778`, a lambda of `assertThrows` with more than one call that can throw: build the arguments before
         the lambda, so that it holds the one call.
       - `java:S3776`, cognitive complexity, and `java:S1141`, a `try` within a `try`: give the part a method of its
         own.
       - `java:S107`, more than seven parameters: give those that belong together a record.
       - `java:S1845`, two members whose names differ in case only, such as a constant `ID` beside a component `id`.
       - `java:S2583`, of the type bug, a null check on a value whose type says it is never null: read a value that
         comes from outside the module through a function typed `@Nullable`.
       - `java:S8491`, a Javadoc comment with no declaration below it, which a method inserted between a comment and
         its method leaves.
       - `java:S1192`, a string literal repeated in one file: give it a constant.
       - `java:S4144`, two methods with the same body, also two parameterized tests that differ in their values only:
         make them one test, or give each the shape its case needs.
6. If `origin/main` moved in a path outside `.plan/orchestrator/`, or the pull request reports a conflict, merge it into
   the branch and pass gates 1 and 3 to 5 again. A move confined to the orchestrator ledger needs no merge: it brings no
   source, and the merge queue builds the merge. Before you enqueue, check the release hold: nothing may merge to `main`
   from a release cut until its run completes, because the release force-pushes to `main`, and on Path A the hold opens
   at the enqueue of the release pull request (`.claude/skills/release/SKILL.md`, ADR-0035; nothing enforces it). If a
   Release run is queued or in progress (`gh run list --workflow release`), or a pull request that changes the version
   in `.github/project.yml` is in the merge queue, do not enqueue: stop and tell the user. Then
   `ci pr merge-queue --pr-number <N>` and `ci pr wait-for-queue-settle --pr-number <N> --timeout 540`, until it settles
   `merged`. A `settle: timeout` with the pull request still in the queue is no failure, another pull request may be
   ahead of it: call it again. Confirm with `ci pr view` that the state reads `merged` with a merge commit. If the queue
   drops it, find out why, fix it, pass the gates again and enqueue again.
7. A pull request that touches `.github/project.yml` starts the Release workflow on merge: read its run afterwards
   (`gh run list --workflow release`, `gh run view`), confirm the `release / guard` job succeeded, record its
   decision, and confirm the run created no tag (`git ls-remote --tags origin` before and after). Never change
   `release.current-version` or `release.next-version`.

## After the merge

1. Do what the spec asks for after a merge. Then, from the main checkout: `git worktree remove <worktree>` (never with
   force), `git-workflow prune-local-and-remote-ref --project-dir . --head <branch>` for every branch of the plan,
   `git-workflow switch-and-pull --project-dir . --base main`. Never `git branch -D`.
2. Run `resolve` again for the current stamp. Write the landing file and send it with the inbox write command. It
   starts with this block, then short sections: Deliverables (with every pull request of the plan), Hypotheses,
   Findings, Decisions taken without asking (the commits no reviewer saw among them), Questions asked, Residue (what
   this runbook missed or got wrong, and what you left for a follow-up).

```landing-facts
schema=landing-facts/1
plan_id=<sender_id>
epic=<slug>
pr=#<N, the one that completed the plan>
merge_state=merged
cleanup_owed=false
deliverables_total=<n>
deliverables_done=<fully met>
total_tokens=unknown
harness=claude
model=<your exact model id; every model used, comma-separated>
effort=<the effort named in the call; not-named when it names none>
plugin_version=<from resolve>
steps=setup:done,implement:done,build-gate:done,self-review:<clear|budget-exhausted>,pr:done,reviews:done,merge:done
unresolved_review_threads=<from review-gate>
review_body_findings_total=<your own count>
review_body_findings_handled=<your own count>
sonar_open_new_issues=<the open count of the Gate 5 read at the final head>
```

3. Validate it: `plan-marshall:plan-orchestrator:orchestrator inbox landing-check --slug <slug> --message <name>`.
   The check counts `unknown` as missing: only `total_tokens` may be reported (the user reads the usage before and
   after the run). A `surface_delta` of `unmeasured` in its answer is no missing key.
4. Last, tell the user what the run taught that would improve this runbook, `CLAUDE.md` or `AGENTS.md`: each point with
   what it cost. Apply it only when the user asks, on a `chore/` branch.
