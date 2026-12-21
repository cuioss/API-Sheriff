envelope_version=1
sender_type=orchestrator
sender_id=operator
epic=api-sheriff-0-3-0
kind=finding
created=2026-12-21T08:43:44Z

# Framework-change follow-up: audit custom implementations, structures and config for simplification

Operator instruction 2026-12-21: analyze the changes of the latest versions thoroughly and check
whether custom implementations, structures or config can be removed or adapted to benefit from the
framework changes. The aspects below are ones already crossed during the `cui-quarkus-parent` 1.8.0
update; treat them as leads, not as an exhaustive list.

Source snapshot: API-Sheriff `main` at `6bd84224` (merge of PR #708, "update cui-quarkus-parent from
1.7.7 to 1.8.0"), carrying Quarkus 4.0.2 / Vert.x 5.2.3 and the rest of the parent 1.8.0 dependency
set. Read the new framework releases and the gateway's remaining custom wiring against each other;
do not assume the current workarounds are still needed just because they were needed to land #708.

Already crossed in #708 (verify each against the current APIs and broader codebase):

- **Jackson / JSON.** Quarkus 4's `quarkus-jackson` now supplies only Jackson 3
  (`tools.jackson.databind.json.JsonMapper`). #708 removed the extension and added
  `quarkus/JacksonObjectMapperProducer.java` to keep the Jackson 2 `ObjectMapper` injected by
  `GatewayJson`. Check whether the gateway can move its JSON rendering (and any remaining Jackson 2
  usage/dependencies) to Jackson 3 and delete the custom producer, or whether other libraries still
  force Jackson 2 and the producer should stay with a recorded reason.
- **HTTP server / TLS customizers.** Quarkus 4 replaced `HttpServerOptionsCustomizer` with
  `HttpServerConfigCustomizer` over `HttpServerConfig` / `Http1ServerConfig` / `Http2ServerConfig` /
  `ServerSSLOptions`. #708 adapted `edge/admission/EdgeHardeningOptions.java`,
  `tls/TlsServerCustomizer.java`, `tls/MtlsServerCustomizer.java`, `tls/ServerTlsDeclarationGate.java`
  and `tls/TerminatedListenerTlsAudit.java`. Check which of these customizers and the manual
  `Http2Settings` / connection-window derivation can now be expressed by built-in Quarkus/Vert.x
  configuration or reduced hook surface. Re-check the management listener's
  `quarkus.management.limits.*` coverage under Quarkus 4 (the tracked comment says Quarkus 3.40.1
  applied only part of the family).
- **Vert.x 5 HTTP/2 internals.** `edge/end/InboundStreamWindow.java` still reaches into Vert.x
  internals (`ConnectionBase`) and converts Vert.x 5's widened `streamId()` to `int`; custom
  connection-window/flow-control accounting and test-only restored Vert.x 4 window defaults exist
  around it (`GatewayEdgeEarlyResponseResetTest`). Check for public Vert.x 5 APIs replacing the
  internal access and for new HTTP/2 settings that remove manual derivation.
- **Upstream request reset/cancel.** Vert.x 5's HTTP/1.x `HttpClientRequest.reset()` no longer
  closes the connection once a response has arrived, so
  `edge/upstream/DispatchStage.resetUpstreamRequest` resets and explicitly closes the HTTP/1.x
  connection (used by `DispatchStage`, `ResponseStage` and `TerminalDispatch`). Check whether
  Vert.x 5's new request lifecycle APIs (for example `HttpClientRequest.cancel()`, or response/stream
  ownership APIs) can replace that workaround and the custom helper, including its abort/timeout and
  early-response call sites.
- **HTTP/2 relay close ordering.** `TerminalDispatch.relayOnEventLoop` now ignores a close handler
  that fires before the end handler for an already-ended HTTP/2 response (`!ctx.response().ended()`)
  and avoids resetting completed upstream exchanges. Verify whether this remains the minimal
  framework-compatible shape or whether a Vert.x 5 API makes the guard unnecessary.
- **gRPC transport.** Quarkus 4 serves gRPC on the HTTP listener (the separate gRPC server was
  removed); #708 repointed the integration `grpc-echo` Dockerfile to
  `quarkus.http.port=9000`. Check production gRPC configuration/proxy code (`GrpcDispatchStage`,
  `quarkus.grpc.*` properties, Docker/compose/docs) for obsolete separate-server assumptions or
  custom adapters that can now be dropped.
- **Configuration/property sweep.** Audit `application.properties`, test resources, compose overlays
  and docs for renamed/removed Quarkus/Vert.x keys and for custom config producers/sources/validation
  (`ConfigProducer`, `NeutralPolicyConfigSource`, `DeclaredKeyMaterialKeys`,
  `ConfigValidationCommand`, custom rules) that newer Quarkus config features could replace or
  simplify. Include the other parent-managed version jumps (for example REST Assured/Surefire and
  Token Sheriff dependencies) where they obsolete local shims or test infrastructure.

Deliverable expectation: a grounded audit of the current tree against the actual released
framework/library APIs, classifying each candidate as **remove**, **adapt**, or **keep with recorded
reason**, with affected files/config keys, the framework feature that replaces the custom code, and
test/doc impact; then stage/route plans for the high-confidence removals or adaptations. Do not treat
this message as authorization to break deliberate gateway-owned boundaries without that evidence.
