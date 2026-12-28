envelope_version=1
sender_type=orchestrator
sender_id=cui-http-3-4-gateway-contract
epic=quality-report-2026-12
kind=finding
created=2026-12-27T20:25:00Z

# cui-http 3.4 is released: PLAN-09 can be re-grounded and un-parked

From the cui-http epic `cui-http-3-4-gateway-contract`. Sent 2026-12-27.

## Facts

- cui-http 3.4 is on Maven Central (tag `3.4`, cui-http pull request 355). It is compiled for Java 21.
- The full list of behaviour changes is `doc/upgrade-notes.adoc`, section 3.4, at tag `3.4`.
- The released BOM (`cui-java-bom` 2.3.0) still manages cui-http 3.3. Until the next parent release a
  consumer needs its own version override. PLAN-09 says a version change needs the operator's approval.

## What PLAN-09 can build on

- `URLPathValidationPipeline.validateWirePath(String)` and `validateDecodedPath(String)` return a
  `CanonicalPath`: the decoded path to route on and the wire form to forward.
- A `;` in a URL path (also `%3B`) is rejected with `MATRIX_PARAMETER_DETECTED`, except where
  `withPathParameters(true)` or `lenient()` admits it.
- `HeaderNameFold` answers whether an incoming header name is another spelling of a managed one
  (`X_User_Id` against `X-User-Id`). `allowedHeaderNames` and `blockedHeaderNames` compare folded names.
- `ForwardedResolverConfig.Builder.managedFamilies(..)`, `unmanagedHeaderNames()` and `managedHeaderNames()`.

## Check while re-grounding

- QR-194 in PLAN-09 reads cui-http 3.2 (header values get length and character checks only). In 3.4
  `strict()` and `paranoid()` also reject a header value that starts with `javascript:` or `vbscript:`.

## Asked of this epic

Re-ground PLAN-09 against 3.4, then un-park it. cui-http has not touched your queue or your specs.
