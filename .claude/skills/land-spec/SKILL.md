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
- a required check that cannot run because a service outside the project is down (_Gates_ 3);
- a failure you cannot fix;
- an active release hold (_Gates_ 6).

Run the inbox read command before you ask: the answer may be there already.

Ask about a "Done when" as soon as you know that it cannot be met as written, at the latest when the findings of gate 2
are in, and submit a build first, so that it runs while the question waits. One run knew it before its pull request was
open and asked only when every gate was green: five merges landed on `main` before the answer, and every gate was passed
again.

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
  `gh run list` and `gh run view`, read-only. `gh run watch <id>` waits for one, and `ci checks rerun --run-id <id>`
  starts such a run again too.
- Builds: only as under _Builds_, never `./mvnw`. Never `install`: a compile check uses `compile`, so `~/.m2` receives
  no SNAPSHOT of this branch.
- Sonar: `plan-marshall:workflow-integration-sonar:sonar read_open_issues` for the open findings and
  `plan-marshall:workflow-integration-sonar:sonar_rest gate-status --project <key> --pr <N>` for the conditions of the
  quality gate. `read_open_issues` leaves out the message of a finding; `sonar_rest search --project <key> --pr <N>`
  gives it.
- Edit, commit and push only in the worktree. Never `git stash`. Never edit the spec or anything under
  `.plan/orchestrator/`. Never read a token or credential file.

## Setup

1. Read `<spec>` fully. Ignore its Hand-Off Command; translate "verify-at-outline" to "before you build on it". Count
   the files its surface and citations touch: a reviewer refuses a pull request above 100 files, so when the estimate
   passes it, plan the split now (code, tests and every document with new text first; the files whose only change is a
   version or a citation second). A split runs like this:
   - Do the whole work on the first branch. Then one commit returns the files of the second part to the state of
     `main`; keep their list and their diff in the progress directory.
   - Before the first push, search the first part for what only the second one brings: links to its new files and its
     rows in a register or a traceability table. Two such leftovers have cost a commit of their own.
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
   `spec_differ: true` says that the copy you were given and the one `spec_source` names differ: compare them, and name
   in the landing a difference that is more than wording. Use its names unchanged: the inbox commands take the
   `sender_id` (`rb-<plan>`), not the plan id, and `review-gate` takes the `bot` value of `required_bots`
   (`coderabbit`), not the login of the account (`coderabbitai`). Its commit trailer is used only where the instructions
   of the session allow attribution lines: decide it before the first commit.
4. The main checkout must be clean. `git fetch origin main`, then
   `plan-marshall:workflow-integration-git:git-workflow worktree-create --plan-id <plan> --branch <feature|fix|chore>/<plan> --base origin/main`,
   and push the branch.
5. Run the inbox read command: now, before every question to the user, before you rerun a check that failed for a reason
   outside the change, and before merging. Answer every item. A decision of the user can arrive there while you work.

## Builds

`plan-marshall:build-maven:maven run --command-args "<goals>" --project-dir <worktree>`, with a Bash timeout of 600000.

- Before the first build, record both:
  `plan-marshall:build-server-client:build_server preflight --project-path <worktree>` (`ready|disabled|down`) and
  `plan-marshall:runbook-lane:runbook_lane build-routing --worktree <worktree>`.
- Pass no `--execution-mode`: the default sends the build to the build server when it is `ready`, else runs it
  in-process. Only if `build-routing` answers `in_process`, pass `--execution-mode in_process`.
- Pass no `--timeout` but where this section names one. The build then runs under the bound the project has learned for
  that command (the measured duration with a margin, kept for all worktrees in the run configuration of the main
  checkout), which fits the long `verify -Ppre-commit` as well as a short one. An explicit `--timeout` replaces the
  learned bound, also with a lower one: the one number `resolve` gives is below the duration of `verify -Ppre-commit`
  and ends it as `timeout`.
- `running` or `queued` with a `job_id` is the normal answer for a build longer than 300 s, not a failure: the call is
  a bounded wait. Re-attach with `plan-marshall:build-server-client:build_server wait --job-id <id> --bound 540`, again
  until the status is terminal. Never background a routed build and never start it a second time.
- A terminal `timeout` means the build ran past its bound. That happens for a command the project has not measured (the
  default is 300 s), for a measured one the plan has made longer, as a new module does, and for any command while other
  builds load the machine, as a second session does: the bound comes from a measured duration, which a loaded machine
  exceeds. Run it once more with an explicit higher `--timeout`; the end of the log says whether a test had failed by
  then: a failed test is a failure to fix before the retry, never one a green retry passes over. Never blindly retry a
  `killed` one.
- One wait per Bash call: a build, a `build_server wait`, a `ci checks wait` or a `wait-for-queue-settle` is the only
  waiting command of its call. Two of them in one call run past the Bash timeout of 600000, and the call goes to the
  background.
- Every full build can wait in the queue behind builds of other sessions: ten of them waited up to 15 minutes each in
  one run, over an hour together. So make each one count: collect the fixes you already know of into one commit before
  you submit it, and use the tests of one module (below) in between. The client has no verb to cancel a build, queued or
  running. Do not edit the worktree while one runs: its result would belong to no commit, and the gate's rewrites would
  mix with your edits. Reading, and a reviewing agent that edits nothing, can go on beside it.
- Run one heavy build at a time on the machine: parallel ones have exhausted its memory, and the kernel then kills a
  build (on Linux, `dmesg` names the process). Before a full build, look for Maven and native-image builds of other
  sessions and at the free memory (`free -m`, on macOS `vm_stat`). Say by message that you start one, so that a session
  that looks at the same moment does not start a second. When another session is building, agree the order with it by
  message (`ListAgents`, `SendMessage`), wait for its answer, and write to it when you are done. Never stop a build you
  did not start.
- On a loaded machine, start `"verify -Ppre-commit"` with `--timeout 1800` at once, in-process as a background command
  of Bash (below): when an earlier build of this session was `queued`, when `uptime` shows a load above the number of
  cores (`getconf _NPROCESSORS_ONLN`), or when you know that other builds run. The learned bound comes from a quieter
  machine and has ended such a build as `timeout` with no test failed, at 597 s, which cost the whole build once more.
- `timeout_source: floor` in a result says that the measured duration was short and the least bound applied, 300 s for
  Maven: a `verify -Ppre-commit` measured at 80 s ended there at a load of 58. An in-process retry with a bound above
  540 runs as a background command of Bash, because the Bash timeout of 600000 ends it in the foreground; a routed build
  is never backgrounded.
- A run of the tests of one module takes a `--timeout` from the start too:
  `"test -pl <module> -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=<pattern>" --timeout 900`. Without `-am` the
  modules below come from `~/.m2`, stale or missing, and the build does not compile; with it, the surefire flag lets
  their tests pass without a match. `-Dtest` applies to every module of the reactor: name the classes of this module by
  its package (`<package as path>/**/*Test`), not by a bare class name a module below may match too. The flag also lets
  the module itself pass without a match: read the test count at the end of the log, and a run that ran no test of the
  module tested nothing. The command is not measured, so the default bound of 300 s ends it as `timeout`. In-process,
  the Bash timeout of 600000 ends it first: give it `--timeout 540` there. Before a commit, name the module's whole base
  package, not only the package you work on: tests that check the whole module, as of assertion messages, builders or
  test doubles, can lie in another package, and tests green in their own package have failed there, which cost three
  more runs. When a green log shows no count, read it in `<module>/target/surefire-reports/`.
- Read `status`, `errors` and `log_file` of every result. The answer of `build_server wait` holds no test count: it is
  at the end of the log `log_file` names. There, `status: success` says only that the wait worked: the result of the
  build is `job_status`.
- Indent a wrapped line of Java as the gate does, 8 columns from the start of its statement and no deeper. The two lines
  it moved in one run stood deeper: the `:` of a wrapped conditional, and a chained call inside an argument. Each cost a
  commit of its own and a gate run whose result belonged to the commit before.

## Rules

- Meet every "Done when" as written. Do not merge, narrow or reword one.
- Confirm or refute every HYPOTHESIS by reading code, and record `file:line`. A premise of the spec that is false is
  corrected in your work and named in the landing; it is not a reason to stop.
- Evidence is something you ran and read. Where a fix needs a test, see the test fail without it first: write the test
  and run it before the fix. When the fix is there already and you disable it for that run, note in the progress file
  which files you are about to put in that state before you change them, and remove the note when they are restored:
  after a compaction or a restart nothing else says that the sources are not the ones to commit. A restart that finds
  the note restores those files before anything is committed.
- Read why a test fails before the fix: only the assertion the fix is to meet counts, not an error of the test itself (a
  wrong cast, a wrong literal), which is corrected and run again before the fix. This holds for every test a "Done when"
  names, a browser test included.
- A value a test expects from a library or a tool, such as the class of an exception or the number of calls it makes, is
  read from a run before it is asserted: write the assertion, run the test, and take the value the run shows when it is
  the right behaviour. Two guessed values have cost a run of the tests each.
- Evidence holds for the pull request body and for every reply too: check a commit id against `git log` and a statement
  about behaviour against the code before you post it, one about a tool outside the repository against a run of that
  tool, and bring the body up to date after every push. A count is such a statement: take the number of keys, routes or
  tests from a command that counts them, not from memory.
- A document that must name the pull request before it exists, as a line that names the fix does, takes the next free
  number: the highest number among issues and pull requests plus one
  (`gh api "repos/cuioss/API-Sheriff/issues?state=all&per_page=1" --jq '.[0].number'`). Compare it with the number
  `ci pr create` returns, and correct it in the next push when another pull request took it.
- A defect you fix, your own find or a reviewer's, is searched for in the rest of the spec's modules. Fix every place
  with the same pattern in the same pull request; leave one as residue only when it would break the file limit.
- A result shape the spec fixes is closed: when a reviewer asks for a member it does not have, do not add it. Answer the
  finding with that reason and name it in the landing's Residue; the shape changes in the specification first.
- A lock order, stated by the spec, an ADR or you, is checked against every place that takes one of the locks, also in
  the classes called while a lock is held. A deadlock fix and its ADR rested on an order another class broke at every
  start: it cost a major review finding, a second design and another round of all gates.
- A fix that adds a path of its own is new code: test it as you test the first version, with a repeated call, a write
  that stopped half way and a neighbour it cannot read. A lookup added for one finding answered a half-written entry as
  complete and failed on an unreadable one: it cost a further review and another round of all gates.
- A fix for a review finding is held against the sentences of the spec and the specification that govern the lines it
  changes, before it is committed, with a test for the case they name. When it changes behaviour, search the Javadoc,
  the ADRs, the developer documentation and the specification for the old rule and correct every place in the same
  commit. One fix broke a rule of the spec, and another left the old order in a Javadoc comment and an ADR: each cost a
  further push with all gates.
- Keep the progress file current: decisions, evidence, what is done. After a restart or a compaction, read it.
- Before a deliverable, load the skills and the persona its `Skills:` and `Persona:` lines name
  (`plan-marshall:persona-<name>`). Note in the progress file which are loaded and which are still to load: after a
  compaction the rest is easily forgotten.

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
   - A rewrite of whitespace alone needs no further build: when `git diff -w` shows nothing and no changed line lies in
     a string literal, a text block or a resource file, commit it and go on, since the compiled code is the same. Most
     rewrites are of that kind, the indentation of a wrapped line.
   - Look at rewritten comparisons of floating-point numbers: `!(x > 0.0)` became `x <= 0.0`, which lets NaN through, in
     two classes. Write `Double.isNaN(x) || x <= 0.0`, which keeps the meaning of the original, with a test for NaN.
   - Fetch and read `git log --oneline HEAD..origin/main` in a call of its own, merge it when it moved, and submit the
     build in a later call: a call that fetched, counted and built in one chain started a build of 11 minutes on a head
     already behind.
2. Have one fresh agent, with `plan-marshall:persona-code-reviewer` loaded, check the diff against every "Done when" and
   against the Sonar rules gate 5 lists as shown by no local build. When the change adds state that is kept from one
   call to the next, ask it also for every place that state is dropped or rebuilt, and for what each leaves behind when
   a call ends early. It reports and does not edit. Fix what holds.
   - Run this review before the first full build of gate 1, on a commit whose module tests are green: its findings
     change the head, and a build made before them is spent.
   - When the change adds a rule that refuses something (lint, an architecture test, a validation), ask the agent also
     for inputs that mean the same and pass: another case or unit, an escape, a computed value. Each is planted in a
     test, and seen to pass the rule before the fix.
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
   - Before that one rerun, read the answer of the service in the log of the job, and ask the service itself whether it
     answers again (`curl -s -o /dev/null -w '%{http_code}' <the URL from the log>`) or read its status page: during an
     outage of the JDK provider (HTTP 403 in `setup-java`) a rerun was spent for nothing. While it reports an outage, do
     not rerun, never in a loop, and do not change the build or the CI matrix to get around it. Finish the other gates
     and look at `main` for a pull request that brought a way around it, then ask the user with the options and what
     each costs. The merge queue builds the same checks, so it is no way around a red one.
   - No checks at all on a new head mean a conflict with `main`, on which the workflows do not start: read `mergeable`
     of the pull request and merge `main` (6.) instead of waiting.
   - A job that runs far longer than its earlier runs hangs or is slow: cancel its run and, when the cancel has no
     effect, force it (`gh api -X POST repos/cuioss/API-Sheriff/actions/runs/<id>/force-cancel`), then use the one
     rerun. Before it, read the log of the job, and in it the gaps between the times, before you look for a deadlock:
     `gh api --allow-escape-sequences repos/cuioss/API-Sheriff/actions/jobs/<job id>/logs`, a 404 until the job has
     ended, which took five minutes after a cancel. One job cancelled at 41 minutes, which takes 12 as a rule, had lost
     the time where Maven resolves dependencies; another ignored the cancel and left no log.
   - When the reviewer did start on its own, fix its findings and those of the first Sonar read in one push.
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
     `review_complete_after_handling` and its review is on record. When you merge on such a review, name in the landing
     the commits no reviewer saw. A spec that asks for the reviews of the final head is stricter and wins: then, unless
     its review of that head is on record, trigger the review again after the last push and wait for it, whatever
     `resolve` says.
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
   - Post the replies one after the other, each after the answer of the one before: replies sent in parallel ended in a
     pending review nobody else sees, and one was lost. The error names its id; `ci pr submit-review --review-id <id>`
     publishes it. Afterwards check that `ci pr reviews` lists none of yours as `PENDING`.
   - Resolve a thread only after the reviewer has answered your reply, and read that answer: three fixes in threads
     resolved right after the reply were incomplete, which cost another round of the gates. When no answer has come by
     the end of one `ci pr wait-for-comments`, resolve the thread, and read a later answer all the same.
   - A reviewer also answers in a thread you have resolved, often within a minute, and `review-gate` counts that thread
     as handled: it has reported `all_handled` while such a reply said, rightly, that a fix was incomplete. After every
     push and once more right before `ci pr merge-queue`, list `ci pr comments` without `--unresolved-only` and read
     every reply of a reviewer that is newer than your last answer in its thread. A reply that holds is a finding like
     any other.
   - `review-gate` can keep a thread you answered and resolved as `thread_concern_remains`: it reads the last comment of
     the reviewer in the thread, and an edit of its first comment ("Addressed in commit …") does not count. Ask the
     reviewer in the thread (`@coderabbitai`) to verify the commit; its answer clears the gate.
   - Before you follow a comment that asks for another wording or behaviour, look for the place in the sources the plan
     implements: the spec, the design documents and the finding itself in the assessment or report the spec cites, not
     the spec alone. Where they ask for what the change does, keep it and answer with the place. A comment followed
     without that look undid a finding of the plan and cost a pull request of its own.
   - CodeRabbit's review body holds findings that `review-gate` has counted as 0 in its sections "Architecture Findings"
     and "Additional comments", the second within "Inline Comments" although no thread exists.
   - A review of CodeRabbit without a finding leaves no entry in `ci pr reviews`. Its status comment shows it: the line
     "Last reviewed commit" names the head, and the check `CodeRabbit` reads as passed and not as skipped. Look there
     before you take the review for missing and trigger it again.
   - A reviewer that reviews every push (CodeRabbit) posts a new review about ten minutes after each one. Its body holds
     findings on the whole change, not only on the push, and findings it was answered on before. Read it before you
     start a long build for that push: a fix it calls for then shares the run with the one you pushed. Answer a repeated
     finding by naming the earlier answer.
   - Collect every fix of a review, wording included, into one push. With a limit of one review per hour (CodeRabbit)
     and a spec that asks for the review of the final head, each further push can cost up to an hour.
   - CodeRabbit's rate limit holds for the whole account, one included review per hour, so a review of another session's
     pull request uses it up too: two refused triggers cost about two hours.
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
     - So does a fix: hold the lines you write for a review or a Sonar finding against the list below as well. Two new
       findings, one of them of the type bug, came from such fixes and turned the quality gate red.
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
       - `java:S9068`, `@Singleton` on a bean or a producer: use `@ApplicationScoped`, or, where the type takes no
         client proxy (a record, a final class) or must exist at start, keep `@Singleton` and give the reason in a `//`
         comment on the line above the annotation.
       - `java:S5738`, a use of an API that is deprecated for removal, as `io.quarkus.arc.DefaultBean` is: move to its
         replacement.
       - `java:S5998`, of the type bug, a regular expression that repeats a group: check the form with a character class
         and plain string tests.
       - `java:S6916`, an `if` inside a `case` of a `switch`: a guard (`case … when`), or the conditions without a
         `switch`.
       - `java:S1130`, a `throws` clause for an exception the method cannot throw, as `throws Exception` on a test:
         remove it.
       - `java:S2637`, of the type bug, a `@Nullable` value that reaches a non-null type, also through `Optional.map`
         over a nullable accessor or an accessor read twice: read it once into a local variable and branch on that.
       - `java:S4449`, a value that can be null passed to a parameter that is not `@Nullable`: check the value before,
         or declare `@Nullable` where null is meant.
       - `java:S6213`, a lambda parameter or local variable named `record` or another restricted identifier: rename it.
       - `java:S1871`, two branches of an `if` or a `switch` with the same body: join their conditions.
       - `java:S6126`, a concatenated string of several lines: write a text block.
       - `java:S6885`, `Math.max` around `Math.min`: use `Math.clamp`. Its first parameter is a `long`, so an `int`
         subtraction passed there is `java:S2184`, of the type bug: cast one operand,
         `Math.clamp((long) a - b, low, high)`.
       - `java:S135`, more than one `break` or `continue` in a loop: give the body a method of its own that answers
         whether to go on.
       - `java:S3457`, a `\n` in a format string: where the text needs `\n` on every platform, join the lines
         (`String.join("\n", …)`) instead of formatting them.
       - `java:S8786`, a regular expression that backtracks, such as `\s*(.*)`, where both parts match the same
         characters: drop the first and strip the group in code.
       - `java:S1117`, a local variable with the name of a field: rename the variable.
       - `java:S127`, a loop counter changed in the body of its `for`: use a `while` loop.
       - `java:S1643`, a string put together with `+=` in a loop: use a `StringBuilder` or a joining collector.
       - `java:S2677`, a `read` whose result is not used: use the result.
       - `java:S2692`, `indexOf(…) > 0`, which leaves out a match at the start: compare with `>= 0` or `== -1`, or say
         with another method that the start is meant to be left out.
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
   - After a merge of `main`, read what it changed in the main sources of the modules your change calls, also when it
     merged without a conflict and every test stays green: a default or a contract that changed there can take the
     reason from a decision of the plan.
   - Gate 1 after such a merge is the same as before it, with the builds the rules add: a green quality-gate run that
     rewrote nothing takes no plain `verify` on top.
   - `main` can move faster than a full round of local builds: it moved three times in one run, and each time the builds
     started again. So when the head before the merge had passed gate 1, push the merge as soon as the tests of the
     modules it touches are green, and run gate 1 beside the checks and the review. Enqueue only when gate 1, the checks
     and gate 5 are all met at that same head; a file gate 1 rewrites or a failure it finds is a new head.
   - After every merge of `main`, look for an ADR number taken twice: git reports no conflict for two files of different
     names. This lists them:
     `git ls-files | grep -E 'doc/adr/[0-9]{3,4}-[^/]*$' | sed -E 's#^doc/adr/([0-9]{3,4})-.*#\1#' | sort | uniq -d`.
     Give your own ADR the next free number and correct its heading and every citation of it, the text of the links
     included; the citations of the other ADR of that number stay. Look once more after your own merge: two pull
     requests in the queue at the same time can still take one number, and the later one is then renumbered in a pull
     request of its own.
   - When the queue drops it for a reason outside the change, as a run cancelled at the time limit of its job while
     Maven still downloaded, before any test ran, nothing is fixed: enqueue again, and pass the gates first only if
     `main` moved.
7. A pull request that touches `.github/project.yml` starts the Release workflow on merge: read its run afterwards
   (`gh run list --workflow release`, `gh run view`), confirm the `release / guard` job succeeded, record its
   decision, and confirm the run created no tag (`git ls-remote --tags origin` before and after). Never change
   `release.current-version` or `release.next-version`.

## After the merge

1. Do what the spec asks for after a merge. Then, from the main checkout: `git worktree remove <worktree>` (never with
   force), `git-workflow prune-local-and-remote-ref --project-dir . --head <branch>` for every branch of the plan,
   `git-workflow switch-and-pull --project-dir . --base main`. Never `git branch -D`. When the main checkout is on a
   branch that is neither `main` nor one of this plan, another session works there: leave the checkout as it is, skip
   `switch-and-pull` and name that in the landing.
   - Read the workflow runs of the merge commit on `main` until they are done
     (`gh run list --branch main --commit <merge commit>`, `gh run watch <id>`): a green merge queue does not make them
     green, and a failed build on `main` has skipped the deploy after it. A run that is missing right after the merge
     may not exist yet: list them again after a minute, and once more after five, before you take the list as complete.
     Read the log of a failed run. A failure your change caused is yours to fix, in a pull request of its own that
     passes the gates. One from outside the change is run again once (`ci checks rerun --run-id <id>`); an unstable test
     is named under Residue with its cause as far as you read it. A run still red stands first under Residue and in what
     you tell the user.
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
