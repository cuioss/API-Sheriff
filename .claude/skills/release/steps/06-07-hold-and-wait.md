# Step 6 — Hold the quiescence window

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

**From the cut until the run completes, nothing merges to `main`** — on Path A that window opens when
the version-bump PR is **enqueued**, not when the run starts, because the queue can land another
entry behind it while the release is still running. This is point 3 of the (iii) mitigation and is
not optional: the release force-pushes to `main` twice. **It is also the half with no mechanism
behind it:** the pre-cut mechanisms of (iii)-2 cover only the window before the cut, and nothing in
the repository rejects a merge landing inside this one. Holding it is on you.

# Step 7 — Wait for the run

```bash
RUN_ID=<the id Step 5 echoed>   # re-declare it: this block is its own shell

test -n "$RUN_ID" || { echo "STOP: RUN_ID is empty - gh run watch would not fail cleanly" >&2; exit 1; }
gh run watch "$RUN_ID" --repo cuioss/API-Sheriff
```

Three jobs, and they fail differently:

- The **`release` job** publishes to Maven Central. Once it is green, **the jars are irrevocable.**
- The **two `publish-image` legs** (`timeout-minutes: 90` each, in parallel) each run the
  integration-test suite on their own architecture, which performs a **GraalVM native compile** —
  the dominant and most variable term. A long wait here is the native compile or Maven Central
  propagation, not a hang. The arm64 leg runs on `ubuntu-24.04-arm`; a leg that sits queued with no
  runner is a runner-availability problem, not a build problem.
- The **`join` job** starts only once both legs are green, and takes minutes: it assembles the
  index, signs and verifies three digests, and only then writes the release tags.

**If an image job fails after `release` succeeded**, you have a partial release: go to
[references/partial-release.md](../references/partial-release.md) and **classify the failure before touching
anything** — a re-run replays the original inputs and only helps a transient failure, and it is
re-run per job, a leg or the join. **Do not re-run the whole workflow.**
