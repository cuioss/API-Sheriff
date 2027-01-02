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

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import javax.crypto.spec.SecretKeySpec;


import de.cuioss.sheriff.gateway.ApiSheriffLogMessages;
import de.cuioss.sheriff.gateway.bff.cookie.CookieSessionBinding;
import de.cuioss.sheriff.gateway.bff.cookie.SealedSessionCookieCodec;
import de.cuioss.sheriff.gateway.bff.cookie.SessionActivityCookieCodec;
import de.cuioss.sheriff.gateway.bff.runtime.BffRuntime;
import de.cuioss.sheriff.gateway.bff.session.SessionCookieCodec;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.bff.session.SessionRelayRegistry;
import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.CookieAllow;
import de.cuioss.sheriff.gateway.config.model.CookiesConfig;
import de.cuioss.sheriff.gateway.config.model.ForwardConfig;
import de.cuioss.sheriff.gateway.config.model.MatchConfig;
import de.cuioss.sheriff.gateway.config.model.Protocol;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.config.model.SecurityDefaultsConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityHeadersConfig;
import de.cuioss.sheriff.gateway.edge.EdgeFixtures;
import de.cuioss.sheriff.gateway.edge.GatewayEdgeRoute;
import de.cuioss.sheriff.gateway.edge.GatewayEdgeRouteBffWiringTest;
import de.cuioss.sheriff.gateway.edge.admission.EdgeHardeningOptions;
import de.cuioss.sheriff.gateway.edge.relay.WebSocketRelayStage.RelayObserver;
import de.cuioss.sheriff.gateway.edge.relay.WebSocketRelayStage.RelayObserver.Direction;
import de.cuioss.sheriff.gateway.edge.upstream.UpstreamFailureMapper;
import de.cuioss.sheriff.gateway.events.GatewayEventCounter;
import de.cuioss.sheriff.gateway.forward.JudgedHeaders;
import de.cuioss.sheriff.gateway.portal.PortalEndpoint;
import de.cuioss.sheriff.gateway.quarkus.SheriffMetrics;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.gateway.routing.RouteTable;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.EgressTrustProfiles;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import de.cuioss.sheriff.gateway.testsupport.SheriffDebugCapture;
import de.cuioss.sheriff.gateway.testsupport.UnreachablePort;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import de.cuioss.tools.logging.LogRecord;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.ServerWebSocket;
import io.vertx.core.http.StreamResetException;
import io.vertx.core.http.UpgradeRejectedException;
import io.vertx.core.http.WebSocket;
import io.vertx.core.http.WebSocketClient;
import io.vertx.core.http.WebSocketConnectOptions;
import io.vertx.core.http.WebSocketFrame;
import io.vertx.core.http.WebSocketFrameType;
import io.vertx.core.net.NetClient;
import io.vertx.core.net.NetServer;
import io.vertx.core.net.NetSocket;
import io.vertx.ext.web.Router;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * End-to-end contract of the WebSocket protocol-dispatch seam, driven over a live Vert.x front server
 * that hosts the {@link GatewayEdgeRoute} against a local stub upstream WebSocket echo server — no
 * Docker, no Quarkus. A real upgrade crosses the whole fixed pipeline, the {@code OriginValidationStage},
 * and the {@link WebSocketRelayStage}: Origin enforcement and bearer auth reject the handshake before
 * the upstream is ever dialed, an accepted upgrade relays frames opaquely in both directions, an
 * unreachable upstream maps to {@code 502} before the {@code 101}, and an idle relay is reclaimed while
 * a heartbeated one survives. The Docker-backed matrix in {@code integration-tests} complements these
 * server-local guarantees.
 * <p>
 * Every await on a frame the relay forwards — through the full edge or through a relay-only server —
 * goes through {@link #awaitRelayed}, so a timeout carries the relay's wiring-versus-frame timeline: the
 * client's first write, the moment the relay installed its handlers, and its first relayed frame per
 * direction. A stall shape that has more than one cause is then told apart in the message itself. Awaits
 * on something other than a relayed frame — the handshake rejections, the idle reclaim's close — keep
 * their plain {@link Awaits} calls.
 */
@EnableGeneratorController
@EnableTestLogger
@DisplayName("WebSocketRelayStage — end-to-end WebSocket dispatch over a live Vert.x server")
@Tag("isolated-fork")
class WebSocketRelayStageTest {

    /** Closes every validator a test or a class set-up builds once that scope is over. */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final String ALLOWED_ORIGIN = "https://app.example";
    private static final String FOREIGN_ORIGIN = "https://evil.example";

    /**
     * A route id carrying a line feed and a forged line, written straight into the route table: the
     * endpoint schema refuses such an id at load, but the relay's log records escape it on their own.
     */
    private static final String FORGED_ROUTE_ID = "wsforged\nX-Forged: 1";

    /** How the relay's log records render {@link #FORGED_ROUTE_ID}. */
    private static final String ESCAPED_ROUTE_ID = "wsforged\\u000AX-Forged: 1";

    /**
     * Absolute paths probed for {@code lsof}, in order. Absolute rather than {@code PATH}-resolved so
     * the diagnostic cannot be redirected by the environment it is diagnosing.
     */
    private static final List<String> LSOF_BINARIES = List.of("/usr/sbin/lsof", "/usr/bin/lsof");

    /** Bound on the diagnostic subprocess: a report that has not arrived by now is not worth waiting for. */
    private static final long LSOF_TIMEOUT_SECONDS = 2;

    /**
     * Sequential upgrades the full-edge early-first-frame regression drives through
     * {@link GatewayEdgeRoute}, each writing its first frame inside the client's own upgrade callback.
     */
    private static final int EARLY_FRAME_EDGE_UPGRADES = 20;

    /** The one-line verdict a relay timeline gives when the client wrote before the relay was wired. */
    private static final String FRAME_WRITTEN_BEFORE_HANDLER = "frame written before handler installed";

    /**
     * The release callback for relay-only servers whose tests observe frames or threads rather than the
     * admission permit; it records nothing.
     */
    private static final Runnable UNOBSERVED_ADMISSION_RELEASE = () -> {
        // the admission lifecycle is pinned by AdmissionReleaseCallback, not here
    };

    private Vertx vertx;
    private ExecutorService virtualThreadExecutor;
    private HttpServer upstreamServer;
    private HttpServer frontServer;
    private WebSocketClient wsClient;
    private WebSocketClient relayUpstreamClient;
    private int frontPort;
    private int upstreamPort;
    private int deadPort;
    private final AtomicInteger upstreamConnects = new AtomicInteger();
    private final AtomicReference<String> upstreamCustomHeader = new AtomicReference<>();

    /**
     * The timeline of the relay under await. The full edge and every relay-only server report into it,
     * and {@link #awaitRelayed} folds it into the message of a relay await that times out.
     */
    private final RelayTimeline relayTimeline = new RelayTimeline();

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();

        // Stub upstream WebSocket echo server: records each accepted handshake and echoes text frames.
        upstreamServer = Awaits.connect(vertx.createHttpServer().webSocketHandler(ws -> {
            upstreamConnects.incrementAndGet();
            upstreamCustomHeader.set(ws.headers().get("X-Custom"));
            ws.textMessageHandler(ws::writeTextMessage);
        }).listen(0, LoopbackHost.ADDRESS), "the stub upstream WebSocket server to start listening");
        upstreamPort = upstreamServer.actualPort();
        relayUpstreamClient = vertx.createWebSocketClient();

        // A port refusing connections for the unreachable-upstream case, below the ephemeral range so
        // neither the front server bound below nor a relay-only server can ever be handed it.
        deadPort = UnreachablePort.pick();

        RouteTable routeTable = new RouteTable(List.of(
                wsRoute("wsopen", "/ws-open", Require.NONE, upstreamPort, Set.of(), null, positiveListNamingNothing()),
                wsRoute("wsforwardall", "/ws-forward-all", Require.NONE, upstreamPort, Set.of(), null, null),
                wsRoute("wsorigin", "/ws-origin", Require.NONE, upstreamPort, Set.of(ALLOWED_ORIGIN), null,
                        positiveListNamingNothing()),
                wsRoute("wssecure", "/ws-secure", Require.BEARER, upstreamPort, Set.of(ALLOWED_ORIGIN), null,
                        positiveListNamingNothing()),
                wsRoute("wsidle", "/ws-idle", Require.NONE, upstreamPort, Set.of(), 1, positiveListNamingNothing()),
                wsRoute(FORGED_ROUTE_ID, "/ws-forged", Require.NONE, upstreamPort, Set.of(), 1,
                        positiveListNamingNothing()),
                wsRoute("wsdead", "/ws-dead", Require.NONE, deadPort, Set.of(), null, positiveListNamingNothing())));

        // Built through the test-only constructor so every relay this edge establishes reports its
        // wiring-versus-frame timeline into the recorder the relay awaits read on timeout.
        GatewayEdgeRoute edge = new GatewayEdgeRoute(routeTable,
                ConfigFixtures.gateway().securityHeaders(securityHeaders()).build(),
                EdgeFixtures.singleton(EdgeFixtures.tokenValidator(VALIDATORS)), vertx, virtualThreadExecutor,
                new EdgeHardeningOptions(), new SheriffMetrics(new SimpleMeterRegistry()), BffRuntime.inert(),
                EgressTrustProfiles.unconsulted(), PortalEndpoint.inert(), GatewayEdgeRouteBffWiringTest.gatewayJson(),
                relayTimeline.observer(RelayObserver.NO_OP));

        frontServer = EdgeFixtures.serve(vertx, edge);
        frontPort = frontServer.actualPort();

        wsClient = vertx.createWebSocketClient();
    }

    @AfterEach
    void tearDown() throws Exception {
        Awaits.teardown(wsClient.close(), "the WebSocket client to close");
        Awaits.teardown(relayUpstreamClient.close(), "the relay upstream client to close");
        Awaits.teardown(frontServer.close(), "the edge front server to close");
        Awaits.teardown(upstreamServer.close(), "the stub upstream server to close");
        virtualThreadExecutor.close();
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    @Test
    @DisplayName("relays text frames opaquely in both directions once the upgrade is accepted")
    void relaysBidirectionalTextFrames() throws Exception {
        // Arrange
        WebSocket socket = connect("/ws-open/room", ALLOWED_ORIGIN);
        CompletableFuture<String> echoed = new CompletableFuture<>();
        socket.textMessageHandler(echoed::complete);

        // Act
        writeRelayed(socket, "hello-relay");

        // Assert — the frame crosses to the upstream, is echoed, and relays back to the client
        assertEquals("hello-relay", awaitRelayed(echoed, "the echoed frame to return through the relay"));
    }

    /**
     * The full-edge regression for the relay's pre-wiring frame window. The edge runs its pipeline on the
     * fixture's plain virtual-thread executor, which binds no Vert.x context to the thread that calls
     * {@link WebSocketRelayStage#relay} — the shape that ran the race before the relay hopped onto the
     * client connection's captured context and paused both legs until wired. Every upgrade writes its
     * first frame inside the client's own upgrade callback, with no gap after the {@code 101}.
     */
    @Test
    @DisplayName("relays a first frame written inside the client's upgrade callback through the full edge, on every upgrade")
    void relaysEarlyFirstFrameThroughTheEdgeOnEveryUpgrade() throws Exception {
        for (int upgrade = 1; upgrade <= EARLY_FRAME_EDGE_UPGRADES; upgrade++) {
            // Arrange
            String frame = Generators.letterStrings(1, 32).next();
            CompletableFuture<String> echoed = new CompletableFuture<>();
            CompletableFuture<WebSocket> opened = new CompletableFuture<>();
            WebSocketConnectOptions options = new WebSocketConnectOptions()
                    .setHost(LoopbackHost.ADDRESS).setPort(frontPort).setURI("/ws-open/room")
                    .addHeader("Origin", ALLOWED_ORIGIN);

            relayTimeline.startUpgrade();

            // Act — the first frame leaves the client inside its upgrade callback
            wsClient.connect(options)
                    .onSuccess(socket -> {
                        socket.textMessageHandler(echoed::complete);
                        writeRelayed(socket, frame);
                        opened.complete(socket);
                    })
                    .onFailure(failure -> {
                        echoed.completeExceptionally(failure);
                        opened.completeExceptionally(failure);
                    });

            // Assert — the frame crosses the edge's relay to the echo upstream and comes back
            assertEquals(frame, awaitRelayed(echoed, "upgrade " + upgrade + " of " + EARLY_FRAME_EDGE_UPGRADES
                    + ": the first frame, written in the client's upgrade callback, to echo through the edge"));
            Awaits.teardown(Awaits.connect(opened, "upgrade " + upgrade + " to report its socket").close(),
                    "upgrade " + upgrade + "'s relayed WebSocket to close");
        }
    }

    @Test
    @DisplayName("rejects a foreign Origin with 403 before dialing the upstream")
    void rejectsForeignOriginBeforeDial() {
        // Act
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> connect("/ws-origin/room", FOREIGN_ORIGIN));

        // Assert — the upgrade is refused 403 and the upstream is never contacted
        UpgradeRejectedException rejected = assertInstanceOf(UpgradeRejectedException.class, failure.getCause());
        assertEquals(403, rejected.getStatus(), () -> rejectionReport(failure));
        assertEquals(0, upstreamConnects.get(), "a rejected Origin never reaches the upstream");
    }

    @Test
    @DisplayName("accepts an allow-listed Origin and relays")
    void acceptsAllowlistedOrigin() throws Exception {
        // Arrange
        WebSocket socket = connect("/ws-origin/room", ALLOWED_ORIGIN);
        CompletableFuture<String> echoed = new CompletableFuture<>();
        socket.textMessageHandler(echoed::complete);

        // Act
        writeRelayed(socket, "allowed");

        // Assert
        assertEquals("allowed", awaitRelayed(echoed, "the echoed frame to return through the relay"));
    }

    @Test
    @DisplayName("rejects a bearer handshake without a token as the unrouted 404 before dialing the upstream")
    void rejectsMissingBearerTokenBeforeDial() {
        // Act
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> connect("/ws-secure/room", ALLOWED_ORIGIN));

        // Assert — authentication (stage 4) rejects the handshake before the WebSocket dispatch runs, and
        // the pre-trust refusal is answered to the untrusted caller as the unrouted 404
        UpgradeRejectedException rejected = assertInstanceOf(UpgradeRejectedException.class, failure.getCause());
        assertEquals(404, rejected.getStatus(), () -> rejectionReport(failure));
        assertNull(rejected.getHeaders().get("WWW-Authenticate"), "no challenge discloses the route");
        assertEquals(0, upstreamConnects.get(), "an unauthenticated handshake never reaches the upstream");
    }

    @Test
    @DisplayName("switch off: rejects a bearer handshake without a token 401 before dialing the upstream")
    void rejectsMissingBearerTokenBeforeDialSwitchOff() throws Exception {
        HttpServer honest = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                .routes(wsRoute("wssecure", "/ws-secure", Require.BEARER, upstreamPort, Set.of(ALLOWED_ORIGIN), null,
                        positiveListNamingNothing()))
                .gatewayConfig(ConfigFixtures.gateway().securityHeaders(securityHeaders())
                        .securityDefaults(SecurityDefaultsConfig.builder().uniformNotFound(false).build()).build())
                .serve();
        try {
            WebSocketConnectOptions options = new WebSocketConnectOptions().setHost(LoopbackHost.ADDRESS)
                    .setPort(honest.actualPort()).setURI("/ws-secure/room").addHeader("Origin", ALLOWED_ORIGIN);

            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> Awaits.connect(wsClient.connect(options), "the WebSocket upgrade to the honest edge"));

            UpgradeRejectedException rejected = assertInstanceOf(UpgradeRejectedException.class, failure.getCause());
            assertEquals(401, rejected.getStatus(), () -> rejectionReport(failure));
            assertEquals(0, upstreamConnects.get(), "an unauthenticated handshake never reaches the upstream");
        } finally {
            Awaits.teardown(honest.close(), "the honest edge front server to close");
        }
    }

    @Test
    @DisplayName("maps an unreachable upstream to 502 before the 101 upgrade, keeping the route's security headers")
    void preservesSecurityHeadersOnHandshakeFailure() {
        // Act — the /ws-dead route's upstream is unreachable, so the handshake fails 502 before the 101
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> connect("/ws-dead/room", ALLOWED_ORIGIN));

        // Assert — the failed-handshake response still carries the route's resolved security headers
        // (applied at stage 2a), mirroring the HTTP (ResponseStage.relay) and gRPC
        // (GrpcStatusMapper.renderRejection) contract
        UpgradeRejectedException rejected = assertInstanceOf(UpgradeRejectedException.class, failure.getCause());
        assertEquals(502, rejected.getStatus(), () -> rejectionReport(failure));
        MultiMap headers = rejected.getHeaders();
        assertEquals("no-store", headers.get("Cache-Control"), "a refused upgrade is never a storable answer");
        assertEquals("nosniff", headers.get("X-Content-Type-Options"),
                "a failed WebSocket handshake carries the route's X-Content-Type-Options header");
        assertEquals("DENY", headers.get("X-Frame-Options"),
                "a failed WebSocket handshake carries the route's X-Frame-Options header");
    }

    @Test
    @DisplayName("forwards no non-allow-listed handshake header on a positive-list route")
    void deniesNonAllowlistedForwardHeader() throws Exception {
        // Arrange — a custom header the route's declared-empty positive-list does not name
        WebSocket socket = connectWithCustomHeader("/ws-open/room");
        CompletableFuture<String> echoed = new CompletableFuture<>();
        socket.textMessageHandler(echoed::complete);

        // Act
        writeRelayed(socket, "go");
        awaitRelayed(echoed, "the echoed frame to return through the relay");

        // Assert — the upstream handshake never saw the unlisted header
        assertNull(upstreamCustomHeader.get(),
                "a header the route's positive-list does not name is not relayed to the upstream");
    }

    /**
     * The matched control for the assertion above: the same handshake against a route declaring no
     * forward block at all. The forward policy governs the WebSocket handshake headers on both
     * postures, so the discriminator is the route's declared mode — not the relay path ignoring the
     * policy. Without this control the assertion above would stay green against a relay that had
     * stopped consulting the forward policy entirely.
     */
    @Test
    @DisplayName("relays an unlisted handshake header on a forward-all route")
    void relaysUnlistedForwardHeaderOnForwardAllRoute() throws Exception {
        // Arrange — the same custom header, against a route that declares neither list
        WebSocket socket = connectWithCustomHeader("/ws-forward-all/room");
        CompletableFuture<String> echoed = new CompletableFuture<>();
        socket.textMessageHandler(echoed::complete);

        // Act
        writeRelayed(socket, "go");
        awaitRelayed(echoed, "the echoed frame to return through the relay");

        // Assert
        assertEquals("leak", upstreamCustomHeader.get(),
                "a route declaring no forward block is forward-all, so the client header crosses");
    }

    @Test
    @DisplayName("reclaims an idle relay after the per-route idle timeout, closing 1001")
    void reclaimsIdleRelay() throws Exception {
        // Arrange — the /ws-idle route has idle_timeout_seconds=1
        WebSocket socket = connect("/ws-idle/room", ALLOWED_ORIGIN);
        CompletableFuture<Short> closeCode = new CompletableFuture<>();
        socket.closeHandler(v -> closeCode.complete(socket.closeStatusCode()));

        // Act + Assert — with no frame in either direction the relay is reclaimed and closed 1001
        assertEquals((short) 1001, Awaits.connect(closeCode, "the idle relay to be reclaimed and closed"),
                "an idle relay is closed with WebSocket code 1001 (Going Away)");
    }

    /**
     * The relay's two route-naming log records — the established INFO and the idle-reclaim WARN — echo
     * the configured route id through {@code RuleSupport.renderForMessage}, so a control character in it
     * is logged as a {@code \\uXXXX} escape and cannot forge a log line (CWE-117).
     */
    @Test
    @DisplayName("renders a control character in the route id escaped in the established and idle-reclaim records")
    void rendersTheRouteIdEscapedInTheRelayRecords() throws Exception {
        // Arrange — the forged route idles after 1s, so one connection drives both records
        WebSocket socket = connect("/ws-forged/room", ALLOWED_ORIGIN);
        CompletableFuture<Short> closeCode = new CompletableFuture<>();
        socket.closeHandler(v -> closeCode.complete(socket.closeStatusCode()));

        // Act — the idle WARN is written before the reclaim closes the client leg
        assertEquals((short) 1001, Awaits.connect(closeCode, "the forged-id relay to be reclaimed and closed"));

        // Assert
        assertRelayRecordEscaped(ApiSheriffLogMessages.INFO.WEBSOCKET_RELAY_ESTABLISHED);
        assertRelayRecordEscaped(ApiSheriffLogMessages.WARN.WEBSOCKET_IDLE_RECLAIM);
    }

    private static void assertRelayRecordEscaped(LogRecord logRecord) {
        String identifier = logRecord.resolveIdentifierString();
        List<String> messages = SheriffDebugCapture.capturedRecords().stream()
                .map(java.util.logging.LogRecord::getMessage)
                .filter(message -> message != null && message.startsWith(identifier)).toList();
        assertAll(identifier,
                () -> assertTrue(messages.stream().anyMatch(message -> message.contains(ESCAPED_ROUTE_ID)),
                        () -> "the record must echo the forged route id escaped: " + messages),
                () -> assertTrue(messages.stream().allMatch(message -> message.chars()
                                .noneMatch(Character::isISOControl)),
                        () -> "the record must carry no raw control character: " + messages));
    }

    @Test
    @DisplayName("keeps a heartbeated relay open past the idle window")
    // NOSONAR java:S2925 - Thread.sleep is load-bearing: the assertion under test is that
    // sub-second real activity, spaced across the real Vert.x idle-timer window, keeps the relay
    // alive; the idle reclaim is a real setTimer, and no virtual clock is available to simulate it.
    @SuppressWarnings("java:S2925")
    void heartbeatKeepsRelayOpen() throws Exception {
        // Arrange — the /ws-idle route idles after 1s; keep it busy with sub-second activity
        WebSocket socket = connect("/ws-idle/room", ALLOWED_ORIGIN);
        CompletableFuture<Void> closed = new CompletableFuture<>();
        socket.closeHandler(closed::complete);

        // Act — three exchanges 400ms apart span past the 1s idle window, each resetting the timer
        for (int i = 0; i < 3; i++) {
            CompletableFuture<String> echoed = new CompletableFuture<>();
            socket.textMessageHandler(echoed::complete);
            writeRelayed(socket, "beat-" + i);
            awaitRelayed(echoed, "the heartbeat frame to be echoed");
            Thread.sleep(400);
        }

        // Assert — activity kept the relay alive; it was never reclaimed
        assertFalse(closed.isDone(), "a heartbeated relay is not reclaimed while activity continues");
    }

    /**
     * A pong is relay activity: the relay sets no pong handler, so a received pong resets the idle timer
     * through the frame handler alone. Only pongs cross the relay here, spaced across more than the
     * route's one-second idle bound, so a relay that did not count them would have been reclaimed
     * ({@link #reclaimsIdleRelay}).
     */
    @Test
    @DisplayName("keeps a relay open past the idle window when only pongs arrive")
    // NOSONAR java:S2925 - Thread.sleep is load-bearing for the same reason as heartbeatKeepsRelayOpen: the
    // idle reclaim is a real Vert.x setTimer and only real elapsed time between the pongs exercises it.
    @SuppressWarnings("java:S2925")
    void pongResetsTheIdleTimer() throws Exception {
        // Arrange — the /ws-idle route idles after 1s
        WebSocket socket = connect("/ws-idle/room", ALLOWED_ORIGIN);
        CompletableFuture<Void> closed = new CompletableFuture<>();
        socket.closeHandler(closed::complete);

        // Act — four unsolicited pongs 400ms apart span 1.6s, past the 1s idle window
        for (int i = 0; i < 4; i++) {
            socket.writeFrame(WebSocketFrame.pongFrame(Buffer.buffer("pong-" + i)));
            Thread.sleep(400);
        }

        // Assert — the pongs kept the relay alive, and it still relays data
        assertFalse(closed.isDone(), "a relay receiving only pongs is not reclaimed");
        CompletableFuture<String> echoed = new CompletableFuture<>();
        socket.textMessageHandler(echoed::complete);
        writeRelayed(socket, "after-pongs");
        assertEquals("after-pongs", awaitRelayed(echoed, "a data frame to echo after the pongs"));
    }

    /**
     * The admission permit a WebSocket request acquires at the edge is held for the relay's whole
     * lifetime, because a completed upgrade takes the connection over and the HTTP end handler never
     * fires. These tests drive {@link WebSocketRelayStage#relay} directly — bypassing the edge, so the
     * release callback is a plain counter rather than a private semaphore — and pin that it runs
     * exactly once on each teardown path, and not at all on the path the edge still releases itself.
     */
    @Nested
    @DisplayName("admission-release callback — exactly once per relay teardown")
    class AdmissionReleaseCallback {

        @Test
        @DisplayName("releases exactly once when an established relay closes, staying idempotent as both legs tear down")
        void releasesOnceOnEstablishedRelayTeardown() throws Exception {
            // Arrange — a live relay over the stub upstream, with the release callback counted
            AtomicInteger releases = new AtomicInteger();
            HttpServer relayServer = startRelayOnlyServer(upstreamPort, releases::incrementAndGet);
            try {
                WebSocket socket = connectTo(relayServer.actualPort());
                CompletableFuture<String> echoed = new CompletableFuture<>();
                socket.textMessageHandler(echoed::complete);
                writeRelayed(socket, "live");
                awaitRelayed(echoed, "the echoed frame to return through the relay");
                assertEquals(0, releases.get(), "an established relay keeps holding its admission permit");

                // Act
                Awaits.teardown(socket.close(), "the relayed WebSocket to close");

                // Assert — closeBoth is re-entered from the upstream leg's close handler once the first
                // pass closed it, so the latch is what keeps the release at exactly one
                awaitReleases(releases, "a graceful close releases the admission permit");
                assertNoFurtherRelease(releases, "the closeBoth latch makes a repeated teardown a no-op");
            } finally {
                Awaits.teardown(relayServer.close(), "the relay-only server to close");
            }
        }

        /**
         * An HTTP/2 request cannot be upgraded to a WebSocket, and Vert.x fails the upgrade without
         * answering it, so the relay's {@code 502} is the only answer the client gets. Without it the
         * stream stays open until the client gives up, while the upstream leg the gateway already
         * upgraded is closed under it.
         */
        @Test
        @DisplayName("HTTP/2: a failed client upgrade is answered 502, closes the upstream leg and releases once")
        void answersBadGatewayWhenTheHttp2ClientUpgradeFails() throws Exception {
            HttpClient http2Client = vertx.createHttpClient(new HttpClientOptions()
                    .setProtocolVersion(HttpVersion.HTTP_2).setHttp2ClearTextUpgrade(false));
            try {
                assertFailedClientUpgrade(http2Client, 502);
            } finally {
                Awaits.teardown(http2Client.close(), "the HTTP/2 client to close");
            }
        }

        /**
         * Vert.x refuses a plain HTTP/1.1 GET as a WebSocket handshake itself, with {@code 400}, before
         * the failure reaches the relay. The relay leaves that answer as it is — the response has ended —
         * and still closes the upstream leg and returns the permit.
         */
        @Test
        @DisplayName("HTTP/1.1: a failed client upgrade keeps Vert.x's own 400, closes the upstream leg and releases once")
        void keepsTheOwnRefusalWhenTheHttp11ClientUpgradeFails() throws Exception {
            HttpClient plainClient = vertx.createHttpClient();
            try {
                assertFailedClientUpgrade(plainClient, 400);
            } finally {
                Awaits.teardown(plainClient.close(), "the plain HTTP client to close");
            }
        }

        /**
         * Sends a plain GET — no WebSocket handshake — through {@code client} to a relay-only server whose
         * upstream accepts the upgrade, so the relay reaches its client-upgrade-failure branch, and asserts
         * the client is answered {@code expectedStatus} within the teardown tier, the upstream leg is
         * closed with {@code 1011} and the admission permit is released exactly once.
         */
        private void assertFailedClientUpgrade(HttpClient client, int expectedStatus) throws Exception {
            CompletableFuture<Short> upstreamClose = new CompletableFuture<>();
            HttpServer closeRecordingUpstream = Awaits.connect(vertx.createHttpServer()
                            .webSocketHandler(ws -> ws.closeHandler(
                                    v -> upstreamClose.complete(ws.closeStatusCode())))
                            .listen(0, LoopbackHost.ADDRESS),
                    "the close-recording stub upstream to start listening");
            AtomicInteger releases = new AtomicInteger();
            HttpServer relayServer = startRelayOnlyServer(closeRecordingUpstream.actualPort(),
                    releases::incrementAndGet);
            try {
                // The answer counts only once its body has ended: a status head on a response left open
                // would still leave the client waiting.
                Future<Integer> answered = client.request(HttpMethod.GET, relayServer.actualPort(),
                        LoopbackHost.ADDRESS, "/relay").compose(request -> request.send()
                        .compose((HttpClientResponse response) ->
                                response.body().map(_ -> response.statusCode())));

                // The answer is written as the upgrade fails, so a short deadline separates it from a
                // client left waiting for its own timeout.
                Awaits.until(answered::isComplete, "the failed client upgrade to be answered",
                        Awaits.TEARDOWN_CEILING_SECONDS);
                assertTrue(answered.succeeded(), () -> "the request to be answered, not failed: " + answered.cause());
                assertEquals(expectedStatus, answered.result(), "the answer to a failed client upgrade");
                assertEquals((short) 1011, Awaits.connect(upstreamClose, "the upstream leg to be closed"),
                        "the already-upgraded upstream leg is closed with 1011");
                awaitReleases(releases, "the client-upgrade-failure branch releases the admission permit");
                assertNoFurtherRelease(releases, "the upgrade-failure branch releases exactly once");
            } finally {
                Awaits.teardown(relayServer.close(), "the relay-only server to close");
                Awaits.teardown(closeRecordingUpstream.close(), "the close-recording stub upstream to close");
            }
        }

        @Test
        @DisplayName("fires once on an upstream-dial failure, whose answer may meet a response that has ended already")
        void releasesOnUpstreamDialFailure() throws Exception {
            // Arrange — the route points at a closed port, so the dial fails before any upgrade
            AtomicInteger releases = new AtomicInteger();
            HttpServer relayServer = startRelayOnlyServer(deadPort, releases::incrementAndGet);
            try {
                // Act
                ExecutionException failure = assertThrows(ExecutionException.class,
                        () -> connectTo(relayServer.actualPort()));

                // Assert — the dial-failure path ends the HTTP response, and the edge's end handler then
                // releases the permit. A client that left during the dial ended the response before, so
                // that end handler ran before the relay permit was recorded and no further end follows:
                // the relay therefore releases as well, through the same idempotent guard.
                assertInstanceOf(UpgradeRejectedException.class, failure.getCause());
                // The answer is written before the release runs, so the count is awaited, not read.
                awaitReleases(releases, "the dial-failure path releases the admission itself, once");
            } finally {
                Awaits.teardown(relayServer.close(), "the relay-only server to close");
            }
        }

        private WebSocket connectTo(int port) throws Exception {
            relayTimeline.startUpgrade();
            return Awaits.connect(wsClient.connect(relayOnlyOptions(port)),
                    "the WebSocket upgrade against the relay-only server");
        }
    }

    /**
     * The answer the relay writes when the upstream dial fails, before any client upgrade, ends through
     * the edge's one end rule ({@code ResponseEnds.endResponse}) like every other answer the edge writes
     * itself. On an HTTP/2 request whose body is still open that rule ends the response and then resets
     * the stream with {@code NO_ERROR}; a bare end would leave the stream half-open, so no reset would
     * ever arrive. Driven over a relay-only server whose route dials a closed port, so the dial-failure
     * branch is reached directly, or an upstream refusing the upgrade, so the relayed refusal is.
     */
    @Nested
    @DisplayName("pre-upgrade failure answer — ended through the one end rule")
    class PreUpgradeFailureEnd {

        @Test
        @DisplayName("HTTP/2 with an open body: the dial-failure 502 arrives whole, then a NO_ERROR reset")
        void dialFailureAnswerOnAnOpenHttp2BodyIsFollowedByANoErrorReset() throws Exception {
            assertAnsweredWholeThenResetNoError(deadPort, 502);
        }

        /**
         * The upstream answers the handshake itself, with a status other than {@code 101}: the relay
         * relays that status verbatim, and the answer passes the same end rule as the dial failure's.
         */
        @Test
        @DisplayName("HTTP/2 with an open body: an upstream's refusal of the upgrade is relayed whole, then a NO_ERROR reset")
        void relayedUpstreamRefusalOnAnOpenHttp2BodyIsFollowedByANoErrorReset() throws Exception {
            int refusal = 403;
            HttpServer refusingUpstream = Awaits.connect(vertx.createHttpServer()
                            .requestHandler(request -> request.response().setStatusCode(refusal).end())
                            .listen(0, LoopbackHost.ADDRESS),
                    "the upgrade-refusing stub upstream to start listening");
            try {
                assertAnsweredWholeThenResetNoError(refusingUpstream.actualPort(), refusal);
            } finally {
                Awaits.teardown(refusingUpstream.close(), "the upgrade-refusing stub upstream to close");
            }
        }

        /**
         * Opens an HTTP/2 upgrade attempt whose body stays open against a relay-only server dialing
         * {@code upstreamTargetPort}, and asserts the answer arrives whole with {@code expectedStatus} and
         * the stream is then reset with {@code NO_ERROR}.
         */
        private void assertAnsweredWholeThenResetNoError(int upstreamTargetPort, int expectedStatus) throws Exception {
            HttpServer relayServer = startRelayOnlyServer(upstreamTargetPort, UNOBSERVED_ADMISSION_RELEASE);
            HttpClient http2Client = vertx.createHttpClient(new HttpClientOptions()
                    .setProtocolVersion(HttpVersion.HTTP_2).setHttp2ClearTextUpgrade(false));
            try {
                HttpClientRequest request = Awaits.connect(http2Client.request(HttpMethod.POST,
                        relayServer.actualPort(), LoopbackHost.ADDRESS, "/relay"), "the HTTP/2 request to open");
                CompletableFuture<Throwable> streamEnd = new CompletableFuture<>();
                request.exceptionHandler(streamEnd::complete);
                Future<Integer> answered = request.response()
                        .compose(response -> response.body().map(body -> response.statusCode()));

                Awaits.connect(request.setChunked(true).write(Generators.letterStrings(8, 16).next()),
                        "the first part of the body to be sent, leaving the body open");
                int status = Awaits.connect(answered, "the pre-upgrade answer to arrive whole");
                Throwable reset = Awaits.connect(streamEnd, "the relay's answer to reset the open stream");

                assertAll("the pre-upgrade answer to an open HTTP/2 body",
                        () -> assertEquals(expectedStatus, status, "the answer the relay writes before any upgrade"),
                        () -> assertEquals(0L, assertInstanceOf(StreamResetException.class, reset).getCode(),
                                "the stream must be reset with NO_ERROR after the answer"));
            } finally {
                Awaits.teardown(http2Client.close(), "the HTTP/2 client to close");
                Awaits.teardown(relayServer.close(), "the relay-only server to close");
            }
        }
    }

    /**
     * A frame that reaches a relay leg the instant that leg is upgraded must survive until the relay has
     * installed its handlers. Both cases run over a relay-only server whose stage defers every relay's
     * wiring by {@link #DEFERRED_WIRING_MILLIS} — a fixed stand-in for any scheduling gap between a
     * leg's upgrade and the installation of its frame handler — and whose router handler hands
     * {@link WebSocketRelayStage#relay} to the fixture's virtual-thread executor, mirroring the edge's
     * own hop off the event loop.
     * <p>
     * The first frame on each leg is written with no gap after that leg's {@code 101}: the client writes
     * inside its own upgrade-completion callback, and the upstream greets from inside its own accept
     * callback. A frame the relay drops is never delivered, so a loss surfaces as the connect-tier await
     * timing out rather than as a wrong value.
     */
    @Nested
    @DisplayName("early frame — a frame sent the instant a leg is upgraded survives until the relay is wired")
    class EarlyFrame {

        /** How long the stage under test defers each relay's wiring once both legs are upgraded. */
        private static final long DEFERRED_WIRING_MILLIS = 500;

        @Test
        @DisplayName("relays a client frame written inside the client's own upgrade callback")
        void relaysClientFrameWrittenOnUpgrade() throws Exception {
            // Arrange — the relay dials the setUp echo upstream
            String frame = Generators.letterStrings(1, 32).next();
            HttpServer relayServer = startDeferredWiringRelayServer(upstreamPort);
            try {
                CompletableFuture<String> echoed = new CompletableFuture<>();
                relayTimeline.startUpgrade();

                // Act — the first frame leaves the client inside its upgrade callback, with no gap
                wsClient.connect(relayOnlyOptions(relayServer.actualPort()))
                        .onSuccess(socket -> {
                            socket.textMessageHandler(echoed::complete);
                            writeRelayed(socket, frame);
                        })
                        .onFailure(echoed::completeExceptionally);

                // Assert — the frame crosses the relay to the echo upstream and comes back
                assertEquals(frame, awaitRelayed(echoed,
                        "the client's first frame, written in its upgrade callback, to echo through the relay"));
            } finally {
                Awaits.teardown(relayServer.close(), "the deferred-wiring relay server to close");
            }
        }

        @Test
        @DisplayName("relays an upstream greeting written the instant the upstream accepts the upgrade")
        void relaysUpstreamGreetingWrittenOnAccept() throws Exception {
            // Arrange — an upstream that speaks first: it greets from inside its own accept callback
            String greeting = Generators.letterStrings(1, 32).next();
            HttpServer greetingServer = Awaits.connect(vertx.createHttpServer()
                            .requestHandler(request -> request.toWebSocket()
                                    .onSuccess(upstreamSide -> upstreamSide.writeTextMessage(greeting)))
                            .listen(0, LoopbackHost.ADDRESS),
                    "the greeting stub upstream to start listening");
            try {
                HttpServer relayServer = startDeferredWiringRelayServer(greetingServer.actualPort());
                try {
                    CompletableFuture<String> greeted = new CompletableFuture<>();
                    relayTimeline.startUpgrade();

                    // Act — the client only listens; the upstream's greeting is the first frame on the relay
                    wsClient.connect(relayOnlyOptions(relayServer.actualPort()))
                            .onSuccess(socket -> socket.textMessageHandler(greeted::complete))
                            .onFailure(greeted::completeExceptionally);

                    // Assert — the greeting crosses the relay to the client
                    assertEquals(greeting, awaitRelayed(greeted,
                            "the upstream's greeting, written on accept, to reach the client"));
                } finally {
                    Awaits.teardown(relayServer.close(), "the deferred-wiring relay server to close");
                }
            } finally {
                Awaits.teardown(greetingServer.close(), "the greeting stub upstream to close");
            }
        }

        /**
         * A {@link WebSocketRelayStageTest#startHoppingRelayServer hopping relay server} whose stage
         * defers every relay's wiring by {@link #DEFERRED_WIRING_MILLIS} on the relay's own Vert.x context.
         */
        private HttpServer startDeferredWiringRelayServer(int upstreamTargetPort) throws Exception {
            return startHoppingRelayServer(upstreamTargetPort, relayUpstreamClient,
                    wiring -> vertx.setTimer(DEFERRED_WIRING_MILLIS, timerId -> wiring.run()), thread -> {
                        // this fixture observes frames, not threads
                    });
        }

    }

    /**
     * A relay opened with a session ends with it. Each case opens a real WebSocket through a relay-only
     * server whose relay is tracked in a {@link SessionRelayRegistry}, and reads the close frame both
     * ends receive: the client from its own socket, the upstream from the stub's accepted socket.
     * <p>
     * The cases that end a relay stand beside the ones that must not: a relay of another session keeps
     * relaying, and a relay closed by its client is deregistered and is not closed a second time when
     * its session's expiry comes. The admission-release callback handed to the stage releases the
     * tracking handle as the edge's own release does, so the registry's entry count is the observable
     * for "nothing is left behind".
     */
    @Nested
    @DisplayName("session-bound relay — closed with 1008 when its session ends")
    class SessionBoundRelay {

        private static final short SESSION_ENDED_CODE = 1008;
        private static final String SESSION_ENDED_REASON = "session ended";
        private static final Duration FAR_EXPIRY = Duration.ofHours(1);

        private final SessionRelayRegistry registry = new SessionRelayRegistry(8, Clock.systemUTC());
        private final List<String> upstreamReceived = new CopyOnWriteArrayList<>();
        private final List<Closed> upstreamCloses = new CopyOnWriteArrayList<>();
        private final AtomicInteger admissionReleases = new AtomicInteger();
        private HttpServer recordingUpstream;

        @BeforeEach
        void startRecordingUpstream() throws Exception {
            recordingUpstream = Awaits.connect(vertx.createHttpServer()
                            .requestHandler(request -> request.toWebSocket().onSuccess(accepted -> {
                                accepted.textMessageHandler(text -> {
                                    upstreamReceived.add(text);
                                    accepted.writeTextMessage(text);
                                });
                                accepted.closeHandler(v -> upstreamCloses.add(
                                        new Closed(accepted.closeStatusCode(), accepted.closeReason())));
                            }))
                            .listen(0, LoopbackHost.ADDRESS),
                    "the close-recording stub upstream to start listening");
        }

        @AfterEach
        void stopRecordingUpstream() throws Exception {
            Awaits.teardown(recordingUpstream.close(), "the close-recording stub upstream to close");
        }

        @Test
        @DisplayName("closes both legs with 1008 'session ended' when the session's end is reported from another thread")
        void closesBothLegsWhenSessionEnds() throws Exception {
            String sessionId = Generators.letterStrings(8, 16).next();
            SessionRelayRegistry.Tracked tracked = track(sessionId, FAR_EXPIRY);
            HttpServer relayServer = relayServerFor(tracked);
            try {
                RelayClient client = new RelayClient(relayServer.actualPort(), "before-the-end");
                assertEquals("before-the-end", Awaits.connect(client.firstMessage, "the relay to echo a frame"),
                        "precondition: the relay is open and relaying");
                assertEquals(1, registry.size(), "precondition: the relay is tracked");

                registry.sessionEnded(sessionId);

                Closed clientClose = Awaits.connect(client.closed, "the client leg to be closed");
                Closed upstreamClose = awaitUpstreamClose();
                assertAll("both legs carry the session-end close",
                        () -> assertEquals(new Closed(SESSION_ENDED_CODE, SESSION_ENDED_REASON), clientClose),
                        () -> assertEquals(new Closed(SESSION_ENDED_CODE, SESSION_ENDED_REASON), upstreamClose),
                        () -> assertEquals(1, admissionReleases.get(), "the admission permit is returned once"),
                        () -> assertEquals(0, registry.size(), "no tracking entry is left behind"));
            } finally {
                Awaits.teardown(relayServer.close(), "the relay-only server to close");
            }
        }

        @Test
        @DisplayName("leaves the relay of another session open")
        void leavesRelayOfAnotherSessionOpen() throws Exception {
            String endedSession = "ended-" + Generators.letterStrings(8, 16).next();
            String liveSession = "live-" + Generators.letterStrings(8, 16).next();
            HttpServer endedRelay = relayServerFor(track(endedSession, FAR_EXPIRY));
            HttpServer liveRelay = relayServerFor(track(liveSession, FAR_EXPIRY));
            try {
                RelayClient ended = new RelayClient(endedRelay.actualPort(), "ended-first");
                RelayClient live = new RelayClient(liveRelay.actualPort(), "live-first");
                Awaits.connect(ended.firstMessage, "the first relay to echo a frame");
                Awaits.connect(live.firstMessage, "the second relay to echo a frame");

                registry.sessionEnded(endedSession);
                Awaits.connect(ended.closed, "the ended session's relay to be closed");
                CompletableFuture<String> afterTheEnd = live.nextMessage();
                Awaits.connect(live.socket, "the live relay's client socket").writeTextMessage("still-relayed");

                assertEquals("still-relayed", Awaits.connect(afterTheEnd, "the live relay to keep relaying"),
                        "the relay of a session that did not end keeps relaying");
                assertFalse(live.closed.isDone(), "and its client leg was not closed");
                assertEquals(1, registry.size(), "only the ended session's relay left the registry");
            } finally {
                Awaits.teardown(liveRelay.close(), "the live relay-only server to close");
                Awaits.teardown(endedRelay.close(), "the ended relay-only server to close");
            }
        }

        @Test
        @DisplayName("closes both legs with 1008 when the session's absolute expiry is reached")
        void closesAtAbsoluteExpiry() throws Exception {
            SessionRelayRegistry.Tracked tracked = track(Generators.letterStrings(8, 16).next(),
                    Duration.ofSeconds(2));
            HttpServer relayServer = relayServerFor(tracked);
            try {
                RelayClient client = new RelayClient(relayServer.actualPort(), "before-expiry");
                assertEquals("before-expiry", Awaits.connect(client.firstMessage, "the relay to echo a frame"),
                        "precondition: the relay is open before the session's expiry");

                Closed clientClose = Awaits.connect(client.closed, "the client leg to be closed at expiry");

                assertEquals(new Closed(SESSION_ENDED_CODE, SESSION_ENDED_REASON), clientClose);
                assertEquals(new Closed(SESSION_ENDED_CODE, SESSION_ENDED_REASON), awaitUpstreamClose());
                assertEquals(1, admissionReleases.get(), "the admission permit is returned once");
                assertEquals(0, registry.size(), "no tracking entry is left behind");
            } finally {
                Awaits.teardown(relayServer.close(), "the relay-only server to close");
            }
        }

        @Test
        @DisplayName("relays not one frame when the session ended while the upstream was being dialed")
        void relaysNothingWhenSessionEndedBeforeWiring() throws Exception {
            String sessionId = Generators.letterStrings(8, 16).next();
            SessionRelayRegistry.Tracked tracked = track(sessionId, FAR_EXPIRY);
            registry.sessionEnded(sessionId);
            HttpServer relayServer = relayServerFor(tracked);
            try {
                RelayClient client = new RelayClient(relayServer.actualPort(), "must-not-be-relayed");

                Closed clientClose = Awaits.connect(client.closed, "the client leg to be closed at once");

                assertEquals(new Closed(SESSION_ENDED_CODE, SESSION_ENDED_REASON), clientClose);
                assertEquals(new Closed(SESSION_ENDED_CODE, SESSION_ENDED_REASON), awaitUpstreamClose());
                assertAll("nothing passed through the relay",
                        () -> assertEquals(List.of(), List.copyOf(upstreamReceived),
                                "the frame the client sent on open never reached the upstream"),
                        () -> assertEquals(List.of(), List.copyOf(client.received)),
                        () -> assertEquals(1, admissionReleases.get(), "the admission permit is returned once"));
            } finally {
                Awaits.teardown(relayServer.close(), "the relay-only server to close");
            }
        }

        @Test
        @DisplayName("relays not one frame when the session's expiry had passed before the relay was wired")
        void relaysNothingWhenExpiryPassedBeforeWiring() throws Exception {
            SessionRelayRegistry.Tracked tracked = track(Generators.letterStrings(8, 16).next(),
                    Duration.ofSeconds(-1));
            HttpServer relayServer = relayServerFor(tracked);
            try {
                RelayClient client = new RelayClient(relayServer.actualPort(), "must-not-be-relayed");

                Closed clientClose = Awaits.connect(client.closed, "the client leg to be closed at once");

                assertEquals(new Closed(SESSION_ENDED_CODE, SESSION_ENDED_REASON), clientClose);
                assertEquals(new Closed(SESSION_ENDED_CODE, SESSION_ENDED_REASON), awaitUpstreamClose());
                assertEquals(List.of(), List.copyOf(upstreamReceived),
                        "the frame the client sent on open never reached the upstream");
                assertEquals(0, registry.size(), "no tracking entry is left behind");
            } finally {
                Awaits.teardown(relayServer.close(), "the relay-only server to close");
            }
        }

        @Test
        @DisplayName("deregisters a relay its client closed, and does not close it again at the session's expiry")
        void deregistersRelayClosedByItsClient() throws Exception {
            String sessionId = Generators.letterStrings(8, 16).next();
            SessionRelayRegistry.Tracked tracked = track(sessionId, Duration.ofSeconds(2));
            HttpServer relayServer = relayServerFor(tracked);
            try {
                RelayClient client = new RelayClient(relayServer.actualPort(), "before-close");
                Awaits.connect(client.firstMessage, "the relay to echo a frame");
                assertEquals(1, registry.size(), "precondition: the relay is tracked");

                Awaits.connect(Awaits.connect(client.socket, "the client socket").close(),
                        "the client to close its socket");
                Closed upstreamClose = awaitUpstreamClose();
                Awaits.connect(vertx.timer(2500, TimeUnit.MILLISECONDS), "the session's expiry to pass");
                registry.sessionEnded(sessionId);

                assertAll("a client-closed relay is gone, once",
                        () -> assertEquals((short) 1000, upstreamClose.code(),
                                "the upstream leg carries the client's own close, not the session-end close"),
                        () -> assertEquals(1, upstreamCloses.size(), "the upstream leg was closed once"),
                        () -> assertEquals(1, admissionReleases.get(), "the admission permit is returned once"),
                        () -> assertEquals(0, registry.size(), "the entry count is back at zero"));
            } finally {
                Awaits.teardown(relayServer.close(), "the relay-only server to close");
            }
        }

        private SessionRelayRegistry.Tracked track(String sessionId, Duration untilExpiry) {
            return registry.track(sessionId, Instant.now().plus(untilExpiry)).orElseThrow();
        }

        /**
         * A relay-only server whose one relay is tracked under {@code tracked}. Its admission release
         * counts itself and releases the handle, as the edge's own release does.
         */
        private HttpServer relayServerFor(SessionRelayRegistry.Tracked tracked) throws Exception {
            return startRelayOnlyServer(recordingUpstream.actualPort(), () -> {
                admissionReleases.incrementAndGet();
                tracked.release();
            }, RelayObserver.NO_OP, () -> tracked);
        }

        /** Waits for the stub upstream to report the close of the relay's upstream leg. */
        private Closed awaitUpstreamClose() throws Exception {
            CompletableFuture<Closed> observed = new CompletableFuture<>();
            long timer = vertx.setPeriodic(10, id -> {
                if (!upstreamCloses.isEmpty()) {
                    observed.complete(upstreamCloses.getFirst());
                }
            });
            try {
                return Awaits.connect(observed, "the upstream leg to be closed");
            } finally {
                vertx.cancelTimer(timer);
            }
        }

        /** One client of a relay-only server: what it received and how its socket was closed. */
        private final class RelayClient {

            private final CompletableFuture<WebSocket> socket = new CompletableFuture<>();
            private final CompletableFuture<Closed> closed = new CompletableFuture<>();
            private final CompletableFuture<String> firstMessage = new CompletableFuture<>();
            private final List<String> received = new CopyOnWriteArrayList<>();
            private final AtomicReference<CompletableFuture<String>> next = new AtomicReference<>();

            /** Opens the socket and writes {@code sendOnOpen} from the upgrade's own callback. */
            RelayClient(int port, String sendOnOpen) {
                relayTimeline.startUpgrade();
                wsClient.connect(relayOnlyOptions(port))
                        .onSuccess(opened -> {
                            opened.textMessageHandler(text -> {
                                received.add(text);
                                firstMessage.complete(text);
                                CompletableFuture<String> awaited = next.getAndSet(null);
                                if (awaited != null) {
                                    awaited.complete(text);
                                }
                            });
                            opened.closeHandler(v -> closed.complete(
                                    new Closed(opened.closeStatusCode(), opened.closeReason())));
                            opened.writeTextMessage(sendOnOpen);
                            socket.complete(opened);
                        })
                        .onFailure(failure -> {
                            socket.completeExceptionally(failure);
                            closed.completeExceptionally(failure);
                            firstMessage.completeExceptionally(failure);
                        });
            }

            /** The next text message this client receives after this call. */
            CompletableFuture<String> nextMessage() {
                CompletableFuture<String> awaited = new CompletableFuture<>();
                next.set(awaited);
                return awaited;
            }
        }
    }

    /** How one end of a WebSocket saw it closed. */
    private record Closed(@Nullable Short code, @Nullable String reason) {
    }

    /**
     * A received pong is control traffic, not data. Vert.x hands a pong that reaches a relay leg to
     * that leg's frame handler, so the relay has to forward it as a pong itself. Were it to fall through to the data path, the other leg would receive it as a binary
     * message, and it would take the direction's single first-data-frame report away from the first
     * real data frame.
     * <p>
     * The stub upstream here sends an unsolicited pong the instant it accepts the upgrade — so it is the
     * first frame on the upstream leg — and a text greeting only when the test signals it. The relay
     * reports a data frame before writing it, so a pong it had reported would be on record before the
     * client could receive it.
     */
    @Nested
    @DisplayName("pong relay — a received pong is forwarded as a pong, never as data")
    class PongRelay {

        @Test
        @DisplayName("forwards an upstream pong as a pong that takes no first-data-frame report")
        void forwardsUpstreamPongAsPongWithoutDataFrameReport() throws Exception {
            // Arrange — an upstream that sends a pong on accept and greets only when signalled
            String pongPayload = Generators.letterStrings(1, 32).next();
            String greeting = Generators.letterStrings(1, 32).next();
            CompletableFuture<ServerWebSocket> upstreamSide = new CompletableFuture<>();
            HttpServer pongServer = Awaits.connect(vertx.createHttpServer()
                            .requestHandler(request -> request.toWebSocket().onSuccess(accepted -> {
                                accepted.writeFrame(WebSocketFrame.pongFrame(Buffer.buffer(pongPayload)));
                                upstreamSide.complete(accepted);
                            }))
                            .listen(0, LoopbackHost.ADDRESS),
                    "the pong-first stub upstream to start listening");
            try {
                HttpServer relayServer = startRelayOnlyServer(pongServer.actualPort(), UNOBSERVED_ADMISSION_RELEASE);
                try {
                    List<WebSocketFrameType> clientFrameTypes = new CopyOnWriteArrayList<>();
                    CompletableFuture<WebSocketFrameType> firstFrameType = new CompletableFuture<>();
                    CompletableFuture<String> pongReceived = new CompletableFuture<>();
                    CompletableFuture<String> greeted = new CompletableFuture<>();
                    relayTimeline.startUpgrade();

                    // Act — the client only listens; the upstream's pong is the first frame on the relay
                    wsClient.connect(relayOnlyOptions(relayServer.actualPort()))
                            .onSuccess(socket -> {
                                socket.pongHandler(data -> pongReceived.complete(data.toString(StandardCharsets.UTF_8)));
                                socket.frameHandler(frame -> {
                                    clientFrameTypes.add(frame.type());
                                    firstFrameType.complete(frame.type());
                                    if (frame.isText()) {
                                        greeted.complete(frame.textData());
                                    }
                                });
                            })
                            .onFailure(failure -> {
                                firstFrameType.completeExceptionally(failure);
                                pongReceived.completeExceptionally(failure);
                                greeted.completeExceptionally(failure);
                            });

                    // Assert (a) — the pong reached the client as a pong, and nothing arrived as binary data
                    assertEquals(WebSocketFrameType.PONG,
                            awaitRelayed(firstFrameType, "the upstream's pong to reach the client"),
                            "the first frame the client receives is the upstream's pong, not a data frame");
                    assertEquals(pongPayload, awaitRelayed(pongReceived, "the client's pong handler to fire"),
                            "the client's pong handler receives the upstream's pong payload");
                    assertEquals(List.of(WebSocketFrameType.PONG), List.copyOf(clientFrameTypes),
                            "the relayed pong reaches the client once, and never as a binary frame");

                    // Assert (b) — the pong took no first-data-frame report
                    assertEquals(0, relayTimeline.reportCount(Direction.UPSTREAM_TO_CLIENT),
                            "a relayed pong is not reported as the direction's first data frame");

                    // Act — the upstream now sends its first data frame
                    Awaits.connect(upstreamSide, "the pong-first upstream to accept the relay's upgrade")
                            .writeTextMessage(greeting);

                    // Assert (c) — the greeting is relayed and is the one first-data-frame report
                    assertEquals(greeting, awaitRelayed(greeted, "the upstream's greeting to reach the client"));
                    assertAll("the greeting, not the pong, is the direction's first data frame",
                            () -> assertEquals(1, relayTimeline.reportCount(Direction.UPSTREAM_TO_CLIENT),
                                    "exactly one first-data-frame report is recorded towards the client"),
                            () -> assertEquals(List.of(WebSocketFrameType.PONG, WebSocketFrameType.TEXT),
                                    List.copyOf(clientFrameTypes),
                                    "the client received the pong and then the greeting, and no binary frame"));
                } finally {
                    Awaits.teardown(relayServer.close(), "the relay-only server to close");
                }
            } finally {
                Awaits.teardown(pongServer.close(), "the pong-first stub upstream to close");
            }
        }
    }

    /**
     * A forwarded control frame is held to the same write-queue bound as a data frame. Vert.x's
     * {@code writeQueueFull()} is a flow-control signal, not a limit — {@code writeFrame} keeps queueing
     * — so a relay that checked it only after data frames would let a peer throttled on data switch to
     * pings or unsolicited pongs and grow the other leg's write queue without bound.
     * <p>
     * The relay dials through a {@link WebSocketRelayStageTest#decoratingDialer dialer} whose upstream leg reports a full write
     * queue and records every frame the relay writes to it. A relay that applies backpressure after a
     * control frame installs its drain handler on that leg right after writing the frame; one that does
     * not never installs it, so the await on the drain handler times out. The client's frame is the only
     * frame the relay writes to the upstream leg, so the recorded writes name the frame the backpressure
     * followed.
     */
    @Nested
    @DisplayName("control-frame backpressure — a relayed ping or pong pauses the source while the target's write queue is full")
    class ControlFrameBackpressure {

        @Test
        @DisplayName("applies write-queue backpressure after relaying a client ping to the upstream")
        void appliesBackpressureAfterRelayingPing() throws Exception {
            assertEquals(List.of(WebSocketFrameType.PING),
                    backpressuredWritesAfter(WebSocketFrame.pingFrame(Buffer.buffer(
                            Generators.letterStrings(1, 32).next()))),
                    "the relay waits for the upstream leg to drain right after forwarding the ping");
        }

        @Test
        @DisplayName("applies write-queue backpressure after relaying an unsolicited client pong to the upstream")
        void appliesBackpressureAfterRelayingPong() throws Exception {
            assertEquals(List.of(WebSocketFrameType.PONG),
                    backpressuredWritesAfter(WebSocketFrame.pongFrame(Buffer.buffer(
                            Generators.letterStrings(1, 32).next()))),
                    "the relay waits for the upstream leg to drain right after forwarding the pong");
        }

        /**
         * Sends {@code controlFrame} from the client through a relay whose upstream leg reports a full
         * write queue, and returns the frame types the relay had written to that leg when it installed
         * its drain handler there.
         */
        private List<WebSocketFrameType> backpressuredWritesAfter(WebSocketFrame controlFrame) throws Exception {
            // Arrange — a relay over the setUp echo upstream whose upstream leg reports a full write queue
            CompletableFuture<List<WebSocketFrameType>> drainAwaited = new CompletableFuture<>();
            HttpServer relayServer = startHoppingRelayServer(upstreamPort,
                    decoratingDialer(relayUpstreamClient, leg -> queueFullLeg(leg, drainAwaited)),
                    RelayObserver.NO_OP, thread -> {
                        // this fixture observes the upstream leg, not threads
                    });
            try {
                relayTimeline.startUpgrade();
                WebSocket socket = Awaits.connect(wsClient.connect(relayOnlyOptions(relayServer.actualPort())),
                        "the WebSocket upgrade against the queue-full relay server");

                // Act
                relayTimeline.recordClientWrite();
                socket.writeFrame(controlFrame);

                // Assert — handed back to the caller
                return awaitRelayed(drainAwaited,
                        "the relay to install a drain handler on the full upstream leg after the control frame");
            } finally {
                Awaits.teardown(relayServer.close(), "the queue-full relay server to close");
            }
        }
    }

    /**
     * Pins the threading {@link WebSocketRelayStage}'s Javadoc claims: the relay's wiring and the
     * upstream leg's frame handling run on the client connection's context — the event-loop thread the
     * router handler ran on — whatever thread called {@link WebSocketRelayStage#relay}.
     * <p>
     * The relay-only server records its router handler's thread, captures the client connection's
     * context there and hands {@code relay()} to the fixture's plain virtual-thread executor, which binds
     * no Vert.x context to the calling thread. A relay that hopped onto the calling thread's context
     * instead of the captured one would dial the upstream — and so run the upstream leg's frame handling
     * — on a freshly bound context. Vert.x spreads fresh contexts across its event loops, so a single
     * upgrade could land on the router's loop by coincidence; the test therefore drives
     * {@link #THREAD_IDENTITY_UPGRADES} sequential upgrades and asserts every one of them.
     */
    @Nested
    @DisplayName("threading — wiring and upstream-leg frame handling run on the client connection's event loop")
    class Threading {

        /** Sequential upgrades whose relay threads are each checked against the router handler's thread. */
        private static final int THREAD_IDENTITY_UPGRADES = 4;

        private final AtomicReference<@Nullable Thread> routerThread = new AtomicReference<>();
        private final AtomicReference<@Nullable Thread> wiringThread = new AtomicReference<>();
        private final Set<Thread> upstreamFrameThreads = ConcurrentHashMap.newKeySet();

        @Test
        @DisplayName("runs the relay wiring and the upstream leg's frame handling on the router handler's event-loop thread")
        void runsWiringAndUpstreamFrameHandlingOnTheClientConnectionEventLoop() throws Exception {
            HttpServer relayServer = startThreadRecordingRelayServer();
            try {
                for (int upgrade = 1; upgrade <= THREAD_IDENTITY_UPGRADES; upgrade++) {
                    // Arrange
                    routerThread.set(null);
                    wiringThread.set(null);
                    upstreamFrameThreads.clear();
                    relayTimeline.startUpgrade();
                    String frame = Generators.letterStrings(1, 32).next();
                    WebSocket socket = Awaits.connect(wsClient.connect(relayOnlyOptions(relayServer.actualPort())),
                            "upgrade " + upgrade + " against the thread-recording relay server");
                    CompletableFuture<String> echoed = new CompletableFuture<>();
                    socket.textMessageHandler(echoed::complete);

                    // Act — one frame round-trip: client leg to the echo upstream, upstream leg back
                    writeRelayed(socket, frame);
                    assertEquals(frame, awaitRelayed(echoed,
                            "upgrade " + upgrade + ": the frame to echo through the relay"));

                    // Assert
                    Thread eventLoop = routerThread.get();
                    assertNotNull(eventLoop, "upgrade " + upgrade + ": the router handler recorded its thread");
                    int current = upgrade;
                    assertSame(eventLoop, wiringThread.get(), () -> "upgrade " + current
                            + ": the relay's wiring runs on the client connection's event-loop thread "
                            + eventLoop.getName() + ", not on " + threadName(wiringThread.get()));
                    assertEquals(Set.of(eventLoop), Set.copyOf(upstreamFrameThreads), () -> "upgrade " + current
                            + ": the upstream leg's frame handling runs on the client connection's event-loop thread "
                            + eventLoop.getName() + ", not on " + upstreamFrameThreads.stream()
                            .map(Thread::getName).toList());
                    Awaits.teardown(socket.close(), "upgrade " + upgrade + "'s relayed WebSocket to close");
                }
            } finally {
                Awaits.teardown(relayServer.close(), "the thread-recording relay server to close");
            }
        }

        /**
         * A {@link WebSocketRelayStageTest#startHoppingRelayServer hopping relay server} against the setUp
         * echo upstream that records the thread of its router handler, of every relay's wiring and of its
         * upstream leg's text-frame handling.
         */
        private HttpServer startThreadRecordingRelayServer() throws Exception {
            return startHoppingRelayServer(upstreamPort,
                    decoratingDialer(relayUpstreamClient, leg -> frameThreadRecordingLeg(leg, upstreamFrameThreads)),
                    wiring -> {
                        wiringThread.set(Thread.currentThread());
                        wiring.run();
                    }, routerThread::set);
        }

        private static String threadName(@Nullable Thread thread) {
            return thread == null ? "no thread (the wiring never ran)" : thread.getName();
        }
    }

    /**
     * Wraps the stage's upstream dialer so that every upstream leg it dials is handed to the relay as
     * {@code decorateLeg} returns it. Every call is forwarded to the real dialer unchanged; only the leg
     * a {@code connect} yields is replaced. The relay's frame handlers are private, so the dialer — a
     * constructor argument of the stage — is the one place the upstream leg can be observed without a
     * production seam.
     *
     * @param delegate    the real dialer
     * @param decorateLeg turns each dialed upstream leg into the leg the relay is handed, for example
     *                    {@link #frameThreadRecordingLeg} or {@link #queueFullLeg}
     * @return a dialer handing the relay decorated upstream legs
     */
    private static WebSocketClient decoratingDialer(WebSocketClient delegate, UnaryOperator<WebSocket> decorateLeg) {
        return WebSocketClient.class.cast(Proxy.newProxyInstance(WebSocketClient.class.getClassLoader(),
                new Class<?>[]{WebSocketClient.class}, (proxy, method, args) -> {
                    Object result = invokeOn(delegate, method, args);
                    if ("connect".equals(method.getName()) && result instanceof Future<?> dialed) {
                        return dialed.map(upstreamWs -> decorateLeg.apply(WebSocket.class.cast(upstreamWs)));
                    }
                    return result;
                }));
    }

    /**
     * An upstream leg that records, in {@code frameThreads}, the thread each text frame reaching its
     * frame handler is handled on. Every call is forwarded to the real leg unchanged; only the frame
     * handler the relay installs is decorated.
     *
     * @param delegate     the real leg
     * @param frameThreads receives the thread of every text frame the leg's handler receives
     * @return the thread-recording leg
     */
    private static WebSocket frameThreadRecordingLeg(WebSocket delegate, Set<Thread> frameThreads) {
        return WebSocket.class.cast(Proxy.newProxyInstance(WebSocket.class.getClassLoader(),
                new Class<?>[]{WebSocket.class}, (proxy, method, args) -> {
                    if ("frameHandler".equals(method.getName()) && args != null && args.length == 1
                            && args[0] instanceof Handler<?> handler) {
                        return invokeOn(delegate, method, new Object[]{threadRecording(handler, frameThreads)});
                    }
                    return invokeOn(delegate, method, args);
                }));
    }

    private static <T> Handler<T> threadRecording(Handler<T> handler, Set<Thread> frameThreads) {
        return event -> {
            if (event instanceof WebSocketFrame frame && frame.isText()) {
                frameThreads.add(Thread.currentThread());
            }
            handler.handle(event);
        };
    }

    /**
     * An upstream leg that reports a full write queue and records the type of every frame the relay
     * writes to it. When the relay installs a drain handler on it, {@code drainAwaited} completes with
     * the frame types written so far. Every other call is forwarded to the real leg unchanged, and the
     * drain handler itself is installed on the real leg as well.
     *
     * @param delegate     the real leg
     * @param drainAwaited completed with the frame types written before the first drain handler was installed
     * @return the queue-full leg
     */
    private static WebSocket queueFullLeg(WebSocket delegate,
            CompletableFuture<List<WebSocketFrameType>> drainAwaited) {
        List<WebSocketFrameType> written = new CopyOnWriteArrayList<>();
        return WebSocket.class.cast(Proxy.newProxyInstance(WebSocket.class.getClassLoader(),
                new Class<?>[]{WebSocket.class}, (proxy, method, args) -> {
                    if (args == null || args.length == 0) {
                        return "writeQueueFull".equals(method.getName()) ? Boolean.TRUE
                                : invokeOn(delegate, method, args);
                    }
                    if ("writeFrame".equals(method.getName()) && args[0] instanceof WebSocketFrame frame) {
                        written.add(frame.type());
                    } else if ("drainHandler".equals(method.getName()) && args[0] instanceof Handler<?>) {
                        drainAwaited.complete(List.copyOf(written));
                    }
                    return invokeOn(delegate, method, args);
                }));
    }

    private static @Nullable Object invokeOn(Object delegate, Method method, @Nullable Object @Nullable [] args)
            throws Throwable {
        try {
            return method.invoke(delegate, args);
        } catch (InvocationTargetException wrapped) {
            Throwable cause = wrapped.getCause();
            throw cause != null ? cause : wrapped;
        }
    }

    /**
     * A relay-await timeout reports the relay's wiring-versus-frame timeline, so a relay test that
     * times out says whether its first frame was written before the relay installed its handlers. The
     * first test drives a real timeout through the helper; the second proves the full edge reports
     * into the recorder at all — without it, every full-edge timeline could silently read
     * "never wired".
     */
    @Nested
    @DisplayName("relay timeline — a relay-await timeout says whether the first frame preceded the wiring")
    class RelayTimelineReport {

        /** The bounded wait the forced timeout runs against; the relay's wiring is held well past it. */
        private static final long BOUNDED_AWAIT_MILLIS = 250;

        @Test
        @DisplayName("names a first write that preceded the wiring when a relay await times out")
        void reportsFrameWrittenBeforeHandlerInstalledOnTimeout() throws Exception {
            // Arrange — a relay-only server whose relay wiring is held until the test releases it
            AtomicReference<@Nullable Runnable> heldWiring = new AtomicReference<>();
            HttpServer relayServer = startRelayOnlyServer(upstreamPort, UNOBSERVED_ADMISSION_RELEASE, wiring -> {
                Context relayContext = Vertx.currentContext();
                heldWiring.set(() -> relayContext.runOnContext(v -> wiring.run()));
            });
            try {
                relayTimeline.startUpgrade();
                WebSocket socket = Awaits.connect(wsClient.connect(relayOnlyOptions(relayServer.actualPort())),
                        "the WebSocket upgrade against the wiring-holding relay server");
                CompletableFuture<String> echoed = new CompletableFuture<>();
                socket.textMessageHandler(echoed::complete);
                writeRelayed(socket, Generators.letterStrings(1, 32).next());
                AtomicReference<@Nullable TimeoutException> original = new AtomicReference<>();

                // Act — a real bounded wait on an echo that cannot arrive while the wiring is held
                TimeoutException failure = assertThrows(TimeoutException.class,
                        () -> withRelayTimeline(relayTimeline, () -> {
                            try {
                                return echoed.get(BOUNDED_AWAIT_MILLIS, TimeUnit.MILLISECONDS);
                            } catch (TimeoutException timedOut) {
                                original.set(timedOut);
                                throw timedOut;
                            }
                        }));

                // Assert — the rethrown timeout keeps the original as cause and carries the timeline
                String message = failure.getMessage();
                assertAll("the relay timeline in the timeout message",
                        () -> assertSame(original.get(), failure.getCause(),
                                "the rethrown timeout carries the original timeout as its cause"),
                        () -> assertFalse(message.contains("client first write: none recorded"),
                                () -> "the client's first write is on the timeline: " + message),
                        () -> assertTrue(message.contains("relay wired: never wired"),
                                () -> "the held wiring reads as never wired: " + message),
                        () -> assertTrue(message.contains("first frame " + Direction.CLIENT_TO_UPSTREAM + ": none"),
                                () -> "no frame was relayed towards the upstream: " + message),
                        () -> assertTrue(message.contains("first frame " + Direction.UPSTREAM_TO_CLIENT + ": none"),
                                () -> "no frame was relayed towards the client: " + message),
                        () -> assertTrue(message.contains("verdict: " + FRAME_WRITTEN_BEFORE_HANDLER),
                                () -> "the verdict names the write that preceded the wiring: " + message));
            } finally {
                Runnable wiring = heldWiring.get();
                if (wiring != null) {
                    wiring.run();
                }
                Awaits.teardown(relayServer.close(), "the wiring-holding relay server to close");
            }
        }

        @Test
        @DisplayName("records the wiring and a first relayed frame in each direction for a relay the full edge builds")
        void fullEdgeRelayReportsIntoTheRecorder() throws Exception {
            // Arrange
            WebSocket socket = connect("/ws-open/room", ALLOWED_ORIGIN);
            CompletableFuture<String> echoed = new CompletableFuture<>();
            socket.textMessageHandler(echoed::complete);

            // Act — one frame round-trip through the edge's relay
            writeRelayed(socket, Generators.letterStrings(1, 32).next());
            awaitRelayed(echoed, "the echoed frame to return through the edge's relay");

            // Assert — the edge handed its observer to the relay stage it built
            assertAll("the full edge reports its relay into the recorder",
                    () -> assertTrue(relayTimeline.wasWired(), "the edge's relay reported its wiring"),
                    () -> assertEquals(Set.of(Direction.CLIENT_TO_UPSTREAM, Direction.UPSTREAM_TO_CLIENT),
                            relayTimeline.relayedDirections(),
                            "the edge's relay reported a first relayed frame in both directions"));
        }
    }

    /**
     * The WebSocket path relays no upstream response header: an upstream {@code Set-Cookie} on its
     * {@code 101} or on a refused upgrade never reaches the client, so a header relay added to this path
     * later has to go through the response relay's shared upstream-header predicate. The route carries
     * {@code cookies.allow: all} — the most permissive policy — so a cookie that still does not arrive is
     * the path relaying no header, not the policy refusing it.
     * <p>
     * The upstream is a raw socket server, because it has to write the handshake answer itself: one
     * that accepts with a {@code Set-Cookie} beside its {@code Sec-WebSocket-Accept}, and one that
     * refuses {@code 403} with a {@code Set-Cookie}.
     */
    @Nested
    @DisplayName("upstream Set-Cookie — none reaches the client on an accepted or a refused upgrade")
    class UpstreamSetCookie {

        private static final String SET_COOKIE = "Set-Cookie";
        private static final String UPSTREAM_COOKIE = "upstream=1; Path=/";
        /** The GUID RFC 6455 section 4.2.2 appends to the client key before hashing it. */
        private static final String HANDSHAKE_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

        private final AtomicInteger handshakesSeen = new AtomicInteger();

        /**
         * An accepted upgrade as the client saw it.
         *
         * @param socket  the upgraded WebSocket
         * @param headers a copy of the headers of its {@code 101}
         */
        private record Upgraded(WebSocket socket, MultiMap headers) {
        }

        @Test
        @DisplayName("an accepted upgrade whose 101 carries a Set-Cookie reaches the client without it")
        void acceptedUpgradeRelaysNoUpstreamSetCookie() throws Exception {
            NetServer upstream = startHandshakeAnsweringUpstream(true);
            HttpServer relayServer = startAllowAllRelayServer(upstream.actualPort());
            try {
                // The handshake headers are readable only in the upgrade's own completion, so they are
                // copied there.
                Upgraded upgraded = Awaits.connect(wsClient.connect(relayOnlyOptions(relayServer.actualPort()))
                                .map(socket -> new Upgraded(socket,
                                        MultiMap.caseInsensitiveMultiMap().addAll(socket.headers()))),
                        "the WebSocket upgrade against the relay server");

                assertAll("the client's 101",
                        () -> assertEquals(1, handshakesSeen.get(),
                                "precondition: the upstream answered the handshake with its Set-Cookie"),
                        () -> assertTrue(upgraded.headers().contains("Upgrade"),
                                () -> "precondition: the client's handshake headers were read: " + upgraded.headers()),
                        () -> assertEquals(List.of(), upgraded.headers().getAll(SET_COOKIE),
                                "no upstream Set-Cookie crosses the WebSocket path, even under allow: all"));
                Awaits.teardown(upgraded.socket().close(), "the relayed WebSocket to close");
            } finally {
                Awaits.teardown(relayServer.close(), "the relay server to close");
                Awaits.teardown(upstream.close(), "the raw upstream to close");
            }
        }

        @Test
        @DisplayName("a refused upgrade whose answer carries a Set-Cookie reaches the client without it")
        void refusedUpgradeRelaysNoUpstreamSetCookie() throws Exception {
            NetServer upstream = startHandshakeAnsweringUpstream(false);
            HttpServer relayServer = startAllowAllRelayServer(upstream.actualPort());
            try {
                Future<WebSocket> upgrade = wsClient.connect(relayOnlyOptions(relayServer.actualPort()));
                ExecutionException failure = assertThrows(ExecutionException.class,
                        () -> Awaits.connect(upgrade, "the refused WebSocket upgrade against the relay server"));

                UpgradeRejectedException rejected = assertInstanceOf(UpgradeRejectedException.class,
                        failure.getCause());
                assertAll("the client's refusal",
                        () -> assertEquals(1, handshakesSeen.get(),
                                "precondition: the upstream refused the handshake with its Set-Cookie"),
                        () -> assertEquals(List.of(), rejected.getHeaders().getAll(SET_COOKIE),
                                "no upstream Set-Cookie crosses a refused upgrade either"));
            } finally {
                Awaits.teardown(relayServer.close(), "the relay server to close");
                Awaits.teardown(upstream.close(), "the raw upstream to close");
            }
        }

        /**
         * A raw upstream that answers the first handshake it reads: a {@code 101} carrying a valid
         * {@code Sec-WebSocket-Accept} and a {@code Set-Cookie} when {@code accept}, otherwise a
         * {@code 403} carrying a {@code Set-Cookie}.
         */
        private NetServer startHandshakeAnsweringUpstream(boolean accept) throws Exception {
            return Awaits.connect(vertx.createNetServer().connectHandler(socket -> {
                Buffer received = Buffer.buffer();
                socket.handler(chunk -> {
                    received.appendBuffer(chunk);
                    String head = received.toString(StandardCharsets.ISO_8859_1);
                    if (!head.contains("\r\n\r\n")) {
                        return;
                    }
                    // Answered once; whatever the relay sends after the handshake is not read.
                    socket.handler(ignored -> {
                    });
                    handshakesSeen.incrementAndGet();
                    if (accept) {
                        socket.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n"
                                + "Connection: Upgrade\r\nSec-WebSocket-Accept: " + acceptKey(clientKey(head))
                                + "\r\n" + SET_COOKIE + ": " + UPSTREAM_COOKIE + "\r\n\r\n");
                    } else {
                        socket.write("HTTP/1.1 403 Forbidden\r\n" + SET_COOKIE + ": " + UPSTREAM_COOKIE
                                + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                                .onComplete(written -> socket.close());
                    }
                });
            }).listen(0, LoopbackHost.ADDRESS), "the raw upstream to start listening");
        }

        /** A relay-only server whose route carries {@code cookies.allow: all}. */
        private HttpServer startAllowAllRelayServer(int upstreamTargetPort) throws Exception {
            Route route = relayOnlyRoute("relay-allow-all", upstreamTargetPort).toBuilder()
                    .effectiveCookies(new CookiesConfig(CookieAllow.ALL, null, null)).build();
            WebSocketRelayStage stage = new WebSocketRelayStage(relayUpstreamClient,
                    new UpstreamFailureMapper(new GatewayEventCounter()), new GatewayEventCounter(),
                    relayTimeline.observer(RelayObserver.NO_OP), JudgedHeaders.of(List.of(route)));
            Router router = Router.router(vertx);
            router.route().handler(ctx -> {
                ctx.request().pause();
                stage.relay(ctx, Vertx.currentContext(), route, Map.of(), Map.of(), "/",
                        UNOBSERVED_ADMISSION_RELEASE, SessionRelayRegistry.untracked());
            });
            return Awaits.connect(vertx.createHttpServer().requestHandler(router).listen(0, LoopbackHost.ADDRESS),
                    "the relay server to start listening");
        }

        /** The {@code Sec-WebSocket-Key} of a raw handshake head. */
        private static String clientKey(String head) {
            for (String line : head.split("\r\n")) {
                int colon = line.indexOf(':');
                if (colon > 0 && "Sec-WebSocket-Key".equalsIgnoreCase(line.substring(0, colon).trim())) {
                    return line.substring(colon + 1).trim();
                }
            }
            throw new IllegalStateException("the handshake carries no Sec-WebSocket-Key: " + head);
        }

        /** The {@code Sec-WebSocket-Accept} answering {@code key} (RFC 6455 section 4.2.2). */
        private static String acceptKey(String key) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-1")
                        .digest((key + HANDSHAKE_GUID).getBytes(StandardCharsets.US_ASCII));
                return Base64.getEncoder().encodeToString(digest);
            } catch (NoSuchAlgorithmException missing) {
                throw new IllegalStateException("SHA-1 is a mandatory JDK algorithm", missing);
            }
        }
    }

    @Test
    @DisplayName("an upstream URI that cannot be parsed ends the upgrade at once and returns the permit")
    void unparsableUpstreamUriEndsTheUpgrade() throws Exception {
        CountDownLatch released = new CountDownLatch(1);
        Route route = relayOnlyRoute("unparsable", upstreamServer.actualPort());
        WebSocketRelayStage stage = new WebSocketRelayStage(relayUpstreamClient,
                new UpstreamFailureMapper(new GatewayEventCounter()), new GatewayEventCounter(),
                relayTimeline.observer(RelayObserver.NO_OP), JudgedHeaders.of(List.of(route)));
        Router router = Router.router(vertx);
        router.route().handler(ctx -> {
            ctx.request().pause();
            stage.relay(ctx, Vertx.currentContext(), route, Map.of(), Map.of(), "/a b", released::countDown,
                    SessionRelayRegistry.untracked());
        });
        HttpServer relayServer = Awaits.connect(
                vertx.createHttpServer().requestHandler(router).listen(0, LoopbackHost.ADDRESS),
                "the relay server to start listening");
        try {
            Future<WebSocket> upgrade = wsClient.connect(relayOnlyOptions(relayServer.actualPort()));
            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> Awaits.connect(upgrade, "the answer to an upgrade whose upstream URI does not parse"));

            assertEquals(502, assertInstanceOf(UpgradeRejectedException.class, failure.getCause()).getStatus());
            Awaits.connect(released, "the admission permit to return");
        } finally {
            Awaits.teardown(relayServer.close(), "the relay server to close");
        }
    }

    /**
     * Stands up a front server whose single route hands the request straight to a fresh
     * {@link WebSocketRelayStage} — no edge, no pipeline — so {@code releaseAdmission} is observable as
     * a plain callback instead of the edge's private admission semaphore. The stage runs each relay's
     * wiring immediately and reports into {@link #relayTimeline}.
     */
    private HttpServer startRelayOnlyServer(int upstreamTargetPort, Runnable releaseAdmission) throws Exception {
        return startRelayOnlyServer(upstreamTargetPort, releaseAdmission, RelayObserver.NO_OP);
    }

    /**
     * As {@link #startRelayOnlyServer(int, Runnable)}, with each relay's wiring handed to
     * {@code wiringDelegate}, so a test can hold or defer it.
     */
    private HttpServer startRelayOnlyServer(int upstreamTargetPort, Runnable releaseAdmission,
            RelayObserver wiringDelegate) throws Exception {
        return startRelayOnlyServer(upstreamTargetPort, releaseAdmission, wiringDelegate,
                SessionRelayRegistry::untracked);
    }

    /**
     * As {@link #startRelayOnlyServer(int, Runnable, RelayObserver)}, with each relay opened under the
     * handle {@code sessionRelay} supplies — the handle of the session the upgrade was let through
     * with, or the no-session handle.
     */
    private HttpServer startRelayOnlyServer(int upstreamTargetPort, Runnable releaseAdmission,
            RelayObserver wiringDelegate, Supplier<SessionRelayRegistry.Tracked> sessionRelay) throws Exception {
        Route route = relayOnlyRoute("relay-only", upstreamTargetPort);
        WebSocketRelayStage stage = new WebSocketRelayStage(relayUpstreamClient,
                new UpstreamFailureMapper(new GatewayEventCounter()), new GatewayEventCounter(),
                relayTimeline.observer(wiringDelegate), JudgedHeaders.of(List.of(route)));
        Router router = Router.router(vertx);
        router.route().handler(ctx -> {
            // Mirror GatewayEdgeRoute.handle(): the request stream is paused before the dispatch, so the
            // asynchronous upstream dial cannot race the body being read out from under toWebSocket().
            ctx.request().pause();
            // The router handler runs on the client connection's event loop, so its current context is the
            // one GatewayEdgeRoute.handle() captures and hands the relay.
            stage.relay(ctx, Vertx.currentContext(), route, Map.of(), Map.of(), "/", releaseAdmission,
                    sessionRelay.get());
        });
        return Awaits.connect(
                vertx.createHttpServer().requestHandler(router).listen(0, LoopbackHost.ADDRESS),
                "the relay-only server to start listening");
    }

    /**
     * Stands up a relay-only front server whose router handler pauses the request, hands its own thread
     * to {@code routerThreadSink} and captures the client connection's context on the event loop, then
     * dispatches {@link WebSocketRelayStage#relay} from the fixture's virtual-thread executor — the same
     * pause, capture and hop the edge performs. The stage dials through {@code dialer}, hands each relay's
     * wiring to {@code wiringDelegate} and reports into {@link #relayTimeline}.
     */
    private HttpServer startHoppingRelayServer(int upstreamTargetPort, WebSocketClient dialer,
            RelayObserver wiringDelegate, Consumer<Thread> routerThreadSink) throws Exception {
        Route route = relayOnlyRoute("hopping-relay", upstreamTargetPort);
        WebSocketRelayStage stage = new WebSocketRelayStage(dialer,
                new UpstreamFailureMapper(new GatewayEventCounter()), new GatewayEventCounter(),
                relayTimeline.observer(wiringDelegate), JudgedHeaders.of(List.of(route)));
        Router router = Router.router(vertx);
        router.route().handler(ctx -> {
            ctx.request().pause();
            routerThreadSink.accept(Thread.currentThread());
            // Captured on the event loop, before the hop, exactly as GatewayEdgeRoute.handle() does.
            Context clientContext = Vertx.currentContext();
            virtualThreadExecutor.execute(() -> stage.relay(ctx, clientContext, route, Map.of(), Map.of(),
                    "/", UNOBSERVED_ADMISSION_RELEASE, SessionRelayRegistry.untracked()));
        });
        return Awaits.connect(
                vertx.createHttpServer().requestHandler(router).listen(0, LoopbackHost.ADDRESS),
                "the hopping relay server to start listening");
    }

    /** The unauthenticated WebSocket route a relay-only server hands its stage, dialing loopback {@code port}. */
    private static Route relayOnlyRoute(String id, int upstreamTargetPort) {
        return Route.builder()
                .id(id)
                .protocol(Protocol.WEBSOCKET)
                .match(MatchConfig.builder().pathPrefix("/relay").build())
                .effectiveAuth(AuthConfig.builder().require(Require.NONE).build())
                .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamTargetPort, ""))
                .effectiveWebSocketIdleTimeoutSeconds(300)
                .build();
    }

    private static WebSocketConnectOptions relayOnlyOptions(int port) {
        return new WebSocketConnectOptions().setHost(LoopbackHost.ADDRESS).setPort(port).setURI("/relay");
    }

    /**
     * Writes a text frame the relay under await is expected to forward, recording the client's first
     * write on {@link #relayTimeline}.
     */
    private void writeRelayed(WebSocket socket, String text) {
        relayTimeline.recordClientWrite();
        socket.writeTextMessage(text);
    }

    /**
     * Awaits a frame the relay forwards, on the connect tier. A timeout is rethrown with the relay's
     * wiring-versus-frame timeline appended — see {@link #withRelayTimeline}.
     *
     * @param relayed the future the relayed frame completes
     * @param what    what is being awaited, surfaced verbatim in the timeout diagnostics
     * @return the relayed value
     */
    private <T> T awaitRelayed(CompletableFuture<T> relayed, String what)
            throws InterruptedException, ExecutionException, TimeoutException {
        return withRelayTimeline(relayTimeline, () -> Awaits.connect(relayed, what));
    }

    /**
     * Runs a relay await and, when it times out, rethrows a {@link TimeoutException} whose cause is the
     * original and whose message is the original message plus {@code timeline}'s rendering. Every
     * other outcome passes through unchanged. {@code Awaits} itself stays generic: the timeline is
     * appended here, at the one place that knows a relay is being awaited.
     *
     * @param timeline   the timeline of the relay under await
     * @param relayAwait the await to run
     * @return the awaited value
     */
    private static <T> T withRelayTimeline(RelayTimeline timeline, RelayAwait<T> relayAwait)
            throws InterruptedException, ExecutionException, TimeoutException {
        try {
            return relayAwait.await();
        } catch (TimeoutException timedOut) {
            TimeoutException withTimeline = new TimeoutException(
                    Objects.requireNonNullElse(timedOut.getMessage(), timedOut.toString())
                            + System.lineSeparator() + timeline.render());
            withTimeline.initCause(timedOut);
            throw withTimeline;
        }
    }

    /**
     * An await on a relayed frame.
     *
     * @param <T> the awaited value's type
     */
    @FunctionalInterface
    private interface RelayAwait<T> {

        T await() throws InterruptedException, ExecutionException, TimeoutException;
    }

    /**
     * Records the timeline of the relay under await: the client's first write, the relay's wiring
     * time and its first relayed frame per direction, all as {@link System#nanoTime()} readings.
     * <p>
     * One timeline covers one relay. {@link #startUpgrade()} clears it before each client upgrade, and
     * each relay restarts the relay-side half at its {@code beforeWiring}. That is sound because every
     * test in this class drives its upgrades sequentially: no two relays are ever live against one
     * recorder at once. Thread-safe: the relay reports from an event loop while the test thread records
     * writes and renders.
     */
    private static final class RelayTimeline {

        private final AtomicReference<@Nullable Long> clientFirstWriteAt = new AtomicReference<>();
        private final AtomicReference<@Nullable Long> wiredAt = new AtomicReference<>();
        private final Map<Direction, Long> firstFrameAt = new ConcurrentHashMap<>();
        /** Every first-frame report in arrival order, so a test can count them rather than only see one. */
        private final List<Direction> reports = new CopyOnWriteArrayList<>();

        /** Clears the whole timeline ahead of a new client upgrade. */
        void startUpgrade() {
            clientFirstWriteAt.set(null);
            restartRelay();
        }

        /** Records the client's first write since {@link #startUpgrade()}; later writes are ignored. */
        void recordClientWrite() {
            clientFirstWriteAt.compareAndSet(null, System.nanoTime());
        }

        boolean wasWired() {
            return wiredAt.get() != null;
        }

        Set<Direction> relayedDirections() {
            return Set.copyOf(firstFrameAt.keySet());
        }

        /**
         * The number of first-frame reports the current relay made in {@code direction}.
         *
         * @param direction the direction to count
         * @return the report count — at most one from a correct relay
         */
        int reportCount(Direction direction) {
            return (int) reports.stream().filter(direction::equals).count();
        }

        /**
         * An observer that records into this timeline and hands each relay's wiring to
         * {@code wiringDelegate}.
         *
         * @param wiringDelegate receives the wiring — {@link RelayObserver#NO_OP} runs it immediately
         * @return the recording observer
         */
        RelayObserver observer(RelayObserver wiringDelegate) {
            return new RelayObserver() {

                @Override
                public void beforeWiring(Runnable wiring) {
                    restartRelay();
                    wiringDelegate.beforeWiring(wiring);
                }

                @Override
                public void wired(long nanoTime) {
                    wiredAt.set(nanoTime);
                }

                @Override
                public void frameRelayed(Direction direction, long nanoTime) {
                    reports.add(direction);
                    firstFrameAt.putIfAbsent(direction, nanoTime);
                }
            };
        }

        /**
         * Renders the timeline, each relay event with its offset from the client's first write, and a
         * one-line verdict.
         *
         * @return the rendering, never {@code null}
         */
        String render() {
            Long write = clientFirstWriteAt.get();
            Long wiring = wiredAt.get();
            StringBuilder text = new StringBuilder(256)
                    .append("relay timeline (System.nanoTime; offsets from the client's first write):");
            line(text, "client first write", write == null ? "none recorded" : write + " ns");
            line(text, "relay wired", wiring == null ? "never wired" : at(wiring, write));
            for (Direction direction : Direction.values()) {
                Long frame = firstFrameAt.get(direction);
                line(text, "first frame " + direction, frame == null ? "none" : at(frame, write));
            }
            line(text, "verdict", verdict(write, wiring));
            return text.toString();
        }

        private void restartRelay() {
            wiredAt.set(null);
            firstFrameAt.clear();
            reports.clear();
        }

        private String verdict(@Nullable Long write, @Nullable Long wiring) {
            if (write == null) {
                return "no client write recorded";
            }
            boolean writePrecededWiring = wiring == null || wiring - write > 0;
            if (writePrecededWiring && firstFrameAt.isEmpty()) {
                return FRAME_WRITTEN_BEFORE_HANDLER;
            }
            return "the first write did not precede an unwired relay";
        }

        private static String at(long nanos, @Nullable Long write) {
            if (write == null) {
                return nanos + " ns";
            }
            long offset = nanos - write;
            return nanos + " ns (" + (offset >= 0 ? "+" : "") + offset + " ns)";
        }

        private static void line(StringBuilder text, String label, String value) {
            text.append(System.lineSeparator()).append("  ").append(label).append(": ").append(value);
        }
    }

    private static void awaitReleases(AtomicInteger releases, String message) throws TimeoutException {
        Awaits.until(() -> releases.get() >= 1, message, Awaits.ADMISSION_RELEASE_CEILING_SECONDS);
        assertEquals(1, releases.get(), message);
    }

    // NOSONAR java:S2925 - Thread.sleep is load-bearing and deliberately NOT an Awaits tier: a bounded
    // settle window is the only way to observe that no *further* release lands after the first one on
    // a live event loop. Absence of an event is not pollable — polling would return as soon as the
    // count is 1, which is exactly the state that holds both when nothing further lands and when a
    // second release is still in flight.
    @SuppressWarnings("java:S2925")
    private static void assertNoFurtherRelease(AtomicInteger releases, String message)
            throws InterruptedException {
        Thread.sleep(250);
        assertEquals(1, releases.get(), message);
    }

    /**
     * The failure message for an unexpected upgrade status: what the rejection said, plus who was
     * actually listening on each port this fixture bound.
     * <p>
     * These two halves answer the two halves of the question. {@code Awaits} enriches the
     * {@link ExecutionException} message with the rejected status, the response headers and the body,
     * and header <em>presence</em> is evidence in ONE direction only. {@code WebSocketRelayStage}
     * applies the gateway's stage-0 security headers in {@code onUpstreamFailure} only on the branch
     * where the head has not yet been written, so a rejection carrying them was written by this
     * gateway relaying an upstream's verbatim status — that inference is sound.
     * <p>
     * The converse is NOT sound, and the discriminator must not be read as if it were: the same
     * method returns early when {@code response.ended()}, and falls through to a bare
     * {@code response.end()} when the head was already written, so a rejection the gateway DID
     * render can arrive with no stage-0 headers. A bare rejection therefore means <em>either</em> the
     * connection never reached the gateway <em>or</em> the gateway rendered it past the header
     * branch — the LISTEN report below is what separates those two, and is the reason it is captured
     * in every case rather than only on the bare path.
     * <p>
     * Supplied lazily to {@code assertEquals}, so a green run pays for none of it.
     *
     * @param failure the wrapper the awaited upgrade failed with
     * @return the rendered report, never {@code null}
     */
    private String rejectionReport(ExecutionException failure) {
        return failure.getMessage() + listenOwners(frontPort, upstreamPort, deadPort);
    }

    /**
     * Renders the LISTEN owner of each named port, one line per port.
     * <p>
     * This is a diagnostic, never a gate: it must not throw and must not fail a test, so every
     * failure mode — a missing binary, an I/O error, an overrun of the two-second bound — degrades to
     * a stated note in the report rather than propagating.
     *
     * @param ports the ports to report on
     * @return the rendered report, never {@code null}
     */
    private static String listenOwners(int... ports) {
        StringBuilder report = new StringBuilder(256)
                .append(System.lineSeparator()).append("LISTEN owners:");
        for (int port : ports) {
            report.append(System.lineSeparator()).append("  ").append(port).append(": ")
                    .append(listenOwner(port));
        }
        return report.toString();
    }

    /**
     * Runs {@code lsof -nP -iTCP:<port> -sTCP:LISTEN} against an absolute binary path.
     *
     * @param port the port to report on
     * @return the single-line rendering, or a stated degradation note
     */
    private static String listenOwner(int port) {
        Optional<String> binary = LSOF_BINARIES.stream()
                .filter(candidate -> Files.isExecutable(Path.of(candidate)))
                .findFirst();
        if (binary.isEmpty()) {
            return "lsof unavailable (no executable at " + String.join(" or ", LSOF_BINARIES) + ")";
        }
        try {
            Process process = new ProcessBuilder(binary.get(), "-nP", "-iTCP:" + port, "-sTCP:LISTEN")
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(Duration.ofSeconds(LSOF_TIMEOUT_SECONDS))) {
                process.destroyForcibly();
                return "lsof unavailable (no answer within " + LSOF_TIMEOUT_SECONDS + "s)";
            }
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            return output.isEmpty() ? "no LISTEN owner" : output.replace("\n", " | ");
        } catch (InterruptedException cause) {
            Thread.currentThread().interrupt();
            return "lsof unavailable (interrupted: " + cause + ")";
        } catch (IOException cause) {
            return "lsof unavailable (" + cause + ")";
        }
    }

    /**
     * A {@code require: session} WebSocket route on a cookie-mode gateway, over the full edge.
     * <p>
     * The session stage counts the upgrade as one access and hands the binding's activity cookie to the
     * response cookies. Whether that cookie then reaches the browser on the {@code 101} is a property of
     * the WebSocket relay, so it is read off the wire here rather than assumed: the {@code 101} carries
     * it. The plain HTTP route on the same edge, with the same session cookie, is the control: it shows
     * that the stage did issue an activity cookie for this session at this instant, so what the upgrade
     * response carries is attributable to the upgrade path and not to the stage.
     */
    @Nested
    @DisplayName("session route in cookie mode — the activity cookie and the upgrade response")
    class SessionActivityCookieOnUpgrade {

        private static final String ACTIVITY_COOKIE_PREFIX = SessionCookieCodec.DEFAULT_COOKIE_NAME + "-activity=";
        private static final Duration SESSION_TTL = Duration.ofHours(1);
        private static final Duration IDLE_TIMEOUT = Duration.ofMinutes(30);

        private HttpServer httpUpstream;
        private HttpServer sessionFront;
        private HttpClient httpClient;
        private String sessionCookie;

        @BeforeEach
        void startSessionEdge() throws Exception {
            httpUpstream = Awaits.connect(vertx.createHttpServer()
                    .requestHandler(request -> request.response().end("upstream"))
                    .listen(0, LoopbackHost.ADDRESS), "the stub HTTP upstream server to start listening");

            byte[] key = new byte[32];
            Arrays.fill(key, (byte) 0x11);
            byte[] salt = new byte[32];
            Arrays.fill(salt, (byte) 0x22);
            byte[] activityKey = new byte[32];
            Arrays.fill(activityKey, (byte) 0x44);
            CookieSessionBinding binding = new CookieSessionBinding(
                    new SealedSessionCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME, "https://idp.example.test", "test-client", SESSION_TTL,
                            SealedSessionCookieCodec.DEFAULT_COOKIE_VALUE_BUDGET, new SecretKeySpec(key, "AES"),
                            (byte) 1),
                    salt,
                    new SessionActivityCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME,
                            new SecretKeySpec(activityKey, "AES"), (byte) 2),
                    IDLE_TIMEOUT);
            // The session was bound two minutes ago and carries no activity cookie, so its last access is
            // older than the binding's 60 s interval: the next request let through earns an activity cookie.
            Instant login = Instant.now().minusSeconds(120);
            String setCookie = binding.bind(SessionRecord.builder()
                    .sessionId(SessionRecord.newSessionId())
                    .accessToken(Generators.letterStrings(16, 32).next())
                    .idToken(Generators.letterStrings(16, 32).next())
                    .sub(Generators.letterStrings(8, 16).next())
                    .expiresAt(login.plus(SESSION_TTL))
                    .build(), login).setCookieHeaders().getFirst();
            sessionCookie = setCookie.substring(0, setCookie.indexOf(';'));

            RouteTable table = new RouteTable(List.of(
                    wsRoute("wssession", "/ws-session", Require.SESSION, upstreamPort, Set.of(ALLOWED_ORIGIN), null,
                            positiveListNamingNothing()),
                    ConfigFixtures.route("httpsession", "/http-session")
                            .effectiveAuth(AuthConfig.builder().require(Require.SESSION).build())
                            .securityHeaders(securityHeaders())
                            .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, httpUpstream.actualPort(), ""))
                            .build()));
            GatewayEdgeRoute edge = new GatewayEdgeRoute(table,
                    ConfigFixtures.gateway().securityHeaders(securityHeaders()).build(),
                    EdgeFixtures.singleton(EdgeFixtures.tokenValidator(VALIDATORS)), vertx, virtualThreadExecutor,
                    new EdgeHardeningOptions(), new SheriffMetrics(new SimpleMeterRegistry()),
                    GatewayEdgeRouteBffWiringTest.activeRuntime(binding), EgressTrustProfiles.unconsulted(),
                    PortalEndpoint.inert(), GatewayEdgeRouteBffWiringTest.gatewayJson(),
                    relayTimeline.observer(RelayObserver.NO_OP));
            sessionFront = EdgeFixtures.serve(vertx, edge);
            httpClient = vertx.createHttpClient();
        }

        @AfterEach
        void stopSessionEdge() throws Exception {
            Awaits.teardown(httpClient.close(), "the HTTP client to close");
            Awaits.teardown(sessionFront.close(), "the session edge front server to close");
            Awaits.teardown(httpUpstream.close(), "the stub HTTP upstream server to close");
        }

        private List<String> activityCookiesOf(MultiMap responseHeaders) {
            return responseHeaders.getAll("Set-Cookie").stream()
                    .filter(header -> header.startsWith(ACTIVITY_COOKIE_PREFIX))
                    .toList();
        }

        private List<String> activityCookiesOfProxiedGet() throws Exception {
            return Awaits.connect(httpClient
                    .request(HttpMethod.GET, sessionFront.actualPort(), LoopbackHost.ADDRESS,
                            "/http-session/page")
                    .compose(request -> request.putHeader("Cookie", sessionCookie).send())
                    .map(response -> {
                        assertEquals(200, response.statusCode(), "precondition: the session request is proxied");
                        return activityCookiesOf(response.headers());
                    }), "the proxied response of the HTTP session route");
        }

        private WebSocket upgradeWithSession() throws Exception {
            WebSocketConnectOptions options = new WebSocketConnectOptions()
                    .setHost(LoopbackHost.ADDRESS).setPort(sessionFront.actualPort()).setURI("/ws-session/room")
                    .addHeader("Origin", ALLOWED_ORIGIN).addHeader("Cookie", sessionCookie);
            relayTimeline.startUpgrade();
            return Awaits.connect(wsClient.connect(options), "the WebSocket upgrade to /ws-session/room");
        }

        @Test
        @DisplayName("control: the same session's proxied HTTP response carries the activity cookie")
        void proxiedHttpResponseCarriesTheActivityCookie() throws Exception {
            assertEquals(1, activityCookiesOfProxiedGet().size(),
                    "the stage issued an activity cookie for this session and the edge wrote it");
        }

        @Test
        @DisplayName("an upgrade with a live session is accepted and relays frames")
        void sessionUpgradeIsAcceptedAndRelays() throws Exception {
            WebSocket socket = upgradeWithSession();
            CompletableFuture<String> echoed = new CompletableFuture<>();
            socket.textMessageHandler(echoed::complete);

            writeRelayed(socket, "session-frame");

            assertEquals("session-frame", awaitRelayed(echoed, "the echoed frame to return through the relay"));
        }

        /**
         * Performs the upgrade handshake over a plain TCP socket and returns the response head as the
         * gateway wrote it. The WebSocket client hands a test no handshake response headers once the
         * upgrade has completed, so the {@code 101} is read off the wire instead.
         */
        private List<String> upgradeResponseHeadLines() throws Exception {
            NetClient netClient = vertx.createNetClient();
            try {
                NetSocket socket = Awaits.connect(
                        netClient.connect(sessionFront.actualPort(), LoopbackHost.ADDRESS),
                        "the TCP connection to the session edge");
                CompletableFuture<String> head = new CompletableFuture<>();
                StringBuilder received = new StringBuilder();
                socket.handler(buffer -> {
                    received.append(buffer.toString(StandardCharsets.ISO_8859_1));
                    int endOfHead = received.indexOf("\r\n\r\n");
                    if (endOfHead >= 0) {
                        head.complete(received.substring(0, endOfHead));
                    }
                });
                socket.write(String.join("\r\n",
                        "GET /ws-session/room HTTP/1.1",
                        "Host: " + LoopbackHost.ADDRESS + ":" + sessionFront.actualPort(),
                        "Upgrade: websocket",
                        "Connection: Upgrade",
                        "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==",
                        "Sec-WebSocket-Version: 13",
                        "Origin: " + ALLOWED_ORIGIN,
                        "Cookie: " + sessionCookie,
                        "", ""));
                return List.of(Awaits.connect(head, "the head of the upgrade response").split("\r\n"));
            } finally {
                Awaits.teardown(netClient.close(), "the raw TCP client to close");
            }
        }

        @Test
        @DisplayName("the 101 of a session upgrade carries the activity cookie")
        void upgradeResponseCarriesTheActivityCookie() throws Exception {
            List<String> head = upgradeResponseHeadLines();

            List<String> activityCookies = head.stream()
                    .filter(line -> line.regionMatches(true, 0, "set-cookie:", 0, "set-cookie:".length()))
                    .map(line -> line.substring("set-cookie:".length()).strip())
                    .filter(value -> value.startsWith(ACTIVITY_COOKIE_PREFIX))
                    .toList();

            assertAll("the upgrade response as the gateway wrote it: " + head,
                    () -> assertTrue(head.getFirst().startsWith("HTTP/1.1 101"),
                            "the upgrade is accepted: " + head.getFirst()),
                    () -> assertEquals(1, activityCookies.size(), "the activity cookies on the 101"));
        }

        @Test
        @DisplayName("an upgrade without a session cookie is rejected before the upstream is dialed")
        void upgradeWithoutSessionIsRejected() {
            WebSocketConnectOptions options = new WebSocketConnectOptions()
                    .setHost(LoopbackHost.ADDRESS).setPort(sessionFront.actualPort()).setURI("/ws-session/room")
                    .addHeader("Origin", ALLOWED_ORIGIN);
            int connectsBefore = upstreamConnects.get();

            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> Awaits.connect(wsClient.connect(options), "the unauthenticated upgrade to be rejected"));

            UpgradeRejectedException rejected = assertInstanceOf(UpgradeRejectedException.class, failure.getCause());
            assertEquals(401, rejected.getStatus(), "a session route answers an upgrade without a session 401");
            assertEquals(connectsBefore, upstreamConnects.get(), "the upstream is never dialed");
        }
    }

    private WebSocket connect(String uri, String origin) throws Exception {
        WebSocketConnectOptions options = new WebSocketConnectOptions()
                .setHost(LoopbackHost.ADDRESS).setPort(frontPort).setURI(uri).addHeader("Origin", origin);
        relayTimeline.startUpgrade();
        return Awaits.connect(wsClient.connect(options), "the WebSocket upgrade to " + options.getURI());
    }

    /** Opens a handshake carrying the {@code X-Custom} header the forward-policy assertions key on. */
    private WebSocket connectWithCustomHeader(String uri) throws Exception {
        WebSocketConnectOptions options = new WebSocketConnectOptions()
                .setHost(LoopbackHost.ADDRESS).setPort(frontPort).setURI(uri)
                .addHeader("Origin", ALLOWED_ORIGIN).addHeader("X-Custom", "leak");
        relayTimeline.startUpgrade();
        return Awaits.connect(wsClient.connect(options), "the WebSocket upgrade to " + options.getURI());
    }

    private static SecurityHeadersConfig securityHeaders() {
        return SecurityHeadersConfig.builder()
                .contentTypeNosniff(Boolean.TRUE)
                .frameDeny(Boolean.TRUE)
                .build();
    }

    /**
     * A WebSocket route whose forward posture is declared explicitly rather than left to the default.
     * <p>
     * Every route here declares a positive-list, and the {@code /ws-forward-all} route deliberately
     * does not — the pair is what keeps both postures pinned. Leaving the posture implicit is what
     * made these fixtures silently change meaning when the absent state flipped from nothing-crosses
     * to forward-all, so the posture is now stated at each call site.
     */
    private static Route wsRoute(String id, String pathPrefix, Require require, int upstreamPort,
            Set<String> allowedOrigins, @Nullable Integer idleTimeoutSeconds, @Nullable ForwardConfig forward) {
        return ConfigFixtures.route(id, pathPrefix)
                .protocol(Protocol.WEBSOCKET)
                .effectiveAuth(AuthConfig.builder().require(require).build())
                // Every route here is unanchored, so it resolves the gateway block — exactly what
                // RouteTableBuilder materializes. Stage 2a applies the ROUTE's block after route
                // selection (ADR-0007), so a fixture route carrying none would strip them.
                .securityHeaders(securityHeaders())
                .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamPort, ""))
                .effectiveAllowedOrigins(allowedOrigins)
                .effectiveWebSocketIdleTimeoutSeconds(idleTimeoutSeconds)
                .effectiveForward(forward)
                .build();
    }

    /**
     * A declared-empty positive-list: the route names no forwardable client header, so none crosses.
     * This is the posture these fixtures shipped with, now stated rather than inherited from a
     * default that has since inverted.
     */
    private static ForwardConfig positiveListNamingNothing() {
        return ForwardConfig.builder().headersAllow(List.of()).build();
    }
}
