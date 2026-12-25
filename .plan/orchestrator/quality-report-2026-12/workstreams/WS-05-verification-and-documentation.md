# WS-05: Tests and documentation

epic: quality-report-2026-12

> Charter document for one workstream. Tracked in the `workstreams[]` field of the epic header.

## Charter

Test content quality and the documentation corpus. Closed when every strengthened test fails under a named mutation and every documented statement matches the code.

## Scope

- In scope: integration-tests/, benchmarks/, demo-client/, doc/**, agent instruction files
- Out of scope: production code (a defect a test exposes is reported to the owning workstream)

## Plans

| Plan | Status | Notes |
|------|--------|-------|
| PLAN-07-test-quality | staged | Integration, benchmark and unit test quality — 45 findings |
| PLAN-08-documentation-threat-model-adr | staged | Documentation, threat model and ADR corpus — 43 findings |

## Sequencing and Surface Notes

- PLAN-08 touches pages every code plan also touches; prefer it last. PLAN-07 is disjoint from every code plan in production source.
