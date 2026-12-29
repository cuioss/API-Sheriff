# Step 0 — Move every container image pin to the latest (MANDATORY, both paths)

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

**A release is always cut on the latest version of every third-party container image, pinned by tag
and digest.** The release builds from `main` and from the tag it cuts there, so new pins have to be
**merged to `main` before the cut**. A re-run cannot pick them up afterwards.

Run the check on an up-to-date `main` (or a worktree cut from `origin/main`):

```bash
python3 .claude/skills/release/check-image-pins.py --repo .
```

| exit | meaning |
|------|---------|
| 0 | every pin is current — go to Step 1 |
| 1 | at least one pin is stale — repin as below |
| 2 | **could not determine** — a stop. An unresolvable reference is never a pass. |

It covers the `FROM` line of every tracked Dockerfile, the `image:` line of every tracked
`docker-compose*.yml`, the digest-pinned image literals in Java sources, and the Dockerfile build
args that hold a version: `K6_VERSION`, which follows the k6 image, and every arg a Go module is
installed at. A version arg or compose image variable it cannot attribute is exit 2. "Latest" is the newest release tag of the same
tag shape, with the digest it serves now. A tag it holds back is printed on a `HELD:` line with its
reason; report those lines to the user. It does not cover GitHub Actions pins (Dependabot), the
`API_SHERIFF_IMAGE` the compose sample runs (Step 10d), or image references written only in prose.

**To repin**, on a branch cut from `origin/main`, in its own PR (never inside the version-bump PR,
which skips bot review):

1. `python3 .claude/skills/release/check-image-pins.py --repo . --write`
2. Read the diff. The script rewrites references, not prose: search the tree for every old version
   number and update the comments and documents that state it. ADRs record history and stay.
3. Run both gates of `AGENTS.md`, _Before Every Commit_, then
   `python3 .plan/execute-script.py plan-marshall:build-maven:maven run --command-args "verify -Pintegration-tests -pl integration-tests -am"`.
4. Prove what that run does not start: build `benchmarks/Dockerfile.k6-dashboard`, start the
   comparison lane if the APISIX pin moved, and run the compose sample (`-Pcompose-sample`) if one of
   its pins moved.
5. Open the PR, get it merged, and wait for `main` to be green. Then run the check again.

**If a newer version breaks something, do not skip the step.** Fix the breakage, or put the question
to the user with `AskUserQuestion`. A tag the user agrees to hold goes into `HELD_TAGS` in the script
with its reason, so the exception is visible in review and printed on every later run.
