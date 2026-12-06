# Step 10 — Update the version-bearing content

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

**Every file that names a concrete version must name the version just released — and every note
written as *"until `$RELEASE_VERSION` ships"* must be deleted, not left to be puzzled over.** These
are the files a new user copy-pastes first, so a stale pin here is the most visible possible defect:
it sends them to an image that either does not exist or is not the release they think they are
running.

**This step runs AFTER the image is verified (Step 8) and public (Step 9), never before.** Pointing
an example at a version that has not finished publishing is the same defect aimed forward instead of
backward. ⛔ **That ordering is not a preference — `deployment/compose-sample/.env` states the rule
about itself: it names an image that exists.** Bumping it inside the version-bump PR would make the
sample name an unpublished tag for the whole window between merge and publish.

## 10a — Enumerate, in TWO passes, because one grep cannot see both classes

**Pass 1 — image pins.** Catches every literal `ghcr.io` coordinate:

```bash
git grep -n -e 'ghcr\.io/cuioss/api-sheriff:[0-9]'
```

**Pass 2 — version-stamped prose.** The maturity callouts, the verification stamps and the
*"until X ships"* notes carry the version as ordinary text, so pass 1 is structurally blind to them:

```bash
git grep -n "$PREV_VERSION"
```

⚠ **`$PREV_VERSION` is not always the version the stale content names, and a zero from pass 2 is only a
zero for that string.** When the previous release published no image — a replacement cut
([references/partial-release.md](../references/partial-release.md)) — the pin and the caveats still name
the last version that *did*: at the 0.2.6 cut `$PREV_VERSION` was `0.2.5`, pass 2 on it returned
**nothing**, and every stale statement named `0.2.4`. Take the version pass 1 reports — the pin
`deployment/compose-sample/.env` carries now — and run pass 2 for that one as well:
`git grep -n -F "<the pinned version>"`. Report both counts.

**Pass 3 — stale stamps, keyed on the PHRASE and not on any version.** ⛔ **Passes 1 and 2 are both
keyed to `$PREV_VERSION`, so neither can see a document that ALREADY fell behind**: once a file
misses one re-stamp it names an older version and becomes permanently invisible to a
`$PREV_VERSION` grep. Sweep the stamp wording itself:

```bash
git grep -n -i -e 'is an ALPHA release' -e 'as of the .* alpha' -e 'at the .* cut' -e 'as of the [0-9]'
```

⚠ **This pass is not hypothetical — it is the one that found a live miss.** At the `0.2.0` cut,
`doc/fapi_status.adoc:8`, the former FAPI next-steps document (since merged into `doc/fapi_status.adoc`) and `doc/features-analysis.adoc:220` were all
still stamped *"the 0.1.0 alpha"* **through the entire 0.1.1 release**, and the repo's own audit had
already recorded it as finding `DOC-8`. A `$PREV_VERSION` grep at the 0.2.0 cut would have looked
for `0.1.1` and walked straight past all three. **Run pass 3 every time.**

⛔ **Pass 2 and pass 3 return BOTH classes of hit, and they are opposites. Partition every hit before editing
anything:**

| class | what to do | why |
|---|---|---|
| **Release-coupled** — a claim about *the current release* | **update to `$RELEASE_VERSION`** | it is asserting something about the cut that just happened |
| **Historical record** — a claim about *what a past version shipped* | ⛔ **NEVER touch** | bumping it rewrites a record of a past fact into a false claim about the present |

**The NEVER-touch set, with the reason each one is in it** — re-derive it, but start here:

- `doc/adr/**` — ADRs record what a named version *actually shipped* (`0005` *"as 0.1.0 actually
  ships it"*, `0015` *"not wired at 0.1.0"*, `0035`'s signing evidence). **An ADR is immutable.**
- `.github/workflows/release.yml` — the `0.1.0` / `0.1.1` comments are *signing evidence* proving
  which trigger produced which certificate. Bumping them destroys the evidence.
- `doc/development/release-process.adoc` — cites the `0.1.1` cut as a worked historical example.
- `doc/user/container-image.adoc` — carries `0.1.1` as *signing evidence* (*"the 0.1.1 case is the
  one that settles it"*), in addition to its `<version>` placeholders. Both reasons to leave it alone.
- The *"tags up to and including 0.2.4 are `linux/amd64` only"* statements in `README.adoc`,
  `deployment/compose-sample/.env`, `doc/user/compose-sample.adoc` and `doc/user/container-image.adoc`.
  They record what a past version shipped (the last single-platform tag), not a claim about the
  release being cut, so a search for the previous version finds them inside files 10b lists as
  release-coupled. Leave the `0.2.4` there; update only the pin and the other release-coupled claims.
- Anything that is not a version at all. ⚠ `git grep "0.1.1"` also matches the CIDR `10.1.0.0/16` in
  `ConfigValidatorTest` and `"regexp-tree": "~0.1.1"` in `demo-client/package-lock.json`.
  **Read each hit; do not stream-edit the grep output.**

## 10b — The release-coupled set

Re-derive it with 10a rather than trusting this table. The table is what the cuts so far found, last
extended at `0.2.6`; a hit here that 10a does not also produce means the enumeration has regressed, and a
10a hit that is not here means the table is missing a row — add it:

| file | what carries the version | found by |
|---|---|---|
| `deployment/compose-sample/.env` | `API_SHERIFF_IMAGE=ghcr.io/cuioss/api-sheriff:<version>` — the sample's single image pin | pass 1 |
| `doc/user/compose-sample.adoc` | the `docker pull ghcr.io/cuioss/api-sheriff:<version>` in *Route A* | pass 1 |
| `README.adoc` | the **ALPHA maturity callout** (*"X is an ALPHA release"*) | pass 2 / 3 |
| `README.adoc` | the **Known Limitations preamble** (*"Verified as still open at the X cut"*) — see 10c | pass 2 / 3 |
| `doc/README.adoc` | the same ALPHA callout, stated for the doc layer | pass 2 / 3 |
| `doc/user/README.adoc` | the same ALPHA callout again — ⛔ **there are THREE, not two** | pass 2 / 3 |
| `deployment/compose-sample/docker-compose.yml` | the **`VERSION SKEW, until X ships` comment block** — see 10d | pass 2 |
| `doc/user/context-path.adoc` | the published-consumer `<parent><version>` (*"The API Sheriff release you are adopting"*) | pass 2 — ⛔ **missing from this table until the 0.2.1 cut** |
| `doc/user/compose-sample.adoc` | besides the `docker pull`: the prerequisite *"A gateway image newer than X"*, the *"Once the pin names a release after X"* lead-in and *"Use Route B while the pin is X or earlier"* — **delete these caveats**; they describe a skew this release ended | pass 1, then the expiry phrases (10d) |
| `doc/user/README.adoc` | the compose-sample summary row: *"…which the sample's BFF needs until the release after X"* | pass 2 for the pinned version |
| `doc/user/bff-cookie.adoc`, `doc/user/bff-session.adoc` | *"The X image the sample pins predates … and refuses this `gateway.yaml` at boot"* | pass 2 for the pinned version |
| `deployment/compose-sample/.env` (prose) | the comment that the local-build override *"is needed on an arm64 host while the pin is at such a tag"* — retire that half; **keep** *"X and every earlier tag is linux/amd64 only"*, a statement about a past version | pass 1 neighbourhood |
| `doc/features-analysis.adoc`, other stamped analysis docs | claims *"at the X cut"* about what the code does (at 0.2.6: the step-up satisfaction check was described as a no-op long after it had been implemented) | pass 3 — verify against the code, restamp only what holds |

> **Do NOT "fix" `doc/user/container-image.adoc`.** It uses a literal `<version>` placeholder
> throughout, deliberately — it is the reference layer and is written to stay true across releases.
> Substituting a concrete version there would make it wrong at the *next* cut. A placeholder is not
> a stale pin; leave it alone.

## 10c — `README.adoc` Known Limitations: RE-VERIFY the content, not just the stamp

⛔ **The preamble says *"Verified as still open at the `$PREV_VERSION` cut"*, and
`doc/README.adoc` plus `doc/user/README.adoc` both cite that section as "the verified limitations at
this cut". It is therefore a claim of verification, and re-stamping it without re-checking the
entries makes the claim false in the most damaging possible way — it asserts an audit nobody ran.**

**Walk every entry and confirm it is still true at `$RELEASE_VERSION`.** Delete what the cycle
fixed; add what it introduced. The method — what counts as evidence, what a status entry may and may not carry — is
[Step 11a](11a-reground-status-docs.md), which applies it to every status document, not only this one. **This is not optional polish** — it is the one section of the README
whose correctness the release explicitly vouches for.

**How to verify an entry:** trace it to the code or the schema that makes it true — the producer, the
default, the class that implements or does not implement it — and to the document that says so; "no one
mentioned it" is not verification. The README's entries each name what to look at (a key, an error code,
a coverage-gap document).

⚠ **Precedent from the 0.2.6 pass:** an opt-in key added during the cycle (`auth.upstream_step_up`)
changed what an existing entry — *which route keys act on a response header* — could truthfully claim; an
entry worded *"from the first two-platform release on"* became wrong the moment a cut published no image;
and the release itself introduced a limitation (two scanner findings in the image's base) that belongs in
the list. Each of the three is a change the entry's author could not have made, because the cause arrived
elsewhere.

⚠ **Precedent from the 0.2.0 cycle, kept because it is the shape this fails in:** two entries went
false *during* the cycle and neither was noticed until a pre-cut review. The
`token-sheriff 0.9.5-SNAPSHOT` limitation was resolved by an out-of-band dependency PR, and *"cookie
mode and refresh do not work together"* was superseded by the cookie-packaging work — **both were
fixed by merges that never looked at the README.** Expect that: a limitation is retired by whoever
fixes the underlying gap, not by whoever wrote the entry.

## 10d — `deployment/compose-sample/docker-compose.yml`: retire the VERSION SKEW block

✅ **The compose files carry no image pin to bump, by design.** `docker-compose.yml` declares
`image: ${API_SHERIFF_IMAGE}` with **no inline `:-default`**, so the pin lives once in `.env` and the
compose file derives it. `docker-compose.plain-http.yml` introduces no gateway image at all (it adds
only the nginx TLS-terminating hop), and every `integration-tests/docker-compose*.yml` uses the
locally built `api-sheriff:distroless` tag, which is never a released coordinate. **None of them is
release-coupled for the image.**

⛔ **What IS release-coupled there is PROSE.** `docker-compose.yml` carries a comment block opening
*"VERSION SKEW, until 0.2.0 ships"* that explains why the pinned default cannot boot the sample and
tells the reader to override with a locally built image. **The moment `$RELEASE_VERSION` is published
and `.env` is bumped, that entire block is false** — it describes a skew that no longer exists and
sends readers to a workaround they no longer need.

**Delete the block in the same change that bumps the pin.** The two are one act: the block exists
*because* the pin lagged, so retiring one without the other leaves the sample self-contradictory.

⚠ **A block of this shape is self-identifying — grep for its own expiry:**

```bash
git grep -n -i -e 'until .* ships' -e 'not published yet' -e 'PREDATES'
```

**Never leave an example carrying a caveat the release has overtaken.** The `0.1.0` cut shipped
`deployment/compose-sample/.env` still reading *"0.1.0 is not published yet"* — accurate when
written, false the moment the release landed, and contradicted by the pin on the very next line.

## 10e — Report what you checked, including the nothing-to-do case

If the version-bearing files are already correct — the common case, since they are usually written
during the cycle leading up to the cut — say so explicitly in the Step 12 report rather than silently
skipping the step. **"Checked, already correct" and "forgot to check" must not look alike.** Report
the counts from both 10a passes, so a zero states which zero it is.

## 10f — Prove the sample against the published image

Everything above is text. The sample is the one artifact that *uses* the pin, and until this step nothing
had been able to pull it — the image did not exist before the release. Run it:

```bash
python3 .plan/execute-script.py plan-marshall:build-maven:maven run \
  --command-args "verify -Pcompose-sample -pl deployment -am -DskipTests" --timeout 900
```

It brings the stack up from the pin in `deployment/compose-sample/.env`, runs `check-bff-login.sh` — a real
login through the BFF at `https://localhost:8443/app` — and tears the stack down. **Read the build log,
not the exit code** (Maven reports `status: running` after 300 seconds on a long build —
[references/operator-mechanics.md](../references/operator-mechanics.md)): it must show
`Found ghcr.io/cuioss/api-sheriff:<version> locally` (or its pull) and `Logged in through the BFF`.
It needs Docker with Compose v2, `keytool`, `openssl`, `python3` and `curl` on the host, three registries
(`ghcr.io`, `quay.io`, Docker Hub) and the sample's host ports free — check `docker ps` first, since a
stack left by another session fails it for a reason that has nothing to do with the release.

If it fails, the pin or a caveat is wrong *or the image is*: that is a finding about the release, not a
reason to edit the test.

## 10g — Ship it as one pull request

One branch from fresh `main` (`chore/point_docs_at_<version>`), one PR. Its footprint is `*.adoc` and the
sample's `.env`, which `CLAUDE.md` § Pre-Commit Process classifies as documentation-only — the Maven gates
are skipped, and 10f is the proof that matters. **It is not a `skip-bot-review` PR**: the bots read it,
they have caught real defects in exactly this kind of text (a prerequisite list that omitted two
registries and the host tools), and every thread is answered and resolved before the merge
([references/operator-mechanics.md](../references/operator-mechanics.md) — including the CodeRabbit
free-review limit, which can add an hour).

## `build-parent/example/pom.xml` — NOT here

The example POM's `<parent><version>` and its `doc/user/downstream-parent.adoc` mirrors move to the
trunk's new SNAPSHOT in **Step 7a**, right after the run completes, not in this step. **Do not start
Step 10 until the Step 7a PR is `MERGED`** (enqueued is not enough); then re-run the Step 7a parity
check on a freshly pulled `main` and report its `reactor=… example=…` line. Do not re-bump them here
— a failing check means Step 7a has not landed, and the fix is to land it.
