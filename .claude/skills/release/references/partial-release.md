# A partial release: classification and recovery

> Part of the [release skill](../SKILL.md).

**Which situation is this?**

- **The dry run (Step 4a) failed.** Nothing was published and the version is still free. The causes and
  remedies below apply unchanged, but "cut a new patch version" does not: fix the cause on `main`, return
  to Step 3, and rehearse again.
- **The release run failed after the `release` job succeeded.** The jars are on Maven Central. Everything
  below applies, in this order: *The release is NOT atomic*, then *If the image lane fails after the
  Maven release*, then — when the cause is carried in the tree — *Cutting a replacement version*.

## The release is NOT atomic

Both `publish-image` legs declare `needs: [release]`, and `join` declares
`needs: [release, publish-image]`, so **the Maven Central publication has already happened** by the
time any image step runs. This cannot be reordered away: the released version does not exist until
the release job has cut it.

**Any image-lane failure leaves a *partial release*** — the jars are on Maven Central and are
irrevocable, while GHCR holds less than a release. What it holds depends on which job failed:

- **A failed or cancelled leg** — the integration-test suite, the SBOM step, the Trivy gate, the
  push, the plain-manifest check or the smoke test on either platform — **leaves the jars and no
  release tag.** Only the join writes release tags, and the join runs only when both legs succeeded;
  `fail-fast` cancels the surviving leg the moment one fails. At most a `leg-<sha>-<arch>` tag is
  left behind, which no consumer is pointed at. **There is no half release.**
- **A failure in the join before the release tags are written** — an index assertion, a signature
  or its verification — **leaves the jars and no release tag.** The join pushes the index under the
  candidate tag `leg-<release-tag sha>-index` alone, and proves, signs and verifies it there; the
  release tags are the last thing it writes. At most `leg-<sha>-<arch>` tags and that candidate tag
  are left behind, which no consumer is pointed at.
- **A failure in the join's last two steps** — promoting the verified index to its release tags, or
  reading them back — is the only case that can leave a release tag behind. It leaves one on an
  index that **was** signed and verified (the promotion re-points the tags at that very digest), so
  the failure is in the tags, not in the signatures; re-run the join.

Everywhere this file or the workflow says a step runs "before anything is pushed", read it as
**before anything is pushed to GHCR**.

> A skill that assumes success is the wrong skill for a non-atomic release. Plan for the partial
> outcome before you cut.

## If the image lane fails after the Maven release

1. **Do not re-run the whole workflow, and do not reach for the other path.** A second dispatch would
   attempt another Maven release of a version that is already published — the dispatch path is
   unconditional and will not refuse it. The merge path *would* refuse (the tag now exists), so
   re-declaring the same version and merging it again achieves nothing but a confusing no-op run.
   Neither is the remedy; the classification below is.
2. **Classify the failure before doing anything — a re-run cannot pick up a fix.** *Re-run failed
   jobs* creates a new **attempt of the same run**: it reuses the original event context and the
   original workflow definition, and both image jobs check out the **release tag**, not `main`. A
   commit merged to `main` after the cut is therefore invisible to the re-run. "Fix it on
   `main`, then re-run" does not work here and must not be attempted.
   - **Transient job/runtime failure** — a registry timeout, a runner flake, a Maven Central
     propagation race. Re-run from the Actions UI, and re-run **only the image job that failed** —
     never the `release` job. Each image job reads its version from `.github/project.yml` at the
     commit that triggered the run and checks out the release tag, so it reproduces the same inputs
     without touching Maven Central. Which job that is:
     - **A leg failed** (`Build, test and push the <platform> image`) — re-run that leg. If
       `fail-fast` cancelled the other leg, re-run it too: the join needs both legs green, and runs
       once they are. A re-run leg rebuilds and retests its image and hands the join its new digest.
     - **Both legs are green and the join failed** (`Join the tested digests into the signed release
       index`) — re-run **the join alone**. It reads the two digests the legs recorded in this run,
       so nothing is rebuilt; it re-assembles the index from them under the candidate tag, signs and
       verifies all three digests, and only then rewrites the release tags.
   - **Anything carried in the tree or the workflow** — the source, the Dockerfile, the base-image
     pin, a `.trivyignore`, `release.yml` itself, a leg's runner label. A re-run reproduces the same
     inputs and so fails the same way, every time. Fix the cause on `main` and **cut a new patch
     version**. Do not re-run.
3. If the failure was the Trivy gate on an unfixable base-image CVE, see the next section for the
   remedy — but note that both remedies (re-pinning the base, adding a `.trivyignore`) are **tree**
   changes, so they land under the second bullet above and need a new patch version rather than a
   re-run. The procedure for that version is *Cutting a replacement version* below.
4. **Maven Central artifacts are never deleted**, and what the abandoned version leaves behind depends
   on what was wrong with it:
   - *Only the image is missing* (a scan, a runner, a registry problem; the jars are sound): the version
     stays published as it is, and the replacement patch version carries the image. This is the
     0.2.5 → 0.2.6 precedent. Mark the abandoned version's notes (Step 11) and leave the artifacts alone.
   - *The artifacts themselves are wrong*: cut a patch version **and publish relocation stubs**, as the
     2026-07-12 incident did ([wiring.md](wiring.md)).

## If the scan blocks on an unfixable base-image CVE

The gate runs with `ignore-unfixed: 'false'`, so it fails on HIGH and CRITICAL findings **including
those with no upstream fix available**. Combined with a digest-pinned base image, a release can
become blocked by a CVE in a layer this repository does not control and cannot patch — in either
architecture's variant of the base, since each leg scans its own image and either one blocks the
release. That is the intended default.

In order of preference:

1. **Re-pin the base image** to a newer digest carrying the fix. This resolves the finding rather
   than hiding it, and is almost always available for a distroless base.
2. **If, and only if, no fixed base exists** — check the registry for a base digest newer than the pin
   and the distribution's tracker for the fixed package, for **both** architectures — a `.trivyignore` at
   the repository root, **temporary by construction**. There is deliberately no `.trivyignore` in the tree
   otherwise: an empty suppression file is an invitation to append to it without the justification.

> **STANDING PROHIBITION.** Never relax `severity`, and never flip `exit-code` to `'0'`, to get a
> release out. Those change the gate for **every future release**; a `.trivyignore` entry is scoped
> to the specific finding and is visible in review.

### The `.trivyignore` variant — what it must carry

Offer it to the user as a recommendation and let them decide (`AskUserQuestion`); do not adopt it on
your own. Once it is approved, it is the following and nothing less:

1. **One line per CVE, each with an expiry:** `CVE-YYYY-NNNNN exp:YYYY-MM-DD`. Trivy honours the `exp:`
   date and stops ignoring the finding when it passes (measured with a past and a future date: the past
   one reports the finding again). Set it a few days after the cut, so the file cannot outlive the
   release by long even if the removal in Step 7a is forgotten. A bare CVE id never expires and is not
   acceptable.
2. **A comment block above the entries** recording: the CVE ids; the package and the affected and fixed
   versions; why it is not exploitable in this image, **with measured evidence from the executable of both
   platforms** (below); who accepted it, and on which date; and that it is temporary for `<version>` and
   is removed after that release is published.
3. **Evidence per platform, not per host.** The two executables are built separately. Run
   `python3 .claude/skills/release/inspect-image-binary.py --image ghcr.io/cuioss/api-sheriff@sha256:<digest> --platform linux/amd64`
   (and `linux/arm64`) against the platform images of the dry run or of a published version; exit 0
   means the executable needs no `libssl`/`libcrypto` and imports no OpenSSL symbol. Evidence gathered on
   one architecture only is evidence about that architecture — a reviewer will say so, rightly.
4. **A before/after measurement of the gate itself**: scan the pinned base for each platform with the
   release's severity settings, once without the file and once with it — the findings listed without it,
   none with it. The dry run (Step 4a) then proves it on the real lane.
5. **What the release then owes** — none of it optional:
   - the release notes carry a **known-findings notice** (Step 11);
   - `README.adoc` Known Limitations carries an entry naming the findings, until a re-pinned base ships
     (Step 10c);
   - Step 7a deletes the file in the post-release PR;
   - the Step 12 report says that **the next release fails the same gate until the base is re-pinned**.

## Cutting a replacement version

For a version whose jars are out but whose image is not, and whose cause is carried in the tree. The
0.2.5 → 0.2.6 cut is the worked example.

1. **Decide with the user** (`AskUserQuestion`): the replacement is the next patch version; the
   abandoned version stays published; which remedy (re-pin, or the `.trivyignore` variant above). Do not
   re-run anything.
2. **One PR carries the remedy and realigns the trunk.** The abandoned release left the trunk on its
   `next-version`, which is ahead of the replacement. Realign it to `<replacement>-SNAPSHOT` as Step 1a
   describes — every reactor POM, `build-parent/example/pom.xml`, `doc/user/downstream-parent.adoc` — in
   the same PR as the remedy and any lane fix (a runner pin, a workflow correction). The full
   pre-commit process applies: it touches POMs and workflow YAML.
   Without the realignment the replacement fails `BuildParentContractTest` at its release tag, after the
   jars are published — which is exactly the failure this whole section exists to avoid.
3. **Rehearse** (Step 4a) from the branch while the PR is open if the lane changed, and from `main` once
   it merged. A replacement that fails its own dry run is cheaper than a second abandoned version.
4. **Declare it** (Step 1c) with `current-version` = the replacement and `next-version` = what the
   abandoned cut declared (here `0.3.0-SNAPSHOT`), not the replacement's own next patch — the line the
   trunk returns to is unchanged.
5. **Cut and verify** as usual (Steps 5–9). The compare range of the replacement's generated notes
   starts at the abandoned version, which is right.
6. **Mark both versions' notes** (Step 11): the abandoned version's notes get a notice that it published
   no image and point at the replacement; the replacement's notes say it is the release that publishes
   the image for the changes since the last version that had one, and carry the known-findings notice
   if the `.trivyignore` variant was used.
7. **Point the documentation at the replacement** (Step 10), never at the abandoned version, and reword
   every statement of the form "the first release that publishes …" so it names the replacement.
8. **Step 7a removes the `.trivyignore`** in the same PR that moves the example POM.
