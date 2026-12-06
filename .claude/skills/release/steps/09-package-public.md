# Step 9 — The package is public: set it after the first release, prove it anonymously after every release

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

**After the first release, set the GHCR `api-sheriff` package to *public*; after *every* release, prove
outside consumers can still pull it.** The setting is a one-time act and has been done; the proof is one
anonymous pull and is the only check in this runbook that stands in the position of someone outside the
organisation. Skipping it because "it was set at 0.1.0" is how a visibility regression would ship.

Setting it, once — organisation package settings → `api-sheriff` → *Change visibility* → **Public**.

This is a GitHub UI action; it cannot be done from the repository, and the in-workflow smoke step
**cannot detect that it is missing** because it pulls with the job's own credentials.

> **The `0.1.0` cut IS the first release, so this section is live, not hypothetical.** Until it is
> done, every check stays green while `docker pull` fails for everyone outside the organisation.

> **PICK *PUBLIC*, NOT *INTERNAL* — the dialog offers all three and `Internal` is the trap.** On the
> 0.1.0 cut the first attempt landed on `Internal`, which reads as "not private, job done" and is
> not. Internal grants every `cuioss` member a pull, so **an org member's `docker pull` succeeds,
> `imagetools inspect` resolves, and `cosign verify` passes** — while anonymous consumers still get
> `401`. Every authenticated check an operator is likely to reach for confirms the wrong thing.
> Internal is also the default landing spot for org-owned packages under some enterprise settings,
> so it is easy to select without noticing.

Confirm afterwards. **Assert the field, then prove the anonymous path — both, in this order.** The
API check names the exact failure (`internal` vs `public`); the anonymous pull is what actually
proves an outside consumer can get the image:

```bash
# 1. ASSERT THE FIELD, when the token can read it. It needs read:packages; without it the API answers
#    403 and the field is UNREADABLE - which is a state to report, not a pass and not a failure.
if VIS=$(gh api /orgs/cuioss/packages/container/api-sheriff --jq .visibility 2>/dev/null); then
  test "$VIS" = "public" \
    || { echo "STOP: package visibility is '${VIS}', not 'public' - outside consumers cannot pull" >&2; exit 1; }
  echo "OK: package visibility field is public"
else
  VIS=unreadable
  echo "NOTE: the visibility field is not readable with this token (no read:packages) - the anonymous proof below carries the verdict, and the report says 'unreadable'" >&2
fi

# 2. PROVE THE ANONYMOUS PATH with an EMPTY Docker config: no cached credential can turn this into an
#    authenticated check that passes while the package is internal - and the operator's own login is
#    left alone. (`docker logout ghcr.io` would delete it; do not use it for this.)
CODE=$(curl -sS -o /dev/null -w '%{http_code}' \
  "https://ghcr.io/token?scope=repository%3Acuioss%2Fapi-sheriff%3Apull&service=ghcr.io") \
  || { echo "ERROR: the anonymous token probe did not evaluate" >&2; exit 1; }
test "$CODE" = "200" \
  || { echo "STOP: the anonymous token probe answered ${CODE}, not 200 - outside consumers cannot pull" >&2; exit 1; }
ANON_CONFIG=$(mktemp -d)
DOCKER_CONFIG="$ANON_CONFIG" docker pull ghcr.io/cuioss/api-sheriff:<version> > /dev/null \
  || { rm -rf "$ANON_CONFIG"; echo "STOP: the anonymous pull failed" >&2; exit 1; }
rm -rf "$ANON_CONFIG"
echo "OK: anonymous token probe 200 and anonymous pull succeeded (visibility field: ${VIS})"
```

**Report what you actually observed.** The field's value verbatim when it was readable; `unreadable (HTTP
403, no read:packages)` when it was not — never a bare "public". When it was unreadable, the anonymous
probe and pull are the whole evidence and the report says so. Widening the token's scope is the user's
call (`gh auth refresh -h github.com -s read:packages`), not a step to take unasked.

> **A still-`401` anonymous probe right after the change is usually `internal`, not propagation
> lag.** The visibility switch takes effect immediately. Re-read the `visibility` field before
> waiting on a delay that is not happening — on the 0.1.0 cut, ten polls over ~150 s all returned
> `401` and the field said `internal` the whole time. A quick unauthenticated corroboration:
>
> ```bash
> curl -sS -o /dev/null -w "%{http_code}\n" \
>   "https://ghcr.io/token?scope=repository%3Acuioss%2Fapi-sheriff%3Apull&service=ghcr.io"
> ```
>
> `200` means public; `401` means it is not, whatever the settings page appears to show.
