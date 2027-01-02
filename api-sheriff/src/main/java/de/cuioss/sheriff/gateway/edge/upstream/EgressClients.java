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
package de.cuioss.sheriff.gateway.edge.upstream;

import java.util.concurrent.TimeUnit;


import de.cuioss.sheriff.gateway.config.ConfigLogMessages;
import de.cuioss.sheriff.gateway.config.model.EgressTlsConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.validation.rule.RuleSupport;
import de.cuioss.sheriff.gateway.edge.assembly.UpstreamTarget;
import de.cuioss.sheriff.gateway.tls.EgressTrustProfileResolver;
import de.cuioss.tools.logging.CuiLogger;
import io.vertx.core.Vertx;
import io.vertx.core.http.Http2Settings;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.PoolOptions;
import io.vertx.core.http.WebSocketClient;
import io.vertx.core.http.WebSocketClientOptions;
import io.vertx.core.net.TrustOptions;
import org.jspecify.annotations.Nullable;

/**
 * Builds the edge's governed egress clients — the shared Vert.x {@link HttpClient} of every upstream
 * target tuple and the one edge-wide {@link WebSocketClient} — and binds the gateway-global
 * {@code egress_tls} settings to each of them.
 * <p>
 * The egress-TLS settings are gateway-global by necessity, not by convenience (ADR-0040): both are
 * fixed at client construction, and one of the governed clients is the edge-wide WebSocket client,
 * which no per-route value could bind. So they are resolved ONCE, when this object is built, and
 * handed to every construction site — the two {@link #clientFor} branches and that WebSocket client.
 * There is no per-route override and no per-request one; Vert.x offers neither. The
 * {@code egress_tls} block governs those three Vert.x clients and no others. It does NOT reach the
 * asset-origin leg: {@code UpstreamAssetSource.httpFetcher} builds a JDK
 * {@code java.net.http.HttpClient}, which carries neither of these settings, so an https asset origin
 * keeps full hostname verification and the JVM default trust store whatever this block says.
 * <p>
 * <strong>Every upstream client is sized from the admission cap.</strong> Vert.x would otherwise give each
 * client five HTTP/1.1 connections, one HTTP/2 connection and — the WebSocket dialer — fifty connections per
 * upstream, whatever the gateway is configured to admit; five slow exchanges would then take an upstream
 * away from every other caller. {@link #poolOptionsFor(int)} gives an HTTP/1.1 upstream as many connections as
 * the gateway admits requests, and an HTTP/2 upstream as many connections as carry that many streams at
 * {@link #HTTP2_STREAMS_PER_CONNECTION} each, so admission, and never the pool, is what bounds the exchanges
 * with one upstream. The forced-HTTP/2 client flow-controls each connection so that its streams cannot
 * starve each other (see {@link #clientOptionsFor}), and the WebSocket dialer opens as many connections as
 * the relay sub-budget allows relays (see {@link #webSocketClient()}).
 * <p>
 * <strong>Every upstream HTTP client bounds how it waits for a connection.</strong> Each HTTP client queues at most
 * {@linkplain #poolOptionsFor(int) a wait-queue bound} of attempts waiting for a pooled connection; an attempt
 * beyond it is refused at once, and the dispatch answers it as the gateway's own saturation
 * ({@code UPSTREAM_POOL_SATURATED}, {@code 503}), which the circuit breaker records as neutral. A TCP connect to
 * the upstream is bounded by {@link #UPSTREAM_DIAL_TIMEOUT_MILLIS} and its TLS handshake by
 * {@link #UPSTREAM_TLS_HANDSHAKE_TIMEOUT_MILLIS}; either expiring is the upstream's own failure, which the
 * breaker counts. The dispatch bounds an attempt's whole wait for a connection on its own
 * ({@code DispatchStage.UPSTREAM_CONNECTION_WAIT_MILLIS}), longer than the dial and handshake timeouts together;
 * a wait that reaches that bound is the upstream's timeout ({@code UPSTREAM_TIMEOUT}, {@code 504}), which the
 * breaker counts as well. All of them are fixed values, not configuration keys. The WebSocket dialer sets
 * no wait-queue bound: the relay sub-budget admits as many relays as the dialer may open connections, so a
 * dial waits only for a connection whose relay permit is already returned — that of a relay that has just
 * ended, or that of a dial whose client left, which is not cancelled and holds its connection until the
 * upstream answers or the handshake bound ends it (see {@link #webSocketClient()}).
 * <p>
 * Built once at boot and immutable afterwards; the clients it creates are Vert.x's own thread-safe
 * clients.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class EgressClients {

    private static final CuiLogger LOGGER = new CuiLogger(EgressClients.class);

    /**
     * The least number of attempts an upstream client queues for a pooled connection, whatever the admission
     * cap: an attempt whose client left still holds its place in the queue until the pool hands it a
     * connection or its wait ends, so a very small admission cap must not let a few of them fill the queue.
     */
    static final int WAIT_QUEUE_FLOOR = 16;

    /**
     * How long one TCP connect to an upstream may take before it fails as the upstream's own failure, which
     * the circuit breaker counts. Together with {@link #UPSTREAM_TLS_HANDSHAKE_TIMEOUT_MILLIS} it is shorter than
     * the dispatch's bound on the whole wait for a connection, so a dial that starts at once fails on it as the
     * upstream's; a dial that starts only after a wait in the queue can meet that bound first, and the attempt
     * then ends as the upstream's timeout (see {@code DispatchStage.UpstreamConnectionWaitExpired}).
     */
    static final int UPSTREAM_DIAL_TIMEOUT_MILLIS = 5_000;

    /**
     * How long the TLS handshake with an upstream may take before it fails as the upstream's own failure,
     * which the circuit breaker counts. Together with {@link #UPSTREAM_DIAL_TIMEOUT_MILLIS} it stays below the
     * dispatch's bound on the whole wait for a connection, so an attempt that dials at once and whose upstream
     * accepts the TCP connection but does not complete its handshake fails on it as the upstream's; one that
     * queued first can meet that bound before, and then ends as the upstream's timeout (see
     * {@code DispatchStage.UpstreamConnectionWaitExpired}).
     */
    static final int UPSTREAM_TLS_HANDSHAKE_TIMEOUT_MILLIS = 4_000;

    /**
     * The largest WebSocket frame the dialer accepts from an upstream, in bytes: {@value}, the size the
     * listener accepts from a client by the default of {@code quarkus.http.websocket-server.max-frame-size},
     * which is not overridden. A larger frame ends the relay.
     */
    public static final int WEBSOCKET_MAX_FRAME_BYTES = 65_536;

    /**
     * How many streams the forced-HTTP/2 client opens on one upstream connection before it opens the next
     * connection: the bound the listener applies to its own connections. An upstream that allows fewer
     * streams is held to its own limit.
     */
    static final int HTTP2_STREAMS_PER_CONNECTION = 100;

    /**
     * The flow-control window the forced-HTTP/2 client grants one upstream stream, in bytes: the HTTP/2
     * default, and the most of an upstream's answer the gateway holds for one caller that stopped reading.
     */
    static final int HTTP2_STREAM_WINDOW_BYTES = 65_535;

    /**
     * The flow-control window the forced-HTTP/2 client grants one upstream connection: twice
     * {@link #HTTP2_STREAMS_PER_CONNECTION} times {@link #HTTP2_STREAM_WINDOW_BYTES}. The product alone lets
     * every stream of the connection fill its own window at once and still leaves the others theirs, so the
     * connection window is never what holds a stream. It is doubled because an upstream may count the bytes
     * it has not sent yet against this window before it starts a further stream — a Vert.x server does — and
     * at the bare product such an upstream starts none once most streams stand still. The doubling costs no
     * memory: what the gateway holds for a connection stays bounded by its streams' own windows.
     */
    static final int HTTP2_CONNECTION_WINDOW_BYTES = 2 * HTTP2_STREAMS_PER_CONNECTION * HTTP2_STREAM_WINDOW_BYTES;

    private final Vertx vertx;
    private final boolean upstreamVerifyHostname;
    private final @Nullable TrustOptions upstreamTrustOptions;
    private final PoolOptions poolOptions;
    private final int webSocketRelayCap;
    private final UpstreamConnectionRetirement connectionRetirement;

    /**
     * Resolves the gateway-global egress-TLS settings once, warning about each relaxed posture.
     *
     * @param vertx                      the Vert.x instance every egress client is created on
     * @param gatewayConfig              the bound gateway document supplying the {@code egress_tls}
     *                                   block
     * @param egressTrustProfileResolver the seam binding {@code egress_tls.upstream_tls_profile}'s
     *                                   logical name to the deployment's trust anchors; consulted
     *                                   here, and only when the document names a profile
     * @param admissionCap               the resolved {@code edge_hardening.admission_cap}, which bounds
     *                                   each upstream client's queue of attempts waiting for a pooled
     *                                   connection and sizes its connection pool (see
     *                                   {@link #poolOptionsFor(int)})
     * @param webSocketRelayCap          the resolved {@code edge_hardening.websocket_relay_cap}, which is
     *                                   how many upstream connections the WebSocket dialer may hold open
     *                                   (see {@link #webSocketClient()})
     * @throws IllegalArgumentException when either cap is not positive
     */
    public EgressClients(Vertx vertx, GatewayConfig gatewayConfig,
            EgressTrustProfileResolver egressTrustProfileResolver, int admissionCap, int webSocketRelayCap) {
        if (webSocketRelayCap < 1) {
            throw new IllegalArgumentException("webSocketRelayCap must be positive: " + webSocketRelayCap);
        }
        this.vertx = vertx;
        this.webSocketRelayCap = webSocketRelayCap;
        this.poolOptions = poolOptionsFor(admissionCap);
        this.connectionRetirement = new UpstreamConnectionRetirement(admissionCap);
        EgressTlsConfig egressTls = egressTlsOf(gatewayConfig);
        this.upstreamVerifyHostname = egressTls.upstreamVerifyHostname();
        String upstreamTlsProfile = egressTls.upstreamTlsProfile();
        // Both postures boot with a WARN and never a refusal, exactly as BROAD_TRUSTED_PROXY (102) and
        // MANAGEMENT_PLAIN_HTTP (115) do: each is a legitimate deployment, so blocking it would be
        // wrong — but neither may reach production silently.
        if (!upstreamVerifyHostname) {
            LOGGER.warn(ConfigLogMessages.WARN.EGRESS_HOSTNAME_VERIFICATION_DISABLED);
        }
        if (upstreamTlsProfile != null) {
            // The name is a free-form configured string: escaped for the record (CWE-117), raw for the
            // registry lookup below.
            LOGGER.warn(ConfigLogMessages.WARN.EGRESS_TRUST_PROFILE_IN_EFFECT,
                    RuleSupport.renderForMessage(upstreamTlsProfile));
        }
        // Only a NAMED profile reaches the resolver. With none named, no setTrustOptions call is made
        // at any of the three sites, so the clients keep the JVM default trust store byte-for-byte as
        // before — the resolved anchors REPLACE a client's trust rather than adding to it, so binding
        // an unrequested profile would silently narrow what every terminated upstream dial trusts.
        this.upstreamTrustOptions = upstreamTlsProfile == null
                ? null
                : egressTrustProfileResolver.resolve(upstreamTlsProfile);
    }

    /**
     * Builds the shared Vert.x client for an upstream-target tuple, bound to the gateway-global
     * egress-TLS settings. Handed to the {@link de.cuioss.sheriff.gateway.edge.assembly.RouteAssembler}
     * as its {@link de.cuioss.sheriff.gateway.edge.assembly.UpstreamClientFactory}. The connections of a
     * forced-HTTP/2 client are watched for the resets they carry ({@link UpstreamConnectionRetirement}).
     *
     * @param target the upstream-target tuple
     * @return a new client for the tuple
     */
    public HttpClient clientFor(UpstreamTarget target) {
        HttpClient client = vertx.createHttpClient(
                clientOptionsFor(target, upstreamVerifyHostname, upstreamTrustOptions), new PoolOptions(poolOptions));
        return target.forcedHttp2() ? connectionRetirement.watch(client) : client;
    }

    /**
     * The pool options every upstream client is created with: a connection pool sized from the admission
     * cap, and a wait queue bounded by the admission cap, never below {@link #WAIT_QUEUE_FLOOR}.
     * <p>
     * <strong>Pool size.</strong> An HTTP/1.1 connection carries one exchange at a time, so an upstream gets
     * as many of them as the gateway admits requests; an HTTP/2 connection carries
     * {@link #HTTP2_STREAMS_PER_CONNECTION} streams, so an upstream gets as many of them as carry the
     * admission cap in streams, rounded up. A request the gateway admitted therefore does not wait for
     * another admitted request to give a connection back — unless an HTTP/2 upstream allows fewer
     * streams on a connection than that bound — and requests the gateway did not admit open none.
     * <p>
     * <strong>Wait queue.</strong> Admission bounds the requests in flight gateway-wide, so the admission cap
     * is as many attempts as can be admitted to wait for one upstream's connections at once, even when every
     * admitted request targets that upstream. The bound keeps the queue at that size whatever else holds a
     * place in it: an attempt whose client left has already returned its admission permit, yet keeps its
     * place until the pool hands it a connection or its wait ends. The bound is per client, one per upstream
     * target.
     *
     * @param admissionCap the resolved {@code edge_hardening.admission_cap}
     * @return the pool options every upstream client is created with
     * @throws IllegalArgumentException when {@code admissionCap} is not positive
     */
    static PoolOptions poolOptionsFor(int admissionCap) {
        if (admissionCap < 1) {
            throw new IllegalArgumentException("admissionCap must be positive: " + admissionCap);
        }
        return new PoolOptions()
                .setHttp1MaxSize(admissionCap)
                .setHttp2MaxSize(Math.ceilDiv(admissionCap, HTTP2_STREAMS_PER_CONNECTION))
                .setMaxWaitQueueSize(Math.max(admissionCap, WAIT_QUEUE_FLOOR));
    }

    /**
     * Builds the edge-wide {@link WebSocketClient}. There is one for the whole edge:
     * {@code HttpClient.webSocket(...)} is deprecated in favour of the dedicated client, and the
     * dialer carries no per-route state — the upstream host, port, TLS flag and URI all ride on the
     * per-dial {@code WebSocketConnectOptions}. It does carry the gateway-global egress-TLS values,
     * because {@code WebSocketConnectOptions} declares neither a hostname-verification nor a trust
     * field: a {@code wss://} relay honours them only if they are bound here, at client construction.
     * <p>
     * <strong>The dialer may hold as many connections as the relay sub-budget allows relays.</strong> Vert.x
     * limits a WebSocket client to fifty connections per upstream and queues every further dial without a
     * bound, so a {@code websocket_relay_cap} above fifty would otherwise leave the relays past the
     * fiftieth waiting for a connection that only a closing relay frees. The relay sub-budget admits no
     * more upgrades than the cap, so with the limit at the cap an admitted dial waits only for a
     * connection that is still closing: a relay returns its permit when it ends, and its dialer
     * connection a moment later, once the upstream has answered the close or the closing timeout has
     * passed. A dial admitted in between waits for that connection, for the handshake bound at most.
     * The same holds for a dial whose client left during the upstream handshake: its permit is
     * returned at once, the dial is not cancelled, and its connection is held until the upstream
     * answers or the handshake bound ends it. The sub-budget so bounds the dials whose client is still
     * there, not every dial in flight.
     * <p>
     * <strong>The largest frame is set, not inherited.</strong> The dialer accepts frames up to
     * {@link #WEBSOCKET_MAX_FRAME_BYTES} from the upstream — the size the listener accepts from the
     * client. The relay forwards frames and never assembles a message, so no message bound applies.
     *
     * @return a new WebSocket client bound to the egress-TLS settings
     */
    public WebSocketClient webSocketClient() {
        return vertx.createWebSocketClient(webSocketClientOptions());
    }

    /** The options {@link #webSocketClient()} builds the dialer with. */
    WebSocketClientOptions webSocketClientOptions() {
        WebSocketClientOptions webSocketClientOptions = new WebSocketClientOptions()
                .setVerifyHost(upstreamVerifyHostname)
                .setMaxConnections(webSocketRelayCap)
                .setMaxFrameSize(WEBSOCKET_MAX_FRAME_BYTES);
        if (upstreamTrustOptions != null) {
            webSocketClientOptions.setTrustOptions(upstreamTrustOptions);
        }
        return webSocketClientOptions;
    }

    /**
     * Resolves the global {@code egress_tls} block into the settings every egress client is built
     * with. An absent block yields {@link EgressTlsConfig#defaults()} — both flags on, no profile —
     * which is exactly the pre-existing behaviour: hostname verification enabled and the JVM default
     * trust store. An absent KEY inside a present block is resolved to {@code true} one layer
     * earlier, by {@code ConfigLoader}'s {@code EgressTlsDeserializer}, so this method never sees the
     * primitive {@code false} Jackson would otherwise bind.
     */
    private static EgressTlsConfig egressTlsOf(GatewayConfig gatewayConfig) {
        EgressTlsConfig egressTls = gatewayConfig.egressTls();
        return egressTls == null ? EgressTlsConfig.defaults() : egressTls;
    }

    /**
     * Builds the options of the shared Vert.x client for an upstream-target tuple. Both branches bound a TCP
     * connect to the upstream and its TLS handshake (see {@link #establishmentBound}). A gRPC route's tuple carries the
     * {@code forcedHttp2} flag, so it gets a client forced to HTTP/2 (h2 over TLS with ALPN, or
     * prior-knowledge h2c in cleartext) — gRPC requires HTTP/2 end-to-end. Every other tuple gets the
     * default client (HTTP/1.1 with h2 upgrade negotiation).
     * <p>
     * Both branches construct from an options object so both bind the gateway-global egress-TLS
     * settings. The default branch's object starts from a bare {@code new HttpClientOptions()} — the
     * same defaults the no-arg {@code createHttpClient()} uses — and carries {@code setVerifyHost},
     * {@code setTrustOptions} only under a configured profile, the dial and TLS-handshake timeouts and the
     * abortive close below. It sets no
     * protocol version, no client-level SSL flag and no change to h2-upgrade negotiation: a route's TLS
     * is still selected per request ({@code DispatchStage}), so a client-level flag here would change
     * behaviour rather than preserve it.
     * <p>
     * <strong>The default branch closes its connections abortively</strong> ({@code SO_LINGER 0}). On
     * HTTP/1.1 the gateway's own reset of an upstream request — an early upstream answer to an upload
     * still in flight, a cap breach, a failed or short inbound body, an abandoned attempt, a relay that
     * failed to start — costs the whole connection, because HTTP/1.1 has no message-scoped cancel. A
     * connection the gateway closes in order holds its local port in {@code TIME_WAIT} for a minute, so
     * a client driving such resets at rate, unauthenticated on a public route, could exhaust the
     * gateway's ephemeral ports; the connect failures that followed would open the per-upstream breaker
     * for every client. Closed abortively, a connection holds no local port once it is gone. The
     * accepted cost: for every connection this client closes, idle-pool evictions included, the
     * upstream sees a TCP reset instead of a FIN and, on TLS, no {@code close_notify}. The forced-HTTP/2
     * branch is left as it is: an HTTP/2 connection is shared by its streams, and the gateway resets a
     * single stream rather than closing the connection.
     * <p>
     * <strong>The forced-HTTP/2 branch flow-controls a connection so its streams cannot starve each other.</strong>
     * A stream whose caller stopped reading returns no window. The client therefore opens at most
     * {@link #HTTP2_STREAMS_PER_CONNECTION} streams on one connection, grants each
     * {@link #HTTP2_STREAM_WINDOW_BYTES} and grants the connection twice the product of the two
     * ({@link #HTTP2_CONNECTION_WINDOW_BYTES}): every stream of a connection can stand still with a full
     * window, and a stream that is being read still has its own and room on the connection.
     * Left at the Vert.x defaults — every stream of an upstream on one connection, a window of 1 MiB per
     * stream and of 16 MiB for the connection — sixteen callers that stopped reading held the whole
     * connection window, and no other call to that upstream received another byte. Streams past that
     * number go to further connections ({@link #poolOptionsFor(int)}).
     * <p>
     * <strong>The resets of cancelled calls are spread.</strong> Calls that are cancelled one after the other,
     * by one caller or by many, would all be reset on the same connection, and an upstream that ends a
     * connection for the number of resets it carried would end every call in flight on it. A connection
     * that carried {@link UpstreamConnectionRetirement#RESETS_PER_CONNECTION} resets within
     * {@link UpstreamConnectionRetirement#RESET_WINDOW} therefore takes no further call: the next one goes to
     * another connection, and those in flight run to their end ({@link UpstreamConnectionRetirement}). The
     * gateway does not limit how many resets it forwards in all.
     */
    static HttpClientOptions clientOptionsFor(UpstreamTarget target, boolean verifyHostname,
            @Nullable TrustOptions trustOptions) {
        if (!target.forcedHttp2()) {
            return egressTlsBound(establishmentBound(new HttpClientOptions().setSoLinger(0)), verifyHostname,
                    trustOptions);
        }
        HttpClientOptions options = establishmentBound(new HttpClientOptions().setProtocolVersion(HttpVersion.HTTP_2))
                .setHttp2MultiplexingLimit(HTTP2_STREAMS_PER_CONNECTION)
                .setHttp2ConnectionWindowSize(HTTP2_CONNECTION_WINDOW_BYTES)
                .setInitialSettings(new Http2Settings().setInitialWindowSize(HTTP2_STREAM_WINDOW_BYTES));
        if ("https".equalsIgnoreCase(target.scheme())) {
            options.setSsl(true).setUseAlpn(true);
        } else {
            // Prior-knowledge h2c: skip the HTTP/1.1 Upgrade dance and speak HTTP/2 in cleartext.
            options.setHttp2ClearTextUpgrade(false);
        }
        return egressTlsBound(options, verifyHostname, trustOptions);
    }

    /**
     * Bounds how long establishing a connection to an upstream may take — the TCP connect by
     * {@link #UPSTREAM_DIAL_TIMEOUT_MILLIS} and the TLS handshake by {@link #UPSTREAM_TLS_HANDSHAKE_TIMEOUT_MILLIS}
     * — so, for an attempt that dials at once, a connection the upstream does not establish fails on these
     * bounds, as the upstream's connection failure, before the dispatch's wait bound could end the attempt as
     * the upstream's timeout.
     */
    private static HttpClientOptions establishmentBound(HttpClientOptions options) {
        return options.setConnectTimeout(UPSTREAM_DIAL_TIMEOUT_MILLIS)
                .setSslHandshakeTimeout(UPSTREAM_TLS_HANDSHAKE_TIMEOUT_MILLIS)
                .setSslHandshakeTimeoutUnit(TimeUnit.MILLISECONDS);
    }

    /**
     * Applies the gateway-global egress-TLS settings to an HTTP client options object, so both
     * {@link #clientFor} branches bind them identically rather than each spelling the pair out.
     * {@code setTrustOptions} is applied only when a profile was configured: a named profile
     * <em>replaces</em> the client's anchors, so passing {@code null} unconditionally is not the same
     * no-op as omitting the call.
     */
    private static HttpClientOptions egressTlsBound(HttpClientOptions options, boolean verifyHostname,
            @Nullable TrustOptions trustOptions) {
        options.setVerifyHost(verifyHostname);
        if (trustOptions != null) {
            options.setTrustOptions(trustOptions);
        }
        return options;
    }
}
