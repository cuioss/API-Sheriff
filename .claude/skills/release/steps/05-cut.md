# Step 5 — Cut the release

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

**Two paths, chosen in Step 1b. Steps 2, 3, 4 and 4a must have passed before either one.**

## Path A — merge the version-bump PR (the ordinary cut)

**This merge is the publishing act.** Everything gating it has already run.

**Record the pre-cut high-water mark first.** Run ids increase monotonically, so the newest existing
`Release` run id is what lets you tell *your* run apart from one that was already in flight:

```bash
PREV_RUN_ID=$(gh run list --repo cuioss/API-Sheriff --workflow "Release" --limit 1 \
  --json databaseId --jq 'first | .databaseId // 0')
echo "$PREV_RUN_ID"
```

Then merge the `chore/release_${RELEASE_VERSION}` PR, re-asserting in the same block that `main`
is still the commit Steps 3(vii) and 4 gated:

```bash
MAIN_SHA=<the SHA Step 4 echoed>   # re-declare it: this block is its own shell

git fetch origin main \
  || { echo "ERROR: could not re-read origin/main - the drift check did not evaluate" >&2; exit 1; }
test "$(git rev-parse origin/main)" = "$MAIN_SHA" \
  || { echo "STOP: origin/main moved since the Step 4 gate - restart Step 3" >&2; exit 1; }

gh pr merge <n> --repo cuioss/API-Sheriff --squash
```

> **NEVER pass `--delete-branch`.** `main` is merge-queue gated, so `gh pr merge` only **enqueues**.
> The flag removes the head ref out from under the queued entry and closes the PR **unmerged** while
> the command still reports success. Poll `origin/main` (or the PR `state`) to learn what actually
> happened; never trust the merge command's immediate output.

**Capture the run — bound to this merge, and failing closed when the match is not unique:**

```bash
PREV_RUN_ID=<the id the block above echoed>   # re-declare it: this block is its own shell

RUN_ID=$(gh run list --repo cuioss/API-Sheriff --workflow "Release" \
  --event pull_request --limit 20 \
  --json databaseId --jq "[.[] | select(.databaseId > ${PREV_RUN_ID}) | .databaseId] | \
    if length == 1 then .[0] else empty end")
test -n "$RUN_ID" \
  || { echo "STOP: no unique new Release run on the pull_request event - read the diagnosis below" >&2; exit 1; }
echo "$RUN_ID"
gh run view "$RUN_ID" --repo cuioss/API-Sheriff --json displayTitle,headBranch,headSha,event,url
```

> **Why there is no `--commit` filter here, unlike Path B.** A `pull_request` run is not keyed to the
> merge commit the queue produced, so filtering on `origin/main` would select nothing and the empty
> result would read exactly like a run that never started. The binding here is the high-water mark
> plus the `pull_request` event; the `gh run view` line is what turns that into an identification —
> confirm it names the version-bump PR before watching it.

**Now READ THE RUN. Do not infer the outcome from the merge having happened** — see *The guard has
been observed both firing and refusing* in [references/wiring.md](../references/wiring.md). One merge-triggered cut (`0.1.1`) and one refusal
(run `31256991225`) have been read off a run, so either outcome confirms a precedent rather than
replacing the reading:

| what the run shows | what decided it | published? |
|---|---|---|
| No `Release` run at all | The trigger did not match: the merge touched no `.github/project.yml` path, or the PR's base was not `main`. The `paths:`/`branches:` prefilter, not the guard | nothing |
| Run exists, `release` job **skipped** | The caller-side `merged == true` gate — the PR was closed **without** merging | nothing |
| Run exists, `release` ran, `publish-image` and `join` **skipped** on `released-version == ''` | **The central guard refused**: `release.current-version` did not change between the merge commit and its first parent, **or** a tag for it already exists. Both are correct refusals. The `release / guard` log line `Release guard: SKIP — …` names which condition refused | nothing |
| `release` succeeded and the two `publish-image` legs are running | The guard proceeded — **the release is being cut** | jars are, or shortly will be, irrevocable — go to Step 6 |

**Tell a correct refusal apart from a broken guard BEFORE reaching for a dispatch.** A dispatch on
top of a refusal you have not diagnosed publishes while the defect goes unreported:

```bash
git fetch origin main
MERGE_SHA=$(git rev-parse origin/main)   # the commit the merge produced
git show "${MERGE_SHA}:.github/project.yml"  | sed -n '/^release:/,/^$/p'
git show "${MERGE_SHA}^:.github/project.yml" | sed -n '/^release:/,/^$/p'
git ls-remote --refs --tags origin 'refs/tags/<version>'
```

- `current-version` **differs** between the merge commit and its first parent **and** no tag for it
  exists → the guard **should** have proceeded. **That is a broken guard. Stop.** Report it against
  `cuioss-organization`; do not substitute a local decision and do not paper over it with a dispatch.
- Otherwise the refusal was correct. Decide deliberately — with the user — whether the situation
  genuinely calls for Path B, and remember Path B is unconditional: it will publish whatever
  `current-version` currently declares.

## Path B — dispatch, deliberately

The fallback: recover a lane that failed after a correct guard decision, or cut a version whose
declaration already landed on `main`. The `release` job's `if:` confines a dispatch to
`refs/heads/main` — a dispatch from any other ref is skipped, silently. Past that ref test
**nothing central refuses on this path**: the operator is the only remaining gate, which is why
Steps 2–4a are not optional here either.

**Record the pre-dispatch high-water mark first.** Run ids increase monotonically, so the newest
existing `Release` run id is what lets the next step tell *your* dispatch apart from one that was
already in flight:

```bash
PREV_RUN_ID=$(gh run list --repo cuioss/API-Sheriff --workflow "Release" --limit 1 \
  --json databaseId --jq 'first | .databaseId // 0')
echo "$PREV_RUN_ID"
```

**Then re-assert that `main` has not moved, and dispatch in the same block.** The dispatch builds
whatever `main` points at *at dispatch time* — not the SHA Step 4 proved green. Between the Step 4
gate and this command, a merge-queue landing can move `main`, and the release would then publish an
unverified commit:

```bash
MAIN_SHA=<the SHA Step 4 echoed>   # re-declare it: this block is its own shell

git fetch origin main \
  || { echo "ERROR: could not re-read origin/main - the drift check did not evaluate" >&2; exit 1; }
test "$(git rev-parse origin/main)" = "$MAIN_SHA" \
  || { echo "STOP: origin/main moved since the Step 4 gate - re-run Steps 3(iii), 4 and 5" >&2; exit 1; }

gh workflow run "Release" --repo cuioss/API-Sheriff --ref main
```

(Equivalently, in the UI: **Actions → Release → Run workflow**, with *Dry run* left unticked — but
the UI has no drift check, so run the two guarded commands above first and dispatch immediately
after.)

⛔ **No `-f dry_run=true` here.** A dry-run dispatch skips the `release` job by design, so it cuts
nothing: it would build, sign and then delete scratch images while the release you meant to cut
never happens.

> **Why `--ref main` and not `--ref "$MAIN_SHA"`.** Dispatching at the gated SHA looks like the
> tighter fix, and it is the wrong one here — for three independent reasons:
> 1. **The signature identity is bound to the ref, and the accepted set is a single value.** Step 8
>    verifies the Cosign signature against a pattern accepting exactly one ref, `refs/heads/main`.
>    That value is the OIDC `job_workflow_ref` of the `join` job, which signs, so it changes with
>    the dispatch ref. A dispatch at a SHA does not match that pattern, so it produces a certificate this
>    runbook's own verification would reject.
> 2. **The release force-pushes to a branch.** `maven-release-plugin` commits the version transition
>    and the workflow force-pushes it to `main`; a dispatch at a detached SHA has no branch to push.
> 3. **`ref` is documented as a branch or tag name.** The workflow-dispatch API documents exactly
>    that, and SHA acceptance is at best undocumented behaviour. The single irreversible act in this
>    repository is the last place to depend on it.
>
> So the window is narrowed the other way: by **re-asserting the SHA immediately before the dispatch
> and aborting non-zero on drift**, which is what the block above does. It is narrowed, not closed —
> the residual is the few milliseconds between the `test` and the API call. The next step is what
> catches that residual: the `--commit "$MAIN_SHA"` filter means a run built at a drifted commit
> yields no match and stops the procedure.

**The dispatch publishes whatever `.github/project.yml` declares at `$MAIN_SHA`** — nothing central
will refuse it, including a re-release of an unchanged version. Step 3(iv) is the only thing standing
between that and a moved release tag.

Capture the run — **bound to this dispatch, and failing closed when the match is not unique**:

```bash
MAIN_SHA=<the SHA Step 4 echoed>            # re-declare both: this block is its own shell
PREV_RUN_ID=<the id the block above echoed>

RUN_ID=$(gh run list --repo cuioss/API-Sheriff --workflow "Release" \
  --event workflow_dispatch --commit "$MAIN_SHA" --limit 20 \
  --json databaseId --jq "[.[] | select(.databaseId > ${PREV_RUN_ID}) | .databaseId] | \
    if length == 1 then .[0] else empty end")
test -n "$RUN_ID" \
  || { echo "STOP: no unique new Release run for $MAIN_SHA - do NOT proceed" >&2; exit 1; }
echo "$RUN_ID"
```

> **Why the binding and the emptiness check are both load-bearing.** Selecting merely the *first*
> queued-or-in-progress `Release` run adopts whatever run happens to be active — an older release
> still finishing, or a colleague's dispatch — and then watches it as though it were yours. And an
> empty selection is worse than a wrong one: `gh run watch "$RUN_ID"` with `RUN_ID` unset does not
> fail cleanly, so a silent miss becomes a confident watch of the wrong thing. Requiring **exactly
> one** run that is newer than the high-water mark, on the `workflow_dispatch` event, at the SHA
> Step 4 gated on, is what makes the identification provable. **The check exits non-zero, so the
> block stops there** — find the run in the Actions UI and confirm which dispatch it belongs to
> before watching anything. A brand-new run can take a moment to appear; re-run the selection once
> before treating an empty result as a real miss.
>
> **An empty selection has a second meaning, and it is the serious one.** Because the filter is
> `--commit "$MAIN_SHA"`, a run that exists but was built at a *different* commit does not match
> either. That is the residual of the pre-dispatch drift check above: it means `main` moved inside
> the last few milliseconds and the release is publishing an unverified commit. Check the Actions UI
> for a `Release` run newer than `$PREV_RUN_ID` at *any* commit before concluding the dispatch
> simply has not appeared yet — and if one exists at another SHA, treat it as an in-flight
> unverified release and cancel it immediately.
