/*
 * Copyright © 2025-present CUI-OpenSource-Software (info@cuioss.de)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package de.cuioss.sheriff.gateway;

import de.cuioss.tools.logging.LogRecord;
import de.cuioss.tools.logging.LogRecordModel;
import lombok.experimental.UtilityClass;

/**
 * DSL-style {@link LogRecord} catalogue for the API Sheriff gateway request-pipeline edge.
 * <p>
 * Structured {@code INFO} (1-99) and {@code WARN} (100-199) messages carry the
 * {@code ApiSheriff} prefix and a stable numeric identifier, so they are greppable and
 * assertable. Identifiers are allocated across every catalogue sharing the {@code ApiSheriff}
 * prefix, not per class, and that allocation is enforced by
 * {@code LogMessagesCatalogueTest} rather than by an inventory kept here by hand.
 * Security-relevant {@code WARN}s record only the failure <em>type</em> and route id —
 * never the raw offending payload. {@code DEBUG} / {@code TRACE} diagnostics use the logger
 * directly and are not catalogued here.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@UtilityClass
public final class ApiSheriffLogMessages {

    private static final String PREFIX = "ApiSheriff";

    /**
     * Info-level messages (INFO range 1-99).
     */
    @UtilityClass
    public static final class INFO {

        /** The route table was compiled and every route assembled with its boot-attached components. */
        public static final LogRecord ROUTE_TABLE_COMPILED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(1)
                .template("Route table compiled: %s route(s) assembled")
                .build();

        /** A WebSocket upgrade was accepted and the opaque bidirectional relay was established. */
        public static final LogRecord WEBSOCKET_RELAY_ESTABLISHED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(4)
                .template("WebSocket relay established for route '%s'")
                .build();

        /** An opaque L4 passthrough relay to the resolved backend was established for a mapped SNI. */
        public static final LogRecord PASSTHROUGH_RELAY_ESTABLISHED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(6)
                .template("Passthrough relay established for SNI '%s' to upstream '%s'")
                .build();

        /** The accept-time SNI front listener bound the public TLS port at boot. */
        public static final LogRecord SNI_FRONT_LISTENER_STARTED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(7)
                .template("Accept-time SNI front listener started on port %s (%s passthrough SNI mapping(s))")
                .build();

        /**
         * The application portal is enabled: its reserved path, the number of active catalog entries
         * and the template source ({@code built-in} or the operator template file) are reported once at
         * boot. The template names operator configuration only — never request or session content.
         */
        public static final LogRecord PORTAL_ENABLED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(19)
                .template("Application portal enabled at '%s' with %s active catalog entries, template: %s")
                .build();

        /**
         * A proxied request's body did not arrive whole and the upstream request was aborted: its body
         * stream failed after the upstream dispatch had begun, for example on broken chunk framing
         * ({@code body-stream-failed}); the client left before the answer ({@code client-left}); or a
         * gRPC call's client held its request stream open without sending its next complete request
         * message within the message bound ({@code client-idle}). An ordinary client-caused termination,
         * not a security filter violation. Records the route id and that fixed disposition only — never
         * the failure's own message or anything the client sent.
         * <p>
         * Latched per route and disposition: the event is reachable by any caller the route admits, at
         * will, so the first occurrence of each disposition on a route is recorded and every repeat of
         * that disposition on that route is a {@code DEBUG} diagnostic. A disposition already latched
         * therefore never hides the first occurrence of another. The rate is carried by the error
         * counter and, per disposition, by {@code sheriff_inbound_body_aborts_total}, not by this record.
         */
        public static final LogRecord INBOUND_BODY_ABORTED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(22)
                .template("Request body on route '%s' did not arrive whole (%s) — upstream request aborted; further occurrences of this disposition on this route stay at DEBUG")
                .build();

        /**
         * A proxied request's body made no progress for the request-body idle timeout while its
         * dispatch held an upstream connection; the upstream request was reset, ending the request's
         * hold on that connection, and the client was answered {@code 408}. On HTTP/1.1 the connection
         * returns to the pool only when no body chunk had been forwarded; a partly sent request closes
         * it. Records the route id and the fixed timeout in seconds only — never body content or
         * headers.
         * <p>
         * Latched per route to bound the log volume: the first occurrence on a route is recorded and
         * every repeat on that route is a {@code DEBUG} diagnostic, so the log holds one record per
         * route. The rate is carried by the error counter, not by this record.
         */
        public static final LogRecord REQUEST_BODY_TIMEOUT = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(23)
                .template("Request body on route '%s' made no progress for %s seconds — upstream request reset; further occurrences on this route stay at DEBUG")
                .build();

        /**
         * A proxied request's body was still arriving when the request-body deadline passed: the
         * upstream request was reset, and the client was answered {@code 408} or, when the upstream had
         * already answered, its relayed response was ended. Records the route id and the fixed deadline
         * in seconds only — never body content or headers.
         * <p>
         * Latched per route to bound the log volume, like {@code ApiSheriff-23}: the first occurrence on
         * a route is recorded and every repeat on that route is a {@code DEBUG} diagnostic. The rate is
         * carried by the error counter, not by this record.
         */
        public static final LogRecord REQUEST_BODY_DEADLINE = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(24)
                .template("Request body on route '%s' did not end within %s seconds — upstream request reset; further occurrences on this route stay at DEBUG")
                .build();

        /**
         * A gRPC call carried no frame in either direction for the fixed stream-idle timeout after its
         * upstream had sent the response headers: the upstream request was reset, and the call was ended
         * with {@code grpc-status: 4} ({@code DEADLINE_EXCEEDED}). Records the route id and the fixed
         * timeout in seconds only — never message content or headers.
         * <p>
         * Latched per route to bound the log volume, like {@code ApiSheriff-23}: the first occurrence on
         * a route is recorded and every repeat on that route is a {@code DEBUG} diagnostic.
         */
        public static final LogRecord GRPC_STREAM_IDLE_TIMEOUT = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(25)
                .template("gRPC call on route '%s' carried no frame in either direction for %s seconds — upstream request reset, call ended with DEADLINE_EXCEEDED; further occurrences on this route stay at DEBUG")
                .build();
    }

    /**
     * Warn-level messages (WARN range 100-199).
     */
    @UtilityClass
    public static final class WARN {

        /**
         * A cui-http security filter rejected a request. Records the route id and the
         * failure type only — the raw offending payload is never logged.
         */
        public static final LogRecord SECURITY_FILTER_VIOLATION = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(100)
                .template("Security filter rejected a request on route '%s': failure type %s")
                .build();

        /**
         * The circuit breaker opened for an upstream: half or more of the last 20 calls whose outcome the
         * upstream decided failed (the gateway's fixed breaker policy, ADR-0064), or a trial call failed
         * while the breaker was half-open. A call the gateway itself ended — the client left, its body broke
         * a bound, the wait queue for an upstream connection was full — is not among them.
         */
        public static final LogRecord CIRCUIT_BREAKER_OPEN = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(103)
                .template("Circuit breaker opened for upstream '%s'")
                .build();

        /** The circuit breaker closed again for an upstream after recovery. */
        public static final LogRecord CIRCUIT_BREAKER_CLOSED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(104)
                .template("Circuit breaker closed for upstream '%s'")
                .build();

        /**
         * Reporting a circuit-breaker state transition failed: the state-change consumer threw. The breaker
         * has already entered the state, and the call that caused the transition keeps its own outcome — a
         * failed report never replaces an answer or a failure, and never strands a half-open trial permit —
         * so what is lost is the report itself: the transition's own record ({@code ApiSheriff-103} /
         * {@code ApiSheriff-104}). No count is lost: the refusals of an open circuit are counted where
         * they are refused. Records the breaker name and the state entered.
         */
        public static final LogRecord CIRCUIT_BREAKER_REPORT_FAILED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(151)
                .template("Reporting circuit breaker for upstream '%s' entering %s failed — the breaker state changed, its transition record may be missing")
                .build();

        /**
         * A WebSocket upgrade was rejected by the Origin allowlist (GW-09 / CSWSH). Records the
         * route id and the rejection disposition ({@code absent} or {@code foreign}) only — the raw
         * offending {@code Origin} value is never logged.
         */
        public static final LogRecord WEBSOCKET_ORIGIN_REJECTED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(105)
                .template("WebSocket upgrade rejected on route '%s': %s origin")
                .build();

        /** An established WebSocket relay was reclaimed after exceeding its idle timeout. */
        public static final LogRecord WEBSOCKET_IDLE_RECLAIM = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(106)
                .template("WebSocket relay on route '%s' reclaimed after idle timeout of %s seconds")
                .build();

        /**
         * A TLS ClientHello was failed closed to the terminated-strict path (GW-06): it carried no
         * usable SNI, was malformed, or exceeded the reassembly bound. Records the disposition only —
         * never the raw ClientHello bytes.
         */
        public static final LogRecord CLIENT_HELLO_FAIL_CLOSED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(107)
                .template("TLS ClientHello failed closed to terminated path: %s")
                .build();

        /**
         * A terminated request's {@code Host} header named a reserved passthrough SNI (Host-vs-SNI
         * smuggle), rejected 404 before route selection. Records a fixed disposition only — never the
         * raw {@code Host} value.
         */
        public static final LogRecord PASSTHROUGH_HOST_SMUGGLED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(108)
                .template("Host-vs-SNI smuggle rejected before route selection: %s")
                .build();

        /**
         * A gateway-terminated reserved POST path exceeded the edge's reserved-body byte ceiling and
         * was rejected {@code 413}. Records the ceiling and a fixed disposition
         * ({@code declared-content-length} or {@code streamed-body}) only — never the offending body,
         * which is precisely the unauthenticated payload this bound exists to refuse.
         */
        public static final LogRecord RESERVED_BODY_TOO_LARGE = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(109)
                .template("Reserved-path request body exceeded the %s byte ceiling (%s) — rejected 413")
                .build();

        /**
         * The directory asset source could not obtain a {@code SecureDirectoryStream} on its root,
         * so it serves assets through the resolved path rather than by descending from the root one
         * confined component at a time. Emitted once per source: it reports a fixed property of the
         * platform, not a per-request event.
         * <p>
         * The consequence is concrete and is stated rather than glossed: the descriptor-relative
         * walk closes the check-then-act window on every path component, the fallback closes it on
         * the final component only, so an ancestor directory of the asset can still be replaced by a
         * symlink after the in-root check and be traversed by the read. The template names the
         * configured asset root — operator-supplied configuration, never request content.
         */
        public static final LogRecord ASSET_CONFINED_WALK_UNAVAILABLE = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(117)
                .template("Asset root '%s' offers no SecureDirectoryStream on this platform — falling back to the resolved-path read, which leaves an ancestor-directory symlink swap after the in-root check unrefused")
                .build();

        /**
         * A source tripped per-source enumeration detection: its recon ledger reached the
         * {@code enumeration_detection} threshold. Emitted once per trip, which the ledger raises at most
         * once per {@code CLEAR} period of a source. Records the source in the canonical form the
         * detection contract fixes (an IPv4 address whole, an IPv6 address as its {@code /64} prefix, or
         * as its {@code /48} aggregate when the ledger began tracking it above its high-water mark;
         * {@code unknown} for an absent or unparseable address and for a trusted proxy's request without a
         * client-address header or with only blank ones; {@code unresolved-via-} followed by that proxy's
         * canonical address when its client-address header carries a non-blank value from which no client
         * resolves), the host folded to the declared {@code match.host} set ({@code *} for any other), the
         * threshold, the window in seconds and the action taken — the configured one, except
         * {@code observe} for the {@code unknown} source, which the gate never acts on — never the raw
         * {@code Host}, the request path or any header.
         */
        public static final LogRecord SOURCE_TRIPPED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(141)
                .template("Source '%s' on host '%s' tripped enumeration detection: %s recon events within %s seconds — action: %s")
                .build();

        /**
         * The per-source detection ledger reached its fixed bound on tracked sources and could not make
         * room, so a source was left untracked: its recon events are not counted and it cannot trip.
         * Under {@code block} and {@code delay} such a source is refused with the block-style
         * {@code 429} instead of being let through uncounted; under {@code observe} it passes.
         * Latched: emitted once per process, on the first overflow; every further overflow is a
         * {@code DEBUG} diagnostic and is counted on {@code sheriff_source_untracked_total}. Records the
         * bound only — never a source address.
         */
        public static final LogRecord SOURCE_UNTRACKED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(142)
                .template("Enumeration detection is tracking its maximum of %s sources — a further source was left untracked: under block or delay it is refused, under observe it cannot trip; further overflows stay at DEBUG and are counted on sheriff_source_untracked_total")
                .build();

        /**
         * A source reached the {@code threat_classification} threshold: its threat ledger tripped. This
         * is the ALERT of the threat tier. Emitted once per trip, which the ledger raises at most once
         * per episode — a source raises its next ALERT only after its score has drained to zero.
         * Records the source in the canonical form the detection contract fixes — an IPv4 address whole, an
         * IPv6 address as its {@code /64} prefix, or as its {@code /48} aggregate when the threat ledger
         * began tracking it above its high-water mark; {@code unknown} for an absent or unparseable address
         * and for a trusted proxy's request without a client-address header or with only blank ones;
         * {@code unresolved-via-} followed by that proxy's canonical address when its client-address header
         * carries a non-blank value from which no client resolves — the
         * host folded to the declared {@code match.host} set ({@code *} for any other), and the
         * ECS-shaped JSON document of
         * the alert, or a fixed marker when that document could not be rendered — never the raw
         * {@code Host}, the request path or any header. Classification only observes: the ALERT changes
         * no answer.
         */
        public static final LogRecord THREAT_ALERT = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(143)
                .template("Source '%s' on host '%s' reached the threat classification threshold — ECS alert: %s")
                .build();

        /**
         * The threat ledger reached its fixed bound on tracked sources and could not make room, so a
         * source was left untracked: its rejections are not scored and it cannot raise an ALERT.
         * Latched: emitted once per process, on the first overflow; every further overflow is a
         * {@code DEBUG} diagnostic and is counted on {@code sheriff_threat_untracked_total}. Records the
         * bound only — never a source address.
         */
        public static final LogRecord THREAT_UNTRACKED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(144)
                .template("Threat classification is tracking its maximum of %s sources — a further source was left untracked and cannot raise an alert; further overflows stay at DEBUG and are counted on sheriff_threat_untracked_total")
                .build();

        /**
         * The accept-time SNI front closed a connection at once, for the
         * {@link de.cuioss.sheriff.gateway.tls.SniFrontListener.Refusal reason} the record names, at the
         * stage that reason refuses at. The parameters are the reason's
         * {@link de.cuioss.sheriff.gateway.tls.SniFrontListener.Refusal#token() token}, its
         * {@link de.cuioss.sheriff.gateway.tls.SniFrontListener.Refusal#stage() stage}, the bound that was
         * full and the window in seconds. The template names no reason and no stage of its own: both
         * come from the refusal being logged, so a reason added to the enum is logged truthfully without
         * the template changing. The reasons, their stages and the bound each one reports are documented
         * on the enum. The bounds count connections waiting for their ClientHello or for their relay's
         * backend dial to settle, so they fill under a flood of slow or silent handshakes and equally
         * behind passthrough backends that do not answer the dial, whose connections each hold a slot for
         * any host-name lookup of the backend plus the full connect timeout. Rate-limited: emitted at most
         * once per fixed window per reason; every further
         * refusal for that reason inside the window is a {@code DEBUG} diagnostic, and every refusal is
         * counted on {@code sheriff_front_connections_refused_total}. Records the reason token, its stage,
         * the bound that was full and the window in seconds only — never the peer address or any byte
         * received.
         */
        public static final LogRecord FRONT_CONNECTION_REFUSED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(146)
                .template("Front connection refused (%s) %s: a bound of %s connections is full — further refusals for this reason within %s seconds stay at DEBUG and are counted on sheriff_front_connections_refused_total")
                .build();

        /**
         * The edge refused a request {@code 503} at admission, before any pipeline stage ran: every
         * permit of the admission cap was in use, or the gateway drains for shutdown. One template for
         * both reasons — the reason token and its fixed description are parameters. Rate-limited:
         * emitted at most once per fixed window per reason; every further refusal for that reason inside
         * the window is a {@code DEBUG} diagnostic, and every refusal is counted on
         * {@code sheriff_requests_total} under the {@code <no-route>} route and the {@code 5xx} status
         * family. Records the reason token, its description and the window in seconds only — never a
         * path, a header, a source address or any other byte of the refused request.
         */
        public static final LogRecord ADMISSION_REFUSED = LogRecordModel.builder()
                .prefix(PREFIX)
                .identifier(156)
                .template("Request refused with 503 at admission (%s): %s — further refusals for this reason within %s seconds stay at DEBUG, and every refusal is counted on sheriff_requests_total under the <no-route> route")
                .build();
    }
}
