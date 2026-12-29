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
package de.cuioss.sheriff.gateway.edge.terminal;

import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import de.cuioss.http.security.config.SecurityConfiguration;
import de.cuioss.sheriff.gateway.ApiSheriffLogMessages;
import de.cuioss.sheriff.gateway.asset.AssetResponseEnvelope;
import de.cuioss.sheriff.gateway.asset.AssetSource;
import de.cuioss.sheriff.gateway.asset.DirectoryAssetSource;
import de.cuioss.sheriff.gateway.bff.challenge.UpstreamDecision;
import de.cuioss.sheriff.gateway.bff.runtime.BffRuntime;
import de.cuioss.sheriff.gateway.bff.session.SessionRelayRegistry;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.edge.admission.EdgeAdmission;
import de.cuioss.sheriff.gateway.edge.admission.EdgeHardeningOptions;
import de.cuioss.sheriff.gateway.edge.assembly.UpstreamClients;
import de.cuioss.sheriff.gateway.edge.end.ConnectionRetirement;
import de.cuioss.sheriff.gateway.edge.end.ResponseEnd;
import de.cuioss.sheriff.gateway.edge.end.ResponseEnds;
import de.cuioss.sheriff.gateway.edge.error.ErrorResponseWriter;
import de.cuioss.sheriff.gateway.edge.error.RejectionReporter;
import de.cuioss.sheriff.gateway.edge.relay.ResponseStage;
import de.cuioss.sheriff.gateway.edge.relay.WebSocketRelayStage;
import de.cuioss.sheriff.gateway.edge.request.EdgeRequests;
import de.cuioss.sheriff.gateway.edge.upstream.DispatchStage;
import de.cuioss.sheriff.gateway.edge.upstream.GrpcDispatchStage;
import de.cuioss.sheriff.gateway.edge.upstream.UpstreamFailureMapper;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayEventCounter;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.forward.ForwardPolicyStage;
import de.cuioss.sheriff.gateway.http.StorageDirectiveHeaders;
import de.cuioss.sheriff.gateway.pipeline.OriginValidationStage;
import de.cuioss.sheriff.gateway.pipeline.PipelineRequest;
import de.cuioss.sheriff.gateway.pipeline.SecurityHeadersStage;
import de.cuioss.sheriff.gateway.portal.ErrorPageClassifier;
import de.cuioss.sheriff.gateway.quarkus.SheriffMetrics;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.tools.logging.CuiLogger;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.streams.ReadStream;
import io.vertx.ext.web.RoutingContext;
import org.jspecify.annotations.Nullable;

/**
 * Serves a route's terminal action once the pipeline has admitted the request (stages 6 / 7): the
 * streamed upstream dispatch and the streamed response relay of a proxy route, the forced-h2 dispatch
 * and trailer relay of a {@code protocol: grpc} route, the opaque relay of a
 * {@code protocol: websocket} route, the buffered governed response of an asset route, the redirect
 * answer and the pipeline's short-circuit answer.
 * <p>
 * The dispatch methods run on the virtual thread; every response mutation is hopped back onto the
 * request's event loop. Thread-safe.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class TerminalDispatch {

    private static final CuiLogger LOGGER = new CuiLogger(TerminalDispatch.class);

    /** Holds the client connection's own Vert.x {@link Context}, captured by the edge root's
     * {@code handle} on that connection's event loop before the virtual-thread hop, for the same reason
     * as {@link EdgeAdmission#ADMISSION_GUARD_KEY}: the hop carries only the {@link RoutingContext}. It
     * has two readers: {@link #dispatchWebSocket} hands it to {@link WebSocketRelayStage#relay}, which
     * runs the upstream dial and the client upgrade on it, whatever thread called {@code relay()}; and
     * every proxied HTTP dispatch reads it in {@link #lateBodyRefusal}, where the HTTP/1.x connection
     * close after a late request-body timeout is decided on it. */
    public static final String CLIENT_CONTEXT_KEY = "sheriff.clientcontext";
    /** Holds the event of the late body refusal of a proxied request (see {@link #lateBodyRefusal}),
     * empty until one is made: a response a bodyless request's refusal reset is never ended afterwards
     * by a relay failure, and a relay failure that follows a late request-body timeout keeps the status
     * the upstream sent. */
    private static final String LATE_BODY_REFUSAL_KEY = "sheriff.latebodyrefusal";
    /** The HTTP/2 error code {@code CANCEL}: the stream is abandoned before its response completed. */
    private static final long HTTP2_CANCEL = 0x8L;
    private static final String LOCATION_HEADER = "Location";
    /** The {@code Cache-Control} response header the redirect terminal action governs. */
    private static final String CACHE_CONTROL_HEADER = "Cache-Control";
    /** The {@code Cache-Control} value forced on an authenticated or cookie-bearing redirect answer. */
    private static final String NO_STORE = "no-store";
    /**
     * The fields a failed relay's unwritten head drops by name, beside replacing its {@code Cache-Control}
     * and dropping every field ending in {@value #TARGETED_CACHE_CONTROL_SUFFIX} (see
     * {@link #prepareFailedRelayHead}).
     * <p>
     * <strong>The rule is a removal list, completed by family, and deliberately not an allowlist.</strong>
     * The question it answers is bounded: which fields could a cache act on to store an answer whose body
     * is gone? There are three families, and the list closes each one:
     * <ul>
     *   <li><em>Freshness</em> — {@code Expires}, {@code Age}, and nginx's {@code X-Accel-Expires}, which an
     *       nginx cache obeys before {@code Cache-Control} and {@code Expires};</li>
     *   <li><em>Validators</em> — {@code ETag} and {@code Last-Modified}, which would let a cache revalidate
     *       the empty answer into a stored one;</li>
     *   <li><em>Cache-targeted directives</em> — a cache they target obeys them in place of
     *       {@code Cache-Control}, so a {@code no-store} written beside them would not reach it: every RFC
     *       9213 field, matched by its {@value #TARGETED_CACHE_CONTROL_SUFFIX} suffix so a vendor's own
     *       ({@code CDN-Cache-Control}, {@code Cloudflare-CDN-Cache-Control}, …) is covered without being
     *       named, plus the two older fields outside that naming, {@code Surrogate-Control} and Akamai's
     *       {@code Edge-Control}.</li>
     * </ul>
     * An allowlist would answer the opposite, open question — which fields may this head carry? — and the
     * head carries more than the upstream's fields: the {@code Set-Cookie} lines a pipeline stage set (a
     * rotated BFF session among them), the gateway's own security headers, whose names follow the
     * configuration, and the fields of the upstream status a late request-body timeout keeps, such as a
     * redirect's {@code Location}. Each of those would have to be named, and one left off — a security
     * header added later, a cookie the stage starts setting — would be stripped silently from exactly the
     * answers no test exercises. Matching is case-insensitive, as header names are.
     * <p>
     * The freshness and cache-targeted names are read from {@link StorageDirectiveHeaders#NAMED}, the one
     * definition the asset path uses too, so a name added there is dropped here as well; the two
     * validators are this list's own.
     */
    static final List<String> UNSTORABLE_ANSWER_REMOVES = Stream
            .concat(StorageDirectiveHeaders.NAMED.stream(), Stream.of("etag", "last-modified")).sorted().toList();
    /** The name suffix of every RFC 9213 targeted cache-control field, matched case-insensitively. */
    static final String TARGETED_CACHE_CONTROL_SUFFIX = StorageDirectiveHeaders.TARGETED_CACHE_CONTROL_SUFFIX;
    /** The {@code Vary} response header a redirect answer carries for its route's header matchers. */
    private static final String VARY_HEADER = "Vary";
    private static final String CONTENT_LENGTH_HEADER = "Content-Length";
    /** The request header the upstream-signalled step-up leg re-resolves the session from. */
    private static final String COOKIE_HEADER = "Cookie";
    /** The upstream response header the upstream-signalled step-up leg reads its challenge from. */
    private static final String WWW_AUTHENTICATE_HEADER = "WWW-Authenticate";
    /** The forwarded request header a replay carries the refreshed access token in. */
    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final int SERVICE_UNAVAILABLE = 503;
    private static final int NOT_FOUND = 404;
    private static final int METHOD_NOT_ALLOWED = 405;
    private static final int BAD_GATEWAY = 502;
    /** The lowest status that is an error answer; an asset answer at or above it is never storable. */
    private static final int LOWEST_ERROR_STATUS = 400;
    private static final int NO_CONTENT = 204;

    /** The shared upstream clients and guards every proxy dispatch resolves its route's pair from. */
    private final UpstreamClients upstreamClients;
    private final long defaultMaxBodySize;
    private final EdgeHardeningOptions hardening;
    private final UpstreamFailureMapper upstreamFailureMapper;
    private final SheriffMetrics sheriffMetrics;
    private final GatewayEventCounter gatewayEventCounter;
    private final BffRuntime bffRuntime;
    private final EdgeAdmission edgeAdmission;
    private final ConnectionRetirement connectionRetirement;
    private final RejectionReporter rejectionReporter;
    private final ErrorResponseWriter errorResponseWriter;
    private final ResponseStage responseStage;
    private final OriginValidationStage originValidationStage;
    private final WebSocketRelayStage webSocketRelayStage;
    /**
     * The route ids a gRPC call ended by its stream-idle bound has already been reported for at
     * {@code INFO} (see {@link #logGrpcStreamIdleTimeout}). Bounded by the number of configured routes.
     */
    private final Set<String> grpcStreamIdleReported = ConcurrentHashMap.newKeySet();

    /**
     * Wires the terminal actions to the boot-built collaborators of the edge.
     *
     * @param upstreamClients       the shared upstream clients and guards the assembler built
     * @param defaultMaxBodySize    the baseline body cap a route without its own security
     *                              configuration dispatches under
     * @param hardening             the edge transport / admission bounds (the request-body idle
     *                              timeout and deadline)
     * @param upstreamFailureMapper the mapper turning guarded-dispatch failures into the error contract
     * @param sheriffMetrics        the Micrometer adapter the upstream duration is recorded through
     * @param gatewayEventCounter   the shared in-process event counter
     * @param bffRuntime            the BFF runtime a session-bound WebSocket relay is tracked by
     * @param edgeAdmission         the admission a WebSocket relay holds and releases its permits under
     * @param connectionRetirement  the retirement a body the dispatch could not finish reading marks
     * @param rejectionReporter     the reporter a late body refusal is metered and logged through
     * @param errorResponseWriter   the writer a directory-asset miss negotiates its error page with
     * @param responseStage         the streamed response relay
     * @param originValidationStage the WebSocket handshake {@code Origin} check
     * @param webSocketRelayStage   the opaque WebSocket relay
     */
    // One parameter per boot-built collaborator the terminal actions share with the rest of the edge;
    // the edge root wires them once. A parameter object would exist only to satisfy the count.
    @SuppressWarnings("java:S107") // wiring constructor, called once by the edge root
    public TerminalDispatch(UpstreamClients upstreamClients, long defaultMaxBodySize,
            EdgeHardeningOptions hardening, UpstreamFailureMapper upstreamFailureMapper,
            SheriffMetrics sheriffMetrics, GatewayEventCounter gatewayEventCounter, BffRuntime bffRuntime,
            EdgeAdmission edgeAdmission, ConnectionRetirement connectionRetirement,
            RejectionReporter rejectionReporter, ErrorResponseWriter errorResponseWriter,
            ResponseStage responseStage, OriginValidationStage originValidationStage,
            WebSocketRelayStage webSocketRelayStage) {
        this.upstreamClients = Objects.requireNonNull(upstreamClients, "upstreamClients");
        this.defaultMaxBodySize = defaultMaxBodySize;
        this.hardening = Objects.requireNonNull(hardening, "hardening");
        this.upstreamFailureMapper = Objects.requireNonNull(upstreamFailureMapper, "upstreamFailureMapper");
        this.sheriffMetrics = Objects.requireNonNull(sheriffMetrics, "sheriffMetrics");
        this.gatewayEventCounter = Objects.requireNonNull(gatewayEventCounter, "gatewayEventCounter");
        this.bffRuntime = Objects.requireNonNull(bffRuntime, "bffRuntime");
        this.edgeAdmission = Objects.requireNonNull(edgeAdmission, "edgeAdmission");
        this.connectionRetirement = Objects.requireNonNull(connectionRetirement, "connectionRetirement");
        this.rejectionReporter = Objects.requireNonNull(rejectionReporter, "rejectionReporter");
        this.errorResponseWriter = Objects.requireNonNull(errorResponseWriter, "errorResponseWriter");
        this.responseStage = Objects.requireNonNull(responseStage, "responseStage");
        this.originValidationStage = Objects.requireNonNull(originValidationStage, "originValidationStage");
        this.webSocketRelayStage = Objects.requireNonNull(webSocketRelayStage, "webSocketRelayStage");
    }

    /**
     * Serves an HTTP or GraphQL route's terminal action: the buffered asset response for an asset
     * route, otherwise the streamed, byte-capped upstream dispatch followed by the streamed response
     * relay.
     * <p>
     * <strong>Upstream-signalled step-up.</strong> Once the upstream response head is in hand, and before
     * any byte of it is written to the client, the head is handed to
     * {@link BffRuntime#decideUpstreamAnswer} with the route, the session the request was let through with,
     * the request's {@code Cookie} header, the upstream status, its {@code WWW-Authenticate} lines and
     * whether the request was dispatched without a body. A route whose effective {@code auth} block does
     * not declare {@code upstream_step_up: true}, and a request let through without a session, are relayed
     * exactly as before. When the decision is to answer instead, the upstream response is discarded unread
     * — its exchange is reset — and the decision's problem is raised to the edge's error path, which
     * answers it with the route's response headers and the pipeline's {@code Set-Cookie} lines, the
     * decision's own appended. When the decision is to replay, the upstream response is discarded the same
     * way and the request is dispatched exactly once more: the same method, URI and forwarded headers with
     * only {@code Authorization} carrying the refreshed access token, under the same bodyless framing, so no
     * body is sent and none is buffered (ADR-0060). The head of the replayed response is handed to
     * {@link BffRuntime#decideReplayedAnswer}, the leg's loop guard, which never refreshes or replays a
     * second time: without a step-up challenge the replayed response is relayed as the client's one
     * response with the refresh's {@code Set-Cookie} lines appended; with one it is discarded the same way
     * and the guard's problem is answered instead, the refresh's {@code Set-Cookie} lines still carried. Only
     * this proxy path consults the leg: asset, redirect, gRPC and WebSocket routes never do.
     * <p>
     * <strong>A held response is released on every exit but its relay.</strong> The challenged response,
     * and on the replay path the replayed one, is held paused and unread while the leg decides on it. Every
     * way that decision ends other than handing that very response to the relay — a replay, an answer
     * instead, or any failure thrown out of {@link BffRuntime#decideUpstreamAnswer} or
     * {@link BffRuntime#decideReplayedAnswer} — releases it, so no exit leaves its upstream exchange open.
     * <p>
     * <strong>How long the hold lasts.</strong> Nothing of the held response is read while the decision
     * runs. The decision re-resolves the session and, for a scope challenge to a bodyless request, makes at
     * most one refresh call to the identity provider; that call is the one wait the hold can span, and it is
     * bounded by the timeouts of the identity-provider client the refresh is made through, never by the
     * upstream. A replay releases the challenged response before it is dispatched, so the hold never spans
     * the replay itself.
     * <p>
     * <strong>A client that leaves during the replay ends it at once.</strong> The client's request has
     * already been read to its end, so the replay is dispatched with the
     * {@linkplain DispatchStage.InboundBody#replayBody() replay view} of the inbound body: it delivers no
     * byte, but the client's departure — a reset stream or a closed connection — reaches the replay's
     * attempt through it, exactly as it reaches a first dispatch. A replay still waiting for a pooled
     * connection or for its upstream head is then released at once instead of being held until the guard's
     * timeout, and a client that left before the replay began has no replay request asked for at all. A body
     * byte that arrives on the stream of the bodyless request during the replay is refused as on a first
     * dispatch, by the {@linkplain #lateBodyRefusal late body refusal}: the client's stream is reset at once.
     * That reset is the gateway's own and no departure, so it does not end the replay, whose upstream attempt
     * is left to the upstream's answer or the guard's fixed per-attempt timeout
     * ({@link de.cuioss.sheriff.gateway.edge.upstream.UpstreamGuards#UPSTREAM_TIMEOUT_SECONDS}). That bound is
     * enough: the client has its answer already, the replay's answer can no longer reach it, and the attempt
     * holds what any upstream attempt holds, for no longer than any upstream attempt may.
     * <p>
     * <strong>An answer to a body still arriving retires the connection.</strong> When the leg answers a
     * challenge to a request whose body has not ended, the request is marked as a body the dispatch could
     * not finish reading (see {@link #answerInstead}): its HTTP/1.x connection is closed once the answer has
     * been written.
     *
     * @param ctx     the request
     * @param request the pipeline request, through stage 5
     * @param route   the selected route
     * @param forward the forward policy's result
     */
    public void dispatchAndRelay(RoutingContext ctx, PipelineRequest request, Route route,
            ForwardPolicyStage.Result forward) {
        String remainder = EdgeRequests.remainderAfterMatchKey(route, EdgeRequests.requireCanonicalPath(request));
        // An asset route serves its terminal action directly — the buffered, gateway-governed
        // asset response — instead of streaming to an upstream. Auth (stage 4) has already run,
        // so an unauthorized request never reaches the source (auth-before-source, ADR-0014).
        if (route.assetSource() != null) {
            serveAsset(ctx, request, route, remainder);
            return;
        }
        String query = EdgeRequests.renderQuery(forward.query());
        ResolvedUpstream upstreamTarget = route.upstream();
        if (upstreamTarget == null) {
            throw new IllegalStateException("proxy dispatch requires a resolved upstream");
        }
        String uri = DispatchStage.upstreamRequestUri(upstreamTarget, remainder, query);
        SecurityConfiguration routeSecurity = route.securityConfiguration();
        long cap = routeSecurity == null ? defaultMaxBodySize : routeSecurity.maxBodySize();

        DispatchStage dispatchStage = new DispatchStage(upstreamClients, cap,
                hardening.requestBodyIdleTimeoutMillis(), hardening.requestBodyDeadlineMillis(), upstreamFailureMapper);
        DispatchStage.BodyFraming framing = DispatchStage.BodyFraming.of(request.method(),
                request.declaredContentLength(), lateBodyRefusal(ctx));
        HttpClientResponse challenged = dispatchUpstream(ctx, route, () -> dispatchStage.dispatch(route,
                request.method(), uri, forward.headers(), inboundBody(ctx), framing));
        // The one replay the leg may make: the same method, URI and forwarded headers with only Authorization
        // changed, framed bodyless exactly like the first dispatch. Its body is the replay view of the inbound
        // body, which carries the client's departure on to the replay's attempt.
        Function<String, HttpClientResponse> replayWith = accessToken -> dispatchUpstream(ctx, route,
                () -> dispatchStage.dispatch(route, request.method(), uri, withBearer(forward.headers(), accessToken),
                        replayBody(ctx), framing));
        // The upstream-signalled step-up leg reads the head while nothing of it has reached the client. Every
        // way the decision ends other than relaying this very response — a replay, an answer instead, or a
        // failure thrown out of the decision seam — releases it unread.
        HttpClientResponse upstream = relayedOrReleased(ctx, challenged,
                () -> decideChallenged(ctx, request, route, framing, challenged, replayWith));
        // The relay mutates the Vert.x HttpServerResponse (status, headers) and subscribes the
        // upstream pipe — all of which are event-loop-bound and NOT safe to touch from this
        // virtual thread. Hop back onto the event loop exactly like every other terminal path
        // (renderProblem / writeShortCircuit / failRelay); doing the relay off-loop races the
        // response object and corrupts / truncates the streamed body.
        List<String> stageSetCookies = request.responseSetCookies();
        // Snapshot both header maps on this virtual thread: the relay runs on the event loop, and a
        // proxied response is the one path where the default-mode map defers to an origin header.
        Map<String, String> setHeaders = Map.copyOf(request.responseHeaders());
        Map<String, String> defaultHeaders = Map.copyOf(request.responseDefaultHeaders());
        relayOnEventLoop(ctx, stageSetCookies, upstream, end -> responseStage.relay(upstream, ctx.response(),
                route.notModifiedEnabled(), route.locationRewriter(), route.effectiveCookies(),
                route.keepIdentityHeaders(), setHeaders, defaultHeaders, end));
    }

    /**
     * Decides what becomes of a challenged upstream response through {@link BffRuntime#decideUpstreamAnswer}:
     * the response itself when it is relayed, the replay's response when the request is replayed, and a
     * thrown problem when the decision answers instead. The caller releases {@code challenged} on every
     * outcome but the first.
     *
     * @param replayWith dispatches the one replay with the given refreshed access token
     * @return the response to relay
     * @throws GatewayException the problem the decision, or the replay's loop guard, answers instead
     */
    private HttpClientResponse decideChallenged(RoutingContext ctx, PipelineRequest request, Route route,
            DispatchStage.BodyFraming framing, HttpClientResponse challenged,
            Function<String, HttpClientResponse> replayWith) {
        UpstreamDecision decision = bffRuntime.decideUpstreamAnswer(route, request.admittingSession().orElse(null),
                request.firstHeader(COOKIE_HEADER).orElse(null), request.mediatedBearer().orElse(null),
                challenged.statusCode(), challenged.headers().getAll(WWW_AUTHENTICATE_HEADER), framing.bodyless());
        return switch (decision) {
            case UpstreamDecision.Relay _ -> challenged;
            case UpstreamDecision.Answer answer -> throw answerInstead(ctx, request, framing, answer);
            case UpstreamDecision.Replay replay -> {
                // Released before the replay is dispatched, so its upstream exchange is not held through the
                // replay; the release the caller makes afterwards finds it already reset.
                discardUnread(ctx, challenged);
                replay.setCookieHeaders().forEach(request::addResponseSetCookie);
                HttpClientResponse replayed = replayWith.apply(replay.accessToken());
                // The loop guard reads the replay's answer once and never replays again; its answer is
                // released on every outcome but its relay, exactly like the first one.
                yield relayedOrReleased(ctx, replayed, () -> {
                    Optional<UpstreamDecision.Answer> guarded = bffRuntime.decideReplayedAnswer(route, replay,
                            replayed.statusCode(), replayed.headers().getAll(WWW_AUTHENTICATE_HEADER));
                    if (guarded.isPresent()) {
                        throw answerInstead(ctx, request, framing, guarded.get());
                    }
                    return replayed;
                });
            }
        };
    }

    /**
     * Runs a decision over an upstream response that is held unread and releases that response on every
     * exit of the decision except the one that returns it for relay — a different response returned, a
     * problem thrown, or any other failure the decision seam throws. Only a response handed on to the
     * relay is left to it; the release is the one {@link #discardUnread} makes, and releasing a response
     * twice is harmless.
     *
     * @param held     the upstream response held paused and unread while the decision runs
     * @param decision decides the response to relay
     * @return the response to relay
     */
    private static HttpClientResponse relayedOrReleased(RoutingContext ctx, HttpClientResponse held,
            Supplier<HttpClientResponse> decision) {
        @Nullable HttpClientResponse relayed = null;
        try {
            relayed = decision.get();
            return relayed;
        } finally {
            if (relayed != held) {
                discardUnread(ctx, held);
            }
        }
    }

    /**
     * Replaces an upstream answer the step-up leg answers instead: the decision's own {@code Set-Cookie}
     * lines join the pipeline's, and the decision's problem is returned for the caller to raise to the
     * edge's error path, which writes the stage headers and the accumulated {@code Set-Cookie} lines with
     * it. The answer itself is released by {@link #relayedOrReleased}.
     * <p>
     * <strong>A request body still arriving retires its connection.</strong> An upstream may challenge a
     * request before it has read the whole body. Releasing its answer resets the upstream request, so the
     * rest of the body is never read, and on HTTP/1.x those bytes would frame the next request on the
     * connection. The request is therefore marked exactly as {@link #dispatchMarkingUnreadBody} marks a
     * body the dispatch could not finish reading ({@link ConnectionRetirement#markFramingRejection}): the
     * HTTP/1.x connection is retired and closed once the answer has been written. On HTTP/2 the mark is a
     * no-op and the one end rule ends just the stream ({@link ResponseEnds#endResponse}). A bodyless
     * request, and a request whose body has ended, is not marked.
     *
     * @return the problem the caller throws
     */
    private GatewayException answerInstead(RoutingContext ctx, PipelineRequest request,
            DispatchStage.BodyFraming framing, UpstreamDecision.Answer answer) {
        if (!framing.bodyless() && !ctx.request().isEnded()) {
            connectionRetirement.markFramingRejection(ctx);
        }
        answer.setCookieHeaders().forEach(request::addResponseSetCookie);
        return answer.problem();
    }

    /**
     * Dispatches a {@code protocol: websocket} route: validates the handshake {@code Origin} against
     * the route's effective allowlist (a foreign / absent origin throws a
     * {@link EventType#WEBSOCKET_ORIGIN_REJECTED} {@link GatewayException} rendered as {@code 403}
     * before any upstream contact — GW-09 / CSWSH), checks that the request is a valid WebSocket
     * opening handshake, then hands the upgrade to the opaque {@link WebSocketRelayStage}. The upstream
     * dial and the client upgrade are performed by the relay stage, so no HTTP {@link ResponseStage}
     * relay runs for a WebSocket route.
     * <p>
     * <strong>Upgrade gate.</strong> Right after the {@code Origin} check, and before the request is
     * tracked with its session, takes a relay sub-budget permit or dials the upstream, the
     * {@link WebSocketUpgradeGate} judges the handshake. A request sent with another method than
     * {@code GET} is refused {@code 405} with {@code Allow: GET} — the route's effective
     * {@code allowed_methods} does not narrow a WebSocket route to {@code GET}, so the gate is where
     * that is enforced. A request that is not HTTP/1.1, whose first {@code Connection} header line does
     * not carry the token {@code upgrade}, or that has no {@code Upgrade} header line whose whole value
     * is {@code websocket}, is refused {@code 426} — on HTTP/1.x with {@code Upgrade: websocket} and
     * {@code Connection: Upgrade}; a {@code Sec-WebSocket-Version} or {@code Sec-WebSocket-Key} repeated
     * on a second header line is refused {@code 400}; a {@code Sec-WebSocket-Version} other than
     * {@code 13} is refused {@code 426} with {@code Sec-WebSocket-Version: 13}; a missing version, or a
     * missing {@code Sec-WebSocket-Key} or one that is not the padded base64 of a 16-byte nonce, is
     * refused {@code 400}; a single decimal {@code Content-Length} above 8192 bytes is refused
     * {@code 413} — reached only under the {@code security_defaults.allow_get_with_content_length_body}
     * opt-in, since the framing gate refuses a {@code GET} declaring a body before route selection
     * without it, and refuses a non-decimal or repeated {@code Content-Length} on every method; a request
     * URI that does not parse as a {@link java.net.URI} is refused {@code 400}. On HTTP/1.x every refusal
     * of a request declaring a body above 8192 bytes — the {@code 413} and an earlier {@code 405},
     * {@code 426} or {@code 400} alike — carries the {@code close} connection option, and the connection
     * is closed once the answer has been written, since the unread body behind it would frame the next
     * request. The two header rules, the {@code 413} and the unparseable request URI mirror the remaining
     * refusals of the vertx-core 4.5.34 HTTP/1.1 upgrade path, so a request the gate admits is not
     * refused by the HTTP stack after the upstream was dialed. A refusal releases the general admission
     * permit through the shared guard and is logged at {@code DEBUG} with the route id and the answered
     * status, and no request data. Without
     * the gate an HTTP/2 request or a plain {@code GET} would have dialed the upstream and held a permit
     * until the relay's client upgrade failed.
     * <p>
     * <strong>What a refusal carries.</strong> Every refusal on this path — the gate's, and the two
     * {@code 503}s below — is answered after route selection and authentication, so it carries what any
     * other response after route selection carries: the route's gateway-authored response headers
     * (its {@code security_headers}), then the refusal's own headers, which win over a gateway header of
     * the same name, then the pipeline's {@code Set-Cookie} lines — among them a successor session
     * cookie the session stage wrote while refreshing the session, which the browser would otherwise
     * never receive. Both are snapshotted on the virtual thread and written on the event loop before
     * the status goes out through {@link ResponseEnds#reject}.
     * <p>
     * <strong>Admission accounting.</strong> Because a completed upgrade takes the connection over, the
     * HTTP end handler the edge root registers never fires for an established relay — the permit
     * would otherwise be stranded for the process lifetime. The per-request CAS guard stashed under
     * {@link EdgeAdmission#ADMISSION_GUARD_KEY} is therefore read back here and handed to the relay as a
     * release callback, which the relay invokes on each of its teardown paths. Routing the release
     * through the same guard keeps it idempotent against the end handler and the executor-rejection
     * rollback, so an upstream-dial failure (which does end the response) can never double-release.
     * <p>
     * <strong>Relay sub-budget.</strong> Because that permit is held for the connection's lifetime, an
     * upgrade must additionally acquire the {@linkplain EdgeHardeningOptions#webSocketRelayCap()
     * WebSocket relay sub-budget} before the hand-off — a second permit taken <em>in addition to</em>
     * the general one, so long-lived relays cannot squeeze ordinary HTTP traffic out of the admission
     * pool. An upgrade beyond that cap is refused {@code 503}, releasing the general permit through
     * the shared guard on the way out so a refusal strands nothing.
     * <p>
     * <strong>Session-bound relays.</strong> An upgrade a session was let through with is tracked in
     * the session runtime's relay registry before the upstream is dialed, and the relay is closed at
     * the session's absolute expiry and — where sessions are held server-side — when the session is
     * destroyed or evicted. A registry at its capacity refuses the upgrade {@code 503}, exactly like
     * an exhausted relay sub-budget; no session-bound relay is ever opened untracked. A relay on a
     * route without a session is not tracked.
     * <p>
     * <strong>Client connection context.</strong> This method runs on a virtual thread, whose Vert.x
     * context is whatever the executor bound to it — the client connection's own context only when the
     * executor propagates it. The relay is therefore handed the context the edge root captured on the
     * connection's event loop under {@link #CLIENT_CONTEXT_KEY}, so the upstream dial, the client upgrade
     * and every relay callback run on the client connection's context regardless of the executor.
     *
     * @param ctx     the upgrade request
     * @param request the pipeline request, through stage 5
     * @param route   the selected {@code protocol: websocket} route
     * @param forward the forward policy's result
     */
    public void dispatchWebSocket(RoutingContext ctx, PipelineRequest request, Route route,
            ForwardPolicyStage.Result forward) {
        originValidationStage.validate(request, route.id(), route.effectiveAllowedOrigins());
        EdgeAdmission.Admitted admissionGuard = Objects.requireNonNull(ctx.get(EdgeAdmission.ADMISSION_GUARD_KEY),
                "admission guard missing — handle() must stash it before dispatch");
        // Every refusal below is answered after route selection and authentication, so it carries the
        // route's security headers and the pipeline's Set-Cookie lines — a successor session cookie among
        // them. Snapshotted here, on the virtual thread, before the event-loop hop.
        Map<String, String> refusalHeaders = Map.copyOf(request.gatewayAuthoredResponseHeaders());
        List<String> refusalSetCookies = List.copyOf(request.responseSetCookies());
        // A request that is no valid WebSocket opening handshake is refused here, before it is tracked,
        // takes a relay permit or dials the upstream: nothing it could not use is spent on it.
        if (WebSocketUpgradeGate.judge(ctx.request())
                instanceof WebSocketUpgradeGate.Verdict.Refused(int status, Map<String, String> verdictHeaders,
                boolean retiresConnection)) {
            LOGGER.debug("Request on WebSocket route '%s' is no valid WebSocket upgrade — refusing it with %s",
                    route.id(), status);
            edgeAdmission.releaseAdmission(admissionGuard);
            ctx.vertx().runOnContext(v -> rejectWebSocketUpgrade(ctx, refusalHeaders, verdictHeaders,
                    refusalSetCookies, status, retiresConnection));
            return;
        }
        String remainder = EdgeRequests.remainderAfterMatchKey(route, EdgeRequests.requireCanonicalPath(request));
        String query = EdgeRequests.renderQuery(forward.query());
        ResolvedUpstream upstreamTarget = route.upstream();
        if (upstreamTarget == null) {
            throw new IllegalStateException("WebSocket dispatch requires a resolved upstream");
        }
        String uri = DispatchStage.upstreamRequestUri(upstreamTarget, remainder, query);
        Context clientContext = Objects.requireNonNull(ctx.get(CLIENT_CONTEXT_KEY),
                "client connection context missing — handle() must capture it before dispatch");
        // A relay opened for a request a session was let through with is tracked under that session, so
        // it is closed when the session ends. Tracked here, on the virtual thread and before the
        // upstream is dialed: the tracking looks the session up again, which must not run on an event
        // loop, and a relay the registry cannot take is refused before anything is opened.
        SessionRelayRegistry.Tracked sessionRelay = SessionRelayRegistry.untracked();
        Optional<PipelineRequest.AdmittingSession> admittingSession = request.admittingSession();
        if (admittingSession.isPresent()) {
            Optional<SessionRelayRegistry.Tracked> tracked = bffRuntime.trackSessionRelay(
                    admittingSession.get().sessionId(), admittingSession.get().expiresAt());
            if (tracked.isEmpty()) {
                LOGGER.debug("Session relay registry at its capacity on route '%s' — refusing the upgrade",
                        route.id());
                edgeAdmission.releaseAdmission(admissionGuard);
                ctx.vertx().runOnContext(v -> rejectWebSocketUpgrade(ctx, refusalHeaders, Map.of(),
                        refusalSetCookies, SERVICE_UNAVAILABLE, false));
                return;
            }
            sessionRelay = tracked.get();
            edgeAdmission.trackSessionRelay(ctx, sessionRelay);
        }
        if (!edgeAdmission.tryAcquireWebSocketRelay(ctx)) {
            // The relay sub-budget is exhausted, or the client left and the request was released before
            // the upgrade got here. The general admission permit may still be held and this request will
            // never reach the relay teardown that would return it, so release it here — through the
            // shared guard, so the 503 response's own end handler cannot double-release.
            LOGGER.debug("WebSocket relay budget exhausted on route '%s' — refusing the upgrade",
                    route.id());
            edgeAdmission.releaseAdmission(admissionGuard);
            ctx.vertx().runOnContext(v -> rejectWebSocketUpgrade(ctx, refusalHeaders, Map.of(),
                    refusalSetCookies, SERVICE_UNAVAILABLE, false));
            return;
        }
        ResponseEnds.applyStageSetCookies(ctx.response(), request.responseSetCookies());
        // The relay is given two maps of different use. The forward headers go to the upstream's
        // handshake. The gateway-authored response headers are written only on a handshake the relay
        // answers itself as failed: that answer is the gateway's own, with no origin header to defer
        // to. A successful 101 carries neither map; besides what Vert.x writes for the handshake, it
        // has the Set-Cookie lines applied above and the subprotocol the upstream selected.
        webSocketRelayStage.relay(ctx, clientContext, route, forward.headers(),
                request.gatewayAuthoredResponseHeaders(), uri, () -> edgeAdmission.releaseAdmission(admissionGuard),
                sessionRelay);
    }

    /**
     * Answers a refused request on a {@code protocol: websocket} route, on the event loop — an upgrade
     * the {@link WebSocketUpgradeGate} refused, or a {@code 503} for a full session relay registry or an
     * exhausted relay sub-budget. The route's gateway-authored response headers are written first, then
     * {@code ownHeaders} — the gate verdict's {@code Allow}, {@code Upgrade}, {@code Connection} or
     * {@code Sec-WebSocket-Version}, which win over a gateway header of the same name — then the
     * pipeline's {@code Set-Cookie} lines, then the status through {@link ResponseEnds#reject}. A
     * refusal that retires its connection — any gate refusal of an HTTP/1.x request declaring a body
     * above the gate's bound, which is never read — additionally closes the connection once the answer
     * has been written ({@link ConnectionRetirement#retireConnectionAfterResponse}). The retirement is
     * armed before {@code ownHeaders} are written, so the verdict's own {@code Connection} value — which
     * names {@code close}, and on a retiring {@code 426} {@code Upgrade, close} — is the one sent. A
     * response that has already ended is left as it is.
     *
     * @param ctx               the refused request
     * @param gatewayHeaders    the route's gateway-authored response headers, snapshotted before the hop
     * @param ownHeaders        the headers the refusal itself carries; empty when there are none
     * @param setCookies        the pipeline's {@code Set-Cookie} values, snapshotted before the hop
     * @param status            the status to answer with
     * @param retiresConnection whether the connection is closed once the answer has been written
     */
    private static void rejectWebSocketUpgrade(RoutingContext ctx, Map<String, String> gatewayHeaders,
            Map<String, String> ownHeaders, List<String> setCookies, int status, boolean retiresConnection) {
        HttpServerResponse response = ctx.response();
        if (response.ended()) {
            return;
        }
        gatewayHeaders.forEach(response::putHeader);
        if (retiresConnection) {
            ConnectionRetirement.retireConnectionAfterResponse(ctx);
        }
        // After the retirement's Connection: close, so a retiring 426 keeps its Upgrade option beside it.
        ownHeaders.forEach(response::putHeader);
        ResponseEnds.applyStageSetCookies(response, setCookies);
        ResponseEnds.reject(ctx, status);
    }

    /**
     * Dispatches a {@code protocol: grpc} route: streams the request opaquely to the forced-h2
     * upstream via {@link GrpcDispatchStage}, then relays the upstream response — including its
     * {@code grpc-status} / {@code grpc-message} trailers — with {@link ResponseStage#relayWithTrailers}.
     * A dispatch failure (including an h2-negotiation failure) surfaces as a {@link GatewayException}
     * that {@link ErrorResponseWriter} renders as a trailers-only gRPC status rather than problem+json.
     * <p>
     * <strong>What bounds the call.</strong> The dispatch arms no request-body idle timeout, so a
     * client-streaming or bidirectional call may pause between its messages. Until the upstream sends its
     * response headers the request side of the call is bounded twice by the dispatch (see
     * {@link GrpcDispatchStage}) — by the message bound, the wait for each complete request message
     * ({@link GrpcDispatchStage#GRPC_MESSAGE_TIMEOUT_MILLIS}), and by the pre-response deadline, the
     * request-body deadline counted from the hand-over of the body
     * ({@link GrpcDispatchStage#GRPC_PRE_RESPONSE_DEADLINE_MILLIS}) — and the call as a whole by the guard's
     * timeout: that timeout bounds each attempt, and a gRPC call is a {@code POST}, which is never retried,
     * so its one attempt is the whole call. From then on the call's {@linkplain ResponseStage.GrpcStreamIdleBound stream-idle bound}
     * bounds it: every request frame the dispatch reads and every upstream frame the relay writes restarts it,
     * and a call that carried no frame in either direction for its fixed five minutes is ended by the
     * relay — the upstream request is reset, and the client response ends through the one end rule with
     * {@code grpc-status: 4} ({@code DEADLINE_EXCEEDED}) in its trailers. Such an end is logged as
     * {@code ApiSheriff-25}, latched per route. A client that leaves before the upstream answers does not
     * wait for any of these: the dispatch releases the upstream request at once and ends as the client's
     * own abort, exactly as an HTTP dispatch does (see {@link DispatchStage}).
     *
     * @param ctx     the request
     * @param request the pipeline request, through stage 5
     * @param route   the selected {@code protocol: grpc} route
     * @param forward the forward policy's result
     */
    public void dispatchGrpc(RoutingContext ctx, PipelineRequest request, Route route,
            ForwardPolicyStage.Result forward) {
        dispatchGrpc(ctx, request, route, forward, ResponseStage.GrpcStreamIdleBound.on(ctx.vertx()));
    }

    /**
     * Dispatches a {@code protocol: grpc} route under the given stream-idle bound — the body of the
     * public {@link #dispatchGrpc(RoutingContext, PipelineRequest, Route, ForwardPolicyStage.Result)},
     * which passes the fixed five-minute {@link ResponseStage.GrpcStreamIdleBound#on bound}.
     * Package-private so a test can run the real dispatch under a bound built with a shorter timeout;
     * the class is {@code final}, so no other seam reaches it.
     *
     * @param ctx       the request
     * @param request   the pipeline request, through stage 5
     * @param route     the selected {@code protocol: grpc} route
     * @param forward   the forward policy's result
     * @param idleBound the call's stream-idle bound
     */
    void dispatchGrpc(RoutingContext ctx, PipelineRequest request, Route route,
            ForwardPolicyStage.Result forward, ResponseStage.GrpcStreamIdleBound idleBound) {
        String remainder = EdgeRequests.remainderAfterMatchKey(route, EdgeRequests.requireCanonicalPath(request));
        String query = EdgeRequests.renderQuery(forward.query());
        ResolvedUpstream upstreamTarget = route.upstream();
        if (upstreamTarget == null) {
            throw new IllegalStateException("gRPC dispatch requires a resolved upstream");
        }
        String uri = DispatchStage.upstreamRequestUri(upstreamTarget, remainder, query);
        SecurityConfiguration routeSecurity = route.securityConfiguration();
        long cap = routeSecurity == null ? defaultMaxBodySize : routeSecurity.maxBodySize();

        GrpcDispatchStage grpcDispatchStage = new GrpcDispatchStage(upstreamClients, cap, upstreamFailureMapper);
        relayGrpcCall(ctx, request, route, idleBound,
                body -> grpcDispatchStage.dispatch(route, request.method(), uri, forward.headers(), body,
                        request.declaredContentLength()));
    }

    /**
     * Runs one gRPC call under its stream-idle bound — the wiring of {@link #dispatchGrpc} once the
     * upstream URI and the body cap are resolved. The dispatch is handed the request body the bound
     * {@linkplain ResponseStage.GrpcStreamIdleBound#watch watches}, the bound is passed to
     * {@link ResponseStage#relayWithTrailers}, and its expiry is logged as {@code ApiSheriff-25}.
     * <p>
     * <strong>The watched body is the armed body itself.</strong> The bound watches the armed
     * {@link DispatchStage.InboundBody} in place and hands it back, so the dispatch still reads a client's
     * departure from it: a client that resets its call or closes its connection before the upstream
     * answers — also once it has ended its request stream, when only the response still reports it —
     * releases the upstream request at once and ends the dispatch as the client's own abort, instead of
     * holding it until the guard's timeout. That abort is a gateway rejection, so the upstream's
     * {@code UpstreamCircuitBreaker} judges it neutral: neither counted as an upstream failure nor
     * recorded as a success, and a half-open trial that ends in it gives its permit back.
     */
    private void relayGrpcCall(RoutingContext ctx, PipelineRequest request, Route route,
            ResponseStage.GrpcStreamIdleBound idleBound, Function<ReadStream<Buffer>, HttpClientResponse> dispatch) {
        // Every request frame the dispatch reads, and every upstream frame the relay writes, keeps the
        // call's stream-idle bound from expiring.
        long upstreamStartNanos = System.nanoTime();
        HttpClientResponse upstream = dispatchMarkingUnreadBody(ctx,
                () -> dispatch.apply(idleBound.watch(inboundBody(ctx))));
        sheriffMetrics.recordUpstreamDuration(route.id(), Duration.ofNanos(System.nanoTime() - upstreamStartNanos));
        gatewayEventCounter.increment(EventType.REQUEST_FORWARDED);
        idleBound.expiry().onSuccess(expired -> logGrpcStreamIdleTimeout(route.id()));
        // The trailer relay mutates the event-loop-bound response; hop back onto the event loop, exactly
        // like the HTTP relay path.
        List<String> stageSetCookies = request.responseSetCookies();
        Map<String, String> setHeaders = Map.copyOf(request.responseHeaders());
        Map<String, String> defaultHeaders = Map.copyOf(request.responseDefaultHeaders());
        relayOnEventLoop(ctx, stageSetCookies, upstream, end -> responseStage.relayWithTrailers(upstream,
                ctx.response(), route.notModifiedEnabled(), route.effectiveCookies(), route.keepIdentityHeaders(),
                setHeaders, defaultHeaders, end, idleBound));
    }

    /**
     * Records one gRPC call its stream-idle bound ended (see {@link ResponseStage.GrpcStreamIdleBound}).
     * <p>
     * <strong>Latched per route, to bound the log volume</strong>, like the request-body idle timeout's
     * record: the first occurrence on a route is recorded at {@code INFO}; every repeat on that route is a
     * {@code DEBUG} diagnostic. The latch is keyed by the route id, so it holds at most one entry per
     * configured route. The record carries the route id and the fixed timeout in seconds only.
     */
    private void logGrpcStreamIdleTimeout(String route) {
        long timeoutSeconds = TimeUnit.MILLISECONDS.toSeconds(
                ResponseStage.GrpcStreamIdleBound.STREAM_IDLE_TIMEOUT_MILLIS);
        if (grpcStreamIdleReported.add(route)) {
            LOGGER.info(ApiSheriffLogMessages.INFO.GRPC_STREAM_IDLE_TIMEOUT, route, timeoutSeconds);
            return;
        }
        LOGGER.debug("gRPC call on route '%s' carried no frame for %s seconds again — already reported once for "
                + "this route, stays at DEBUG for the rest of the process", route, timeoutSeconds);
    }

    /**
     * Writes a redirect route's terminal answer on the event loop: the configured status, the
     * accumulated stage headers and {@code Set-Cookie} lines, the gateway-owned
     * {@code Cache-Control: no-store} when the answer is {@linkplain RedirectStage.Answer#noStore()
     * uncacheable} and the gateway-owned {@code Vary} when the answer names
     * {@linkplain RedirectStage.Answer#vary() varying request headers}, then the {@code Location} —
     * written last so no stage header can displace it — and an empty body.
     * <p>
     * All three gateway-owned headers are written <em>after</em> the stage headers, so none can be
     * displaced by an accumulated value of the same name. Neither {@code Cache-Control} nor
     * {@code Vary} is a gateway-owned security header, so neither carries a {@code header_modes}
     * entry and the set/default precedence does not apply to them — and a redirect answer has no
     * origin response to defer to in any case.
     * <p>
     * {@code Vary} is the one exception to "written after, so it wins": writing it last would
     * otherwise DISCARD the stage value rather than override a competing one, and the stage value is
     * load-bearing — the CORS reflection announces {@code Origin} there. It is therefore merged with
     * the answer's names through {@link SecurityHeadersStage#mergedVary}, the same rule the stage
     * itself uses.
     *
     * @param ctx     the request
     * @param request the pipeline request, through stage 4
     * @param answer  the redirect stage's answer
     */
    public void writeRedirect(RoutingContext ctx, PipelineRequest request, RedirectStage.Answer answer) {
        Map<String, String> stageHeaders = request.gatewayAuthoredResponseHeaders();
        List<String> stageSetCookies = request.responseSetCookies();
        ctx.vertx().runOnContext(v -> {
            HttpServerResponse response = ctx.response();
            if (response.ended()) {
                return;
            }
            response.setStatusCode(answer.status());
            stageHeaders.forEach(response::putHeader);
            ResponseEnds.applyStageSetCookies(response, stageSetCookies);
            if (answer.noStore()) {
                response.putHeader(CACHE_CONTROL_HEADER, NO_STORE);
            }
            if (!answer.vary().isEmpty()) {
                // MERGE, not replace. The stage headers written above can already carry a Vary — the
                // CORS reflection announces Origin there — and overwriting it would drop that name
                // while adding these, trading one cache-variant bug for another.
                response.putHeader(VARY_HEADER,
                        SecurityHeadersStage.mergedVary(stageHeaders.get(VARY_HEADER), answer.vary()));
            }
            response.putHeader(LOCATION_HEADER, answer.location());
            ResponseEnds.endResponse(ctx, response::end);
        });
    }

    /**
     * Writes the pipeline's short-circuit answer on the event loop — a CORS preflight, or a stage that
     * answered the request itself (the BFF navigation redirect) — with the accumulated stage headers
     * and {@code Set-Cookie} lines.
     *
     * @param ctx     the request
     * @param request the pipeline request carrying the short-circuit status
     */
    public void writeShortCircuit(RoutingContext ctx, PipelineRequest request) {
        int status = request.shortCircuitStatus().orElse(NO_CONTENT);
        Map<String, String> responseHeaders = request.gatewayAuthoredResponseHeaders();
        List<String> setCookies = request.responseSetCookies();
        ctx.vertx().runOnContext(v -> {
            HttpServerResponse response = ctx.response();
            if (response.ended()) {
                return;
            }
            response.setStatusCode(status);
            responseHeaders.forEach(response::putHeader);
            ResponseEnds.applyStageSetCookies(response, setCookies);
            ResponseEnds.endResponse(ctx, response::end);
        });
    }

    /**
     * Starts a streamed response relay on the request's event loop — the relay mutates the
     * event-loop-bound {@link HttpServerResponse} — after applying the pipeline's {@code Set-Cookie}
     * values, and routes <em>every</em> relay failure to {@link #failRelay}: one the relay reports on
     * its future, and one thrown while the relay is being started (an upstream response that can no
     * longer be piped throws from {@code pipe} synchronously). A thrown failure must not escape this
     * runOnContext task: it would reach only Vert.x's uncaught-exception handler, the client response
     * would never end, and the client would wait for its own timeout.
     * <p>
     * <strong>A relay that fails releases the upstream response.</strong> The dispatched upstream
     * response is still paused when the relay is started, and only the relay would consume it. When
     * starting the relay throws, the upstream exchange is therefore reset before the client is answered.
     * A failure the relay reports on its future — above all a client that left mid-body, an HTTP/1.x
     * client closing its connection or an HTTP/2 client resetting its stream — resets the upstream
     * exchange too, before {@code failRelay} answers: a Vert.x pipe whose destination fails resumes its
     * source with no handler on it, so without the reset the upstream body would be read and discarded to
     * its end, and an upstream whose body never ends would hold its pooled connection for good. Either
     * way, on HTTP/1.x the upstream connection is closed instead of being held, and on HTTP/2 the one
     * stream is reset. For an exchange that already ended, or was already reset — a late body refusal
     * resets the upstream request before the relay fails, a gRPC call's stream-idle expiry resets it and
     * then completes the relay rather than failing it — the reset is a no-op.
     * <p>
     * <strong>A client that leaves fails the relay even while the upstream is quiet.</strong> A relay
     * notices a client that left mid-body only when its next write fails, and an upstream that sent its
     * head and then went quiet gives it nothing to write: the relay would wait on the upstream for as long
     * as the upstream stays quiet, holding its pooled connection all along. The client response closing
     * before it ended — an HTTP/1.x client closing its connection, an HTTP/2 client resetting its stream —
     * is therefore observed on its own, through the request's end handlers, and fails the relay outcome at
     * once; so does a response already closed when the relay starts. The relay outcome settles exactly
     * once, from whichever comes first — the relay's own result or the client leaving — so a client that
     * leaves still reaches the one reset site above and {@code failRelay} once: the relay failure that the
     * reset causes afterwards arrives on an outcome already settled and is ignored. A client that leaves
     * after the relay finished changes nothing.
     * <p>
     * <strong>A relay ends its response through the one end rule.</strong> The relay is handed a
     * {@link ResponseEnd} that routes the end of the client response through
     * {@link ResponseEnds#endResponse}: once the upstream response has been streamed, an HTTP/2 stream
     * whose request body is still open — an upstream that answered before reading the whole body —
     * stops receiving that body, the upstream request still receiving it is reset, and the end and a
     * {@code NO_ERROR} reset follow once the body stops arriving or the time cap passes. The relay's
     * future completes after that.
     * <p>
     * <strong>Once the relay has handed its end over, that end is the only one.</strong> The answer has
     * then been relayed whole, and only its end is still to come — on HTTP/2, possibly after that wait. A
     * client that leaves in the meantime, and an end that fails because the client has left, still fail
     * the relay outcome and reach the one reset site, where the reset of an exchange already read to its
     * end is a no-op, but they are not answered by {@code failRelay}: there is no truncated answer to
     * complete, and its end would be a second one.
     * <p>
     * <strong>Nothing is left open by not answering them.</strong> After the hand-over the outcome fails in
     * two ways only, and neither leaves a client waiting on this response. <em>The end itself failed.</em>
     * Vert.x marks a response ended before it writes its last frame, so behind a failed end there is no
     * response left that could still be ended — a second end is refused — and the end fails only on a
     * stream already reset or a connection already closed, or on a write error, which the transport
     * answers itself by resetting the stream (HTTP/2) or closing the connection (an HTTP/1.x I/O failure).
     * A deferred end that finds the response ended by another writer fails as well, and that response is
     * ended. <em>The response reported an exception or a close before it ended.</em> It does so for a
     * stream its client reset, for a stream or connection error — which the transport answers with a reset
     * or a close of its own — and for a closed connection.
     *
     * @param ctx             the request whose response the relay writes
     * @param stageSetCookies the pipeline's accumulated {@code Set-Cookie} values
     * @param upstream        the dispatched upstream response the relay streams
     * @param relay           starts the relay with the {@link ResponseEnd} it must end the response
     *                        through, and returns the future completing when it has finished
     */
    public static void relayOnEventLoop(RoutingContext ctx, List<String> stageSetCookies, HttpClientResponse upstream,
            Function<ResponseEnd, Future<Void>> relay) {
        ctx.vertx().runOnContext(v -> {
            Promise<Void> outcome = Promise.promise();
            // Set once the relay hands the end of the response to the one end rule: from then on the
            // answer is whole and that end is its only one.
            AtomicBoolean endHandedOver = new AtomicBoolean();
            // A quiet upstream gives the relay no write that could fail, so the client leaving is
            // observed on its own: a response that closes before it ended fails the outcome at once.
            ctx.addEndHandler(ended -> {
                // Under Vert.x 5 an HTTP/2 stream closed by its normal response end may report the
                // close handler before the end handler, as a failed end of a response that has already
                // been ended. The answer is whole then — the relay outcome settles from the relay's
                // own future — and failing it here would reset an upstream exchange that completed and
                // close its pooled connection under the next request.
                if (ended.failed() && !ctx.response().ended()) {
                    outcome.tryFail(ended.cause());
                }
            });
            HttpServerResponse response = ctx.response();
            if (response.closed() && !response.ended()) {
                outcome.tryFail(new IllegalStateException("the client response closed before the relay started"));
            }
            startRelay(ctx, stageSetCookies, relay, endHandedOver).onComplete(relayed -> {
                if (relayed.succeeded()) {
                    outcome.tryComplete();
                } else {
                    outcome.tryFail(relayed.cause());
                }
            });
            outcome.future().onFailure(failure -> {
                // The one reset site for a relay that failed to start, failed after the hand-over, or
                // lost its client: nothing reads the upstream body any more, so release the exchange
                // instead of letting it drain or idle. A response that has already ended completed its
                // exchange — the upstream body was read whole before the end, or the early-answer end
                // rule already reset the request — and resetting it would close a pooled connection the
                // next request may hold.
                if (!ctx.response().ended()) {
                    DispatchStage.resetUpstreamRequest(upstream.request());
                }
                if (endHandedOver.get()) {
                    // The relay had already handed its end to the one end rule — on HTTP/2 still waiting
                    // for request data to stop — so the client left an answer that was relayed whole.
                    // That end stays the only one: answering this as a failed relay would end the
                    // response a second time. No client is left waiting behind it: a failed end leaves a
                    // response Vert.x already counts as ended, on a stream or connection that is gone.
                    LOGGER.debug("Client left while the end of its relayed response waited: %s", failure.getMessage());
                    return;
                }
                if (failure instanceof ResponseStage.ClientReadStalled) {
                    // The client takes no byte: an end would wait behind what it does not read, and the
                    // request's admission permit with it. The response is given up instead.
                    LOGGER.debug("Response relay gave its client up: %s", failure.getMessage());
                    ResponseEnds.abortResponse(ctx.request());
                    return;
                }
                failRelay(ctx, failure, upstream.statusCode());
            });
        });
    }

    /**
     * Serves an asset route's terminal action: resolves the confined asset through the route's
     * {@link AssetSource} (behind the shared {@code PathConfinement} and gateway-owned
     * {@code AssetResponseEnvelope}) and writes the buffered, governed response back to the
     * client. GET/HEAD-only enforcement and header governance live in the source and envelope;
     * this method only routes and writes.
     */
    private void serveAsset(RoutingContext ctx, PipelineRequest request, Route route, String remainder) {
        AssetSource source = route.assetSource();
        if (source == null) {
            throw new IllegalStateException("asset dispatch requires an asset source");
        }
        AssetSource.Served served = DispatchStage.serveAsset(source, request.method(), remainder);
        writeBufferedAsset(ctx, request, served, source instanceof DirectoryAssetSource);
    }

    /**
     * Writes a buffered asset response. A {@code source: directory} miss ({@code 404}) is the one asset
     * outcome that negotiates an HTML error page ({@link ErrorPageClassifier.Exit#DIRECTORY_ASSET_NOT_FOUND});
     * every other outcome — and every answer of a {@code source: upstream} route, the origin's governed
     * answer or the source's own refusal ({@link ErrorPageClassifier.Exit#UPSTREAM_ASSET}) — is written
     * in its governed shape.
     */
    private void writeBufferedAsset(RoutingContext ctx, PipelineRequest request, AssetSource.Served served,
            boolean directorySource) {
        if (directorySource && served.status() == NOT_FOUND && errorResponseWriter.answeredWithErrorPage(ctx, request,
                ErrorPageClassifier.classify(ErrorPageClassifier.Exit.DIRECTORY_ASSET_NOT_FOUND), served.status(),
                List.of())) {
            return;
        }
        Map<String, String> stageHeaders = request.gatewayAuthoredResponseHeaders();
        List<String> stageSetCookies = request.responseSetCookies();
        Route route = request.selectedRoute();
        ctx.vertx().runOnContext(v -> {
            HttpServerResponse response = ctx.response();
            if (response.ended()) {
                return;
            }
            response.setStatusCode(served.status());
            ResponseEnds.applyStageSetCookies(response, stageSetCookies);
            // An asset answer that is an error is never storable, whoever made it: the source's
            // refusal (404, 405, 413, 502, 504) and a status a secondary origin sent alike. The
            // fields a cache would obey in place of Cache-Control go with it.
            boolean unstorable = served.status() >= LOWEST_ERROR_STATUS;
            assetResponseHeaders(stageHeaders, served.headers()).forEach((name, value) -> {
                if (!unstorable || !StorageDirectiveHeaders.defeatsNoStore(name)) {
                    response.putHeader(name, value);
                }
            });
            if (unstorable) {
                response.putHeader(CACHE_CONTROL_HEADER, NO_STORE);
            }
            String sourceAllow = response.headers().get(AssetResponseEnvelope.ALLOW);
            if (served.status() == METHOD_NOT_ALLOWED && route != null && sourceAllow != null) {
                // Whoever refused the verb, the asset source or its origin, named the verbs it takes;
                // the route's verb gate may refuse one of them, and none is added to what was named.
                response.putHeader(AssetResponseEnvelope.ALLOW,
                        AssetResponseEnvelope.allowValueWithin(sourceAllow, route.effectiveAllowedMethods()));
            }
            ResponseEnds.endResponse(ctx, () -> response.end(Buffer.buffer(served.body())));
        });
    }

    /**
     * The header set of a buffered asset response: what the asset source proposed and the envelope
     * governed, with the gateway's own response headers laid over it.
     * <p>
     * <strong>A gateway-authored header beats the source's header of the same name.</strong> The
     * stage headers — the configured {@code security_headers} in {@code set} and in {@code default}
     * mode alike, the CORS answer, a {@code Cache-Control: no-store} a stage forced — are the
     * gateway's statement about its own origin, and an asset response is gateway-authored: a
     * {@code source: upstream} origin that sends its own {@code Strict-Transport-Security},
     * {@code Content-Security-Policy} or {@code X-Frame-Options} never replaces the configured value.
     * Names are compared case-insensitively, as header names are.
     * <p>
     * Three exceptions, each the envelope's own decision rather than the source's:
     * <ul>
     *   <li>{@code Content-Type} and {@code X-Content-Type-Options} are always the envelope's — the
     *       type of the served file and {@code nosniff}.</li>
     *   <li>A {@code Cache-Control: no-store} of the envelope — the authenticated asset — stays,
     *       whatever {@code Cache-Control} a stage wrote.</li>
     *   <li>{@code Vary} is merged, never replaced ({@link SecurityHeadersStage#mergedVary}): the
     *       source's field names and the gateway's both describe what the answer varies on, and
     *       dropping either would let a shared cache serve the wrong variant.</li>
     * </ul>
     *
     * @param stageHeaders the gateway-authored response headers of the request
     * @param governed     the asset source's governed headers ({@link AssetSource.Served#headers()})
     * @return the headers to write, keyed case-insensitively
     */
    static Map<String, String> assetResponseHeaders(Map<String, String> stageHeaders, Map<String, String> governed) {
        Map<String, String> merged = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        merged.putAll(governed);
        stageHeaders.forEach((name, value) -> {
            if (VARY_HEADER.equalsIgnoreCase(name)) {
                merged.put(name, SecurityHeadersStage.mergedVary(merged.get(name),
                        Arrays.stream(value.split(",")).map(String::trim).filter(field -> !field.isEmpty()).toList()));
            } else if (!isEnvelopeDecided(name, merged.get(name))) {
                merged.put(name, value);
            }
        });
        return merged;
    }

    /**
     * @param name     a gateway-authored header name
     * @param governed the value the asset envelope carries under that name, or {@code null}
     * @return whether the envelope's value stands against the gateway-authored one: its
     *         {@code Content-Type}, its {@code X-Content-Type-Options}, and its
     *         {@code Cache-Control: no-store}
     */
    private static boolean isEnvelopeDecided(String name, @Nullable String governed) {
        if (governed == null) {
            return false;
        }
        return AssetResponseEnvelope.CONTENT_TYPE.equalsIgnoreCase(name)
                || AssetResponseEnvelope.CONTENT_TYPE_OPTIONS.equalsIgnoreCase(name)
                || AssetResponseEnvelope.CACHE_CONTROL.equalsIgnoreCase(name)
                && AssetResponseEnvelope.NO_STORE.equalsIgnoreCase(governed.trim());
    }

    /**
     * Runs an upstream dispatch and, when it ends with a body the dispatch could not finish reading,
     * marks the request exactly as a framing-gate rejection is marked
     * ({@link ConnectionRetirement#markFramingRejection}) before the failure propagates. Two triggers
     * leave such a body behind:
     * <ul>
     *   <li>the dispatch refused the body on its framing — a body byte on a bodyless method, or a body
     *       disagreeing with its declared length, both a {@link EventType#SECURITY_FILTER_VIOLATION}
     *       answered {@code 400};</li>
     *   <li>the body made no progress for the request-body idle timeout, was still arriving at the
     *       request-body deadline, or was read again only after that deadline had passed — an upstream that
     *       resumed reading it late, or an attempt that obtained its pooled connection only after the
     *       deadline — {@link EventType#REQUEST_BODY_TIMEOUT}, answered {@code 408}.</li>
     * </ul>
     * The upstream-signalled step-up leg marks the request the same way when it answers a challenge to a
     * request whose body is still arriving (see {@link #answerInstead}).
     * In every case the bytes behind the answer were not read, so they cannot frame a following request:
     * on HTTP/1.x the connection is retired — recorded at once, the answer carries
     * {@code Connection: close} and the connection is closed once it has been written. On HTTP/2 the
     * answer ends that one stream through the one end rule ({@link ResponseEnds#endResponse}), its open
     * body is reset with {@code NO_ERROR}, and the connection stays open.
     */
    private HttpClientResponse dispatchMarkingUnreadBody(RoutingContext ctx, Supplier<HttpClientResponse> dispatch) {
        try {
            return dispatch.get();
        } catch (GatewayException rejected) {
            EventType eventType = rejected.getEventType();
            if (eventType == EventType.SECURITY_FILTER_VIOLATION || eventType == EventType.REQUEST_BODY_TIMEOUT) {
                connectionRetirement.markFramingRejection(ctx);
            }
            throw rejected;
        }
    }

    /**
     * Runs one proxied upstream dispatch through {@link #dispatchMarkingUnreadBody}, recording its upstream
     * duration and counting the request as forwarded — once per dispatch, so a replayed request counts
     * twice.
     */
    private HttpClientResponse dispatchUpstream(RoutingContext ctx, Route route, Supplier<HttpClientResponse> dispatch) {
        long upstreamStartNanos = System.nanoTime();
        HttpClientResponse upstream = dispatchMarkingUnreadBody(ctx, dispatch);
        sheriffMetrics.recordUpstreamDuration(route.id(), Duration.ofNanos(System.nanoTime() - upstreamStartNanos));
        gatewayEventCounter.increment(EventType.REQUEST_FORWARDED);
        return upstream;
    }

    /**
     * Releases an upstream response the step-up leg replays or answers instead, without reading a byte of
     * it: its exchange is reset on the event loop, like every other release of an upstream response.
     */
    private static void discardUnread(RoutingContext ctx, HttpClientResponse upstream) {
        ctx.vertx().runOnContext(v -> DispatchStage.resetUpstreamRequest(upstream.request()));
    }

    /**
     * The forwarded headers of a replay: {@code headers} with the value of its {@code Authorization} field
     * — matched case-insensitively, kept under its name and in its place — replaced by
     * {@code Bearer accessToken}, and every other field unchanged. The field is appended when absent.
     *
     * @param headers     the forwarded headers of the first dispatch
     * @param accessToken the refreshed access token
     * @return a new map; {@code headers} is not modified
     */
    static Map<String, String> withBearer(Map<String, String> headers, String accessToken) {
        Map<String, String> replayed = new LinkedHashMap<>();
        boolean replaced = false;
        for (Map.Entry<String, String> header : headers.entrySet()) {
            if (AUTHORIZATION_HEADER.equalsIgnoreCase(header.getKey())) {
                replayed.put(header.getKey(), BEARER_PREFIX + accessToken);
                replaced = true;
            } else {
                replayed.put(header.getKey(), header.getValue());
            }
        }
        if (!replaced) {
            replayed.put(AUTHORIZATION_HEADER, BEARER_PREFIX + accessToken);
        }
        return replayed;
    }

    /**
     * The request body of a replay: the {@linkplain DispatchStage.InboundBody#replayBody() replay view} of
     * the body the edge root armed under {@link ResponseEnds#INBOUND_BODY_KEY}, which delivers no byte and
     * carries the client's departure on to the replay's attempt, or an ended body carrying nothing where
     * none was armed. A replay is made only for a request dispatched without a body, and the client's
     * request has been read to its end by the first dispatch, so it cannot be subscribed to again.
     */
    private static ReadStream<Buffer> replayBody(RoutingContext ctx) {
        DispatchStage.InboundBody armed = ctx.get(ResponseEnds.INBOUND_BODY_KEY);
        return armed != null ? armed.replayBody() : DispatchStage.InboundBody.ended();
    }

    /**
     * The late-violation callback of a proxied request (see {@link DispatchStage.BodyFraming}): a
     * refusal of the request body that came only after the dispatch handed the upstream response over
     * for relay. It runs before the dispatch resets the upstream request, and every refusal is metered
     * and logged like the same rejection answered before the hand-over
     * ({@link RejectionReporter#reportRejection}).
     * <p>
     * <strong>A body byte on a bodyless method</strong> ({@link EventType#SECURITY_FILTER_VIOLATION}):
     * the dispatch can no longer answer it with a {@code 400}, and ending the response would present a
     * truncated answer as complete, so the client response is <strong>reset</strong> instead — on HTTP/2
     * the one stream, with {@code CANCEL}. Under the {@code @VirtualThreads} executor the context is
     * preserved, so the callback runs on the loop of the client connection and the response is reset
     * before the aborted relay could end it; the event stashed under
     * {@link #LATE_BODY_REFUSAL_KEY} keeps {@link #failRelay} from ending it afterwards.
     * <p>
     * <strong>A body still arriving at the request-body deadline, or read again after it passed</strong>
     * ({@link EventType#REQUEST_BODY_TIMEOUT}): the status the upstream sent stands. The reset of the
     * upstream request that follows this callback fails the relay, and what {@link #failRelay} does then
     * depends on the head. A client response whose head is already written cannot be completed and is
     * aborted ({@link ResponseEnds#abortTruncatedResponse}) — an HTTP/1.x connection is closed, an HTTP/2
     * stream is reset with {@code CANCEL} — and never ended as a whole answer. A client response whose
     * head has not been written yet — the upstream sent its head but no body byte had been relayed, or
     * the relay had not started — is ended with the upstream's status and no body through
     * {@link ResponseEnds#endResponse}, on HTTP/2 followed by a {@code NO_ERROR} reset, never answered
     * {@code 502}: the event
     * stashed under {@link #LATE_BODY_REFUSAL_KEY}, recorded here before the reset, tells
     * {@code failRelay} so. The body behind it was not read, so an HTTP/1.x connection is recorded as
     * retired here, before that reset, in the synchronized retired set only
     * ({@link ConnectionRetirement#recordRetirement}). Under the {@code @VirtualThreads} executor the
     * context is preserved, so this callback runs on the loop of the client connection, the loop that owns
     * the request's context data; the retirement still writes only to the synchronized set and leaves that
     * data to the relay's end. The end that follows
     * recognises the late timeout from the event stashed under {@link #LATE_BODY_REFUSAL_KEY} and closes
     * the connection (see {@link #failRelay}); a response that has already ended has its HTTP/1.x
     * connection closed instead, decided on the client connection's own context, the one the response is
     * ended on (see {@link #closeIfEndedOn}).
     */
    private Consumer<GatewayException> lateBodyRefusal(RoutingContext ctx) {
        AtomicReference<@Nullable EventType> lateRefusal = new AtomicReference<>();
        ctx.put(LATE_BODY_REFUSAL_KEY, lateRefusal);
        Context clientContext = Objects.requireNonNull(ctx.get(CLIENT_CONTEXT_KEY),
                "client connection context missing — handle() must capture it before dispatch");
        return refusal -> {
            rejectionReporter.reportRejection(ctx, refusal);
            lateRefusal.set(refusal.getEventType());
            if (refusal.getEventType() == EventType.REQUEST_BODY_TIMEOUT) {
                retireAfterLateBodyTimeout(ctx, clientContext);
                return;
            }
            HttpServerResponse response = ctx.response();
            if (!response.ended()) {
                response.reset(HTTP2_CANCEL);
            }
        };
    }

    /**
     * Records the HTTP/1.x connection of a request whose body outlived the request-body deadline after
     * the hand-over as retired, so nothing further is processed on it and the relay's end closes it (see
     * {@link #failRelay}); when the response has already ended there is no end to come, and the connection
     * is closed instead (see {@link #closeIfEndedOn}). A no-op on HTTP/2, where the one end rule ends just
     * the stream.
     * <p>
     * The retirement is recorded at once, on the thread the callback runs on, so it is in place before the
     * upstream request is reset and the relay fails. Under the {@code @VirtualThreads} executor the context
     * is preserved, so this runs on the loop of the client connection, which owns the request's context
     * data; it nevertheless writes only to the synchronized retired set and never to that context data, a
     * plain map, and the relay's end learns of the late timeout from the event stashed under
     * {@link #LATE_BODY_REFUSAL_KEY}.
     */
    private void retireAfterLateBodyTimeout(RoutingContext ctx, Context clientContext) {
        connectionRetirement.recordRetirement(ctx);
        if (ResponseEnds.isHttp1(ctx.request().version())) {
            closeIfEndedOn(clientContext, ctx.request());
        }
    }

    /**
     * Closes the HTTP/1.x connection of {@code request} when its response has already ended, deciding on
     * {@code clientContext}, the context the response is ended on. Under the {@code @VirtualThreads}
     * executor the context is preserved, so the late callback already runs on the loop of the client
     * connection; the decision is still scheduled onto {@code clientContext} so that it is read where the
     * response is ended: a response the relay ends normally just before this decision is seen as ended
     * and its connection is closed. A response not yet ended is left to the relay's end, which closes the
     * marked connection.
     */
    static void closeIfEndedOn(Context clientContext, HttpServerRequest request) {
        clientContext.runOnContext(v -> {
            if (request.response().ended()) {
                request.connection().close();
            }
        });
    }

    /** @return the event of this request's late body refusal, or {@code null} when none was made */
    private static @Nullable EventType lateBodyRefusalOf(RoutingContext ctx) {
        AtomicReference<@Nullable EventType> lateRefusal = ctx.get(LATE_BODY_REFUSAL_KEY);
        return lateRefusal == null ? null : lateRefusal.get();
    }

    /**
     * The request body to stream upstream: the decorator the edge root armed under
     * {@link ResponseEnds#INBOUND_BODY_KEY}, which remembers an inbound failure, or the bare request
     * where none was armed.
     */
    private static ReadStream<Buffer> inboundBody(RoutingContext ctx) {
        DispatchStage.InboundBody armed = ctx.get(ResponseEnds.INBOUND_BODY_KEY);
        return armed != null ? armed : ctx.request();
    }

    /**
     * Starts the relay on the event loop, turning a failure thrown while starting it into a failed
     * future, which {@link #relayOnEventLoop} answers — releasing the paused upstream response first —
     * exactly like a failure the relay reports on its future. The {@link ResponseEnd} the relay is handed
     * sets {@code endHandedOver} before it passes the end to the one end rule. An end that fails before the
     * response was ended — the end rule or the ending itself throwing before anything was written, at once or,
     * for an HTTP/2 end deferred until the request body stops, later — is no end at all: the flag is cleared
     * again and the failure reaches the relay as the end's failed future, so the relay's failure reaches
     * {@link #failRelay} and the client response is still ended.
     */
    private static Future<Void> startRelay(RoutingContext ctx, List<String> stageSetCookies,
            Function<ResponseEnd, Future<Void>> relay, AtomicBoolean endHandedOver) {
        // Deliberately the broad RuntimeException: whatever starting the relay throws, the client
        // must be answered, so no narrower catch is correct. The failure is not swallowed — it is
        // handed to failRelay exactly like a failure the relay reports on its future.
        // cui-rewrite:disable InvalidExceptionUsageRecipe
        try {
            ResponseEnds.applyStageSetCookies(ctx.response(), stageSetCookies);
            return relay.apply(ending -> {
                endHandedOver.set(true);
                try {
                    // A deferred end (HTTP/2, request body still open) runs the ending later and fails its
                    // future when it throws, without ending the response. The relay is handed the future
                    // andThen returns, which completes only after the flag was cleared, so the relay's
                    // failure can never reach the outcome while the flag still says the end was handed over.
                    return ResponseEnds.endResponse(ctx, ending).andThen(ended -> {
                        if (ended.failed() && !ctx.response().ended()) {
                            endHandedOver.set(false);
                        }
                    });
                } catch (RuntimeException endFailure) {
                    if (!ctx.response().ended()) {
                        endHandedOver.set(false);
                    }
                    return Future.failedFuture(endFailure);
                }
            });
        } catch (RuntimeException startFailure) {
            return Future.failedFuture(startFailure);
        }
    }

    /**
     * Answers a relay that failed, so the client is never left waiting.
     * <p>
     * <strong>A response whose head was already written is given up, never ended.</strong> Its head
     * announced a body the relay can no longer deliver: ending it would write the terminating chunk
     * behind a part of that body, so the client — and a shared cache in front of it — would take the
     * cut-off answer for the whole one, and a response framed by {@code Content-Length} would leave the
     * client waiting for bytes that never come. The response is aborted instead
     * ({@link ResponseEnds#abortTruncatedResponse}): an HTTP/1.x connection is closed without the
     * terminating chunk, an HTTP/2 stream is reset with {@code CANCEL}, and either tells the
     * client that the answer is incomplete. The one exception is a body delimited by the close of the
     * connection, as an HTTP/1.0 client receives it: there the close is also how a whole answer ends,
     * so nothing the gateway could send carries the signal.
     * <p>
     * A response whose head is still unwritten is answered {@code 502}, except after a late request-body
     * timeout ({@link #lateBodyRefusal}), where the response ends with the status the upstream sent and no
     * body (see {@link #prepareFailedRelayHead}). That end passes the one end rule
     * ({@link ResponseEnds#endResponse}) like every other response end: an HTTP/2 stream whose request
     * body is still open is reset with {@code NO_ERROR} once it has been written. An HTTP/1.x connection
     * marked for retirement — a body that outlived the request-body deadline after the hand-over
     * ({@link #lateBodyRefusal}), told by the late refusal's event (see {@link #retireFailedRelayConnection})
     * — carries {@code Connection: close} when its head is still unwritten and is closed once the end has
     * been written. A response a bodyless request's late body refusal reset
     * ({@link #lateBodyRefusal}) is never ended here.
     *
     * @param ctx            the request whose relay failed
     * @param failure        the relay's failure, logged at {@code DEBUG} only
     * @param upstreamStatus the status of the upstream response the relay was streaming
     */
    private static void failRelay(RoutingContext ctx, Throwable failure, int upstreamStatus) {
        LOGGER.debug(failure, "Response relay failed: %s", failure.getMessage());
        ctx.vertx().runOnContext(v -> {
            HttpServerResponse response = ctx.response();
            EventType lateRefusal = lateBodyRefusalOf(ctx);
            // A response a late body refusal reset is never ended: an end would present the truncated
            // answer as complete.
            if (response.ended() || lateRefusal == EventType.SECURITY_FILTER_VIOLATION) {
                return;
            }
            if (response.headWritten()) {
                ResponseEnds.abortTruncatedResponse(ctx);
                return;
            }
            prepareFailedRelayHead(response, lateRefusal == EventType.REQUEST_BODY_TIMEOUT, upstreamStatus);
            retireFailedRelayConnection(ctx, lateRefusal);
            ResponseEnds.endResponse(ctx, response::end);
        });
    }

    /**
     * Retires the connection a failed relay's response is written on, when it has to be: the HTTP/1.x
     * connection of a request whose body outlived the request-body deadline after the hand-over
     * ({@link EventType#REQUEST_BODY_TIMEOUT}), told by the event the late callback stashed under
     * {@link #LATE_BODY_REFUSAL_KEY} rather than by a mark on the request's context data, which that
     * callback — running on the upstream request's event loop — must not write. Runs on the event loop,
     * before the response is ended.
     * <p>
     * No other failure retires the connection here. The context-data mark the gateway's own error
     * writers act on ({@link ConnectionRetirement#retireMarkedConnection}) cannot be present: it is left
     * only by {@link ConnectionRetirement#markFramingRejection}, and none of its callers lets a marked
     * request start a relay that could fail: the framing gate, {@link #dispatchMarkingUnreadBody} and
     * {@link #answerInstead} each end the dispatch with the rejection they mark, and the edge route marks
     * a request whose method it does not know, which it answers without a dispatch.
     *
     * @param ctx         the request whose relay failed
     * @param lateRefusal the event of the request's late body refusal, or {@code null} when none was made
     */
    private static void retireFailedRelayConnection(RoutingContext ctx, @Nullable EventType lateRefusal) {
        if (lateRefusal == EventType.REQUEST_BODY_TIMEOUT && ResponseEnds.isHttp1(ctx.request().version())) {
            ConnectionRetirement.retireConnectionAfterResponse(ctx);
        }
    }

    /**
     * Sets the head of a failed relay's response that has not been written yet; a written head is left
     * as it is — Vert.x refuses a status change once {@code headWritten()} is true — and
     * {@link #failRelay} gives such a response up instead of ending it.
     * <p>
     * No body byte follows an unwritten head, so the {@code Content-Length} the relay copied from the
     * upstream is removed: left in place, it would frame the answer as carrying the upstream body, and
     * the client would wait for bytes that never come. The status is the one the upstream sent when the
     * relay failed because a late request-body timeout reset the upstream request — the upstream had
     * already answered, and its status stands — and {@code 502} for every other failure.
     * <p>
     * <strong>The answer is never storable.</strong> The head still carries the caching metadata the relay
     * copied from the upstream response, which describes a body this answer does not carry. A cache honouring
     * it would store the empty answer as that response and serve it again, so the head is made uncacheable:
     * {@code Cache-Control: no-store} replaces the upstream's directives, and the freshness fields, the
     * validators and the cache-targeted directives are removed — the rule, and why it is a removal list
     * rather than an allowlist, is stated at {@link #UNSTORABLE_ANSWER_REMOVES}. The cache-targeted fields
     * must go as well: a cache they target obeys them in place of {@code Cache-Control} (RFC 9213), so a
     * {@code no-store} written beside them would not reach that cache. Every other field is kept. The
     * status is kept rather than turned into a {@code 502} for a {@code 2xx}: the upstream has acted on the
     * request, and a {@code 502} would tell the client it may simply send it again (see the architecture's
     * late request-body timeout).
     */
    static void prepareFailedRelayHead(HttpServerResponse response, boolean bodyTimedOutLate, int upstreamStatus) {
        if (response.headWritten()) {
            return;
        }
        MultiMap headers = response.headers();
        headers.remove(CONTENT_LENGTH_HEADER);
        UNSTORABLE_ANSWER_REMOVES.forEach(headers::remove);
        // A copy of the names: the map is changed while they are walked.
        List.copyOf(headers.names()).stream()
                .filter(TerminalDispatch::isTargetedCacheControl)
                .forEach(headers::remove);
        headers.set(CACHE_CONTROL_HEADER, NO_STORE);
        response.setStatusCode(bodyTimedOutLate ? upstreamStatus : BAD_GATEWAY);
    }

    /**
     * @param name a response header name
     * @return whether the name is an RFC 9213 targeted cache-control field, in any letter case
     */
    private static boolean isTargetedCacheControl(String name) {
        return StorageDirectiveHeaders.isTargetedCacheControl(name);
    }
}
