# Step 8 — Verify that EXACTLY ONE release fired

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

> **"It worked" is not the check. "Exactly one of each" is.** A `force: true` tag push and a
> re-runnable workflow both make "more than one" a real failure mode, and a duplicate is far harder
> to see than an absence.

Expected artifact set at `<version>`:

**1 — one git tag** (bare, no prefix; `cui-parent-pom` sets `<tagNameFormat>@{project.version}</tagNameFormat>`):

```bash
git fetch --tags --force \
  || { echo "ERROR: git fetch --tags failed - the counts below would read a stale view" >&2; exit 1; }
test "$(git tag --list '<version>' | wc -l)" -eq 1 \
  || { echo "STOP: expected exactly one LOCAL tag <version>" >&2; exit 1; }
test "$(git ls-remote --refs --tags origin 'refs/tags/<version>' | wc -l)" -eq 1 \
  || { echo "STOP: expected exactly one REMOTE tag <version>" >&2; exit 1; }
echo "OK: exactly one tag <version>, local and remote"
```

> **`| grep -w '<version>'` would be the wrong check here** — for the reasons Step 3(iv) already
> gives: `.` is a regex any-character and `-w` treats `-` as a word boundary, so `-w '0.1.0'` also
> matches `0.1.0-rc1`. The exact `refs/tags/<version>` pattern plus `--refs` (which drops the
> `^{}` peeled ref an annotated tag also publishes) counts one ref and nothing else.

**2 — one GitHub release:**

```bash
gh release view '<version>' --repo cuioss/API-Sheriff --json tagName,name,createdAt,url
gh release list --repo cuioss/API-Sheriff --limit 10
```

**3 — one Maven Central deployment** of `de.cuioss.sheriff.gateway:*:<version>`. Propagation lags
the run; allow time before treating an absence as a failure:

⛔ **A `404` here is lag, not "unpublished" — and the release log will tempt you to read it the other way.**
The effective release profile configures `central-publishing-maven-plugin` with `autoPublish=true` and
`waitUntil=validated`, so the `release` job returns as soon as the deployment is validated and the
Portal then publishes it on its own. The plugin nevertheless prints *"Deployment `<uuid>` has been
validated. To finish publishing visit https://central.sonatype.com/publishing/deployments"* — that line
is **boilerplate emitted at the validated state regardless of `autoPublish`**. The line that states what
actually happens is the one **before** it: *"Uploaded bundle successfully … Deployment will publish
automatically"*.

At the 0.2.0 cut that boilerplate was misread as "validated, awaiting a manual Publish, still
droppable", and on that premise the `0.2.0` tag and GitHub release were deleted — while the Portal was
already publishing. Both had to be restored. The measured lag was ~38 minutes (validated `08:21:44`,
`maven-metadata.xml` `lastUpdated` `08:59:28`). **A green `release` job means the jars are irrevocable,
exactly as [references/partial-release.md](../references/partial-release.md) § *The release is NOT atomic* says. Never act on "it is still droppable" without reading the
deployment's state in the Portal itself.**

The release stages exactly **three** coordinates — `api-sheriff`, `api-sheriff-parent` and
`api-sheriff-build-parent` (read off the `central-staging/…` lines of the `release` job log at the 0.2.0
cut; the other reactor modules are not deployed). Probe all three, and classify the status rather than
collapsing every failure into "lag":

```bash
V='<version>'
BASE=https://repo1.maven.org/maven2/de/cuioss/sheriff/gateway
present=0; lag=0; broken=0
for a in api-sheriff api-sheriff-parent api-sheriff-build-parent; do
  code=$(curl -sS -o /dev/null -w '%{http_code}' "$BASE/$a/$V/") || code=transport-error
  case "$code" in
    200) present=$((present+1)); echo "OK   $a:$V" ;;
    404) lag=$((lag+1));         echo "LAG  $a:$V (404 - propagation, re-check later)" ;;
    *)   broken=$((broken+1));   echo "FAIL $a:$V ($code - NOT a propagation signal)" >&2 ;;
  esac
done
[ "$broken" -eq 0 ] || { echo "ERROR: the check did not evaluate cleanly - this is NOT a pass" >&2; exit 1; }
[ "$present" -eq 3 ] || { echo "NOT YET: $present/3 present, $lag still 404 - re-run later" >&2; exit 1; }
echo "OK: all three coordinates present on Central"
```

Only a `404` is propagation; any other status, or a transport failure, means the check never
evaluated and is reported as such. **All three must be present** — one coordinate showing up is not
the release showing up.

**4 — one container image index, at the matching version, over exactly two platform images.**
Precisely: **one index digest carrying two tags; the index lists exactly `linux/amd64` and
`linux/arm64`; each platform image carries the release version label for its own platform; and
three signatures verify** — the index digest and both platform digests.

These commands run with whatever credentials the operator's Docker holds, so they prove **the
artifacts**, not **access for outside consumers** — a private or `internal` package passes every one of
them. Step 9 is the anonymous proof; say in the report which checks were which.

**4a — one index digest, two tags.** Resolve **both** tags to a digest and compare them.
`imagetools inspect` answers from the registry rather than the local cache, so the comparison is
about what was published, not about what this machine happens to hold:

```bash
IMAGE=ghcr.io/cuioss/api-sheriff
TAG_SHA=sha-<40-char release-tag commit SHA>

VERSION_DIGEST=$(docker buildx imagetools inspect "$IMAGE:<version>" | awk '/^Digest:/{print $2; exit}')
SHA_DIGEST=$(docker buildx imagetools inspect "$IMAGE:$TAG_SHA" | awk '/^Digest:/{print $2; exit}')
echo "version tag -> $VERSION_DIGEST"
echo "sha tag     -> $SHA_DIGEST"

if [ -n "$VERSION_DIGEST" ] && [ "$VERSION_DIGEST" = "$SHA_DIGEST" ]; then
  echo "OK: one digest, two tags"
  echo "INDEX_DIGEST=$VERSION_DIGEST"
else
  echo "STOP: the tags disagree, or a digest did not resolve - this release is NOT verified" >&2
  exit 1
fi
```

The digest is read off the `Digest:` line rather than through `--format '{{.Manifest.Digest}}'`: some
buildx versions ignore the format and print the whole description, and two tags that print differently
then look like two digests (a false "the tags disagree" at the 0.2.6 cut).

**An empty digest is a failed check, not a passed one** — hence the `-n` guard: an unauthenticated
pull of a still-private *or still-internal* package (Step 9) returns nothing, and comparing two
empty strings would otherwise report success.

**4b — that digest is an index over exactly the two platforms.** Read the index document itself and
take the two platform digests out of it — never from a fresh tag lookup, so they belong to the index
just verified. Requires `jq`:

```bash
IMAGE=ghcr.io/cuioss/api-sheriff
INDEX_DIGEST=<the INDEX_DIGEST 4a echoed>   # re-declare it: this block is its own shell

RAW=$(docker buildx imagetools inspect --raw "$IMAGE@$INDEX_DIGEST") \
  || { echo "ERROR: could not read $IMAGE@$INDEX_DIGEST - the check did not evaluate" >&2; exit 1; }
MEDIA_TYPE=$(printf '%s' "$RAW" | jq -r '.mediaType // ""')
case "$MEDIA_TYPE" in
  application/vnd.oci.image.index.v1+json|application/vnd.docker.distribution.manifest.list.v2+json) ;;
  *) echo "STOP: $INDEX_DIGEST is not an image index (media type '$MEDIA_TYPE')" >&2; exit 1 ;;
esac
PLATFORMS=$(printf '%s' "$RAW" | jq -r '.manifests[] | "\(.platform.os)/\(.platform.architecture)"' | sort | paste -sd ' ' -)
test "$PLATFORMS" = "linux/amd64 linux/arm64" \
  || { echo "STOP: the index lists '$PLATFORMS', expected exactly 'linux/amd64 linux/arm64'" >&2; exit 1; }
AMD64_DIGEST=$(printf '%s' "$RAW" | jq -r '.manifests[] | select(.platform.architecture == "amd64") | .digest')
ARM64_DIGEST=$(printf '%s' "$RAW" | jq -r '.manifests[] | select(.platform.architecture == "arm64") | .digest')
echo "OK: one index over exactly linux/amd64 and linux/arm64"
echo "AMD64_DIGEST=$AMD64_DIGEST"
echo "ARM64_DIGEST=$ARM64_DIGEST"
```

The platform check compares the **sorted, space-joined list**, so a third entry — an attestation, a
third platform — or a platform listed twice fails it as surely as a missing one.

**4c — each platform image carries the release version, for its own platform.** Pull each platform
digest explicitly for its platform — an arm64 image pulls and inspects on an amd64 machine, it just
cannot run there — and check its OS, architecture and version label together:

```bash
IMAGE=ghcr.io/cuioss/api-sheriff
AMD64_DIGEST=<the AMD64_DIGEST 4b echoed>   # re-declare both: this block is its own shell
ARM64_DIGEST=<the ARM64_DIGEST 4b echoed>

for PAIR in "linux/amd64=$AMD64_DIGEST" "linux/arm64=$ARM64_DIGEST"; do
  PLATFORM=${PAIR%%=*}
  DIGEST=${PAIR#*=}
  docker pull --platform "$PLATFORM" "$IMAGE@$DIGEST" > /dev/null \
    || { echo "ERROR: could not pull $PLATFORM $DIGEST - the check did not evaluate" >&2; exit 1; }
  SEEN=$(docker image inspect "$IMAGE@$DIGEST" \
    --format '{{.Os}}/{{.Architecture}} {{index .Config.Labels "org.opencontainers.image.version"}}')
  test "$SEEN" = "$PLATFORM <version>" \
    || { echo "STOP: $IMAGE@$DIGEST reports '$SEEN', expected '$PLATFORM <version>'" >&2; exit 1; }
  echo "OK: $PLATFORM -> $DIGEST, version <version>"
done
```

The join already asserts the index shape in its `Assert every index tag names one two-platform
index` step, and each leg checked its own labels in `Smoke the published image by digest`; the
commands above are the **independent** confirmation, which is the whole point of this step — a check
that only re-reads the workflow's own claim confirms nothing.

**4d — three signatures.** Verify the Cosign signature of **each of the three digests**, using
**exactly** these two identity values. They are derived from the `join` job's OIDC identity — the
job that signs — which embeds the ref the run was triggered from, and every release this project has
cut embedded the **same** one, `refs/heads/main`:

```bash
IMAGE=ghcr.io/cuioss/api-sheriff
INDEX_DIGEST=<the INDEX_DIGEST 4a echoed>   # re-declare all three: this block is its own shell
AMD64_DIGEST=<the AMD64_DIGEST 4b echoed>
ARM64_DIGEST=<the ARM64_DIGEST 4b echoed>

for DIGEST in "$INDEX_DIGEST" "$AMD64_DIGEST" "$ARM64_DIGEST"; do
  test -n "$DIGEST" || { echo "STOP: a digest is empty - re-declare all three from the echoes" >&2; exit 1; }
  cosign verify "$IMAGE@$DIGEST" \
    --certificate-oidc-issuer https://token.actions.githubusercontent.com \
    --certificate-identity-regexp '^https://github\.com/cuioss/API-Sheriff/\.github/workflows/release\.yml@refs/heads/main$' \
    > /dev/null \
    || { echo "STOP: $IMAGE@$DIGEST does not verify under the published identity" >&2; exit 1; }
  echo "OK: signature verified for $DIGEST"
done
```

**All three must verify.** The index signature does not stand in for the platform ones: a consumer
who pins a platform digest pulls that digest, and `cosign` checks the signature of exactly the
reference it is given.

⚠ **Verify with Cosign v3, not v2.** The workflow installs Cosign through `sigstore/cosign-installer`
v4.x, which defaults to Cosign **v3**, and v3 attaches the signature in the new Sigstore bundle format.
Cosign **v2 cannot see it** and reports *"no signatures found"* — a result that reads exactly like a
supply-chain failure and is not one. Without a local install, the official image works — **pinned by
digest**, because a verification step must not pull its own verifier by a mutable tag:
`docker run --rm ghcr.io/sigstore/cosign/cosign:v3.0.6@sha256:de9c65609e6bde17e6b48de485ee788407c9502fa08b8f4459f595b21f56cd00 verify …`
with the same two identity flags (the digest is the multi-arch index `v3.0.6` resolved to at the 0.2.1
cut). At that cut v2.4.1 reported no signatures and v3.0.6 verified the same digest cleanly.

**Both release paths sign under `refs/heads/main`, and that is read off the certificates rather than
inferred from the trigger config.** 0.1.0 (`github_workflow_trigger = workflow_dispatch`) and 0.1.1
(`github_workflow_trigger = pull_request`) both carry
`job_workflow_ref = .../workflows/release.yml@refs/heads/main`. A pull request closed *by being
merged* runs against the branch it was merged into, so the merge path never produces a merge-ref
identity. The value is a *regexp* only because the identity string contains dots that must be
escaped; it stays anchored at both ends and bound to this repository and this workflow file — **do
not** relax it to a wildcard. The workflow runs this same command against all three digests it
signs, so a failure here is a real supply-chain signal, not a stale expectation.

**Six sites in three files carry this pattern** — `.github/workflows/release.yml` **three times**
(the `A CONSUMER VERIFIES WITH EXACTLY THESE TWO VALUES` comment block, the `join` verify step's
`RELEASE_IDENTITY_REGEXP` env value, and the same step's dry-run `IDENTITY_REGEXP`, which carries
the pattern's repository-and-workflow prefix with the dispatching ref in place of `refs/heads/main`),
`doc/user/container-image.adoc` **twice** (the operator-facing commands for the index digest and for
a platform digest), and this step file once (4d above). Nothing mechanical keeps them in sync; changing
one means changing all six. ADR-0070 records the same value as part of its decision, but an ADR is
never edited — a change of identity is a new ADR, not a seventh site.

> **Ignore the benchmark run this triggers.** `.github/workflows/benchmark.yml` fires on
> `push: tags: ["*"]`, so the release's tag push **starts a benchmark run**. That run belongs to the
> release, not to a code change, and **its lane is known-flaky**. Do **not** read it as a pass or a
> failure of the released code, and do not block the release on it.
