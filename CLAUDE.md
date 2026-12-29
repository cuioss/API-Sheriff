# CLAUDE.md

@AGENTS.md

The sections below are specific to Claude Code and plan-marshall.

## Maven Runs Through the Executor

Where `.plan/execute-script.py` exists, run every Maven build through it, never `./mvnw` or `mvn`
directly; the executor supplies the wrapper. `AGENTS.md` and the skills write `./mvnw <arguments>`:
pass those arguments as `--command-args`.

```bash
python3 .plan/execute-script.py plan-marshall:build-maven:maven run --command-args "verify -Ppre-commit" [--project-dir <path>]
```

- `--project-dir` builds another checkout (an ad-hoc worktree, for instance) without `cd`-ing into
  it. A worktree has no executor of its own, because the file is untracked.
- Use a 10-minute Bash timeout (600000 ms) and read the TOON result (`status`, `errors[]`,
  `warnings[]`, `log_file`) rather than the exit code. A compiler warning's file and line are on the
  `warnings[]` row.
- Without the executor (the `@claude` job in CI, a clone without plan-marshall), run `./mvnw` as
  written.

## Build Gate Map

`build.map` in `.plan/marshal.json` decides which footprints get the quality gate. Its entries for
`Dockerfile*`, `docker-compose*.yml`, `*.css` and `*.ts` are hand-added, and a re-seed erases them.
When `BuildGateCoverageContractTest` fails, re-add the entry instead of deleting the test. A change
to `.plan/marshal.json` triggers no CI build, so gate a commit that touches `build.map` yourself,
whatever `build-decision` says. Details: `doc/development/build-gate-discipline.adoc`.

## Review Threads and Post-Merge

- To assert there are no unresolved threads:
  `python3 .plan/execute-script.py plan-marshall:tools-integration-ci:ci pr comments --pr-number <n> --unresolved-only`.
  Count only rows with a non-empty `thread_id`; `review_body`, `review` and `issue_comment` rows
  have none and stay listed.
- A plan-marshall plan reports the merge and stops there: checking the post-merge runs is the
  orchestrator's job.

## Files and Tools

- `.plan/temp/` is covered by the `Edit(.plan/**)` permission, which applies to Write too.
- Use Edit, Read and Write instead of `echo` or `cat`, and Glob, Grep and Read instead of `find`,
  `grep` or `ls` where the session has them.
