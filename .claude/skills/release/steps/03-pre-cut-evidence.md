# Step 3 — Re-assert the pre-cut safety evidence (MANDATORY)

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

The plan that authored this skill recorded a baseline and the method. **Items (i), (iii) and (iv)
are TIME-VARYING — they were true at the SHA they were recorded at, not forever. Re-assert all three
here, at cut time. Do not inherit them.**

Item (vii) is time-varying too.

**On Path A every item in this step runs BEFORE the merge**, because the merge is the release. On
Path B it runs before the dispatch. Same assertions, same ordering rule.

**(i) Confirm the release trigger is still in its guarded form, and name the SHA you read it at.**

```bash
git fetch origin main && git rev-parse origin/main   # record this SHA in your report
```

**Read `.github/workflows/release.yml` at that SHA** — `origin/main`, not your local `HEAD`: for a
`pull_request` event GitHub evaluates the workflow definition **from the base branch**, so on Path A
it is the base-branch copy that decides what your merge does.

Confirm **all five**, and treat any one of them failing as a stop:

1. The `on:` block carries **exactly** `workflow_dispatch` — whose only input is the boolean
   `dry_run`, default `false` — plus the `pull_request` trigger with `types: [closed]`,
   `branches: [main]`, `paths: ['.github/project.yml']` — **and nothing else.** No `push`, no
   `schedule`, no additional path, no widened `branches:`, no extra `types:`, no further dispatch
   input.
2. The `release` job's `if:` still carries **all three** operands, ANDed:
   `(github.event_name != 'workflow_dispatch' || github.ref == 'refs/heads/main')`,
   `(github.event_name != 'pull_request' || github.event.pull_request.merged == true)` and
   `(github.event_name != 'workflow_dispatch' || inputs.dry_run != true)`. The second is the
   merged-ness gate. The first is what confines a dispatch to `main` — `workflow_dispatch:` carries
   no branch filter of its own, and the Cosign identity Step 8 verifies accepts only
   `refs/heads/main`, so losing that operand would let a dispatch from any ref publish under an
   identity the project's own verification command then rejects. The third is what keeps a dry run
   from ever cutting a release, from `main` or from any other ref.
3. Both image jobs, `publish-image` and `join`, still carry the release-path operand
   `needs.release.result == 'success' && needs.release.outputs.released-version != ''` — the central
   guard's own verdict, surfaced — with the dry-run operand
   `github.event_name == 'workflow_dispatch' && inputs.dry_run == true && needs.release.result == 'skipped'`
   as the **only** alternative, both behind `!cancelled()`; and `join` additionally requires
   `needs.publish-image.result == 'success'`. Without the guard operand a guard-skipped merge would
   still spend two 90-minute native builds and then re-push and re-sign an already-released tag.
   Without the leg-success operand on `join`, a red leg would let the join publish an index over one
   platform.
4. The pinned `cuioss-organization` ref is still a **release** ref carrying the central guard
   (`uses: cuioss/cuioss-organization/.github/workflows/reusable-maven-release.yml@<sha> # vX.Y.Z`).
   A moved pin, or a pin to something that is not a release, moves the decision out from under this
   procedure.
5. **Every runner label is pinned — none floats.** `ubuntu-latest` moved to ubuntu-26.04 under an
   unchanged workflow, and the amd64 leg then pushed an image *index* where the lane requires a plain
   manifest. The label is what the legs push and the join compares through, so it is part of the
   release's inputs:

   ```bash
   git fetch origin main \
     || { echo "ERROR: could not read origin/main - the runner check did not evaluate" >&2; exit 1; }
   git show origin/main:.github/workflows/release.yml | grep -n -E '^[[:space:]]*(runs-on|runner):' \
     || { echo "ERROR: no runner label found - the check did not evaluate" >&2; exit 1; }
   if git show origin/main:.github/workflows/release.yml | grep -q -E '^[[:space:]]*(runs-on|runner):.*-latest'; then
     echo "STOP: a release runner label floats (-latest) - pin it, behind a dry run" >&2; exit 1
   fi
   ```

   Read the printed lines: each names a versioned runner (`ubuntu-24.04`, `ubuntu-24.04-arm`), and the
   `runs-on: ${{ matrix.runner }}` lines resolve to the matrix's `runner:` entries. Comment lines never
   match the pattern. A pinned label that GitHub has *retired* queues for ever instead of failing —
   Step 4a is what shows that. **Move the labels together and behind a dry run**, as the comment in
   `release.yml` says. (The `release` job's own runner is chosen inside the pinned reusable workflow and is
   `cuioss-organization`'s to move.)

**A claim about the trigger that does not name a SHA is unverifiable later** — and that is *more*
load-bearing now, not less: the trigger is armed, so what the `on:` block and these `if:` gates say
at the base-branch SHA is exactly what decides whether your merge publishes.

**(ii) Confirm `release.yml` is the only invocation of `reusable-maven-release.yml`.**

```bash
git ls-files .github/workflows/
git status --short --untracked-files=all .github/workflows/
```

Then **`Read` every listed file** and confirm exactly one invokes `reusable-maven-release.yml`.

> **A CONTENT SEARCH IS NOT VALID EVIDENCE HERE.** The architecture inventory does not walk
> `.github/**`. `architecture search --content --literal --pattern "reusable-maven-release.yml"`
> returns `count: 0` with `files_scanned: 934`, **no unreadable entries and no elision** — a
> clean-looking zero — **while the string is present in `release.yml`'s `release` job.** That zero is a
> **coverage gap, never an absence.** Use direct `Read` enumeration, always.

**(iii) Confirm the merge queue is quiesced and `main` is settled — IMMEDIATELY before the cut.**

```bash
gh pr list --repo cuioss/API-Sheriff --state open --json number,title
git fetch origin main && git rev-parse origin/main
```

A queue entry requires an open PR, so the open-PR list bounds the queue. **Path B: zero open PRs
means an empty queue. Path A: the only permitted entry is the `chore/release_${RELEASE_VERSION}` PR itself** —
anything else open can land ahead of it and move the commit your release is cut from.

> **CONCURRENCY HAZARD — this is a check-then-act (TOCTOU) window on two shared resources: the merge
> queue and `main` itself.** `main` is merge-queue gated, and the release **force-pushes to `main`
> twice** (`Push changes` and `Push tag`, both `force: true`), succeeding against the protected
> branch because `cuioss-release-bot` is a queue bypass actor. **A force push racing a merge-queue
> landing can discard commits.**
>
> The window is **not** closed by ordering. It is **bounded** — partly mechanically, partly by
> procedure — and the two halves are not equally strong:
> 1. Assert quiescence **immediately before** the cut, not minutes earlier.
> 2. **The pre-cut half has a mechanism, and it differs by path.** On Path B, Step 5 re-reads
>    `origin/main` and aborts non-zero unless it still equals the `$MAIN_SHA` Step 4 gated on, so a
>    landing between the gate and the dispatch stops the release instead of publishing an unverified
>    commit. On Path A the merge queue supplies it: the queue re-runs the required checks on the
>    `merge_group` ref, so the commit that lands has been tested against whatever else landed first —
>    which is why *no other entry* may be in the queue with the version-bump PR.
> 3. **The post-cut half has none: nothing merges until the release run completes.** Tell the
>    team, and do not merge anything yourself, from the cut until Step 7 reports the run finished.
>    No branch policy, merge freeze or workflow check enforces this — it is an operator obligation,
>    and a merge landing inside that window can still race the release force-push. Treat it as a
>    residual operator risk, not a closed safeguard — ADR-0035 records it as exactly that residual
>    risk, and states plainly that nothing enforces the post-dispatch merge hold.

**(iv) Confirm no tag for the release version already exists.**

```bash
git fetch --tags --force \
  || { echo "ERROR: git fetch --tags failed - both checks below would read a stale tag view" >&2; exit 1; }
git rev-parse --verify --quiet 'refs/tags/<version>'; case $? in
  0) echo "STOP: local tag <version> already exists" >&2; exit 1 ;;
  1) echo "OK: no local tag <version>" ;;
  *) echo "ERROR: the check did not evaluate - this is NOT a pass" >&2; exit 1 ;;
esac
git ls-remote --exit-code --tags origin 'refs/tags/<version>'; case $? in
  0) echo "STOP: remote tag <version> already exists" >&2; exit 1 ;;
  2) echo "OK: no remote tag <version>" ;;
  *) echo "ERROR: the check did not evaluate - this is NOT a pass" >&2; exit 1 ;;
esac
```

**Both must report `OK`. Anything else stops the release** — including `ERROR`, which means the
check never evaluated and is therefore not a pass.

> **Match the full ref, and branch on the exit code.** `git tag --list '<version>'` and
> `git ls-remote … | grep …` only *print*; a procedure that reads their output by eye is not a guard,
> and a re-run that slips past it reaches the workflow's `force: true` tag push. `grep -w '<version>'`
> is doubly wrong: `.` is a regex any-character, and `-w` treats `-` as a word boundary, so
> `-w '0.1.0'` also matches `refs/tags/0.1.0-rc1`. The exact `refs/tags/<version>` forms above match
> one ref and nothing else.
>
> **Why this is checked directly:** the tag push is `force: true`, so a re-run can **MOVE** an
> existing release tag rather than refusing. `release:prepare` would likely fail first, but that is
> *incidental* protection, not a designed guard.
>
> **The central guard checks tag-absence too — that is why this check is worth running first, not
> why it is redundant.** On Path A a pre-existing tag is one of the two conditions on which the guard
> refuses, so a `STOP` here tells you *in advance* that the merge would publish nothing. Learning it
> here costs a re-read; learning it from the run costs a merge you then have to explain. On Path B
> nothing central refuses at all — the dispatch is unconditional — so this is the only check standing
> between a re-dispatch and a moved release tag.

**(v) Confirm smallrye-config still matches the Quarkus this project resolves.**

```bash
python3 .claude/skills/release/check-quarkus-alignment.py --repo . --check-resolved
```

| exit | meaning |
|------|---------|
| 0 | aligned — proceed |
| 1 | **misaligned** — stop, fix, restart |
| 2 | **could not determine** — also a stop. An unresolvable check is never a pass. |

⛔ **`version.quarkus` is INHERITED here, not project-owned — corrected 2026-09-11, and the previous
wording had silently disabled this gate.** The parent is `de.cuioss:cui-quarkus-parent`, which
declares `version.quarkus` (3.39.3 as of `cui-quarkus-parent` 1.7.4) and drives **both** the
`quarkus-maven-plugin` version and the `io.quarkus:quarkus-bom` import from that one property.
Properties **do** inherit through a real `<parent>`; what cannot supply them is an *imported* BOM.
`pom.xml` restates the `quarkus-bom` import deliberately — first, so it wins the smallrye-config
convergence over `java-ee-10-bom` and `token-sheriff-bom` — using the same inherited property, so
the plugin and the platform still cannot drift apart.

> **Why this paragraph is worth its length.** The earlier text asserted the opposite — *"the parent
> chain declares no Quarkus version at all, and it cannot"* — and the script was written to match,
> scanning reactor POM **text** only. Once the project adopted `cui-quarkus-parent`, an inherited pin
> read as *"not declared anywhere"* and the check returned exit **2** on every invocation. **Exit 2 is
> a hard blocker by design, so the gate went from protecting the release to blocking it — and a gate
> that cannot run is the one that gets waved through, which is precisely the outage it exists to
> prevent.** TokenSheriff hit this identically on the 0.9.5 cut and fixed the script rather than
> removing it; that fix is ported here. **Do not "simplify" this check away because the stack now
> comes from the parent** — the inheritance is what made the *plugin-versus-platform* drift
> inexpressible, and it is not what this check measures.

**What this check still measures, and why the parent does not subsume it.** The risk is a *second*
Quarkus line entering the build and splitting the `io.smallrye.config` family. `token-sheriff-bom`
carries its own `version.quarkus`, inherited from `token-sheriff-parent` — **a separate input, and
since `cui-quarkus-parent` 1.7.4 a different one:** `token-sheriff` 0.9.5 was built on Quarkus 3.39.2
while this project inherits 3.39.3. With the lines diverged, the import ordering is what keeps a single
Quarkus line in the build, and `--check-resolved` is what proves smallrye-config did not split.
Re-measured on the 1.7.4 bump (#300): Quarkus `3.39.3`, `token-sheriff`'s Quarkus artifacts resolved
onto 3.39.3, every `io.smallrye.config` artifact `3.17.2`, unsplit. The `token-sheriff-bom` paragraph in
`pom.xml` carries the same measurement.

✅ **No separate install step — the check builds what it needs.** `--check-resolved` runs
`install -DskipTests -DskipITs` in the **same** Maven invocation as `dependency:list`, so a module
resolves its sibling at the current `-SNAPSHOT` from the reactor rather than from a repository that has
never seen that version. Before that, the check returned exit **2** on a freshly released trunk
(*"CANNOT DETERMINE"*) until someone installed the reactor by hand — which is how it behaved on the
1.7.4 bump (#300). Ported from `cuioss-organization` v0.27.0
(cuioss/cuioss-organization#275, closing #274, where the same gap deadlocked that workflow's own
`quarkus-alignment` job). **Keep the two copies in step.**

⚠ **A build break now reports as exit 2, not exit 1.** Because the install shares the invocation, a
reactor that does not build yields *"CANNOT DETERMINE: install + dependency:list exited …"* with the
Maven `[ERROR]` lines attached, instead of the check's own `MISALIGNED` verdict. Both are blocking, so
the gate holds either way — but read the attached output before assuming the alignment itself is at
fault. Verified against a deliberately split smallrye-config: the split was caught, reported through
the enforcer's `requireSameVersions` failure.

Why it matters: Quarkus' deployment classes are compiled against one specific smallrye-config
release, so a newer version — even an internally coherent one — fails augmentation with
`failed to access io.smallrye.config.ConfigMappingLoader$ConfigMappingImplementation`. That shipped
twice through `cuioss-parent-pom` and cost five weeks of red builds the first time. The
`requireSameVersions` enforcer guard cannot catch it: nothing is split, so it stays correctly silent.

⚠ **Three copies of this check exist and none inherits from another** — this one, TokenSheriff's, and
`cuioss-organization`'s `workflow-scripts/check-quarkus-alignment.py`, which its
`reusable-maven-build.yml` runs as the `quarkus-alignment` job. The org copy is the one that receives
fixes first (the install fix came from there); this copy and TokenSheriff's are maintained in parallel
by hand. **A fix to any of them is a fix owed to the other two.** ⚠ **Re-measure the `token-sheriff-bom` paragraph in
`pom.xml` on every `${version.token-sheriff}` bump**; that is a dependency-bump-time obligation this
release gate does not discharge.

**(vi) Confirm the non-reactor example POM's parent version still tracks the reactor.**

```bash
python3 -c "import xml.etree.ElementTree as ET; ns={'m':'http://maven.apache.org/POM/4.0.0'}; r=ET.parse('pom.xml').getroot().find('m:version',ns).text.strip(); e=ET.parse('build-parent/example/pom.xml').getroot().find('m:parent/m:version',ns).text.strip(); print('reactor=%s example=%s' % (r, e)); raise SystemExit(0 if r == e else 1)"
```

(Written as a single `python3 -c` rather than a heredoc on purpose: an agent executing this procedure
is bound by the one-command-per-call and no-heredoc rules, so a heredoc here would prescribe a step
it may not run.)

Exit `0` proceeds; exit `1` **stops the release** — fix `build-parent/example/pom.xml` first, then
restart Step 3.

**`build-parent/example/pom.xml` is NOT a reactor module** — it is absent from the root `<modules>`,
deliberately, because a native build must never enter the default lane. The consequence is the whole
reason this item exists: **no version-bump tooling reaches it.** `release:prepare` inside the pinned
`reusable-maven-release.yml` rewrites the reactor's POMs only, this repository configures no
`versions-maven-plugin` or `maven-release-plugin` of its own, and nothing else edits that file. Its
`<parent><version>` is a hand-maintained pin.

`BuildParentContractTest.adoptingAReleaseIsAParentVersionBump` asserts that pin *tracks* the reactor
root version, so a missed bump is not silent — it turns `main` red on the first build after the cut.
This item catches a drift that already exists *before* spending a release on it; **Step 7a is what
stops the cut itself leaving one behind.** Both are
required: this one looks backward, that one forward.

⛔ **NEITHER of them can see the release-tag skew, and at the 0.2.0 cut that cost a release.** The two
checks compare the example against the reactor **as it stands on the trunk**, where the two agree by
construction before a cut and again after Step 7a. The commit the release *tags* is a third state
neither one reads: `release:prepare` transitions the reactor to the released version (`0.2.0`) and
walks past the non-reactor example, which still carries `0.2.0-SNAPSHOT`. Each `publish-image` leg
checks out **that tag** and runs the suite there. So an assertion demanding exact equality fails every release,
and it fails *after* the Maven deployment step — which is exactly what happened on 2026-09-11.

**Do not "fix" this by re-tightening the assertion.** `exampleParentVersionTracksReactor` now admits
that one state — a release reactor against exactly that version's `-SNAPSHOT` — and nothing else; a
genuine lag names a *different* version and still fails, on the trunk and at a tag alike. Test `(2a)`
exercises the release-tag branch directly, because the trunk only ever takes the equality branch and
the branch would otherwise stay unproven until the next cut failed on it.

**(vii) Confirm every container image pin is still the latest.**

The check runs on a checkout of the commit `origin/main` names now, never on whatever the working
tree happens to hold, and Step 4 gates that same commit:

```bash
git fetch origin main \
  || { echo "ERROR: could not read origin/main - the pin check did not evaluate" >&2; exit 1; }
PIN_SHA=$(git rev-parse origin/main)
PIN_TREE=".plan/temp/pin-check-${PIN_SHA}"
git worktree add --detach "$PIN_TREE" "$PIN_SHA" \
  || { echo "ERROR: could not check out ${PIN_SHA} - the pin check did not evaluate" >&2; exit 1; }
python3 "$PIN_TREE/.claude/skills/release/check-image-pins.py" --repo "$PIN_TREE"
PIN_RESULT=$?
git worktree remove --force "$PIN_TREE"
test "$PIN_RESULT" -eq 0 \
  || { echo "STOP: the pin check exited ${PIN_RESULT} for ${PIN_SHA}" >&2; exit 1; }
echo "$PIN_SHA"
```

Exit `0` proceeds. Registries move between Step 0 and the cut — the Quarkus base images are rebuilt
at least weekly — so exit `1` **stops the release**: repin as in Step 0, merge, and restart Step 3.
On Path A, bring the version-bump branch up to date with the new `main` afterwards. Exit `2` stops it
too.
