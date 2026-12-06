# Step 7a — Re-align `build-parent/example/pom.xml` with the trunk, IMMEDIATELY

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

⛔ **This runs as soon as Step 7 reports the run finished — before Step 8, and never deferred to
Step 10.** The release's `release` job pushes `[maven-release-plugin] prepare for next development
iteration` to `main`, moving the reactor to the next SNAPSHOT while this non-reactor POM stays on
the old one. From that push onward `main` is red, and so is every PR built against it. Steps 8–10
legitimately take an hour or more (Central propagation alone was ~38 minutes at the 0.2.0 cut), and
Step 10 must wait for the image to be public — so bundling this bump into Step 10 guaranteed a red
`main` for that whole window.

**That is not hypothetical — it is why this is its own step.** At the 0.2.3 cut the bump sat in the
Step 10 PR, and the first unrelated PR to build in the gap (#353, a test fix) failed
`BuildParentContractTest` on a base it had not touched and had to carry the bump itself.

You may prepare the branch while the run is still going — but only once the `release` job has
pushed its `prepare for next development iteration` commit, since that commit is what the branch
must be based on. **Enqueue it only after Step 7 reports the run complete** — the Step 6 merge hold
still applies.

**On a partial release, classify first.** If a `publish-image` leg or the `join` failed, Step 7's
classification comes before this step, not after it. The bump itself is needed on every branch of that classification —
the trunk moved to the next SNAPSHOT when the `release` job succeeded, whatever happened to the
image, and a follow-up patch cut needs a green `main` — so classification changes *when* you get
here, never *whether*.

**Enqueued is not landed.** `gh pr merge` only enqueues. Step 8 checks the published artifacts and
does not depend on `main`, so it may proceed while this PR is queued. **Step 10 may not:** before
starting it, confirm the PR is `MERGED` and re-run the parity check below against a freshly pulled
`main` — Step 10 deliberately does not re-bump these files, so it relies on this having landed.

**Not optional, and not part of Step 10.** Every Step 10 file names the version just *released*;
this one must name the trunk's new *SNAPSHOT*, because it is a `<parent>` pin on this repository's
own build parent. Set it to whatever `pom.xml`'s `<version>` says on `main` after the release
force-pushed its version bump:

```bash
git fetch origin main && git checkout main && git pull
python3 -c "import xml.etree.ElementTree as ET; ns={'m':'http://maven.apache.org/POM/4.0.0'}; r=ET.parse('pom.xml').getroot().find('m:version',ns).text.strip(); e=ET.parse('build-parent/example/pom.xml').getroot().find('m:parent/m:version',ns).text.strip(); print('reactor=%s example=%s' % (r, e)); raise SystemExit(0 if r == e else 1)"
```

Non-zero means the example lags. Edit its `<parent><version>` to the reactor value, re-run the check,
and ship it — with the `doc/user/downstream-parent.adoc` mirrors below — as **its own small PR**.
It touches a `pom.xml`, so the full Pre-Commit Process in `CLAUDE.md` applies to it.

**If the cut used a temporary `.trivyignore`, this PR deletes it.** The file was approved for one release
([references/partial-release.md](../references/partial-release.md) § *The `.trivyignore` variant*), its
entries carry an expiry a few days out, and leaving it in the tree turns a one-release exception into
standing policy. Remove it in this same PR — the example POM bump already makes the PR touch POMs, so the
full Pre-Commit Process applies either way:

```bash
git rm .trivyignore && git ls-files .trivyignore | wc -l   # prints 0
```

Two consequences to say out loud in the Step 12 report, because this deletion re-arms the gate: **the
next release fails the image scan on those findings until the base image is re-pinned to a build that
carries the fix**, and the Step 3(vii) pin check will say nothing about it — it reports what the registry
serves, and the registry may not have changed.

**Why no tooling does this for you.** `build-parent/example/pom.xml` is deliberately *not* a reactor
module — it is absent from the root `<modules>` so a native build never enters the default lane — so
`release:prepare` inside the pinned `reusable-maven-release.yml` rewrites every reactor POM's version
and walks straight past this one. This repository configures no `versions-maven-plugin` or
`maven-release-plugin` of its own, so nothing else touches it either. The pin is hand-maintained, and
this step is the hand.

**What fails when it is missed.** `BuildParentContractTest.adoptingAReleaseIsAParentVersionBump`
asserts the example's parent version equals the reactor root version, so every build of `main` —
and every PR built against it — is red from the moment the release pushes its
`prepare for next development iteration` commit until this bump lands. Fix the POM; **do not widen
that assertion to tolerate a lagging version** — its own failure message argues against exactly
that, and the guard is the only reason a missed bump is visible at all.

Do **not** solve this by adding the example to `<modules>`. Its header records why it is outside the
reactor, and that reasoning is unchanged by the release cadence.

**`doc/user/downstream-parent.adoc` mirrors this pin and must move with it, in the same commit.**
The guide reproduces `build-parent/example/pom.xml` verbatim in three places — the embedded POM's
`<parent><version>`, the "In the example" column of the two-line-diff table, and the "dependency
resolves to" sentence in the bootstrap step — so all three carry the SNAPSHOT literally rather than
by reference and none of them is caught by the Step 10a passes (they are neither an image pin, nor
`$PREV_VERSION` prose, nor a stale-stamp phrase). Sourcery caught this miss on PR #322 at the 0.2.2
cut: the example was bumped to `0.2.3-SNAPSHOT` and this file was left at `0.2.2-SNAPSHOT`, so
following the guide from a fresh trunk checkout would resolve a dependency that does not exist
locally. Re-grep for the SNAPSHOT literal directly rather than trusting the enumeration passes:

```bash
git grep -n -- '-SNAPSHOT' doc/user/downstream-parent.adoc
```

Every hit must equal the reactor version the `build-parent/example/pom.xml` check above just
confirmed; fix any that lag and ship them in the same commit as that POM bump.
