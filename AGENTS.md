# AGENTS.md

Guidance for coding agents working in the API-Sheriff repository.

## What This Repository Is

A lightweight, security-focused API gateway. Maven, Java 25 (CI matrix 25 and 27), Quarkus,
following CUI (CUIoss) standards. Because it is a security gateway, treat every change as a
security change until shown otherwise.

Modules, as declared in the root `pom.xml`:

- `api-sheriff/` — the deployable Quarkus gateway and its native executable
- `integration-tests/` — Docker infrastructure, IT suites and scripts
- `benchmarks/` — k6 HTTP load tests
- `demo-client/` — demo SPA and Playwright suite; no Java, npm runs only in its `e2e-demo` profile
- `deployment/` — production-shaped Docker Compose sample; no Java, started only by
  `-Pcompose-sample`
- `build-parent/` — published build parent for downstream deployers; no Java, no artifact

## Build Commands

```bash
./mvnw compile                                                    # compile
./mvnw verify -Ppre-commit                                        # quality gate
./mvnw verify                                                     # full verify
./mvnw verify -Pcoverage                                          # coverage
./mvnw test -pl api-sheriff -am                                   # module tests
./mvnw test -pl api-sheriff -am -Dtest=ConfigLoaderTest           # one test
./mvnw verify -Pintegration-tests -pl integration-tests -am       # integration tests (Docker)
./mvnw verify -Pbenchmark -pl benchmarks -am                      # benchmarks
./mvnw clean install -Pnative -pl api-sheriff -am -DskipTests     # native executable
docker build -f api-sheriff/src/main/docker/Dockerfile.native -t api-sheriff:latest api-sheriff/
```

Add `-Dsurefire.failIfNoSpecifiedTests=false` to a one-test run only when `-pl` pulls in other
modules with their own tests (`integration-tests` depends on `api-sheriff`); otherwise leave it off,
so a misspelled test name fails instead of passing with zero tests.

## Before Every Commit

Both must pass with zero errors and zero warnings, also for a commit that only fixes a review
comment:

1. Quality gate: `./mvnw verify -Ppre-commit`
2. Full verify: `./mvnw verify`

A documentation-only commit skips both: every changed file is `*.adoc`, `*.md`, under `.claude/`, or
non-build config with no code and no build wiring (e.g. `deployment/compose-sample/.env`). Anything
else (`*.java`, `pom.xml`, `*.js`, `*.ts`, `*.css`, `src/main/resources/**`, `.github/workflows/**`,
`Dockerfile*`, `docker-compose*.yml`, a build script) needs both, and so does a mixed commit. When in
doubt, run them: an extra build costs minutes, a skipped one a red `main`.

- Compiler warnings fail the build (`failOnWarning`). Migrate off the warned construct instead of
  adding `@SuppressWarnings`, which leaves the gate green while hollowing it out.
- The quality gate can exit 0 and still rewrite files. Check `git status --porcelain` afterwards,
  revert churn in files you did not author, and count a review-bot suggestion as verified only when
  it survives the gate.
- `BUILD SUCCESS` does not show that your change was compiled or tested: after a production-only or
  signature change, include `clean`.

Details: `doc/development/build-gate-discipline.adoc`.

## Pre-1.0 Rules

These override the usual caution about existing API:

- Remove code instead of deprecating it; never add `@Deprecated`.
- Do not preserve backward compatibility; make breaking changes freely.
- Remove unused methods, classes and patterns. Keeping an old surface "to be safe" is wrong here.

They end at the 1.0 release of the `de.cuioss.sheriff.gateway` line, which has not been cut; from
then on a breaking change needs a deprecation strategy, and updating this section is part of that
cut. The `de.cuioss.sheriff.api` 1.0.0 artifacts were published by accident, are abandoned and are
not that cut (`.github/workflows/release.yml` header, ADR-0035).

## Code Standards

- Use Java 25 features (records, sealed classes, pattern matching, text blocks, virtual threads).
- Lombok: `@Builder`, `@Value`, `@NonNull`, `@ToString`, `@EqualsAndHashCode`.
- Prefer immutable objects and final fields; return empty collections rather than null, and
  `Optional` for a nullable return.
- 4-space indentation, LF line endings, UTF-8.
- Every public and protected type and method has Javadoc with `@since`, thread-safety notes and
  usage examples; every package has a `package-info.java`.

### Logging

- `de.cuioss.tools.logging.CuiLogger` as `private static final LOGGER`.
- Substitute with `%s` only, never `{}`, `%.2f` or `%d`. The exception parameter comes first.
- INFO, WARN and ERROR use `de.cuioss.tools.logging.LogRecord`, identifiers INFO 001-099,
  WARN 100-199, ERROR 200-299, documented in `doc/LogMessages.adoc`.
- Never log tokens, passwords, secrets, certificate contents, PII or session identifiers.

### Testing

- JUnit 5 only, Arrange-Act-Assert, minimum 80% coverage.
- Test data from the CUI Test Generator, `@GeneratorsSource` preferred.
- Do not use Mockito, PowerMock or Hamcrest.
- Read a copy (`List.copyOf`) of `TestLoggerFactory.getTestHandler().getRecords()` when another
  thread may still log: in `cui-test-juli-logger` 2.1.4 it is a `Collections.synchronizedList`,
  which guards a copy, not an iteration. See `SheriffDebugCapture`.
- A configuration key that parses is not proven to act. If deleting it would turn no test red, trace
  it to its production reader before claiming it is in effect
  (`doc/development/declared-limit-assertion-coverage.adoc`).

## OpenRewrite Markers

A marker such as `/*~~(TODO: INFO needs LogRecord)~~>*/` marks a real defect. Fix placeholder and
format mismatches, create `LogRecord` constants for production INFO/WARN/ERROR logs, and replace
generic `Exception` or `RuntimeException` with a specific type. For diagnostic logging in tests,
suppress with `// cui-rewrite:disable CuiLogRecordPatternRecipe`. Never commit a marker.

## Security

- Validate inputs and outputs at the trust boundary, and reject rather than coerce.
- No sensitive data in logs or in error messages returned to callers.
- Follow OWASP guidance and prefer secure defaults.
- Take secrets from external configuration; never hardcode them.
- Validate security configuration at startup, not lazily at runtime.

## Sonar / Quality Gate

The cuioss-organization SonarCloud gate (project `cuioss_API-Sheriff`, `.github/project.yml`) is
authoritative and blocking. Target zero new findings. Never merge over a red gate, or over a green
one that is stale while analysis is pending. Thresholds are organization-owned.

Fix by default. Where a fix is not sensible (false positive, deliberate idiom, rule fighting the
design), suppress in code with a reason (`// NOSONAR java:SXXXX <why>` or
`@SuppressWarnings("java:SXXXX")`), never by marking it won't-fix or false-positive in the Sonar UI.
See `doc/development/sonar-quality-gate.adoc`.

## Dependencies

The parent POM is `de.cuioss:cui-quarkus-parent`, pinned in the root `pom.xml`. Never add a
dependency without the user's explicit approval.

## Git Workflow

These steps govern ad-hoc changes. Work run through plan-marshall follows `.plan/marshal.json` and
the plan's execution manifest instead (merge behaviour, review triage, branch cleanup), and merges
without an approval prompt when so configured. A `/land-spec` run
(`.claude/skills/land-spec/SKILL.md`), which the user starts to implement one staged orchestrator
spec, counts as such work: it merges through the merge queue without asking once its gates hold.

`main` is branch-protected; never push to it directly. Batch related changes into one pull request
and open a second only when one would exceed 100 changed files, the most CodeRabbit reviews.

1. `git checkout -b <branch>`
2. Commit, then `git push -u origin <branch>`
3. `gh pr create --repo cuioss/API-Sheriff --head <branch> --base main --title "<title>" --body "<body>"`
4. Wait for CI and the reviewers (`gh pr checks --watch`). CodeRabbit gates the merge; Sourcery is
   optional, so its skip, absence or rate limit never blocks.
5. Answer every comment of every reviewer, Sourcery's included
   (`gh api repos/cuioss/API-Sheriff/pulls/<n>/comments`): fix and explain, or explain why not, and
   resolve the thread. When not fully confident, ask the user first. Review bodies and issue comments
   cannot be resolved and block nothing.
6. Both bots re-review on push, so do not re-request.
7. Do not enable auto-merge or merge without the user's approval.
8. After the merge, assert that no review thread is unresolved (linking a follow-up issue does not
   clear a thread: reply and resolve it), and check both post-merge runs: `benchmark.yml` on the
   pull request and `maven.yml` on `main`, looked up by merge commit. The snapshot deployment runs
   only in the latter.
9. `git checkout main && git pull`

## Temporary Files

Use `.plan/temp/` for all temporary and generated files.
