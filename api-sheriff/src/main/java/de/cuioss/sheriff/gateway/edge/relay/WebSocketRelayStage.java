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
package de.cuioss.sheriff.gateway.edge.relay;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;


import de.cuioss.sheriff.gateway.ApiSheriffLogMessages;
import de.cuioss.sheriff.gateway.bff.session.SessionRelayRegistry;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.config.validation.rule.RuleSupport;
import de.cuioss.sheriff.gateway.edge.end.ResponseEnds;
import de.cuioss.sheriff.gateway.edge.upstream.EgressClients;
import de.cuioss.sheriff.gateway.edge.upstream.UpstreamFailureMapper;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayEventCounter;
import de.cuioss.sheriff.gateway.forward.JudgedHeaders;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.tools.logging.CuiLogger;
import io.netty.channel.Channel;
import io.vertx.core.Context;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpConnection;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.ServerWebSocket;
import io.vertx.core.http.UpgradeRejectedException;
import io.vertx.core.http.WebSocket;
import io.vertx.core.http.WebSocketBase;
import io.vertx.core.http.WebSocketClient;
import io.vertx.core.http.WebSocketConnectOptions;
import io.vertx.core.http.WebSocketFrame;
import io.vertx.core.http.WebSocketFrameType;
import io.vertx.core.http.impl.websocket.WebSocketFrameImpl;
import io.vertx.core.internal.http.WebSocketInternal;
import io.vertx.core.net.impl.ConnectionBase;
import io.vertx.ext.web.RoutingContext;
import org.jspecify.annotations.Nullable;

/**
 * The WebSocket relay terminal action — the protocol-dispatch seam's WebSocket leg, replacing the
 * HTTP {@link de.cuioss.sheriff.gateway.edge.upstream.DispatchStage} for a {@code protocol: websocket}
 * route once the pipeline and the
 * {@code OriginValidationStage} have accepted the handshake.
 * <p>
 * <strong>Dial-before-upgrade.</strong> The upstream WebSocket is dialed first, over the edge-wide
 * Vert.x {@link WebSocketClient} — the dedicated dialer that replaced the deprecated
 * {@code HttpClient.webSocket(WebSocketConnectOptions)}. One client serves every route because the
 * dialer carries no per-route state: host, port, TLS and URI all ride on the per-dial
 * {@link WebSocketConnectOptions}. Only when the upstream confirms {@code 101} is the client
 * upgrade completed ({@link io.vertx.core.http.HttpServerRequest#toWebSocket()}); the two legs are
 * then relayed opaquely. If the upstream is unreachable or times out, the failure is mapped to
 * {@code 502}/{@code 504} <em>before</em> the client upgrade, so no half-open upgrade is ever left
 * dangling. If the upstream <em>refuses</em> the upgrade with a status, that status is relayed to
 * the client verbatim. If the upstream confirms {@code 101} but the client upgrade then fails, the
 * already-upgraded upstream leg is closed, and the client's request — which no upgrade took over — is
 * answered {@code 502} unless Vert.x has answered it already. Vert.x refuses an invalid HTTP/1.1
 * handshake itself, with {@code 400} or {@code 426}, before the failure reaches the relay, and that
 * answer is left as it is; an HTTP/2 request cannot be upgraded at all, and Vert.x fails it without
 * answering, so without the {@code 502} the stream would stay open until the client gave up. Each of
 * the relay's answers is an ordinary response end, written while no client upgrade holds the
 * connection, so it carries the gateway's stage-0 security headers and is ended through the edge's one
 * end rule ({@link ResponseEnds#endResponse}).
 * <p>
 * <strong>Opaque bidirectional relay.</strong> Every data frame — text, binary, continuation — is
 * forwarded to the other leg byte for byte, with fragmentation preserved and no per-frame filtering: a
 * text fragment is forwarded as the bytes it carried, so one that ends inside a character keeps them. A
 * close frame closes both legs at once with the peer's code and reason, whether or not the peer closes
 * its connection, and a leg that closes without one closes the other.
 * <p>
 * <strong>A ping gets one answer, and it is the gateway's.</strong> Vert.x answers a ping on the leg it
 * arrives on and offers no switch for that. The relay still forwards the ping, so the other peer sees
 * the keep-alive, and drops the pong that peer sends for it — matched by payload against the last
 * {@value #REMEMBERED_PINGS} forwarded pings of that direction — so the pinger receives one pong. That
 * pong says that the gateway's leg is alive; it says nothing about the other peer. A pong that answers
 * no remembered ping is forwarded as a pong.
 * <p>
 * <strong>A peer that does not read holds the relay back.</strong> After every frame the relay looks at
 * the write queues of both legs and at whether their channels still take bytes; while either is full,
 * both legs are paused, and they resume when both have drained. A leg whose own channel takes no more
 * bytes is not read from either. Pausing it alone would not do: Vert.x answers a ping when it is read
 * from the channel, paused or not, and writes the answer straight to the channel. The leg a frame
 * arrived on counts too, so a peer that floods pings and reads nothing is no longer read from, and its
 * unread answers stay bounded by the write buffer of its channel. Such a peer is not seen to leave
 * while it is held back; the relay's idle timeout ends it.
 * <p>
 * <strong>What belongs to one hop stays on it.</strong> No {@code Sec-WebSocket-*} request header is
 * forwarded. The dialer sends its own key and version and offers no extension, so an extension the
 * client offered — compression above all — is negotiated with the client alone. The subprotocols the
 * client offers are offered to the upstream through the dial, and the one the upstream selects is the
 * one the client is told; an upstream that selects none of them fails the dial, and the upgrade is
 * answered {@code 502}. The dial, the upstream's answer to the handshake included, is bounded by
 * {@link #UPSTREAM_HANDSHAKE_TIMEOUT_MILLIS}; an upstream that accepts the connection and does not
 * answer in time is answered for with {@code 504}. A frame larger than {@link #MAX_FRAME_BYTES} ends the
 * relay.
 * <p>
 * An established relay is bounded by the route's per-route {@code idle_timeout_seconds}: a timer,
 * reset by any frame in either direction (ping/pong counting as activity), closes both legs with
 * WebSocket close code {@code 1001} (Going Away) on expiry and meters
 * {@link EventType#WEBSOCKET_IDLE_TIMEOUT}.
 * <p>
 * <strong>A relay opened with a session ends with it.</strong> A relay whose request a session was let
 * through with is closed, on both legs with close code {@code 1008} and the reason
 * {@code session ended}, at the session's absolute expiry — a timer armed when the relay is wired —
 * and earlier when the session runtime reports that the session was destroyed or evicted, which it can
 * only where sessions are held server-side. Relayed frames do not move either deadline, and the
 * session's idle deadline arms no timer here. A relay opened without a session is bound to neither.
 * <p>
 * <strong>Threading.</strong> Every socket operation is event-loop-bound, so the relay runs on the client
 * connection's context: {@code GatewayEdgeRoute.handle()} captures it on the connection's event loop
 * before the virtual-thread hop, and {@link #relay} hops onto it whatever thread calls it. The upstream
 * dial and its success and failure callbacks, the client upgrade's completion, {@code establishRelay} and
 * every {@code RelaySession} handler — frame, close, exception, idle timer and drain — run on the
 * client connection's context; the upstream connection is created from that context and shares its
 * event loop, so the frame relay is single-threaded. Before this fix the relay hopped onto the context
 * of whatever thread called {@code relay()}. In production, Quarkus's context-preserving virtual-thread
 * executor had already bound the client connection's context to that thread, and the early-frame
 * integration test saw no loss in N = 50 upgrades; the client-leg production consequence is therefore
 * refuted as far as measured ({@code d3-production-verdict: GREEN}, inconclusive with stated power —
 * zero losses in 50 upgrades bounds the per-upgrade loss rate below about 6% at 95% confidence). The
 * unit fixture's plain virtual-thread executor did not bind that context, and that is where the
 * client-leg loss reproduced.
 * <p>
 * <strong>No frame reaches a leg before its handler.</strong> Vert.x delivers a WebSocket's inbound
 * frames from the moment the socket exists, while the relay installs its frame handlers only when
 * {@code RelaySession.start()} runs; a frame arriving on either leg in between was dispatched to no
 * handler and lost. {@code WebSocketRelayStageTest}'s deterministic reproductions, which defer the wiring
 * by a fixed delay, proved that window on both legs — the client's first frame written in its own upgrade
 * callback, and an upstream greeting written on accept, were each lost in every recorded run. Three
 * remedies were evaluated against them:
 * <ol>
 *   <li><em>(a) Hop to the captured client connection context — taken.</em> {@link #relay} runs the
 *       upstream dial, its callbacks and the client upgrade on the context {@code GatewayEdgeRoute}
 *       captured on the client connection's event loop, whatever thread called {@code relay()}. On its
 *       own it cannot close the upstream leg, whose window spans the whole asynchronous client upgrade,
 *       nor survive a scheduling gap before the wiring runs.</li>
 *   <li><em>(b) Pause each leg at acquisition, resume after wiring — taken.</em> The upstream leg is
 *       paused as the first statement of the dial's success callback and the client leg as the first
 *       statement of the upgrade's completion; {@code RelaySession.start()} installs every handler on
 *       both legs, then resumes both. A frame that arrives in between waits in Vert.x's own inbound
 *       buffer, so the reproductions pass with their deferred wiring still in place.</li>
 *   <li><em>(c) A gateway-side early-frame buffer — rejected.</em> Pausing already buffers inside Vert.x;
 *       a buffer of the gateway's own would add a bounded-drop surface — a drop log record and its
 *       documentation — for no gain.</li>
 * </ol>
 * No frame is dropped by this design, so the window has no log record and no counter.
 * <p>
 * <strong>An established relay owns an admission permit for its lifetime.</strong> A completed client
 * upgrade takes the connection over, so the HTTP response never ends and the edge's end handler never
 * fires — the relay is therefore handed a release callback and is the component responsible for
 * returning the permit. It is invoked on every teardown path and never at upgrade completion: releasing
 * on upgrade would under-count concurrent relays and re-open the exhaustion window the callback exists
 * to close. Two terminal paths carry it — the established relay's single idempotent
 * {@code RelaySession.closeBoth} funnel (graceful close, abrupt disconnect, idle reclaim, relay error,
 * session end),
 * and the client-upgrade-failure branch of {@link #onUpstreamConnected}, which constructs no
 * {@code RelaySession} at all. Where that branch ends the response with its {@code 502}, the edge's own
 * end handler fires as well and both releases pass the same idempotent guard; the branch's own release
 * is what returns the permit for a request it does not answer itself. The
 * upstream-dial-failure path ({@link #onUpstreamFailure}) ends the HTTP response, so the edge's own end
 * handler releases the permit, and then invokes the callback as well: a client that left while the
 * upstream was being dialed has had that end handler run before the dial failed, and the repeated
 * release, which passes the same idempotent guard, returns whatever it could not see yet.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class WebSocketRelayStage {

    private static final CuiLogger LOGGER = new CuiLogger(WebSocketRelayStage.class);

    private static final String HTTPS = "https";
    private static final int DEFAULT_IDLE_TIMEOUT_SECONDS = 300;
    private static final int BAD_GATEWAY = 502;
    private static final short CLOSE_NORMAL = 1000;
    private static final short CLOSE_INTERNAL_ERROR = 1011;
    /**
     * The close code of a relay closed because its session ended: {@code 1008} (Policy Violation), on
     * both legs. Whatever ended the session — its absolute expiry, a logout, a logout the identity
     * provider sent, an eviction — the code and {@link #SESSION_ENDED_REASON} are the same, so the close
     * frame tells the peer that the session is over and nothing about why.
     */
    private static final short CLOSE_SESSION_ENDED = 1008;
    /** The one close reason sent with {@link #CLOSE_SESSION_ENDED}. */
    private static final String SESSION_ENDED_REASON = "session ended";

    /**
     * The largest WebSocket frame either leg of a relay accepts, in bytes: 65,536. A larger frame ends
     * the relay. The edge-wide dialer is built with it ({@link EgressClients#webSocketClient()}); the
     * listener leg accepts the same size, which is the default of
     * {@code quarkus.http.websocket-server.max-frame-size} and is not overridden. A message larger than
     * one frame crosses as fragments, which the relay forwards one by one and never assembles.
     */
    public static final int MAX_FRAME_BYTES = EgressClients.WEBSOCKET_MAX_FRAME_BYTES;

    /** The request header a client offers its subprotocols in, and the response header naming the selected one. */
    private static final String SUBPROTOCOL_HEADER = "Sec-WebSocket-Protocol";

    /** The prefix of the handshake headers, which belong to one hop and are never forwarded. */
    private static final String HANDSHAKE_HEADER_PREFIX = "sec-websocket-";

    /**
     * How many pings per direction the relay remembers as answered by the gateway's own leg, so that the
     * pong the other peer sends for one of them is not delivered as a second answer.
     */
    private static final int REMEMBERED_PINGS = 16;

    /**
     * How often a relay that is held back looks whether both legs can take frames again, in milliseconds.
     * The legs' drain handlers resume it as well; the look covers what they do not report.
     */
    private static final long BACKPRESSURE_POLL_MILLIS = 50L;
    /**
     * How long after its end a relay leaves a connection to close on its own, in milliseconds. A leg
     * closes when its peer answers the close frame; a peer that takes no bytes never receives that
     * frame, and the closing timeout of the transport starts only once the frame is written. What is
     * left of either connection at this point is closed by the relay.
     */
    static final long CLOSING_DEADLINE_MILLIS = 10_000L;

    /**
     * How long the upstream may take to answer the WebSocket handshake once the dial has started, in
     * milliseconds. An upstream that accepts the connection and does not answer in time is the upstream's
     * timeout ({@code 504}).
     */
    public static final long UPSTREAM_HANDSHAKE_TIMEOUT_MILLIS = 10_000L;

    private final WebSocketClient webSocketClient;
    private final UpstreamFailureMapper failureMapper;
    private final GatewayEventCounter eventCounter;
    private final RelayObserver observer;
    private final JudgedHeaders judgedHeaders;
    private final long handshakeTimeoutMillis;

    /**
     * Creates a relay stage whose relay wiring is handed to the given {@link RelayObserver} instead of
     * running directly, and which reports each relay's wiring time and first relayed frame per
     * direction to it, so a test can observe or deliberately delay the moment the relay's frame
     * handlers are installed. Public only so the edge root, in the parent package, can build the stage;
     * selected by no configuration key or system property.
     * Production builds the stage through {@code GatewayEdgeRoute}'s CDI constructor, which passes
     * {@link RelayObserver#NO_OP}; only a test hands it anything else.
     *
     * @param webSocketClient the edge-wide dialer for every upstream WebSocket handshake
     * @param failureMapper the shared mapper turning an upstream dial failure into the error contract
     * @param eventCounter  the shared in-process event counter
     * @param observer      the test observer every established relay hands its wiring to
     * @param judgedHeaders the headers the gateway judges one line of; a subprotocol offer route
     *                      selection matched on is passed on as the judged line alone
     */
    public WebSocketRelayStage(WebSocketClient webSocketClient, UpstreamFailureMapper failureMapper,
            GatewayEventCounter eventCounter, RelayObserver observer, JudgedHeaders judgedHeaders) {
        this(webSocketClient, failureMapper, eventCounter, observer, judgedHeaders, UPSTREAM_HANDSHAKE_TIMEOUT_MILLIS);
    }

    /**
     * <strong>Test-only.</strong> As the public constructor, with the given bound on the upstream's
     * handshake answer in place of {@link #UPSTREAM_HANDSHAKE_TIMEOUT_MILLIS}, so a test can observe the
     * bound without waiting for it. No configuration key or system property reaches it.
     *
     * @param handshakeTimeoutMillis how long the upstream may take to answer the handshake, positive
     */
    WebSocketRelayStage(WebSocketClient webSocketClient, UpstreamFailureMapper failureMapper,
            GatewayEventCounter eventCounter, RelayObserver observer, JudgedHeaders judgedHeaders,
            long handshakeTimeoutMillis) {
        if (handshakeTimeoutMillis <= 0) {
            throw new IllegalArgumentException("handshakeTimeoutMillis must be positive: " + handshakeTimeoutMillis);
        }
        this.handshakeTimeoutMillis = handshakeTimeoutMillis;
        this.webSocketClient = Objects.requireNonNull(webSocketClient, "webSocketClient");
        this.failureMapper = Objects.requireNonNull(failureMapper, "failureMapper");
        this.eventCounter = Objects.requireNonNull(eventCounter, "eventCounter");
        this.observer = Objects.requireNonNull(observer, "observer");
        this.judgedHeaders = Objects.requireNonNull(judgedHeaders, "judgedHeaders");
    }

    /**
     * Dials the upstream WebSocket and, on success, upgrades the client and establishes the opaque
     * relay. Runs asynchronously on the client connection's context, whatever thread calls it; the
     * caller returns immediately.
     * <p>
     * The stage-0 security headers accumulated on the request are retained across the asynchronous
     * dial so that a handshake-failure response — a failed dial or an upstream refusal
     * ({@link #onUpstreamFailure}), or the {@code 502} answering a failed client upgrade
     * ({@link #onUpstreamConnected}) — carries the same gateway-controlled headers as the HTTP
     * ({@link ResponseStage#relay}) and gRPC ({@link GrpcStatusMapper#renderRejection}) rejection paths.
     *
     * @param ctx             the routing context (client request/response and Vert.x handle)
     * @param clientContext   the client connection's own Vert.x context, captured on its event loop
     *                        before any virtual-thread hop; the upstream dial, its callbacks, the client
     *                        upgrade and every relay callback run on it
     * @param route           the selected WebSocket route (upstream, idle timeout)
     * @param forwardHeaders  the mode-filtered forwarded header set computed by stage 5
     * @param securityHeaders the stage-0 security headers accumulated on the response, applied to a
     *                        handshake-failure response before it is ended
     * @param requestUri      the upstream request URI (path + mode-filtered query)
     * @param releaseAdmission the edge's idempotent admission-release callback, invoked once at relay
     *                        teardown — on the established relay's {@code closeBoth} funnel, on the
     *                        client-upgrade-failure branch and after a failed dial — and never at upgrade
     *                        completion
     * @param sessionRelay    the handle under which the relay is tracked with the session the request
     *                        was let through with, or {@link SessionRelayRegistry#untracked()} for a
     *                        request without one. The relay only reads it; the caller stops the tracking
     *                        through {@code releaseAdmission}
     */
    // Each parameter is one independent input of the hand-off from the edge; the last two are the two
    // lifetimes the relay is bound to, the admission permit and the session.
    @SuppressWarnings("java:S107")
    public void relay(RoutingContext ctx, Context clientContext, Route route,
            Map<String, String> forwardHeaders, Map<String, String> securityHeaders, String requestUri,
            Runnable releaseAdmission, SessionRelayRegistry.Tracked sessionRelay) {
        Objects.requireNonNull(sessionRelay, "sessionRelay");
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(clientContext, "clientContext");
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(forwardHeaders, "forwardHeaders");
        Objects.requireNonNull(securityHeaders, "securityHeaders");
        Objects.requireNonNull(requestUri, "requestUri");
        Objects.requireNonNull(releaseAdmission, "releaseAdmission");
        Map<String, String> retainedSecurityHeaders = Map.copyOf(securityHeaders);
        // No per-upstream HttpClient here: the handshake is dialed by the edge-wide WebSocketClient, so
        // the route assembler builds no client or guard for a WebSocket route at all. DispatchStage
        // resolves those for the HTTP leg, which does consume them. The resolved upstream below IS this
        // path's input.
        ResolvedUpstream upstream = route.upstream();
        if (upstream == null) {
            throw new IllegalStateException("WebSocket dispatch requires a resolved upstream");
        }
        WebSocketConnectOptions options = new WebSocketConnectOptions()
                .setHost(upstream.host())
                .setPort(upstream.port())
                .setSsl(HTTPS.equalsIgnoreCase(upstream.scheme()))
                .setURI(requestUri)
                // Bounds the whole dial, the upstream's answer to the handshake included: an upstream that
                // accepts the connection and then says nothing would otherwise hold the dial open for good.
                .setConnectTimeout(handshakeTimeoutMillis)
                .setTimeout(handshakeTimeoutMillis);
        // The handshake headers belong to one hop. The dialer writes its own key and version; an extension
        // the client offered is negotiated with the client alone, since the dialer negotiates none and
        // could not read the frames of one the upstream switched on; the subprotocols are offered through
        // the dial itself, which is also what lets the dialer accept the one the upstream selects.
        forwardHeaders.forEach((name, value) -> {
            if (!isHandshakeHeader(name)) {
                options.addHeader(name, value);
            }
        });
        List<String> offeredSubProtocols = offeredSubProtocols(ctx.request());
        if (!offeredSubProtocols.isEmpty()) {
            options.setSubProtocols(offeredSubProtocols);
        }
        RelayLifetime lifetime = new RelayLifetime(clientContext, releaseAdmission, sessionRelay);
        // The client connection's own context, not the calling thread's: a virtual thread may carry no
        // context, or one the executor bound for its own purposes, and a hop onto either would run the
        // client upgrade's completion off the connection's event loop.
        clientContext.runOnContext(_ -> {
            URISyntaxException unparsable = syntaxErrorOf(requestUri);
            if (unparsable != null) {
                onUpstreamFailure(ctx, route, unparsable, lifetime, retainedSecurityHeaders);
                return;
            }
            long dialStartedNanos = System.nanoTime();
            webSocketClient.connect(options)
                    .onSuccess(upstreamWs -> onUpstreamConnected(ctx, route, upstreamWs, lifetime,
                            retainedSecurityHeaders))
                    .onFailure(failure -> onUpstreamFailure(ctx, route,
                            dialFailure(failure, System.nanoTime() - dialStartedNanos), lifetime,
                            retainedSecurityHeaders));
        });
    }

    /**
     * The transport parses the request URI once its connection is open and before it starts the handshake
     * timeout. An exception there ends neither the dial nor the timeout: the call would stay open, with
     * its admission permit, for as long as the client waits. The URIs the dispatch builds are in their
     * wire form and always parse; this check keeps the bound independent of that.
     *
     * @param requestUri the upstream request URI
     * @return why the URI cannot be parsed, or {@code null} when it can
     */
    private static @Nullable URISyntaxException syntaxErrorOf(String requestUri) {
        try {
            new URI(requestUri);
            return null;
        } catch (URISyntaxException unparsable) {
            return unparsable;
        }
    }

    /**
     * Names a dial that the handshake bound ended as a timeout. Vert.x ends such a dial by closing the
     * connection and reports the close, which reads like an upstream that hung up; a dial that failed
     * no earlier than the bound is therefore the upstream's timeout, whatever the transport called it.
     * An upstream's own refusal of the upgrade is kept as it is.
     */
    private Throwable dialFailure(Throwable failure, long elapsedNanos) {
        if (failure instanceof UpgradeRejectedException
                || elapsedNanos < TimeUnit.MILLISECONDS.toNanos(handshakeTimeoutMillis)) {
            return failure;
        }
        TimeoutException timeout = new TimeoutException(
                "the upstream did not complete the WebSocket handshake within " + handshakeTimeoutMillis + " ms");
        timeout.initCause(failure);
        return timeout;
    }

    /**
     * @param name a forwarded request-header name
     * @return whether it is a WebSocket handshake header, which is never forwarded to the upstream
     */
    private static boolean isHandshakeHeader(String name) {
        return name.toLowerCase(Locale.ROOT).startsWith(HANDSHAKE_HEADER_PREFIX);
    }

    /**
     * The subprotocols the client offers, in its order: every comma-separated token of every
     * {@code Sec-WebSocket-Protocol} line of the request, or of its first line alone when a route of the
     * table matches on that header.
     */
    private List<String> offeredSubProtocols(HttpServerRequest request) {
        List<String> offered = new ArrayList<>();
        for (String line : judgedHeaders.crossing(SUBPROTOCOL_HEADER, request.headers().getAll(SUBPROTOCOL_HEADER))) {
            for (String token : line.split(",")) {
                String subProtocol = token.strip();
                if (!subProtocol.isEmpty()) {
                    offered.add(subProtocol);
                }
            }
        }
        return offered;
    }

    /**
     * What an established relay is bound to beyond its two legs: the client connection's context every
     * close has to run on, the admission permit it returns at teardown, and the session it ends with.
     *
     * @param clientContext    the client connection's own Vert.x context
     * @param releaseAdmission the edge's idempotent admission-release callback
     * @param sessionRelay     the handle the relay is tracked under with its session
     */
    private record RelayLifetime(Context clientContext, Runnable releaseAdmission,
    SessionRelayRegistry.Tracked sessionRelay) {
    }

    private void onUpstreamConnected(RoutingContext ctx, Route route, WebSocket upstreamWs,
            RelayLifetime lifetime, Map<String, String> securityHeaders) {
        // Hold the upstream leg's inbound frames from the moment it is acquired: an upstream that speaks
        // first would otherwise reach a leg with no frame handler during the asynchronous client upgrade.
        // RelaySession.start() resumes it once every handler is installed.
        upstreamWs.pause();
        // The upgrade replaces the HTTP connection, and with it the handler that gives the connection's
        // slot under quarkus.http.limits.max-connections back.
        UpgradedConnectionClose.retain(ctx.request().connection());
        // The subprotocol the upstream selected is the one the client is told: Vert.x writes the headers
        // of the response into the 101 it answers the client's handshake with.
        String selectedSubProtocol = upstreamWs.subProtocol();
        if (selectedSubProtocol != null && !ctx.response().headWritten()) {
            ctx.response().putHeader(SUBPROTOCOL_HEADER, selectedSubProtocol);
        }
        ctx.request().toWebSocket()
                .onSuccess(clientWs -> {
                    // Likewise for the client leg: its first frame may already be in flight.
                    clientWs.pause();
                    establishRelay(ctx, route, clientWs, upstreamWs, lifetime);
                })
                .onFailure(failure -> {
                    // The upstream is already upgraded but the client handshake could not complete. No
                    // upgrade took the client connection over, so its request still needs an answer: Vert.x
                    // gives an invalid HTTP/1.1 handshake its own 400 or 426 before failing, but fails an
                    // HTTP/2 request without answering, so answer 502 — as a failed dial is answered —
                    // unless the response has already ended. Then return the admission permit — ending the
                    // response fires the edge's end handler too, and both releases pass the same idempotent
                    // guard — and close the upstream leg. No RelaySession is constructed here, so this
                    // branch owns its own release rather than relying on the end handler alone.
                    LOGGER.debug(failure, "WebSocket client upgrade failed on route '%s': %s", route.id(),
                            failure.getMessage());
                    if (!ctx.response().headWritten()) {
                        // No upgrade was answered, so no subprotocol was agreed either.
                        ctx.response().headers().remove(SUBPROTOCOL_HEADER);
                    }
                    endBeforeUpgrade(ctx, BAD_GATEWAY, securityHeaders);
                    lifetime.releaseAdmission().run();
                    closeQuietly(upstreamWs, CLOSE_INTERNAL_ERROR, "client upgrade failed");
                });
    }

    private void onUpstreamFailure(RoutingContext ctx, Route route, Throwable failure, RelayLifetime lifetime,
            Map<String, String> securityHeaders) {
        int status;
        if (failure instanceof UpgradeRejectedException rejected) {
            // The upstream explicitly refused the upgrade with a status — relay it verbatim.
            status = rejected.getStatus();
            LOGGER.debug("WebSocket upstream refused upgrade on route '%s' with status %s", route.id(), status);
        } else {
            EventType type = failureMapper.classify(failure);
            eventCounter.increment(type);
            status = type.hasHttpMapping() ? type.httpStatus() : BAD_GATEWAY;
            LOGGER.debug(failure, "WebSocket upstream dial failed on route '%s': %s", route.id(),
                    failure.getMessage());
        }
        endBeforeUpgrade(ctx, status, securityHeaders);
        // The end of the response returns the permit through the edge's end handler. A client that left
        // before the dial was answered has had that handler run already, possibly before the relay's
        // sub-permit was taken, so the release is repeated here; it is idempotent.
        lifetime.releaseAdmission().run();
    }

    /**
     * Ends a response no client upgrade took over with {@code status}, carrying the gateway's stage-0
     * security headers. A response that has already ended is left as it is; on one whose head is
     * already written only the end is added.
     */
    private static void endBeforeUpgrade(RoutingContext ctx, int status, Map<String, String> securityHeaders) {
        HttpServerResponse response = ctx.response();
        if (response.ended()) {
            return;
        }
        if (!response.headWritten()) {
            // Apply the gateway (stage-0) security headers before the head is written, mirroring the
            // HTTP (ResponseStage.relay) and gRPC (GrpcStatusMapper.renderRejection) rejection paths.
            securityHeaders.forEach(response::putHeader);
            response.setStatusCode(status);
            // A refusal is never a storable answer (see ErrorResponseWriter's problem document).
            response.putHeader("Cache-Control", "no-store");
        }
        // No upgrade has happened, so this is an ordinary response end and passes the one end rule.
        ResponseEnds.endResponse(ctx, response::end);
    }

    private void establishRelay(RoutingContext ctx, Route route, ServerWebSocket clientWs,
            WebSocket upstreamWs, RelayLifetime lifetime) {
        Integer declaredIdleSeconds = route.effectiveWebSocketIdleTimeoutSeconds();
        int idleSeconds = declaredIdleSeconds == null ? DEFAULT_IDLE_TIMEOUT_SECONDS : declaredIdleSeconds;
        LOGGER.info(ApiSheriffLogMessages.INFO.WEBSOCKET_RELAY_ESTABLISHED, RuleSupport.renderForMessage(route.id()));
        eventCounter.increment(EventType.REQUEST_FORWARDED);
        // The admission permit stays held for the relay's whole lifetime — the session releases it from
        // its single teardown funnel, never here at upgrade completion.
        RelaySession session = new RelaySession(ctx.vertx(), route.id(), clientWs, upstreamWs, idleSeconds,
                lifetime, channelOf(ctx.request().connection()));
        observer.beforeWiring(session::start);
    }

    /** The channel under a connection, or {@code null} for a connection of a kind that shows none. */
    private static @Nullable Channel channelOf(HttpConnection connection) {
        return connection instanceof ConnectionBase transport ? transport.channel() : null;
    }

    private static void closeQuietly(WebSocketBase ws, short code, @Nullable String reason) {
        if (!ws.isClosed()) {
            ws.close(code, reason);
        }
    }

    /**
     * <strong>Test-only</strong> observation seam on an established relay's wiring and first frames.
     * Every established relay hands the installation of its frame, close and exception handlers
     * ({@code RelaySession.start()}) to {@link #beforeWiring(Runnable)} rather than running it
     * directly, so a test can defer that installation and reproduce a frame that reaches a leg before
     * its handler exists. The relay then reports the moment its handlers are installed
     * ({@link #wired(long)}) and the moment it relays the first data frame in each direction
     * ({@link #frameRelayed(Direction, long)}), so a test that times out waiting for a relayed frame
     * can tell whether that frame was written before the relay was wired.
     * <p>
     * Public only so the edge root, in the parent package, can hand it on; reachable only through the
     * constructor of this stage and the test-only constructor of {@code GatewayEdgeRoute}: no
     * configuration key or system property selects an observer, and
     * production always runs with {@link #NO_OP}. The two reporting callbacks default to no-ops; the
     * relay itself neither logs nor meters what it reports here.
     *
     * @since 1.0
     */
    public interface RelayObserver {

        /** The production observer: runs the wiring immediately, on the calling thread, and records nothing. */
        RelayObserver NO_OP = Runnable::run;

        /**
         * Receives an established relay's wiring. An implementation must run {@code wiring} exactly
         * once, on the relay's Vert.x context — immediately, or later through that context (for example
         * from a {@code vertx.setTimer} callback) to model a scheduling gap.
         *
         * @param wiring installs every handler on both relay legs and arms the idle timer
         */
        void beforeWiring(Runnable wiring);

        /**
         * Called once per relay, on the client connection's context, when every handler on both legs
         * is installed — before either leg is resumed, so it precedes every
         * {@link #frameRelayed(Direction, long)} of the same relay. The default does nothing.
         *
         * @param nanoTime the {@link System#nanoTime()} reading taken at that moment
         */
        default void wired(long nanoTime) {
            // no-op by default: production observes nothing
        }

        /**
         * Called on the client connection's context when the relay forwards its first data frame —
         * text, binary or continuation — in {@code direction}; at most once per direction per relay.
         * Ping, pong and close frames are not reported. The default does nothing.
         *
         * @param direction the leg the frame arrived on and the leg it is forwarded to
         * @param nanoTime  the {@link System#nanoTime()} reading taken as the frame is forwarded, just
         *                  before it is written to the other leg — so the report precedes the frame's
         *                  arrival at the far end
         */
        default void frameRelayed(Direction direction, long nanoTime) {
            // no-op by default: production observes nothing
        }

        /** The two directions a relay forwards frames in. */
        enum Direction {

            /** A frame the client sent, forwarded to the upstream. */
            CLIENT_TO_UPSTREAM,

            /** A frame the upstream sent, forwarded to the client. */
            UPSTREAM_TO_CLIENT
        }
    }

    /**
     * One established relay: the two legs, the idle-timeout timer, the frame-relay wiring, and the
     * admission permit the relay holds for its lifetime. All callbacks run on the client connection's
     * context — the upstream leg's on the upstream connection created from it, which shares its event
     * loop — so the mutable {@code closed} / timer state is single-threaded and needs no synchronization.
     * <p>
     * {@link #closeBoth} is the single idempotent teardown funnel every terminal path reaches — client
     * close, upstream close, idle reclaim and relay error alike — so it is also the single site the
     * admission-release callback is invoked from, exactly once.
     * <p>
     * A non-static inner class: the session holds no event counter or relay observer of its own but reads
     * both from the enclosing stage — the stage's {@code eventCounter}, which it meters the idle reclaim
     * on, and the stage's {@code observer}, which it reports its wiring time and first relayed frames to.
     */
    private final class RelaySession {

        private final Vertx vertx;
        private final String routeId;
        private final ServerWebSocket clientWs;
        private final WebSocket upstreamWs;
        private final int idleSeconds;
        private final long idleMillis;
        private final Runnable releaseAdmission;
        private final Context clientContext;
        private final SessionRelayRegistry.Tracked sessionRelay;
        /** The directions whose first data frame has already been reported to the enclosing stage's observer. */
        private final Set<RelayObserver.Direction> reportedDirections =
                EnumSet.noneOf(RelayObserver.Direction.class);
        /**
         * Per direction, the payloads of the pings the relay forwarded last, oldest first and at most
         * {@link #REMEMBERED_PINGS}: each was answered by the gateway's own leg when it arrived.
         */
        private final Map<RelayObserver.Direction, Deque<Buffer>> answeredPings =
                new EnumMap<>(RelayObserver.Direction.class);
        private long idleTimerId = -1L;
        private long sessionExpiryTimerId = -1L;
        private long backpressureTimerId = -1L;
        private boolean closed;
        /** Whether both legs are paused because a write queue is full. */
        private boolean heldBack;
        /** Per leg, whether the relay paused its connection because its channel took no more bytes. */
        private boolean clientReadsPaused;
        private boolean upstreamReadsPaused;
        /**
         * The channel of each leg, {@code null} for a leg whose channel cannot be reached — a test
         * double. The client leg's is the channel of the request's connection: the WebSocket the upgrade
         * returns is wrapped by the router and shows none.
         */
        private final @Nullable Channel clientChannel;
        private final @Nullable Channel upstreamChannel;

        RelaySession(Vertx vertx, String routeId, ServerWebSocket clientWs, WebSocket upstreamWs, int idleSeconds,
                RelayLifetime lifetime, @Nullable Channel clientChannel) {
            this.vertx = vertx;
            this.routeId = routeId;
            this.clientWs = clientWs;
            this.upstreamWs = upstreamWs;
            this.idleSeconds = idleSeconds;
            this.idleMillis = idleSeconds * 1000L;
            this.releaseAdmission = lifetime.releaseAdmission();
            this.clientContext = lifetime.clientContext();
            this.sessionRelay = lifetime.sessionRelay();
            this.clientChannel = clientChannel;
            this.upstreamChannel = upstreamWs instanceof WebSocketInternal transport
                    ? transport.channelHandlerContext().channel()
                    : null;
        }

        void start() {
            // A peer whose close frame arrived while the other leg was being set up has closed its leg
            // already, and such a leg takes no handler: the relay ends here, with that peer's code.
            WebSocketBase gone = upstreamWs.isClosed() ? upstreamWs : clientWs;
            if (gone.isClosed()) {
                closeBoth(resolveCloseCode(gone.closeStatusCode()), gone.closeReason());
                return;
            }
            wire(clientWs, upstreamWs, RelayObserver.Direction.CLIENT_TO_UPSTREAM);
            wire(upstreamWs, clientWs, RelayObserver.Direction.UPSTREAM_TO_CLIENT);
            clientWs.closeHandler(v -> closeBoth(resolveCloseCode(clientWs.closeStatusCode()), clientWs.closeReason()));
            upstreamWs.closeHandler(v ->
                    closeBoth(resolveCloseCode(upstreamWs.closeStatusCode()), upstreamWs.closeReason()));
            clientWs.exceptionHandler(this::abort);
            upstreamWs.exceptionHandler(this::abort);
            resetIdle();
            // Before the resume below: a relay whose session is already over closes here and relays
            // nothing — the frames still buffered meet the closed latch.
            bindToSession();
            // Reported before the resume below, so the wiring time precedes every relayed frame's.
            observer.wired(System.nanoTime());
            // Both legs were paused at acquisition; only now that every handler is installed may their
            // buffered frames flow. This precedes any write-queue backpressure pause, which is only ever
            // applied from a relayed frame.
            clientWs.resume();
            upstreamWs.resume();
        }

        /**
         * Binds the relay to the end of the session it was opened with: the session's absolute expiry,
         * by a timer of the relay's own, and an earlier end the session runtime reports. A relay opened
         * without a session is bound to neither.
         * <p>
         * The reported end arrives on whatever thread ended the session — a logout, a login, the
         * session sweep — so the action registered here only hands the close over to the client
         * connection's context, where every other relay callback runs.
         */
        private void bindToSession() {
            sessionRelay.onSessionEnd(() -> clientContext.runOnContext(v -> closeForSessionEnd()));
            Optional<Duration> untilExpiry = sessionRelay.untilAbsoluteExpiry();
            if (untilExpiry.isEmpty()) {
                return;
            }
            // The session may have ended while the upstream was being dialed. Closing here, and not only
            // through the hand-over above, keeps even the first buffered frame from being relayed.
            if (sessionRelay.sessionEnded() || !untilExpiry.get().isPositive()) {
                closeForSessionEnd();
                return;
            }
            sessionExpiryTimerId = vertx.setTimer(Math.max(1L, untilExpiry.get().toMillis()),
                    id -> closeForSessionEnd());
        }

        private void closeForSessionEnd() {
            if (closed) {
                return;
            }
            LOGGER.debug("WebSocket relay on route '%s' closed because its session ended", routeId);
            closeBoth(CLOSE_SESSION_ENDED, SESSION_ENDED_REASON);
        }

        private void wire(WebSocketBase source, WebSocketBase target, RelayObserver.Direction direction) {
            // The frame handler receives every frame, pongs included: relayFrame resets the idle timer
            // first and forwards a pong to the other leg as a pong, so no separate pong handler is set.
            source.frameHandler(frame -> relayFrame(target, direction, frame));
        }

        private void relayFrame(WebSocketBase target, RelayObserver.Direction direction, WebSocketFrame frame) {
            if (closed) {
                return;
            }
            resetIdle();
            if (frame.isClose()) {
                // A close frame ends the relay at once, on both legs and with the peer's own code and
                // reason. Waiting for the close handler instead would wait for the peer's connection to
                // close, which a peer that sends the frame and keeps its connection open never does.
                closeBoth(frame.closeStatusCode(), frame.closeReason());
                return;
            }
            if (frame.isPing()) {
                // Vert.x has already answered this ping on the leg it arrived on, and cannot be told not
                // to. It is forwarded all the same, so the other peer still sees the keep-alive; the pong
                // that peer sends for it is then dropped below, and the pinger gets one answer.
                rememberAnsweredPing(direction, frame.binaryData());
                target.writeFrame(WebSocketFrame.pingFrame(frame.binaryData()));
                applyBackpressure();
                return;
            }
            if (frame.type() == WebSocketFrameType.PONG) {
                // A pong is control traffic: forwarded as a pong, never converted into a data frame by
                // dataFrame() and never taking the direction's first-data-frame report below.
                if (!answersForwardedPing(direction, frame.binaryData())) {
                    target.writeFrame(WebSocketFrame.pongFrame(frame.binaryData()));
                }
                applyBackpressure();
                return;
            }
            // Only text, binary and continuation frames get here. Reported before the write, so the report is on record before the frame can reach the other end.
            if (reportedDirections.add(direction)) {
                observer.frameRelayed(direction, System.nanoTime());
            }
            target.writeFrame(dataFrame(frame));
            applyBackpressure();
        }

        private void rememberAnsweredPing(RelayObserver.Direction direction, Buffer payload) {
            Deque<Buffer> remembered = answeredPings.computeIfAbsent(direction, _ -> new ArrayDeque<>());
            if (remembered.size() == REMEMBERED_PINGS) {
                remembered.removeFirst();
            }
            remembered.addLast(payload);
        }

        /**
         * @param direction the direction the pong travels in
         * @param payload   the pong's payload
         * @return whether the pong answers a ping the relay forwarded the other way and still remembers;
         *         that ping is forgotten with the call
         */
        private boolean answersForwardedPing(RelayObserver.Direction direction, Buffer payload) {
            Deque<Buffer> remembered = answeredPings.get(opposite(direction));
            return remembered != null && remembered.removeFirstOccurrence(payload);
        }

        private static RelayObserver.Direction opposite(RelayObserver.Direction direction) {
            return direction == RelayObserver.Direction.CLIENT_TO_UPSTREAM
                    ? RelayObserver.Direction.UPSTREAM_TO_CLIENT
                    : RelayObserver.Direction.CLIENT_TO_UPSTREAM;
        }

        /**
         * The frame to write for a relayed data frame. A text frame is rebuilt from its bytes and not from
         * its text: one fragment of a message may end inside a character, and decoding it on its own
         * would replace the bytes of that character. Vert.x offers no public factory for a text frame of
         * bytes, so the frame is built through its implementation class.
         */
        private static WebSocketFrame dataFrame(WebSocketFrame frame) {
            if (frame.isText()) {
                return new WebSocketFrameImpl(WebSocketFrameType.TEXT, frame.binaryData().getBytes(), frame.isFinal());
            }
            if (frame.isContinuation()) {
                return WebSocketFrame.continuationFrame(frame.binaryData(), frame.isFinal());
            }
            return WebSocketFrame.binaryFrame(frame.binaryData(), frame.isFinal());
        }

        /**
         * Holds the relay back while a write queue is full: both legs stop delivering frames until both
         * queues have drained. Called after every relayed frame.
         * <p>
         * The queue of the leg a frame arrived on counts as much as the queue of the leg it was written
         * to. Vert.x answers every ping on the leg it arrives on, so a peer that sends pings and reads
         * nothing fills the queue of its own leg; a relay that only watched the other leg would go on
         * reading from it.
         * <p>
         * Pausing a leg is not enough for that peer. A paused Vert.x WebSocket delivers no frame, but it
         * goes on reading its connection and answers every ping it reads, so the pongs pile up for
         * a peer that reads none. A leg whose channel takes no more bytes therefore stops reading that channel as well
         * ({@link #stopReadingBackedUpChannels}), which leaves the flood in the peer's own send buffer.
         * The channel of a leg that is merely paused for the other's sake is still read, so that leg
         * still sees its peer close and its listener or dialer shut down; how much of it Vert.x reads
         * while the leg is paused is Vert.x's own inbound flow control to bound.
         * <p>
         * The reading is stopped by pausing the leg's connection ({@link ConnectionReads}) and never
         * through the channel's auto-read setting, which belongs to that flow control: see there for
         * what a second writer of the setting did.
         */
        private void applyBackpressure() {
            if (heldBack || closed || !eitherQueueFull()) {
                return;
            }
            if (clientWs.isClosed() || upstreamWs.isClosed()) {
                // A leg whose close frame was read is closed before its close handler has run, and
                // Vert.x refuses a drain handler on it. The close handler ends the relay; nothing is
                // held back for a leg that is gone.
                return;
            }
            heldBack = true;
            clientWs.pause();
            upstreamWs.pause();
            stopReadingBackedUpChannels();
            clientWs.drainHandler(_ -> resumeOnceDrained());
            upstreamWs.drainHandler(_ -> resumeOnceDrained());
            // The drain handlers report the frames the relay wrote. The pongs Vert.x writes on its own
            // pass that queue by, so a channel they filled reports no drain: it is looked at again.
            backpressureTimerId = vertx.setPeriodic(BACKPRESSURE_POLL_MILLIS, _ -> resumeOnceDrained());
        }

        /**
         * Stops the reading of each channel that takes no more bytes: what its peer sends stays with the
         * peer until the peer reads again. Looked at on every pass while the relay is held back, since a
         * channel that still took bytes when the relay was held can fill afterwards.
         */
        private void stopReadingBackedUpChannels() {
            if (!clientReadsPaused && clientChannel != null && !clientChannel.isWritable()) {
                clientReadsPaused = ConnectionReads.pause(clientChannel);
            }
            if (!upstreamReadsPaused && upstreamChannel != null && !upstreamChannel.isWritable()) {
                upstreamReadsPaused = ConnectionReads.pause(upstreamChannel);
            }
        }

        private void resumeOnceDrained() {
            if (!heldBack || closed) {
                return;
            }
            if (eitherQueueFull()) {
                stopReadingBackedUpChannels();
                return;
            }
            heldBack = false;
            cancelBackpressurePoll();
            clientWs.resume();
            upstreamWs.resume();
            resumeConnectionsOnceDelivered();
        }

        /**
         * Lets a relay that ends while it is held back finish its close. Both legs deliver again: the
         * frames Vert.x holds for a paused leg stand in front of the peer's answer to the close frame,
         * and a leg left paused never reaches that answer and waits out the closing timeout instead.
         * What is delivered meets the {@code closed} latch and is dropped.
         */
        private void releaseHeldLegs() {
            if (!heldBack) {
                return;
            }
            heldBack = false;
            resumeUnlessClosed(clientWs);
            resumeUnlessClosed(upstreamWs);
        }

        private static void resumeUnlessClosed(WebSocketBase leg) {
            if (!leg.isClosed()) {
                leg.resume();
            }
        }

        /**
         * Resumes the connections {@link #stopReadingBackedUpChannels} paused, in a task behind the
         * delivery the resumed legs have just scheduled, and only when the relay has not been held
         * back again by then. A relay held back again in the middle of that delivery has left frames
         * in a leg's queue, and a connection resumed over such a queue feeds it without bound
         * ({@link ConnectionReads}); it stays paused until the relay next resumes. The connections
         * of a relay that has ended are left to {@link #watchClosingConnections}.
         */
        private void resumeConnectionsOnceDelivered() {
            if (!clientReadsPaused && !upstreamReadsPaused) {
                return;
            }
            clientContext.runOnContext(_ -> {
                if (heldBack || closed) {
                    return;
                }
                if (clientReadsPaused) {
                    resumeReads(clientChannel);
                    clientReadsPaused = false;
                }
                if (upstreamReadsPaused) {
                    resumeReads(upstreamChannel);
                    upstreamReadsPaused = false;
                }
            });
        }

        private static void resumeReads(@Nullable Channel channel) {
            if (channel != null && channel.isActive()) {
                ConnectionReads.resume(channel);
            }
        }

        /**
         * Looks after both connections from the end of the relay until they are gone.
         * <p>
         * The end of the relay does not end the reading: a closing leg still answers every ping its
         * peer sends, and the relay no longer sees those frames. So a connection whose channel takes
         * no bytes is paused here as it is while the relay runs — its peer reads nothing, the close
         * frame included, and each ping handled would be answered into a buffer nobody empties — and
         * one whose channel takes bytes again is resumed, so that the answer of a peer that reads
         * again to the close frame is read.
         * <p>
         * A peer that never reads again would hold its connection for good: the closing timeout of the
         * transport starts when the close frame is written, which never happens for it. Whatever is
         * left of either connection {@link #CLOSING_DEADLINE_MILLIS} after the end is therefore closed
         * at the channel.
         */
        private void watchClosingConnections() {
            long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CLOSING_DEADLINE_MILLIS);
            vertx.setPeriodic(BACKPRESSURE_POLL_MILLIS, timerId -> {
                boolean expired = System.nanoTime() - deadlineNanos >= 0;
                clientReadsPaused = holdClosingConnection(clientChannel, clientReadsPaused, expired);
                upstreamReadsPaused = holdClosingConnection(upstreamChannel, upstreamReadsPaused, expired);
                if (expired || isGone(clientChannel) && isGone(upstreamChannel)) {
                    vertx.cancelTimer(timerId);
                }
            });
        }

        /**
         * One look at the connection of an ended relay: closed when the deadline has passed, paused
         * while its channel takes no bytes, resumed once it takes them again.
         *
         * @return whether the connection is paused after this look
         */
        private static boolean holdClosingConnection(@Nullable Channel channel, boolean paused, boolean expired) {
            if (channel == null || !channel.isActive()) {
                return false;
            }
            if (expired) {
                ConnectionReads.closeAtOnce(channel);
                return false;
            }
            if (!channel.isWritable()) {
                return paused || ConnectionReads.pause(channel);
            }
            if (paused) {
                ConnectionReads.resume(channel);
            }
            return false;
        }

        private static boolean isGone(@Nullable Channel channel) {
            return channel == null || !channel.isActive();
        }

        private void cancelBackpressurePoll() {
            if (backpressureTimerId != -1L) {
                vertx.cancelTimer(backpressureTimerId);
                backpressureTimerId = -1L;
            }
        }

        private boolean eitherQueueFull() {
            return queueFull(clientWs, clientChannel) || queueFull(upstreamWs, upstreamChannel);
        }

        /**
         * Whether a leg cannot take more: its write queue is full, or its channel is not writable. A
         * closed leg has no queue to wait for, and Vert.x refuses the question on one. The
         * write queue counts the frames the relay wrote. The pong Vert.x writes for every ping goes to the
         * channel directly and is counted by the channel alone, so a peer that sends pings and reads no
         * pong fills the channel while the write queue stays empty.
         */
        private static boolean queueFull(WebSocketBase leg, @Nullable Channel channel) {
            if (leg.isClosed()) {
                return false;
            }
            return leg.writeQueueFull() || channel != null && !channel.isWritable();
        }

        private void resetIdle() {
            if (closed) {
                return;
            }
            if (idleTimerId != -1L) {
                vertx.cancelTimer(idleTimerId);
            }
            idleTimerId = vertx.setTimer(idleMillis, id -> onIdle());
        }

        private void onIdle() {
            if (closed) {
                return;
            }
            LOGGER.warn(ApiSheriffLogMessages.WARN.WEBSOCKET_IDLE_RECLAIM, RuleSupport.renderForMessage(routeId),
                    Integer.toString(idleSeconds));
            eventCounter.increment(EventType.WEBSOCKET_IDLE_TIMEOUT);
            closeBoth((short) EventType.WEBSOCKET_IDLE_TIMEOUT.wsCloseCode(), "idle timeout");
        }

        private void abort(Throwable failure) {
            LOGGER.debug(failure, "WebSocket relay error on route '%s': %s", routeId, failure.getMessage());
            closeBoth(CLOSE_INTERNAL_ERROR, "relay error");
        }

        private void closeBoth(short code, @Nullable String reason) {
            if (closed) {
                return;
            }
            closed = true;
            // The relay held the admission permit for its whole lifetime; return it here, behind the
            // latch, so every terminal path releases it exactly once.
            releaseAdmission.run();
            if (idleTimerId != -1L) {
                vertx.cancelTimer(idleTimerId);
                idleTimerId = -1L;
            }
            if (sessionExpiryTimerId != -1L) {
                vertx.cancelTimer(sessionExpiryTimerId);
                sessionExpiryTimerId = -1L;
            }
            cancelBackpressurePoll();
            releaseHeldLegs();
            closeLeg(clientWs, code, reason);
            closeLeg(upstreamWs, code, reason);
            watchClosingConnections();
        }

        private static void closeLeg(WebSocketBase ws, short code, @Nullable String reason) {
            if (!ws.isClosed()) {
                ws.close(code, reason);
            }
        }

        private static short resolveCloseCode(@Nullable Short code) {
            return code != null ? code : CLOSE_NORMAL;
        }
    }
}
