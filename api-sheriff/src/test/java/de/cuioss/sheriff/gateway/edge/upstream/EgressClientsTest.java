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

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.LogRecord;


import de.cuioss.sheriff.gateway.config.ConfigLogMessages;
import de.cuioss.sheriff.gateway.config.model.EgressTlsConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.edge.assembly.UpstreamTarget;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.EgressTrustProfiles;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import de.cuioss.sheriff.gateway.tls.EgressTrustProfileResolver;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.TestLoggerFactory;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import io.quarkus.tls.TlsConfiguration;
import io.quarkus.tls.TlsConfigurationRegistry;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.Http2Settings;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpConnection;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.PoolOptions;
import io.vertx.core.http.WebSocket;
import io.vertx.core.http.WebSocketClient;
import io.vertx.core.http.WebSocketConnectOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for the pool and connect bounds {@link EgressClients} builds every upstream client with: the
 * queue of attempts waiting for a pooled connection is bounded by the admission cap, never below a
 * floor, and a TCP connect to an upstream is bounded on both client branches. One case pins the boot
 * WARN that names the upstream trust profile, escaped.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@EnableTestLogger
@DisplayName("EgressClients — the wait-queue bound and the dial timeout of every upstream client")
@Tag("isolated-fork")
class EgressClientsTest {

    @ParameterizedTest(name = "admission_cap {0}")
    @ValueSource(ints = {EgressClients.WAIT_QUEUE_FLOOR, 2048, 4096})
    @DisplayName("bounds the wait queue by the admission cap")
    void boundsTheWaitQueueByTheAdmissionCap(int admissionCap) {
        PoolOptions options = EgressClients.poolOptionsFor(admissionCap);

        assertEquals(admissionCap, options.getMaxWaitQueueSize(),
                "no upstream client queues more attempts than the gateway can admit");
    }

    @ParameterizedTest(name = "admission_cap {0}")
    @ValueSource(ints = {1, EgressClients.WAIT_QUEUE_FLOOR - 1})
    @DisplayName("never bounds the wait queue below the floor")
    void neverBoundsTheWaitQueueBelowTheFloor(int admissionCap) {
        PoolOptions options = EgressClients.poolOptionsFor(admissionCap);

        assertEquals(EgressClients.WAIT_QUEUE_FLOOR, options.getMaxWaitQueueSize(),
                "a small admission cap still leaves room for attempts its departed clients left queued");
    }

    @Test
    @DisplayName("bounds the TLS handshake of the default and of the forced-HTTP/2 client, dial and handshake below the connection wait")
    void boundsTheTlsHandshakeOfBothBranches() {
        HttpClientOptions plain = EgressClients.clientOptionsFor(
                new UpstreamTarget("https", "upstream.example", 8443, false), true, null);
        HttpClientOptions forcedHttp2 = EgressClients.clientOptionsFor(
                new UpstreamTarget("https", "upstream.example", 8443, true), true, null);

        assertAll("the TLS handshake timeout of every upstream client",
                () -> assertEquals(EgressClients.UPSTREAM_TLS_HANDSHAKE_TIMEOUT_MILLIS,
                        plain.getSslHandshakeTimeoutUnit().toMillis(plain.getSslHandshakeTimeout()), "the default client"),
                () -> assertEquals(EgressClients.UPSTREAM_TLS_HANDSHAKE_TIMEOUT_MILLIS,
                        forcedHttp2.getSslHandshakeTimeoutUnit().toMillis(forcedHttp2.getSslHandshakeTimeout()),
                        "the forced-HTTP/2 client"),
                () -> assertTrue(EgressClients.UPSTREAM_DIAL_TIMEOUT_MILLIS + EgressClients.UPSTREAM_TLS_HANDSHAKE_TIMEOUT_MILLIS
                        < DispatchStage.UPSTREAM_CONNECTION_WAIT_MILLIS,
                        "a connection the upstream does not establish fails as the upstream's before the connection "
                                + "wait bound ends the attempt as the upstream's timeout"));
    }

    /**
     * CWE-117: {@code egress_tls.upstream_tls_profile} is a free-form configured string, and
     * {@code ApiSheriff-119} names it at boot. The record is written before the profile is resolved, so
     * an unbound name carrying a line feed reaches it — escaped — and the boot is then refused by the
     * resolver, whose own refusal is escaped as well.
     */
    @Test
    @DisplayName("escapes a line feed in the upstream trust-profile name of the in-effect WARN")
    void escapesALineFeedInTheTrustProfileWarning() {
        GatewayConfig gateway = GatewayConfig.builder()
                .version(1)
                .egressTls(new EgressTlsConfig(true, true, "pinned\nApiSheriff-200 forged", true, null))
                .build();
        EgressTrustProfileResolver unbound = new EgressTrustProfileResolver(new TlsConfigurationRegistry() {

            @Override
            public Optional<TlsConfiguration> get(String name) {
                return Optional.empty();
            }

            @Override
            public Optional<TlsConfiguration> getDefault() {
                return Optional.empty();
            }

            @Override
            public void register(String name, TlsConfiguration configuration) {
                throw new UnsupportedOperationException("the egress clients never register");
            }
        });
        Vertx vertx = Vertx.vertx();
        try {
            GatewayException refused = assertThrows(GatewayException.class,
                    () -> new EgressClients(vertx, gateway, unbound, EgressClients.WAIT_QUEUE_FLOOR, 1),
                    "an unbound profile refuses the boot after the in-effect WARN");

            String identifier = ConfigLogMessages.WARN.EGRESS_TRUST_PROFILE_IN_EFFECT.resolveIdentifierString();
            List<String> warnings = TestLoggerFactory.getTestHandler().resolveLogMessages(TestLogLevel.WARN).stream()
                    .map(LogRecord::getMessage)
                    .filter(message -> message != null && message.startsWith(identifier))
                    .toList();
            assertAll("the escaped in-effect WARN",
                    () -> assertEquals(1, warnings.size(), () -> "exactly one in-effect WARN: " + warnings),
                    () -> assertTrue(warnings.getFirst().contains("pinned\\u000AApiSheriff-200 forged"),
                            warnings.getFirst()),
                    () -> assertEquals(-1, warnings.getFirst().indexOf('\n'), "no raw line feed in the WARN"),
                    () -> assertEquals(-1, refused.getMessage().indexOf('\n'), "no raw line feed in the refusal"));
        } finally {
            vertx.close();
        }
    }

    @Test
    @DisplayName("bounds the TCP connect of the default and of the forced-HTTP/2 client")
    void boundsTheDialOfBothBranches() {
        HttpClientOptions plain = EgressClients.clientOptionsFor(
                new UpstreamTarget("http", "upstream.example", 8080, false), true, null);
        HttpClientOptions forcedHttp2 = EgressClients.clientOptionsFor(
                new UpstreamTarget("https", "upstream.example", 8443, true), true, null);

        assertAll("the dial timeout of every upstream client",
                () -> assertEquals(EgressClients.UPSTREAM_DIAL_TIMEOUT_MILLIS, plain.getConnectTimeout(),
                        "the default client"),
                () -> assertEquals(EgressClients.UPSTREAM_DIAL_TIMEOUT_MILLIS, forcedHttp2.getConnectTimeout(),
                        "the forced-HTTP/2 client"),
                () -> assertTrue(EgressClients.UPSTREAM_DIAL_TIMEOUT_MILLIS < DispatchStage.UPSTREAM_CONNECTION_WAIT_MILLIS,
                        "a dial that does not complete fails as the upstream's before the connection wait bound "
                                + "ends the attempt as the upstream's timeout"));
    }

    @ParameterizedTest(name = "admission_cap {0}")
    @ValueSource(ints = {1, 5, 6, 100, 101, 2048})
    @DisplayName("sizes the connection pool of an upstream from the admission cap")
    void sizesThePoolFromTheAdmissionCap(int admissionCap) {
        PoolOptions options = EgressClients.poolOptionsFor(admissionCap);

        assertAll("the pool of one upstream client",
                () -> assertEquals(admissionCap, options.getHttp1MaxSize(),
                        "one HTTP/1.1 connection for every request the gateway admits"),
                () -> assertEquals(Math.ceilDiv(admissionCap, EgressClients.HTTP2_STREAMS_PER_CONNECTION),
                        options.getHttp2MaxSize(),
                        "as many HTTP/2 connections as carry the admission cap in streams"));
    }

    @ParameterizedTest(name = "admission_cap {0}")
    @ValueSource(ints = {0, -1})
    @DisplayName("refuses a pool for an admission cap that is not positive")
    void refusesAPoolForANonPositiveCap(int admissionCap) {
        assertThrows(IllegalArgumentException.class, () -> EgressClients.poolOptionsFor(admissionCap));
    }

    @Test
    @DisplayName("flow-controls a forced-HTTP/2 connection so that its streams cannot starve each other")
    void flowControlsTheForcedHttp2Connection() {
        HttpClientOptions forcedHttp2 = EgressClients.clientOptionsFor(
                new UpstreamTarget("http", "upstream.example", 8080, true), true, null);

        assertAll("the flow control of the forced-HTTP/2 client",
                () -> assertEquals(EgressClients.HTTP2_STREAMS_PER_CONNECTION, forcedHttp2.getHttp2MultiplexingLimit()),
                () -> assertEquals(EgressClients.HTTP2_STREAM_WINDOW_BYTES,
                        forcedHttp2.getInitialSettings().getInitialWindowSize()),
                () -> assertEquals(2 * forcedHttp2.getHttp2MultiplexingLimit()
                        * forcedHttp2.getInitialSettings().getInitialWindowSize(),
                        forcedHttp2.getHttp2ConnectionWindowSize(),
                        "every stream of a connection can hold a full window at once, twice over"));
    }

    /**
     * The clients the gateway builds, driven against live upstreams: the bounds above are values, and
     * these cases show that the clients are built with them.
     */
    @Nested
    @DisplayName("the clients as built")
    class ClientsAsBuilt {

        /** More than the fifty connections Vert.x gives a WebSocket client by default. */
        private static final int RELAY_CAP = 60;

        /** More than the five HTTP/1.1 connections Vert.x gives a client by default. */
        private static final int ADMISSION_CAP = 24;

        /** Larger than the window Vert.x grants a stream by default, so an unread answer stands still on it. */
        private static final int ANSWER_BYTES = 2 * 1024 * 1024;

        /** The size of one chunk of such an answer; {@link #ANSWER_BYTES} is a multiple of it. */
        private static final int ANSWER_CHUNK_BYTES = 16_384;

        /** More callers than fill the 16 MiB connection window Vert.x grants by default, at 1 MiB a stream. */
        private static final int STALLED_CALLS = 20;

        private Vertx vertx;
        private EgressClients egress;

        @BeforeEach
        void setUp() {
            vertx = Vertx.vertx();
            egress = new EgressClients(vertx, GatewayConfig.builder().version(1).build(),
                    EgressTrustProfiles.unconsulted(), ADMISSION_CAP, RELAY_CAP);
        }

        @AfterEach
        void tearDown() throws Exception {
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        @Test
        @DisplayName("the WebSocket dialer opens as many connections to one upstream as the relay cap, and no more")
        void webSocketDialerOpensTheRelayCap() throws Exception {
            // Arrange
            AtomicInteger accepted = new AtomicInteger();
            HttpServer upstream = Awaits.connect(vertx.createHttpServer()
                            .webSocketHandler(_ -> accepted.incrementAndGet()).listen(0, LoopbackHost.ADDRESS),
                    "the upstream to listen");
            WebSocketClient dialer = egress.webSocketClient();
            WebSocketConnectOptions dial = new WebSocketConnectOptions().setHost(LoopbackHost.ADDRESS)
                    .setPort(upstream.actualPort()).setURI("/");

            // Act — one dial more than the cap, none of them closed
            List<Future<WebSocket>> dials = new ArrayList<>();
            for (int index = 0; index <= RELAY_CAP; index++) {
                dials.add(dialer.connect(dial));
            }
            Awaits.until(() -> dials.stream().filter(Future::succeeded).count() == RELAY_CAP,
                    "as many dials as the relay cap to be established", 30);

            // Assert
            assertAll("one dial more than the relay cap",
                    () -> assertEquals(RELAY_CAP, accepted.get(), "the upstream accepted the relay cap"),
                    () -> assertEquals(1, dials.stream().filter(dialed -> !dialed.isComplete()).count(),
                            "the dial past the cap waits; the relay sub-budget admits none"));
        }

        @Test
        @DisplayName("the WebSocket dialer accepts the largest frame and is built with that bound")
        void webSocketDialerIsBuiltWithTheFrameBound() {
            assertEquals(EgressClients.WEBSOCKET_MAX_FRAME_BYTES, egress.webSocketClientOptions().getMaxFrameSize());
        }

        @Test
        @DisplayName("an HTTP/1.1 upstream serves as many exchanges at once as the gateway admits")
        void http1UpstreamServesTheAdmissionCapAtOnce() throws Exception {
            // Arrange — an upstream that answers nobody until it has seen every request
            List<HttpServerRequest> held = new CopyOnWriteArrayList<>();
            AtomicInteger connections = new AtomicInteger();
            HttpServer upstream = Awaits.connect(vertx.createHttpServer().requestHandler(held::add)
                    .connectionHandler(_ -> connections.incrementAndGet())
                    .listen(0, LoopbackHost.ADDRESS), "the upstream to listen");
            HttpClient client = egress.clientFor(
                    new UpstreamTarget("http", LoopbackHost.ADDRESS, upstream.actualPort(), false));

            // Act
            List<Future<HttpClientResponse>> answers = new ArrayList<>();
            for (int index = 0; index < ADMISSION_CAP; index++) {
                answers.add(client.request(HttpMethod.GET, upstream.actualPort(), LoopbackHost.ADDRESS, "/")
                        .compose(HttpClientRequest::send));
            }

            // Assert — every request is on the wire at once: none waits for another's connection
            Awaits.until(() -> held.size() == ADMISSION_CAP, "every admitted request to reach the upstream at once", 30);
            // The control: one request more than the gateway admits waits for a connection to come back
            // and opens none of its own.
            Future<HttpClientResponse> beyond = client.request(HttpMethod.GET, upstream.actualPort(),
                    LoopbackHost.ADDRESS, "/beyond").compose(HttpClientRequest::send);
            held.getFirst().response().end();
            Awaits.until(() -> held.size() == ADMISSION_CAP + 1, "the request beyond the cap to follow on a returned connection", 30);
            held.forEach(request -> {
                if (!request.response().ended()) {
                    request.response().end();
                }
            });
            for (Future<HttpClientResponse> answer : answers) {
                assertEquals(200, Awaits.connect(answer, "an answer").statusCode());
            }
            assertAll("the request beyond the cap",
                    () -> assertEquals(200, Awaits.connect(beyond, "its answer").statusCode()),
                    () -> assertEquals(ADMISSION_CAP, connections.get(),
                            "it waited for a pooled connection: the pool never grew past the cap"));
        }

        @Test
        @DisplayName("calls whose answers are not read do not keep a further call on that HTTP/2 upstream from its answer")
        void stalledHttp2CallsDoNotStarveAnother() throws Exception {
            // Arrange
            // An upstream that writes each answer only as fast as its stream takes it, as a streaming
            // upstream does. One that hands a whole answer to its transport at once is no measure of the
            // gateway's windows: a Vert.x server then starts no further stream once the bytes it has not
            // sent pass the connection window, whatever the stream windows are.
            HttpServer upstream = Awaits.connect(vertx.createHttpServer()
                    .requestHandler(request -> writeAsTaken(request.response()))
                    .listen(0, LoopbackHost.ADDRESS), "the h2c upstream to listen");
            HttpClient client = egress.clientFor(
                    new UpstreamTarget("http", LoopbackHost.ADDRESS, upstream.actualPort(), true));
            for (int index = 0; index < STALLED_CALLS; index++) {
                HttpClientResponse stalled = Awaits.connect(
                        client.request(HttpMethod.POST, upstream.actualPort(), LoopbackHost.ADDRESS, "/")
                                .compose(HttpClientRequest::send), "the head of a call nobody reads");
                stalled.pause();
            }

            // Act
            Buffer read = Awaits.connect(
                    client.request(HttpMethod.POST, upstream.actualPort(), LoopbackHost.ADDRESS, "/")
                            .compose(HttpClientRequest::send).compose(HttpClientResponse::body),
                    "the answer of the call that is read");

            // Assert
            assertEquals(ANSWER_BYTES, read.length());
        }

        /** Writes {@link #ANSWER_BYTES} to {@code response}, a chunk whenever its write queue has room. */
        private void writeAsTaken(HttpServerResponse response) {
            response.setChunked(true);
            Buffer chunk = Buffer.buffer(new byte[ANSWER_CHUNK_BYTES]);
            AtomicInteger left = new AtomicInteger(ANSWER_BYTES);
            vertx.setPeriodic(1, timer -> {
                if (response.closed()) {
                    vertx.cancelTimer(timer);
                    return;
                }
                while (left.get() > 0 && !response.writeQueueFull()) {
                    response.write(chunk);
                    left.addAndGet(-ANSWER_CHUNK_BYTES);
                }
                if (left.get() <= 0) {
                    vertx.cancelTimer(timer);
                    response.end();
                }
            });
        }

        @Test
        @DisplayName("streams past the per-connection bound go to a further HTTP/2 connection")
        void streamsPastTheBoundUseAFurtherConnection() throws Exception {
            // Arrange — an upstream that answers nobody, and counts its connections
            Set<HttpConnection> connections = ConcurrentHashMap.newKeySet();
            AtomicInteger requests = new AtomicInteger();
            HttpServer upstream = Awaits.connect(vertx.createHttpServer(
                    new HttpServerOptions().setInitialSettings(new Http2Settings().setMaxConcurrentStreams(1_000)))
                    .requestHandler(request -> {
                        connections.add(request.connection());
                        requests.incrementAndGet();
                    }).listen(0, LoopbackHost.ADDRESS), "the h2c upstream to listen");
            EgressClients wide = new EgressClients(vertx, GatewayConfig.builder().version(1).build(),
                    EgressTrustProfiles.unconsulted(), 2 * EgressClients.HTTP2_STREAMS_PER_CONNECTION, RELAY_CAP);
            HttpClient client = wide.clientFor(
                    new UpstreamTarget("http", LoopbackHost.ADDRESS, upstream.actualPort(), true));
            int calls = EgressClients.HTTP2_STREAMS_PER_CONNECTION + 1;

            // Act — the first call opens the connection and learns that the upstream would take a
            // thousand streams on it; only then do the others follow, so nothing but the gateway's own
            // bound can send one of them to a second connection
            client.request(HttpMethod.POST, upstream.actualPort(), LoopbackHost.ADDRESS, "/")
                    .compose(HttpClientRequest::send);
            Awaits.until(() -> requests.get() == 1, "the first call to reach the upstream", 30);
            assertEquals(1, connections.size(), "one call is on one connection");
            for (int index = 1; index < calls; index++) {
                client.request(HttpMethod.POST, upstream.actualPort(), LoopbackHost.ADDRESS, "/")
                        .compose(HttpClientRequest::send);
            }

            // Assert
            Awaits.until(() -> requests.get() == calls, "every call to reach the upstream", 30);
            assertEquals(2, connections.size(),
                    "the call past the bound travels on a second connection, as do its resets");
        }

        @ParameterizedTest(name = "{0} cancelled calls on {1} connections")
        @CsvSource({"99, 1", "100, 1", "101, 2", "250, 3"})
        @DisplayName("calls cancelled one after the other move to a further HTTP/2 connection at the reset bound")
        void callsCancelledInSequenceLeaveTheConnectionAtTheBound(int cancelledCalls, int expectedConnections)
                throws Exception {
            // Arrange — an upstream that answers nobody, and counts the resets each connection is sent
            Map<HttpConnection, AtomicInteger> connections = new ConcurrentHashMap<>();
            AtomicInteger requests = new AtomicInteger();
            AtomicInteger resets = new AtomicInteger();
            HttpServer upstream = Awaits.connect(vertx.createHttpServer()
                    .requestHandler(request -> {
                        AtomicInteger onConnection = connections.computeIfAbsent(request.connection(),
                                _ -> new AtomicInteger());
                        // Never answered, so a stream of this upstream closes only by the client's reset
                        request.response().closeHandler(_ -> {
                            onConnection.incrementAndGet();
                            resets.incrementAndGet();
                        });
                        requests.incrementAndGet();
                    }).listen(0, LoopbackHost.ADDRESS), "the h2c upstream to listen");
            HttpClient client = egress.clientFor(
                    new UpstreamTarget("http", LoopbackHost.ADDRESS, upstream.actualPort(), true));

            // Act — each call reaches the upstream and is cancelled before the next one starts, as the
            // calls of a caller that gives each one up do: never more than one stream is open
            for (int call = 1; call <= cancelledCalls; call++) {
                int reached = call;
                HttpClientRequest request = Awaits.connect(
                        client.request(HttpMethod.POST, upstream.actualPort(), LoopbackHost.ADDRESS, "/"),
                        "a call to open");
                UpstreamConnectionRetirement.leavingAfter(HttpClientRequest::send).apply(request);
                Awaits.until(() -> requests.get() == reached, "the call to reach the upstream", 30);
                DispatchStage.resetUpstreamRequest(request);
                Awaits.until(() -> resets.get() == reached, "the reset to reach the upstream", 30);
            }

            // Assert
            assertAll("the resets of calls cancelled in sequence",
                    () -> assertEquals(expectedConnections, connections.size()),
                    () -> assertTrue(connections.values().stream()
                                    .allMatch(sent -> sent.get() <= UpstreamConnectionRetirement.RESETS_PER_CONNECTION),
                            () -> "no connection carries more than the bound: " + connections.values()));
        }
    }
}
