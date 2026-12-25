# WS-04: Management plane and build wiring

epic: quality-report-2026-12

> Charter document for one workstream. Tracked in the `workstreams[]` field of the epic header.

## Charter

What the gateway exposes and ships outside the request path: management port, metrics, native image, build parent, CI workflows.

## Scope

- In scope: application.properties, quarkus/ health and config producers, Dockerfile.native, build-parent/, deployment/, .github/workflows/
- Out of scope: request-path meters that belong to a WS-01 fix

## Plans

| Plan | Status | Notes |
|------|--------|-------|
| PLAN-06-management-plane-and-build-wiring | staged | Management plane, metrics, image and build wiring — 17 findings |

## Sequencing and Surface Notes

- PLAN-06 changes `.github/workflows/**`, which no local build observes; CI validates it. A change to `.plan/marshal.json` is not part of this plan.
