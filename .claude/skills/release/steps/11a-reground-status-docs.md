# Step 11a — Reground the status documents

> Part of the [release skill](../SKILL.md). Read its [guarded-block conventions](../SKILL.md#guarded-block-conventions) before running any block here.

**A status document states what is true now — never what was done.** The documents that list open
issues, known limitations, planned work and open gaps rot in one direction: items get implemented by
changes that never looked at the list, and the list keeps carrying them, or carries the story of how
they were retired. Step 10c re-verifies the README's Known Limitations because the release vouches for
it; this step is the same discipline applied to **every** status document, plus the rule that decides
what is *allowed to stay* in one.

**Run it after the Step 10 PR is `MERGED`** (both touch `README.adoc`), and as its own PR. It is not
release-coupled, so a cut that only needs the pins can skip it — **say so in the report** rather than
letting "skipped" and "forgot" look alike.

## 11a.1 — Enumerate the set; do not trust a list

```bash
git grep -n -i -E '^=+ .*(Known Limitations|Open Gaps|Open [A-Za-z ]*Verdicts|Planned, Not Implemented|Out of Scope|Next Steps|Deferred)' -- '*.adoc'
git grep -l -i -E 'Report-Only Finding|Verified as still open|still open at' -- '*.adoc'
```

The set the headings grep produced at the 0.2.6 cut, and what the passes made so far did with each. The
first four rows are the 0.2.6 pass; the last two were walked in a follow-up after the cut, because the
0.2.6 pass had not covered them:

| document | section | walked |
|---|---|---|
| `README.adoc` | *Known Limitations* | 0.2.6 pass: reworded |
| `doc/fapi_status.adoc` | the requirement matrix, *Open Gaps and Next Steps*, *Out of Scope* | 0.2.6 pass: reworded |
| `doc/features-analysis.adoc` | *Tier 3 — Planned, Not Implemented*, the summary matrix | 0.2.6 pass: no change |
| `doc/development/declared-limit-assertion-coverage.adoc` | *Open Gaps* and the two *Report-Only Finding* sections | 0.2.6 pass: reworded |
| `doc/development/test-corpus-integrity.adoc` | *Open Strengthening Verdicts in the Integration Lane* | follow-up pass: 9 rows, 6 closed and removed, 3 kept |
| `doc/development/cookie-deliverability-blindness.adoc` | the *enumerated property surface* and its *Standing backlog* — an analysis note with no status heading | follow-up pass: backlog kept (two unasserted properties), history reworded |

**A document the grep finds that is not in this table is a row it is missing — add it. A row the grep no
longer finds was restructured — say so in the report.** A pass that cannot say which documents it left
unwalked has reported a coverage it does not have; an analysis note with no status heading (the cookie
row) is found by reading the document for a *backlog*, *count* or *remaining* statement, not by grep.
Walk the set **one by one**: a rewrite of the whole set in one sweep verifies nothing.

## 11a.2 — Verify each item against the thing that makes it true

For every open item, find its producer and read it — "no one mentioned it" is not verification.

| claim | evidence that settles it |
|---|---|
| a control exists / does not exist | the class that implements it, and the test that goes red if it is removed (`doc/development/declared-limit-assertion-coverage.adoc`: *if the key were deleted, would a test go red?*) |
| a gap in the engine (`token-sheriff`) | the engine's source **at the pinned version** — `gh api -H "Accept: application/vnd.github.raw" "repos/cuioss/TokenSheriff/contents/<path>?ref=<version.token-sheriff>"` — never the engine's `main` and never a memory of an earlier version |
| a bound or cap (`256 per source`, a size, a timeout) | the constant in the code **and where in the flow it applies** — a cap on retained state is not a bound on outbound requests (the 0.2.6 pass found exactly that conflation) |
| an integration test covers it | the test file exists **and its Javadoc says it proves that**, not a name match |
| a coverage-matrix row is `GAP` / `PARTIAL` | grep the test sources for the key; a row can be open for a reason that has since closed |
| a config key written in prose | the key's **schema shape** — `not_modified.enabled`, not `not_modified: false`. A reader copies the token, and the loader validates against the schema before binding. A review bot caught this at 0.2.6 |

Cross-check the same fact in the other documents that state it (`doc/user/bff-session.adoc` states the
login-record bounds the FAPI document refers to). Two documents that disagree are a finding.

## 11a.3 — Decide each item, then rewrite

| verdict | action |
|---|---|
| **Still open, accurately worded** | keep |
| **Still open, but the text carries more than status** | cut it to *the limit, its bound, the mitigation an operator has* |
| **Partly closed** | narrow it to the part that is still open |
| **Implemented / closed** | **delete the entry.** Do not move it to a "done" list, do not leave a "now fixed" note. History belongs to the ADRs, the release notes and `git log` |
| **Wrong against the code** | correct it — and look for the same claim elsewhere |

**What a status entry must not carry:**

- **How a closed item was closed.** *"Three rows once stood here and were closed by …"* is a lesson, not a
  status; keep the lesson only where it is stated once and still teaches (the matrix rows that name their
  dedicated instance do), never as narrative about the past.
- **History words.** Sweep for them and read each hit:

  ```bash
  git grep -n -i -E 'since (token-sheriff|[0-9]+\.[0-9])|was once|previously|formerly|used to|retired|this row was|no longer|from [0-9]+\.[0-9]+(\.[0-9]+)? on' -- README.adoc doc/fapi_status.adoc doc/features-analysis.adoc doc/development/*.adoc
  ```

  A hit is **history** (delete or rewrite as a present-tense fact) or a **current condition that names a
  version** (keep: *"tags up to and including 0.2.4 are `linux/amd64` only"* tells a consumer what to
  expect of a tag, and Step 10 lists it in its never-touch set). The test is whether a reader who has
  never seen the old state needs the sentence to act correctly now.
- **The safeguards around a limit.** A limitation entry states the limit, its bound and the operator's
  mitigation. The controls that are implemented belong in the document that states them
  (`doc/fapi_status.adoc`, the configuration reference) — link to it, do not restate it.

**Report-only findings stay as findings.** A section recording *"reported, not fixed"* is current status as
long as the defect stands; verify the defect still stands (the guard still globs the way the note says, the
count still matches the tagged block) and keep it. Delete it only when the code no longer has the hole.

## 11a.4 — Ship it as one pull request

One branch from fresh `main` (`docs/reground_status_<version>`), one PR. The footprint is `*.adoc` only,
which `CLAUDE.md` § Pre-Commit Process classifies as documentation-only — the Maven gates are skipped. **It
is a bot-reviewed PR** (the label `skip-bot-review` is for the version bump, not for this): the bots read
prose against the schema and the code, and answer-and-resolve applies to every thread
([references/operator-mechanics.md](../references/operator-mechanics.md) — including the CodeRabbit
free-review limit).

## 11a.5 — Report

For each document in the set: items **kept**, **reworded**, **removed**, **found wrong and corrected** —
as counts, so "nothing to change" states which nothing it is. Name every document the grep found that
the walk did **not** cover, and why. Include the PR.
