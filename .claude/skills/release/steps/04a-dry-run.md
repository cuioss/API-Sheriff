# Step 4a — Rehearse the image lane with a dry run (MANDATORY, both paths)

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

**A release publishes to Maven Central first, irrevocably, and only then runs the image lane.** A lane
that is broken *today* therefore leaves a partial release: jars out, no image. The dry run runs the
**same lane** — both legs with their full integration-test suites, the Trivy gate, the push, the smoke
test, the join with its index assertions — *without* the release, and deletes everything it pushed. It
is the only rehearsal there is, and it costs an hour or two of runner time against a partial release.

**Why this is mandatory rather than "when the lane changed".** Two inputs of the lane move with no change
in this repository, so `main`'s green checks say nothing about either:

- **The vulnerability database.** The scan gate fails on HIGH and CRITICAL findings, unfixed ones
  included. A base image pinned by digest stays byte-identical while new CVEs are filed against its
  packages. At the 0.2.5 cut two HIGH `libssl` findings appeared that way, in the base image's amd64 and
  arm64 variants alike: the arm64 leg's gate failed (and `fail-fast` cancelled the amd64 leg) *after*
  the jars were published. A dry run on the cut day would have failed the same gate with nothing spent.
- **The runner images.** `ubuntu-latest` moved to ubuntu-26.04, whose Docker image store pushed an image
  *index* where the lane requires a plain manifest. A dry run of the 0.2.6 lane found it; a release would
  have found it after Central. The labels are pinned now (Step 3(i), item 5) — and moving them is itself a
  reason to rehearse.

**Only the user can waive this step**, with `AskUserQuestion`, and the waiver is recorded in the Step 12
report. "The lane has not changed" is not a waiver: it is the reason the step exists.

## Which ref to dispatch from

- **From `main`, by default.** It proves the tree that will be released. A dry run dispatched from `main`
  **does not sign**: a signature made from `refs/heads/main` would satisfy the published operator
  identity whatever the run was for, so the join skips signing and its verification and says so in a
  notice. That is expected, not a defect.
- **From the branch, when the cut depends on a change to the lane** — `release.yml`, the Dockerfile, a
  runner label, the base-image pin, a `.trivyignore`, the integration-test stack the legs run. A dispatch
  runs the workflow definition of the ref it is dispatched from, so the branch proves its own change
  before it merges, and signing and verification run under the branch's identity. Merge the change, then
  rehearse again from `main`: the lane that releases is the one on `main`.

## Dispatch and capture

Run this after Step 4 has gated `$MAIN_SHA`. Record the high-water mark first, then dispatch, then bind
to the run — the same discipline as Step 5 Path B, and for the same reason:

```bash
PREV_RUN_ID=$(gh run list --repo cuioss/API-Sheriff --workflow "Release" --limit 1 \
  --json databaseId --jq 'first | .databaseId // 0')
echo "$PREV_RUN_ID"
```

```bash
MAIN_SHA=<the SHA Step 4 echoed>   # re-declare it: this block is its own shell

git fetch origin main \
  || { echo "ERROR: could not re-read origin/main - the drift check did not evaluate" >&2; exit 1; }
test "$(git rev-parse origin/main)" = "$MAIN_SHA" \
  || { echo "STOP: origin/main moved since the Step 4 gate - re-run Steps 3(iii), 4 and 4a" >&2; exit 1; }

gh workflow run "Release" --repo cuioss/API-Sheriff --ref main -f dry_run=true
```

(From a branch: `--ref <branch>` and no drift check against `$MAIN_SHA`.)

```bash
PREV_RUN_ID=<the id the first block echoed>   # re-declare it: this block is its own shell

RUN_ID=$(gh run list --repo cuioss/API-Sheriff --workflow "Release" --event workflow_dispatch --limit 20 \
  --json databaseId --jq "[.[] | select(.databaseId > ${PREV_RUN_ID}) | .databaseId] | \
    if length == 1 then .[0] else empty end")
test -n "$RUN_ID" \
  || { echo "STOP: no unique new Release run - find it in the Actions UI before watching anything" >&2; exit 1; }
echo "$RUN_ID"
gh run view "$RUN_ID" --repo cuioss/API-Sheriff --json displayTitle,headBranch,headSha,event,url
```

Confirm `headBranch`/`headSha` are what you dispatched. A new run can take a moment to appear; re-run
the selection once before treating an empty result as a miss.

## Wait

The lane takes up to **90 minutes per leg** (the two native compiles dominate; the legs run in
parallel). That is past the foreground limit of one Bash call, so wait in the background and read the
result when it completes — do not poll:

```bash
RUN_ID=<the id the previous block echoed>   # re-declare it: this block is its own shell
test -n "$RUN_ID" || { echo "STOP: RUN_ID is empty - gh run watch would not fail cleanly" >&2; exit 1; }
gh run watch "$RUN_ID" --repo cuioss/API-Sheriff --exit-status > /dev/null 2>&1
echo "watch exit: $?"
```

Run that with `run_in_background`; `--exit-status` makes a failed run a non-zero exit.

## Read the result — green is a conjunction, not a colour

```bash
RUN_ID=<the id the previous block echoed>   # re-declare it: this block is its own shell

gh run view "$RUN_ID" --repo cuioss/API-Sheriff --json status,conclusion,jobs \
  --jq '{status,conclusion,jobs:[.jobs[]|{name,conclusion}]}'

gh run view "$RUN_ID" --repo cuioss/API-Sheriff --json status,conclusion,jobs --jq '
  .status == "completed" and .conclusion == "success"
  and ([.jobs[] | select(.name | startswith("Build, test and push the")) | select(.conclusion == "success")] | length) == 2
  and ([.jobs[] | select(.name | startswith("Join the tested digests")) | select(.conclusion == "success")] | length) == 1
  and ([.jobs[] | select(.name | startswith("Delete the package versions")) | select(.conclusion == "success")] | length) == 1
  and ([.jobs[] | select(.conclusion != "success" and .conclusion != "skipped")] | length) == 0' \
  | grep -qx true \
  || { echo "STOP: the dry run is not green - both legs, the join and the cleanup must all have succeeded" >&2; exit 1; }
echo "OK: dry run ${RUN_ID} green"
```

Expected shape: the `release` job **skipped**, both `Build, test and push the <platform> image` legs,
`Join the tested digests into the signed release index` and `Delete the package versions this dry run
created` all `success`. A green **cleanup** is part of the result: it means the dry run left no package
version behind. A red one names what to delete by hand in the package settings.

## When the dry run is red

**Nothing was published, so nothing is burnt — the version is still free.** That is the point of the
step. Classify, fix, and rehearse again:

| what failed | what it means | next |
|---|---|---|
| a leg's **Trivy gate** on a base-image CVE | the finding a release would have hit | [references/partial-release.md](../references/partial-release.md) § *If the scan blocks on an unfixable base-image CVE* — re-pin, or the user-approved `.trivyignore`; land it on `main`; return to Step 3 |
| a leg's push, plain-manifest check or smoke test | the runner, the Docker store, or the registry | read the leg's log; if the cause is a runner or an action, pin it and land that on `main` |
| the integration-test suite | a defect in the tree | fix on `main`, return to Step 3 |
| a registry timeout, a runner flake | transient | **Re-run all jobs**, or dispatch a new dry run — **not** *Re-run failed jobs*: the cleanup of an attempt deletes every digest it recorded, so a failed-jobs re-run's join looks for a green leg's digest that is already gone |
| the cleanup | package versions left behind | delete what it names in the package settings; a leftover `dryrun-<run_id>-<attempt>` tag harms no consumer |

## After a green dry run: has `main` moved?

The dry run took an hour or more, and the Step 3 assertions are about to age. Re-read `origin/main`:

```bash
git fetch origin main && git rev-parse origin/main   # compare with $MAIN_SHA
```

- **Unchanged** — continue to Step 5, which re-asserts it again immediately before the cut.
- **Moved** — re-run Steps 3(iii), (iv), (vii) and Step 4 on the new SHA. **Rehearse again** if the move
  touched anything the lane builds or runs — `api-sheriff/`, `integration-tests/`, a Dockerfile,
  `release.yml`, a pin, a POM; a move that only touched documentation does not need it.

Report the run id and its result in Step 12.
