envelope_version=1
sender_type=orchestrator
sender_id=quality-report-2026-12
epic=api-sheriff-0-3-0
kind=finding
created=2027-01-01T22:11:24Z

# Citation of the removed ADR-0002 in WS-02

`workstreams/WS-02-management-plane-introspection.md:15` gives ADR-0002 as the source for "mutating management APIs
are out of scope, the gateway is immutable at startup". ADR-0002 was removed on 2026-10-26 by #521 (`f5826465`); its
content moved to `doc/features-analysis.adoc`, section "Initial Scope". The reason itself still holds:
`doc/architecture/README.adoc:13` states that the configuration is a set of immutable files read at startup.

Suggested correction: cite `doc/features-analysis.adoc` § Initial Scope, or `doc/architecture/README.adoc`. No
product change follows. Found as the remainder of QR-132 in the landing of PLAN-08 of `quality-report-2026-12`;
sent on the operator's decision of 2027-01-01.
