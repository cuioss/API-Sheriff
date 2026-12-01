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
package de.cuioss.sheriff.gateway.events;

import org.jspecify.annotations.Nullable;

/**
 * The catalogue of gateway events, each carrying its {@link EventCategory} and, for
 * request-time failures, the HTTP status the edge renders. Modelled on
 * {@code token-sheriff}'s {@code SecurityEventCounter.EventType}.
 * <p>
 * <strong>Success / informational events carry a {@code null} category</strong> (per CUI
 * convention) and have no HTTP mapping ({@code httpStatus == 0}) — they are metric
 * counters only. <strong>Configuration events</strong> carry {@link EventCategory#CONFIGURATION}
 * but also have no HTTP mapping: they occur at boot and abort startup rather than
 * producing a response. <strong>Request-time failures</strong> carry a category and a
 * positive HTTP status, matching the error contract in
 * {@code doc/architecture/observability-and-errors.adoc}. The one request-time failure without a
 * status of its own is {@link #PRE_TRUST_INTERNAL_FAILURE}: it is counted under its own name and
 * answered as {@link #NO_ROUTE_MATCHED}.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public enum EventType {

    // --- Success / informational (no category, no HTTP mapping) ---

    /** A request was successfully forwarded to its upstream. */
    REQUEST_FORWARDED(null, 0),
    /** A bearer token was refreshed. */
    TOKEN_REFRESHED(null, 0),
    /** Gateway configuration was loaded and validated at boot. */
    CONFIG_LOADED(null, 0),

    // --- Configuration failures (boot only, never an HTTP response) ---

    /** Configuration failed validation; the gateway refuses to start. */
    CONFIG_INVALID(EventCategory.CONFIGURATION, 0),
    /** A route weakens an authentication default via an explicit override. */
    AUTH_WEAKENED(EventCategory.CONFIGURATION, 0),

    // --- Routing (404 / 405) ---

    /** No route matched the canonical path (deny-by-default routing). */
    NO_ROUTE_MATCHED(EventCategory.ROUTING, 404),
    /**
     * A terminated request's {@code Host} header names a {@code passthrough_sni} hostname reserved
     * for the accept-time L4 split (Host-vs-SNI smuggle); rejected {@code 404} before route
     * selection so the passthrough backend identity cannot be reached through the terminated
     * listener.
     */
    PASSTHROUGH_HOST_SMUGGLED(EventCategory.ROUTING, 404),
    /** The request method is outside the route's effective {@code allowed_methods}. */
    METHOD_NOT_ALLOWED(EventCategory.ROUTING, 405),

    // --- Input validation (400 / 408 / 413) ---

    /** A cui-http security filter rejected the request. */
    SECURITY_FILTER_VIOLATION(EventCategory.INPUT_VALIDATION, 400),
    /** The normalized path is outside the route's {@code allowed_paths} whitelist. */
    PATH_NOT_ALLOWED(EventCategory.INPUT_VALIDATION, 400),
    /** A collection / parameter limit was exceeded. */
    PARAMETER_LIMIT_EXCEEDED(EventCategory.INPUT_VALIDATION, 400),
    /**
     * A gateway-terminated reserved POST path — the back-channel logout receiver, the one such path
     * that still consumes a request body now that the gateway drives {@code response_mode=query} and
     * its OIDC callback is a bodyless top-level GET — declared or streamed a body beyond the edge's
     * {@code reserved_body_max_bytes} ceiling. That path is read before the pipeline's per-route
     * body cap can apply, so the ceiling is enforced at the read itself and the request is rejected
     * {@code 413} without the oversized body ever being buffered.
     * <p>
     * Contrast {@link #CONTENT_TOO_LARGE}, which is the <em>per-route</em>
     * {@code security_filter.max_body_bytes} cap on the proxy path. This event is exclusively the
     * edge-level {@code reserved_body_max_bytes} ceiling on gateway-terminated reserved paths.
     */
    RESERVED_BODY_TOO_LARGE(EventCategory.INPUT_VALIDATION, 413),
    /**
     * A proxied request declared or streamed a body beyond its route's
     * {@code security_filter.max_body_bytes} cap. The cap has two enforcement points: the
     * {@code Content-Length} fast-reject in {@code ThoroughChecksStage}, which rejects before any
     * body is read, and the streaming byte counter in {@code DispatchStage}, which aborts a chunked
     * or under-declared body mid-transfer once the cap is crossed.
     * <p>
     * Contrast {@link #RESERVED_BODY_TOO_LARGE}, which is the edge's {@code reserved_body_max_bytes}
     * ceiling on gateway-terminated reserved BFF POST paths. This event is exclusively the per-route
     * proxy-path cap.
     */
    CONTENT_TOO_LARGE(EventCategory.INPUT_VALIDATION, 413),
    /**
     * A proxied request's body stream failed after the upstream dispatch had begun — the client
     * disconnected mid-upload, or the body's chunk framing broke — so the body never arrived whole.
     * {@code DispatchStage} aborts the upstream request at once and reports this event; the
     * {@code 400} is the status of the exchange, which a client that has already gone never reads.
     * The same event reports a client that left — reset its stream or closed its connection — before
     * its proxied request was answered, with or without a body: an upstream request in flight is aborted
     * at once rather than held until the upstream guard's timeout, and one still waiting for a pooled
     * connection is never sent once the pool hands it one.
     * <p>
     * Contrast {@link #CONTENT_TOO_LARGE}, which is a body that kept arriving past the route's
     * {@code security_filter.max_body_bytes} cap. This event is a body that stopped arriving, whatever
     * its size. It is <strong>not</strong> a {@link #SECURITY_FILTER_VIOLATION}: no filter judged the
     * request, and an ordinary dropped upload raises no security warning. It is attributed to the
     * client, never to the upstream, so the route's circuit breaker records it as neutral: it is neither
     * counted as a failure nor recorded as a success.
     */
    INBOUND_BODY_ABORTED(EventCategory.INPUT_VALIDATION, 400),
    /**
     * A proxied request's body made no progress for the gateway's fixed request-body idle timeout
     * while its dispatch held an upstream connection and was reading the body. {@code DispatchStage}
     * resets the upstream request, which ends the dispatch's hold on that connection at once, and
     * reports this event; the client is answered {@code 408}. On HTTP/1.1 the connection returns to the
     * pool only when no body chunk had been forwarded; a partly sent request closes it. The wait for a
     * pooled connection, the upstream's backpressure and
     * the time after the response was handed over are not counted, and bodyless requests are never
     * watched. The same event reports a body still arriving at the gateway's fixed request-body deadline.
     * A {@code protocol: grpc} route is never watched by the idle timeout — its message bound ends a
     * client idle between request messages as an {@link #INBOUND_BODY_ABORTED} instead — and is watched by
     * the deadline only until the upstream answers: a request stream still open at that pre-response
     * deadline is reported as this event, which a gRPC route renders as {@code DEADLINE_EXCEEDED} — unless the
     * upstream's backpressure had paused the stream without a break for at least the gRPC upstream stall
     * threshold when the deadline was acted on, which is an {@link #UPSTREAM_TIMEOUT} instead. A shorter pause,
     * such as the flow-control waits of a client sending faster than a healthy upstream reads, leaves it this
     * event.
     * <p>
     * Contrast {@link #INBOUND_BODY_ABORTED}, which is a body stream that failed — this event is a body
     * that is still open but stopped arriving — and {@link #UPSTREAM_TIMEOUT}, which is attributed to the
     * upstream: an attempt exceeding the upstream guard's timeout or the connection wait bound, and on a gRPC
     * route also the upstream's sustained stall at the pre-response deadline above. This event is
     * attributed to the request, never to the upstream, which was given no request bytes to answer: it
     * is neutral to the route's circuit breaker — neither counted as a failure nor recorded as a success —
     * and it is never retried.
     */
    REQUEST_BODY_TIMEOUT(EventCategory.INPUT_VALIDATION, 408),

    // --- Authentication (401) ---

    /** No bearer token was presented on a route requiring one. */
    TOKEN_MISSING(EventCategory.AUTHENTICATION, 401),
    /** The presented bearer token was invalid or expired. */
    TOKEN_INVALID(EventCategory.AUTHENTICATION, 401),

    // --- Authorization (403) ---

    /** Valid credentials lacking a required scope. */
    SCOPE_MISSING(EventCategory.AUTHORIZATION, 403),
    /** A CSRF origin check failed. */
    CSRF_REJECTED(EventCategory.AUTHORIZATION, 403),
    /**
     * The upstream of a session route whose effective {@code auth} block declares
     * {@code upstream_step_up: true} answered a step-up challenge — an RFC 6750
     * {@code insufficient_scope} or an RFC 9470 {@code insufficient_user_authentication} — that the
     * gateway could not cure by one refresh and one bodyless replay. The challenged upstream answer is
     * discarded and the client is answered {@code 403} {@code application/problem+json}; when the
     * challenge can be met in the browser the problem carries a {@code step_up_url} extension member on
     * {@code oidc.step_up.path}, otherwise it carries none.
     */
    UPSTREAM_STEP_UP_REQUIRED(EventCategory.AUTHORIZATION, 403),

    // --- Upstream (502 / 503 / 504) ---

    /** Upstream connection failure or an invalid upstream response. */
    UPSTREAM_ERROR(EventCategory.UPSTREAM, 502),
    /** The circuit breaker is open; the upstream was not called. */
    UPSTREAM_CIRCUIT_OPEN(EventCategory.UPSTREAM, 503),
    /**
     * The attempt obtained no pooled upstream connection because the upstream client's queue of attempts
     * waiting for one was full. It is the gateway's own saturation rather than the upstream's failure, so the
     * dispatch ends as a gateway rejection the route's circuit breaker records as neutral — neither a failure
     * nor a success — and the upstream was never sent the request. A wait for a connection — in that queue and
     * while the connection was resolved and dialled — that outlasts the gateway's connection wait bound is not this event: it
     * is an {@link #UPSTREAM_TIMEOUT}. A connection the upstream refuses, and a dial that does not complete
     * within the dial timeout, remain {@link #UPSTREAM_ERROR} or {@link #UPSTREAM_TIMEOUT}. The breaker counts
     * all of these.
     */
    UPSTREAM_POOL_SATURATED(EventCategory.UPSTREAM, 503),
    /**
     * An attempt to the upstream timed out: the upstream guard's fixed per-attempt timeout, or another timeout
     * the attempt failed with, passed. That includes an attempt whose wait for a pooled upstream connection
     * outlasted the gateway's connection wait bound ({@code DispatchStage.UpstreamConnectionWaitExpired}): the
     * attempt usually queued behind connections the upstream is holding (the bound also covers resolving the
     * upstream's host name for a new connection), its request unsent, and it is never retried.
     * On a {@code protocol: grpc} route the same event reports an earlier end the gRPC dispatch attributes to
     * the upstream: a pre-response deadline acted on while the upstream's backpressure had held the request
     * stream paused, without a break, for at least the gRPC upstream stall threshold
     * ({@code DispatchStage.UpstreamStalledRequest}). It is attributed to the upstream: the route's circuit
     * breaker counts it as a failure.
     */
    UPSTREAM_TIMEOUT(EventCategory.UPSTREAM, 504),

    // --- Pre-trust internal failure (counted, never rendered as itself) ---

    /**
     * An unexpected internal failure after route selection and before the trust boundary, while
     * {@code security_defaults.uniform_not_found} is on. Its single raise site is
     * {@code ErrorResponseWriter.renderUnexpected}, reached from the trailing
     * {@code RuntimeException} catch of the edge's per-request flow. It has no HTTP mapping of its own:
     * the caller is answered the floored unrouted {@code 404} ({@link #NO_ROUTE_MATCHED}), so a failure
     * on a routed address cannot be told from an absent one. It carries the {@link EventCategory#ROUTING}
     * category because that is the answer it is rendered as, and because a category is what lets the
     * error metric count it under its own {@code event} label. The same failure after the trust
     * boundary, or with the switch off, keeps the uncategorized {@code 500}.
     */
    PRE_TRUST_INTERNAL_FAILURE(EventCategory.ROUTING, 0),

    // --- Per-source enumeration detection ---

    /**
     * A source's recon ledger reached the {@code enumeration_detection} threshold and tripped.
     * Raised once per trip by the trip listener {@code SourceGate} registers on the recon
     * {@code SourceLedger}, whatever the configured action — under the default {@code observe} it is
     * the only effect of the trip. Informational: it describes the source, not a request, so it has
     * no category and no HTTP mapping.
     */
    SOURCE_TRIPPED(null, 0),
    /**
     * A request was refused because its source is blocked under {@code enumeration_detection}
     * action {@code block}, or, under action {@code delay}, because the tripped source's share of the
     * held-answer sub-budget is used up. Raised by {@code SourceGate} on the event loop before edge
     * admission, so the refusal holds no admission permit, no virtual thread and no timer; the edge
     * answers {@code 429} with {@code Retry-After}.
     */
    SOURCE_BLOCKED(EventCategory.RATE_LIMITING, 429),

    // --- BFF pending-authorization store capacity (503) and per-source share (informational) ---

    /**
     * A login, step-up or session-widening start was refused because the BFF's pending-authorization
     * store already holds its full capacity of live records. Raised by
     * {@code InMemoryPendingAuthorizationStore.store} after the pushed authorization request, so no
     * pending record is stored and no binding cookie is minted; no other source's live record is
     * evicted to make room. The edge answers {@code 503} with
     * {@code Retry-After: 30} ({@code PendingAuthorizationStore.SATURATED_RETRY_AFTER_SECONDS}). A
     * capacity refusal, not caller probing: it is not a reconnaissance signal, stays outside the
     * pre-trust uniform-{@code 404} closed set, and its {@link EventCategory#RATE_LIMITING} category
     * carries threat weight {@code 0}.
     */
    PENDING_AUTHORIZATION_SATURATED(EventCategory.RATE_LIMITING, 503),
    /**
     * A source that already held its full per-source share of the BFF's pending-authorization store
     * started one more login, step-up or session widening, so the store evicted that source's own oldest
     * pending record to admit the new one ({@code InMemoryPendingAuthorizationStore.store}, ADR-0085). No
     * other source's record is touched and the request itself is admitted. Informational, not a
     * rejection: it describes the source's share of the store, not a refused request, so it has no
     * category and no HTTP mapping. Counted on {@code sheriff_session_events_total} under its own name;
     * the evicted login's later callback finds no pending record.
     */
    PENDING_AUTHORIZATION_OWN_OLDEST_EVICTED(null, 0),

    // --- BFF server-session lifecycle (informational; no category, no HTTP mapping) ---

    /** A server-side session was established after a successful IdP login ({@code require: session}). */
    SESSION_CREATED(null, 0),
    /** A server-side session was destroyed (RP-initiated logout, back-channel logout, TTL eviction, or refresh failure). */
    SESSION_DESTROYED(null, 0),
    /**
     * A transparent token refresh failed and its session was destroyed: the identity provider rejected
     * the refresh token (including a replay rejected under strict rotation), the gateway refused a
     * redeemed response, or the rotated session could not be persisted.
     */
    SESSION_REFRESH_FAILED(null, 0),
    /** A back-channel logout token was accepted and its affected sessions were destroyed. */
    BACKCHANNEL_LOGOUT(null, 0),

    // --- BFF back-channel logout rejection (400) ---

    /**
     * A back-channel {@code logout_token} failed signature or claim validation; the back-channel
     * logout receiver rejects the request {@code 400} (OpenID Connect Back-Channel Logout), so it
     * carries an HTTP mapping despite being an authentication-class failure.
     */
    LOGOUT_TOKEN_INVALID(EventCategory.AUTHENTICATION, 400),

    // --- WebSocket (403 on the handshake; 1001 "Going Away" close on the established relay) ---

    /**
     * A WebSocket upgrade presented a foreign or absent {@code Origin} against the route's
     * effective allowlist (GW-09 / cross-site WebSocket hijacking). Rejected as an HTTP
     * {@code 403} <em>before</em> the {@code 101} upgrade completes, so it carries an HTTP mapping.
     */
    WEBSOCKET_ORIGIN_REJECTED(EventCategory.AUTHORIZATION, 403),
    /**
     * An established WebSocket relay was reclaimed after exceeding its per-route
     * {@code idle_timeout_seconds}. It occurs after the {@code 101} upgrade, so it has no HTTP
     * mapping; the edge closes both legs with WebSocket close code {@code 1001} (Going Away).
     */
    WEBSOCKET_IDLE_TIMEOUT(null, 0, 1001);

    private final @Nullable EventCategory category;
    private final int httpStatus;
    private final int wsCloseCode;

    EventType(@Nullable EventCategory category, int httpStatus) {
        this(category, httpStatus, 0);
    }

    EventType(@Nullable EventCategory category, int httpStatus, int wsCloseCode) {
        this.category = category;
        this.httpStatus = httpStatus;
        this.wsCloseCode = wsCloseCode;
    }

    /**
     * @return this event's category, or {@code null} for a success / informational event
     */
    public @Nullable EventCategory category() {
        return category;
    }

    /**
     * @return the HTTP status the edge renders for this event, or {@code 0} when the event
     *         has no HTTP mapping (success / informational or boot-only configuration events)
     */
    public int httpStatus() {
        return httpStatus;
    }

    /**
     * @return {@code true} when this event represents a failure (carries a category)
     */
    public boolean isFailure() {
        return category != null;
    }

    /**
     * @return {@code true} when this event maps to an HTTP status (a request-time failure)
     */
    public boolean hasHttpMapping() {
        return httpStatus > 0;
    }

    /**
     * @return the WebSocket close code the edge sends when this event terminates an established
     *         relay, or {@code 0} when the event has no WebSocket-close mapping
     */
    public int wsCloseCode() {
        return wsCloseCode;
    }
}
