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
package de.cuioss.sheriff.gateway.edge;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.LogRecord;


import de.cuioss.sheriff.gateway.config.model.EdgeHardeningConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.RedirectConfig;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.config.model.SecurityHeadersConfig;
import de.cuioss.sheriff.gateway.edge.admission.EdgeHardeningOptions;
import de.cuioss.sheriff.gateway.quarkus.SheriffMetrics;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import de.cuioss.sheriff.gateway.testsupport.SheriffDebugCapture;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import de.cuioss.test.juli.LogAsserts;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.Http2Settings;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpConnection;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerConfig;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.PoolOptions;
import io.vertx.core.http.StreamResetException;
import io.vertx.core.internal.logging.LoggerFactory;
import io.vertx.core.net.NetClient;
import io.vertx.core.net.NetServer;
import io.vertx.core.net.NetSocket;
import io.vertx.ext.web.Router;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The one end rule of the edge, driven over a live Vert.x edge against a loopback stub upstream: an
 * HTTP/2 response answered while its request body is still open is ended once request data stops
 * arriving or a time cap passes and is then followed by a {@code NO_ERROR} stream reset, and nothing
 * else is.
 * <p>
 * <strong>Why it matters.</strong> A client whose upload is answered before its body was sent — an
 * upstream that answers without reading the body, or any answer the gateway writes itself — is left
 * with a half-open stream. A Go-style client then resets every such stream itself, and enough client
 * resets on one connection trip the server's Rapid-Reset guard, which drops the connection with every
 * sibling stream on it. The gateway's own {@code NO_ERROR} reset after the complete response tells the
 * client to stop sending, so it does not have to reset the stream itself. That reset must not race the
 * data the client is still sending, either: the transport answers every data frame that arrives after
 * it with a {@code STREAM_CLOSED} reset and counts those against the same limit — the case
 * {@link #uploadsStillSendingWhenAnsweredStayOnOneConnection} drives, and, for a client that trickles
 * its body across a link with latency, {@link #uploadsTricklingAcrossLinkLatencyStayOnOneConnection}.
 * <p>
 * <strong>What the stub upstream does.</strong> A request to a path under {@value #EARLY} is answered
 * at once, before its body is read; one under {@value #PARTIAL} is answered at once with the first
 * chunk of a body that never ends, and its connection is then dropped, so the upstream body fails
 * mid-stream; one under {@value #HELD} is received and never answered; every other request is
 * answered {@code ok} once its body has ended. It records every request it saw, and
 * whether that request's body ended or failed — a failed body is how the upstream observes the gateway
 * resetting the upstream request, i.e. forwarding being stopped. It also records every connection it
 * accepted, the requests that connection carried and how it ended: closed in order, when its close
 * arrived with no failure before it, or reset, when the peer's TCP reset reached it first as an
 * {@link IOException}.
 * <p>
 * <strong>Abort attribution.</strong> The gateway's own reset is never a client abort: it is neither
 * metered nor logged as {@code INBOUND_BODY_ABORTED}, while a client dropping its connection mid-body
 * still is metered ({@link #droppedUploadUpstreamConnectionIsClosedByReset}); its {@code INFO} record is
 * pinned by {@code GatewayEdgeFramingCorpusTest.clientDisconnectMidUploadIsNotASecurityWarning}.
 * <p>
 * <strong>Credit a stream holds is given back.</strong> A body the gateway does not read returns no
 * flow-control window, so a stream that ends without its body being read must hand that window back to
 * the connection: an upload refused by the admission cap, through the {@code NO_ERROR} reset after its
 * {@code 503} ({@link #admissionRefusedUploadReturnsItsConnectionWindow}), and an upload its client
 * resets while its dispatch waits for a pooled upstream connection, which also gives back its admission
 * permit ({@link #uploadResetWhileWaitingForAnUpstreamConnectionReturnsItsWindowAndPermit}).
 */
@EnableGeneratorController
@EnableTestLogger
@DisplayName("GatewayEdgeRoute — HTTP/2 responses that end while the request body is still open")
@Tag("isolated-fork")
class GatewayEdgeEarlyResponseResetTest {

    /** Closes the default validator of every edge a test builds once that test is over. */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    /** The upstream path prefix the stub answers at once, before reading the request body. */
    private static final String EARLY = "/early";
    /**
     * The upstream path prefix the stub answers at once, before reading the request body, with one
     * chunk of a body whose connection is then dropped.
     */
    private static final String PARTIAL = "/partial";
    /** The upstream path prefix the stub receives and never answers. */
    private static final String HELD = "/held";
    /** The route every proxied request of this fixture takes; the prefix is stripped upstream. */
    private static final String ROUTE = "up";
    private static final String ORIGIN = "https://app.example";
    private static final String CONTENT_LENGTH = "Content-Length";
    private static final String INBOUND_BODY_ABORTED = "INBOUND_BODY_ABORTED";
    /** The INFO record an aborted inbound body is reported with. */
    private static final String INBOUND_BODY_ABORTED_RECORD = "ApiSheriff-22";
    private static final String CRLF = "\r\n";
    /** The further request sent on a connection after a reset, as the upstream sees it. */
    private static final String AFTER_GET = "GET /after";
    /**
     * The per-connection reset limit the front server of the still-sending case enforces — in both
     * directions, as the transport applies it to the resets it receives and to those it sends. Lower than
     * the production default so the case stays short; the mechanism is the same.
     */
    private static final int RESET_LIMIT = 20;
    /** Early-answered uploads the still-sending case sends over one connection: well above the limit. */
    private static final int SENDING_UPLOADS = 3 * RESET_LIMIT;
    /**
     * Uploads the still-sending case keeps in flight at once on that connection on a front server
     * carrying the edge's options: more than the {@link #upstreamPoolSize()} connections the upstream
     * client pools, so the bodies the gateway holds back exhaust each stream's flow-control window — the
     * connection window there has room for every stream's — while the uploads beyond the pool wait for a
     * pooled upstream connection, which that connection window must survive.
     * <p>
     * On a front server with Vert.x's default single-stream connection window the case keeps only
     * {@link #upstreamPoolSize()} uploads in flight instead, so that no more uploads are sending at once
     * than the upstream pool has connections for. There an upload waiting for a connection would use the
     * connection window up with a body the gateway does not read yet and starve the forwarded ones by
     * construction — the stall {@link #uploadsWaitingForAnUpstreamConnectionDoNotStallTheOnesHoldingOne}
     * keeps out of production by sizing the connection window, not one the early-answer end can resolve.
     */
    private static final int SENDING_BATCH = 10;
    /** The size of each chunk a still-sending upload writes. */
    private static final int CHUNK_BYTES = 8 * 1024;
    /** What one still-sending upload sends at most: far beyond any flow-control window. */
    private static final long UPLOAD_CAP_BYTES = 16L * 1024 * 1024;
    /** Early-answered uploads the upstream-connection case sends, one after the other. */
    private static final int EARLY_ANSWERS = 24;
    /** The delay the latency relay adds to everything it forwards, in each direction. */
    private static final long LINK_LATENCY_MILLIS = 50L;
    /**
     * The gap between two DATA frames of a trickling upload: longer than the end rule's 50 ms check,
     * shorter than that check plus one round trip of the latency relay.
     */
    private static final long TRICKLE_GAP_MILLIS = 100L;
    /** The DATA frames a trickling upload writes after its first part; the last one ends its body. */
    private static final int TRICKLE_FRAMES = 3;
    /** Early-answered trickling uploads the trickle case sends over one connection: well above the limit. */
    private static final int TRICKLING_UPLOADS = 10 * RESET_LIMIT;
    /** The gap between two DATA frames of an upload trickling faster than the end rule's 50 ms check. */
    private static final long FAST_TRICKLE_GAP_MILLIS = 20L;
    /** The end rule's time cap: the longest the end of an early answer is held back. */
    private static final long EARLY_ANSWER_CAP_MILLIS = 1_000L;
    /** How much later than the cap the reset of a never-quiet upload may arrive across the latency relay. */
    private static final long CAP_MARGIN_MILLIS = 1_000L;
    /**
     * How far below the cap the reset of an upload that stopped sending must arrive, counted from its
     * first body write. The wait cannot begin before that write has crossed the latency relay, so a reset
     * written at the cap reaches the client no sooner than the cap plus one round trip of the relay after
     * it — {@value #EARLY_ANSWER_CAP_MILLIS} + 2 x {@value #LINK_LATENCY_MILLIS} ms at the least, so a
     * cap exit lands at least this margin plus 100 ms above the bound. A quiet exit reaches it within a
     * few hundred milliseconds, after {@value #TRICKLE_FRAMES} trickled frames about 600 ms.
     */
    private static final long QUIET_EXIT_MARGIN_MILLIS = 100L;

    private Vertx vertx;
    private ExecutorService virtualThreadExecutor;
    private HttpServer upstreamServer;
    private NetClient netClient;
    private int frontPort;
    /** The body the stub upstream answers an early request with. */
    private String earlyAnswer;
    /** The one chunk of its body the stub upstream sends a partial request before failing it. */
    private String partialChunk;
    /** The stub upstream's connection of a partial request, once its one chunk has been written. */
    private final CompletableFuture<HttpConnection> partialUpstreamConnection = new CompletableFuture<>();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final List<HttpServer> frontServers = new CopyOnWriteArrayList<>();
    private final List<NetServer> latencyRelays = new CopyOnWriteArrayList<>();
    private final List<HttpClient> httpClients = new CopyOnWriteArrayList<>();

    /** Every request the stub upstream received a head for, as {@code METHOD path}. */
    private final List<String> upstreamStarted = new CopyOnWriteArrayList<>();
    /** Every request whose body the stub upstream read to its end. */
    private final List<String> upstreamCompleted = new CopyOnWriteArrayList<>();
    /** Every request whose body failed at the stub upstream — the gateway reset it. */
    private final List<String> upstreamAborted = new CopyOnWriteArrayList<>();
    /** Every connection the stub upstream accepted, with the requests it carried and how it ended. */
    private final List<UpstreamConnection> upstreamConnections = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
        earlyAnswer = Generators.letterStrings(16, 32).next();
        partialChunk = Generators.letterStrings(16, 32).next();
        // HTTP/1.1 only, which is all the gateway's default upstream client speaks: without h2c to
        // detect, the stub reports a connection when it is accepted rather than with its first bytes.
        upstreamServer = Awaits.connect(vertx.createHttpServer(new HttpServerOptions().setHttp2ClearTextEnabled(false))
                .connectionHandler(this::trackUpstreamConnection)
                .requestHandler(this::handleUpstreamRequest)
                .listen(0, LoopbackHost.ADDRESS), "the stub upstream server to start listening");
        frontPort = startEdge(new EdgeHardeningOptions());
        netClient = vertx.createNetClient();
    }

    @AfterEach
    void tearDown() throws Exception {
        for (HttpClient client : httpClients) {
            Awaits.teardown(client.close(), "an HTTP client to close");
        }
        for (NetServer relay : latencyRelays) {
            Awaits.teardown(relay.close(), "a latency relay to close");
        }
        Awaits.teardown(netClient.close(), "the raw TCP client to close");
        for (HttpServer frontServer : frontServers) {
            Awaits.teardown(frontServer.close(), "an edge front server to close");
        }
        Awaits.teardown(upstreamServer.close(), "the stub upstream server to close");
        virtualThreadExecutor.close();
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    private void trackUpstreamConnection(HttpConnection connection) {
        UpstreamConnection tracked = new UpstreamConnection(connection);
        upstreamConnections.add(tracked);
        connection.exceptionHandler(tracked::failed);
        connection.closeHandler(closed -> tracked.closed());
    }

    private void handleUpstreamRequest(HttpServerRequest request) {
        String label = request.method() + " " + request.path();
        boolean early = request.path().startsWith(EARLY);
        boolean held = request.path().startsWith(HELD);
        boolean partial = request.path().startsWith(PARTIAL);
        upstreamStarted.add(label);
        upstreamConnections.stream().filter(tracked -> tracked.connection() == request.connection()).findFirst()
                .ifPresent(tracked -> tracked.requests().add(label));
        AtomicBoolean settled = new AtomicBoolean();
        request.handler(chunk -> {
            // Read and discard: the body is observed only by whether it ends or fails.
        });
        request.exceptionHandler(failure -> {
            if (settled.compareAndSet(false, true)) {
                upstreamAborted.add(label);
            }
        });
        request.endHandler(end -> {
            if (settled.compareAndSet(false, true)) {
                upstreamCompleted.add(label);
                if (!early && !held && !partial) {
                    request.response().end("ok");
                }
            }
        });
        if (early) {
            request.response().end(earlyAnswer);
        } else if (partial) {
            request.response().setChunked(true).write(partialChunk)
                    .onSuccess(written -> partialUpstreamConnection.complete(request.connection()));
        }
    }

    @Test
    @DisplayName("an upstream answering before the body ended: whole 200, then a NO_ERROR reset; forwarding stops")
    void earlyUpstreamAnswerIsFollowedByANoErrorReset() throws Exception {
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        HttpClientRequest sibling = open(http2Client, frontPort, "POST", "/up/sibling");
        HttpConnection connection = sibling.connection();
        AtomicBoolean connectionLost = new AtomicBoolean();
        connection.closeHandler(closed -> connectionLost.set(true));
        connection.goAwayHandler(goAway -> connectionLost.set(true));
        Awaits.connect(sibling.setChunked(true).write(Generators.letterStrings(4, 12).next()),
                "the sibling stream to send part of its body");
        Awaits.until(() -> upstreamStarted.contains("POST /sibling"),
                "the upstream to receive the head of the sibling request", Awaits.CONNECT_CEILING_SECONDS);

        Upload upload = startUpload(http2Client, frontPort, "POST", "/up" + EARLY + "-upload", Map.of());
        Answer answer = Awaits.connect(answerOf(upload.request()), "the early answer to arrive whole");
        Throwable streamEnd = Awaits.connect(upload.streamEnd(), "the edge to reset the open upload stream");
        Awaits.until(() -> upstreamAborted.contains("POST " + EARLY + "-upload"),
                "the upstream request of the early-answered upload to be reset", Awaits.CONNECT_CEILING_SECONDS);
        Answer siblingAnswer = Awaits.connect(sibling.end().compose(sent -> answerOf(sibling)),
                "the sibling to be answered");
        Answer after = sendAfter(http2Client, frontPort);

        assertAll("an early upstream answer on an open HTTP/2 upload",
                () -> assertEquals(200, answer.response().statusCode()),
                () -> assertEquals(earlyAnswer, answer.body(), "the response must arrive whole before the reset"),
                () -> assertEquals(0L, assertInstanceOf(StreamResetException.class, streamEnd).getCode(),
                        "the stream must be reset with NO_ERROR"),
                () -> assertEquals(List.of("POST " + EARLY + "-upload"), upstreamAborted,
                        "the upstream request still receiving the body is reset, and only that one"),
                () -> assertEquals(200, siblingAnswer.response().statusCode(), "the sibling stream completes"),
                () -> assertEquals(200, after.response().statusCode(), "a further stream is served"),
                () -> assertSame(connection, upload.request().connection()),
                () -> assertSame(connection, after.connection(), "the further stream reuses the connection"),
                () -> assertFalse(connectionLost.get(), "the connection must neither close nor receive GOAWAY"),
                () -> assertEquals(0.0, errorCount(INBOUND_BODY_ABORTED),
                        "the gateway's own reset is never metered as an aborted inbound body"),
                () -> LogAsserts.assertNoLogMessagePresent(TestLogLevel.INFO, INBOUND_BODY_ABORTED_RECORD));
    }

    /**
     * Early-answered HTTP/2 uploads against an HTTP/1.1 upstream, each still holding an open body larger
     * than the answer when it is answered. The gateway resets every such upstream request, and HTTP/1.1
     * has no message-scoped cancel, so each reset costs the upstream connection it was sent on. A
     * connection the gateway closes in order, with a FIN, holds the gateway's local port in
     * {@code TIME_WAIT}; a stream of early answers at rate then exhausts the gateway's ephemeral ports,
     * the connect failures that follow open the per-upstream breaker, and every client is refused. Every
     * upstream connection the gateway closes after an early answer must therefore reach the upstream as a
     * TCP reset, and none as an orderly close.
     * <p>
     * <strong>The cost that stays.</strong> The reset still costs the connection: the
     * {@value #EARLY_ANSWERS} early answers open {@value #EARLY_ANSWERS} upstream connections, one each,
     * because a connection whose request was reset is never pooled again. The case reports that count in
     * its failure message and asserts no bound on it.
     */
    @Test
    @DisplayName("early answers on an HTTP/1.1 upstream: every upstream connection the gateway closes is reset, none closed in order")
    void earlyAnsweredUpstreamConnectionsAreClosedByReset() throws Exception {
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        List<String> earlyUploads = new ArrayList<>();

        for (int i = 0; i < EARLY_ANSWERS; i++) {
            String path = EARLY + "-port-" + i;
            Upload upload = startUpload(http2Client, frontPort, "POST", "/up" + path, Map.of(),
                    Generators.letterStrings(CHUNK_BYTES, CHUNK_BYTES).next());
            Awaits.connect(answerOf(upload.request()), "the early answer to " + path + " to arrive whole");
            Awaits.connect(upload.streamEnd(), "the edge to reset the open upload stream of " + path);
            earlyUploads.add("POST " + path);
        }
        Awaits.until(() -> upstreamStarted.containsAll(earlyUploads)
                        && connectionsCarrying(earlyUploads).stream().allMatch(UpstreamConnection::ended),
                "every upstream connection of the early-answered uploads to end", Awaits.CONNECT_CEILING_SECONDS);

        List<UpstreamConnection> earlyConnections = connectionsCarrying(earlyUploads);
        List<UpstreamConnection> notReset = earlyConnections.stream()
                .filter(connection -> !connection.reset()).toList();
        assertAll("upstream connections closed after early answers",
                () -> assertFalse(earlyConnections.isEmpty(), "the early-answered uploads must reach the upstream"),
                () -> assertTrue(notReset.isEmpty(), () -> notReset.size()
                        + " upstream connection(s) did not end in a TCP reset — one closed in order holds a local"
                        + " port in TIME_WAIT (" + EARLY_ANSWERS + " early answers opened " + earlyConnections.size()
                        + " upstream connection(s)): " + notReset.stream().map(UpstreamConnection::outcome).toList()));
    }

    /**
     * The gateway's own reset of the upstream request still receiving an early-answered upload is
     * routine — it is how forwarding stops — and so leaves no {@code ERROR} record behind: neither one
     * of the gateway nor the {@code Stream reset: 0} report Vert.x's {@code HttpClientRequestImpl}
     * writes for an upstream request whose failure no handler takes.
     * <p>
     * Vert.x logs through JUL in this fixture, so the test logger observes that report; the case
     * closes with a control that emits an {@code ERROR} through Vert.x's logging facade and fails
     * unless it is captured, so the absence it states was examined.
     */
    @Test
    @DisplayName("an early upstream answer leaves no ERROR record for the gateway's own upstream reset")
    void earlyAnswerLeavesNoErrorRecordForTheGatewaysOwnUpstreamReset() throws Exception {
        String upstreamPath = EARLY + "-logged";
        List<String> upload = List.of("POST " + upstreamPath);
        HttpClient http2Client = client(HttpVersion.HTTP_2);

        Upload early = startUpload(http2Client, frontPort, "POST", "/" + ROUTE + upstreamPath, Map.of());
        Awaits.connect(answerOf(early.request()), "the early answer to arrive whole");
        Awaits.connect(early.streamEnd(), "the edge to reset the open upload stream");
        Awaits.until(() -> !connectionsCarrying(upload).isEmpty()
                        && connectionsCarrying(upload).stream().allMatch(UpstreamConnection::ended),
                "the upstream connection the gateway reset to end", Awaits.CONNECT_CEILING_SECONDS);

        List<LogRecord> errors = SheriffDebugCapture.capturedRecords().stream()
                .filter(captured -> Level.SEVERE.equals(captured.getLevel()))
                .toList();
        String control = "vertx error capture control " + Generators.letterStrings(8, 16).next();
        LoggerFactory.getLogger(GatewayEdgeEarlyResponseResetTest.class).error(control);

        assertAll("ERROR records of an early answer",
                () -> assertTrue(errors.isEmpty(), () -> errors.size()
                        + " ERROR record(s) for the gateway's own upstream reset: " + errors.stream()
                        .map(captured -> captured.getLoggerName() + ": " + SheriffDebugCapture.rendered(captured))
                        .toList()),
                () -> assertTrue(SheriffDebugCapture.capturedRecords().stream()
                                .anyMatch(captured -> Level.SEVERE.equals(captured.getLevel())
                                        && control.equals(captured.getMessage())),
                        "an ERROR written through Vert.x's logging is not captured, so the absence above would "
                                + "say nothing about Vert.x's own reports"));
    }

    /**
     * A relay that fails mid-stream, after the response head has been written, on an upload whose body
     * is still open. The relay leaves the truncated response to its failure path, which must not end it
     * as if it were whole: the request body is stopped as the end rule stops it, and the stream is then
     * reset with {@code INTERNAL_ERROR}, so the client sees a failed response and not a complete one,
     * and the connection carries on. The upstream connection is dropped only once the client has received the
     * head, so the failure is a mid-stream one and not a relay that failed to start.
     */
    @Test
    @DisplayName("an upstream body failing mid-stream on an open HTTP/2 upload: the stream is reset with INTERNAL_ERROR")
    void midStreamRelayFailureIsEndedThroughTheEndRule() throws Exception {
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        Upload upload = startUpload(http2Client, frontPort, "POST", "/up" + PARTIAL + "-upload", Map.of());
        HttpConnection connection = upload.request().connection();
        AtomicBoolean connectionLost = new AtomicBoolean();
        connection.closeHandler(closed -> connectionLost.set(true));
        connection.goAwayHandler(goAway -> connectionLost.set(true));
        Future<Answer> truncated = answerOf(upload.request());

        Awaits.connect(upload.request().response(), "the relayed response head to arrive");
        HttpConnection upstreamConnection = Awaits.connect(partialUpstreamConnection,
                "the upstream to write the first chunk of its body");
        Awaits.connect(upstreamConnection.close(), "the upstream to drop its connection mid-body");
        Throwable truncation = truncated.toCompletionStage().toCompletableFuture()
                .handle((answer, failure) -> failure)
                .get(Awaits.CONNECT_CEILING_SECONDS, TimeUnit.SECONDS);
        Throwable streamEnd = Awaits.connect(upload.streamEnd(), "the edge to reset the open upload stream");
        Answer after = sendAfter(http2Client, frontPort);

        assertAll("a relay failing mid-stream on an open HTTP/2 upload",
                () -> assertEquals(2L, assertInstanceOf(StreamResetException.class, truncation).getCode(),
                        "the truncated body must fail at the client, never end as a whole answer"),
                () -> assertEquals(2L, assertInstanceOf(StreamResetException.class, streamEnd).getCode(),
                        "the stream must be reset by the gateway with INTERNAL_ERROR"),
                () -> assertEquals(200, after.response().statusCode(), "a further stream is served"),
                () -> assertSame(connection, after.connection(), "the further stream reuses the connection"),
                () -> assertFalse(connectionLost.get(), "the connection must neither close nor receive GOAWAY"),
                () -> assertEquals(0.0, errorCount(INBOUND_BODY_ABORTED),
                        "the gateway's own reset is never metered as an aborted inbound body"),
                () -> LogAsserts.assertNoLogMessagePresent(TestLogLevel.INFO, INBOUND_BODY_ABORTED_RECORD));
    }

    /**
     * Uploads that keep sending — as fast as flow control lets them — when the upstream answers them,
     * many more than the reset limit, over one connection. A reset written while their data is still on
     * the way would draw one {@code STREAM_CLOSED} reset from the transport per frame that arrives after
     * it, and the limit would close the connection with {@code GOAWAY ENHANCE_YOUR_CALM}. The gateway
     * instead stops granting window, ends each response once request data stops arriving or the time
     * cap passes, and resets the stream then.
     * <p>
     * The front server here keeps Vert.x's default single-stream connection window of 65,535 bytes, so
     * the held-back bodies use up the connection's own window: each still-sending upload holds back up
     * to one 65,535-byte stream window of its body, so the {@link #upstreamPoolSize()} uploads kept in
     * flight at once would hold back several times the connection window and use it up, and the
     * connection-window branch of the end rule stays exercised. No more uploads than the upstream pool
     * holds are in flight at once, so every upload of a batch is meant to find an upstream connection
     * while it sends — see {@link #SENDING_BATCH} for why none should wait for one here.
     */
    @Test
    @DisplayName("uploads still sending when answered early: each answered whole, then reset by the gateway; no GOAWAY")
    void uploadsStillSendingWhenAnsweredStayOnOneConnection() throws Exception {
        assertUploadsStillSendingWhenAnsweredStayOnOneConnection(
                withRstFloodLimit(singleWindowServerConfig(), RESET_LIMIT), upstreamPoolSize());
    }

    /**
     * The still-sending case of {@link #uploadsStillSendingWhenAnsweredStayOnOneConnection} on a front
     * server carrying the edge's own options, so the early-answer end of ADR-0066 holds under the
     * connection window production uses: there the held-back bodies use up each stream's window rather
     * than the connection's, and the gateway must still end every response, reset it {@code NO_ERROR}
     * and keep the connection. It keeps {@link #SENDING_BATCH} uploads in flight at once, more than the
     * upstream pool holds, so some of them wait for an upstream connection beside the ones sending.
     */
    @Test
    @DisplayName("uploads still sending when answered early, under the edge's own options: the same end, no GOAWAY")
    void uploadsStillSendingWhenAnsweredStayOnOneConnectionUnderTheEdgesOptions() throws Exception {
        assertUploadsStillSendingWhenAnsweredStayOnOneConnection(
                withRstFloodLimit(edgeServerOptions(), RESET_LIMIT), SENDING_BATCH);
    }

    /**
     * Uploads that trickle their body — a few small DATA frames, {@value #TRICKLE_GAP_MILLIS} ms apart —
     * when the upstream answers them, sent across a link with {@value #LINK_LATENCY_MILLIS} ms of
     * latency in each direction, many more than the reset limit over one connection. A gap that long
     * leaves the stream's window unmoved for longer than the end rule's 50 ms check, yet the next frame
     * is already on the way: the client sent it before anything the gateway wrote after that check could
     * reach it. Taking the unmoved window as a stopped sender would reset the stream while that frame
     * is in flight, the transport would answer its arrival with a {@code STREAM_CLOSED} reset, and the
     * reset limit would close the connection with {@code GOAWAY ENHANCE_YOUR_CALM}. The gateway instead
     * confirms the quiet window with one HTTP/2 PING: the client acknowledges it only after the frames
     * it sent before seeing it, so the frame on the way moves the window before the acknowledgement
     * arrives and the wait goes on, until the client ends its body and the response is ended with it.
     * <p>
     * The latency relay is what makes the case: on bare loopback every frame the client sends arrives
     * at once, so a slow sender and a stopped one look alike to the PING. The gap is longer than the
     * 50 ms check and shorter than that check plus one round trip of the relay, with
     * {@value #TRICKLE_GAP_MILLIS} - 50 = 50 ms of margin on the lower bound and
     * 50 + 2 x {@value #LINK_LATENCY_MILLIS} - {@value #TRICKLE_GAP_MILLIS} = 50 ms on the upper one.
     * The uploads are sent in batches of {@link #SENDING_BATCH}, so the whole run stays inside the
     * reset guard's 30-second window and every transport reset it draws counts against one limit.
     */
    @Test
    @DisplayName("uploads trickling across link latency when answered early: each answered whole; no GOAWAY; the connection is kept")
    void uploadsTricklingAcrossLinkLatencyStayOnOneConnection() throws Exception {
        int port = startEdge(new EdgeHardeningOptions(),
                withRstFloodLimit(edgeServerOptions(), RESET_LIMIT));
        int relayPort = startLatencyRelay(port);
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        List<HttpConnection> connections = new CopyOnWriteArrayList<>();
        List<Long> goAwayCodes = new CopyOnWriteArrayList<>();
        List<TricklingUpload> uploads = new ArrayList<>();

        for (int started = 0; started < TRICKLING_UPLOADS; started += SENDING_BATCH) {
            List<TricklingUpload> batch = new ArrayList<>();
            for (int i = 0; i < SENDING_BATCH; i++) {
                batch.add(startTricklingUpload(http2Client, relayPort, "/up" + EARLY + "-trickling-" + (started + i),
                        connections, goAwayCodes));
            }
            Awaits.connect(Future.join(batch.stream().map(TricklingUpload::answer).toList()).otherwiseEmpty(),
                    "every trickling upload of the batch to be answered or to fail");
            uploads.addAll(batch);
        }
        Answer after = sendAfter(http2Client, relayPort);

        List<TricklingUpload> notAnswered = uploads.stream().filter(upload -> !upload.answeredWith(earlyAnswer))
                .toList();
        assertAll("uploads trickling across link latency when answered early",
                () -> assertEquals(TRICKLING_UPLOADS, uploads.size()),
                () -> assertTrue(notAnswered.isEmpty(), () -> notAnswered.size()
                        + " upload(s) were not answered whole, first: " + notAnswered.getFirst().outcome()),
                () -> assertTrue(goAwayCodes.isEmpty(), () -> "the edge sent GOAWAY " + goAwayCodes),
                () -> assertEquals(1, connections.size(), "every upload must share the one connection"),
                () -> assertEquals(200, after.response().statusCode(), "a further stream is served"),
                () -> assertSame(connections.getFirst(), after.connection(),
                        "the further stream reuses the connection"));
    }

    /**
     * The matched control of {@link #uploadsTricklingAcrossLinkLatencyStayOnOneConnection} for a client
     * that stops at once, across the same latency relay: its window stands still, the PING the gateway
     * sends then is acknowledged with the window still unmoved, and the answer ends whole, followed by
     * the gateway's {@code NO_ERROR} reset — the PING confirms the quiet exit, it does not take it away.
     * The reset must arrive less than {@value #EARLY_ANSWER_CAP_MILLIS} - {@value #QUIET_EXIT_MARGIN_MILLIS}
     * ms after the one body write, so a wait that ran to the cap instead fails the case.
     */
    @Test
    @DisplayName("across link latency, an upload that stops sending is answered whole after a PING, then reset NO_ERROR well before the cap")
    void stoppedSenderAcrossLinkLatencyIsAnsweredAndReset() throws Exception {
        int relayPort = startLatencyRelay(frontPort);
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        HttpClientRequest request = open(http2Client, relayPort, "POST", "/up" + EARLY + "-stopped");
        HttpConnection connection = request.connection();
        List<Long> goAwayCodes = new CopyOnWriteArrayList<>();
        List<Buffer> pings = new CopyOnWriteArrayList<>();
        connection.goAwayHandler(goAway -> goAwayCodes.add(goAway.getErrorCode()));
        connection.pingHandler(pings::add);
        CompletableFuture<Throwable> streamEnd = new CompletableFuture<>();
        request.exceptionHandler(streamEnd::complete);
        Future<Answer> answered = answerOf(request);

        long lastWriteNanos = System.nanoTime();
        Awaits.connect(request.setChunked(true).write(Generators.letterStrings(16, 32).next()),
                "the first and only part of the body to be sent");
        Answer answer = Awaits.connect(answered, "the early answer to arrive whole");
        Throwable reset = Awaits.connect(streamEnd, "the edge to reset the stopped upload");
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastWriteNanos);
        Answer after = sendAfter(http2Client, relayPort);

        assertAll("an upload that stops sending, across link latency",
                () -> assertEquals(200, answer.response().statusCode()),
                () -> assertEquals(earlyAnswer, answer.body(), "the response must arrive whole before the reset"),
                () -> assertEquals(0L, assertInstanceOf(StreamResetException.class, reset).getCode(),
                        "the stream must be reset by the gateway with NO_ERROR"),
                () -> assertFalse(pings.isEmpty(), "the quiet exit must have been confirmed with a PING"),
                () -> assertTrue(elapsedMillis < EARLY_ANSWER_CAP_MILLIS - QUIET_EXIT_MARGIN_MILLIS,
                        () -> "a stopped sender must be ended by the quiet exit, not the cap: the reset arrived "
                                + elapsedMillis + " ms after the last body write"),
                () -> assertTrue(goAwayCodes.isEmpty(), () -> "the edge sent GOAWAY " + goAwayCodes),
                () -> assertEquals(200, after.response().statusCode(), "a further stream is served"),
                () -> assertSame(connection, after.connection(), "the further stream reuses the connection"));
    }

    /**
     * The matched control of {@link #uploadsTricklingAcrossLinkLatencyStayOnOneConnection} for a client
     * that trickles {@value #TRICKLE_FRAMES} frames {@value #TRICKLE_GAP_MILLIS} ms apart across the same
     * latency relay and then stops <em>without</em> ending its body. While it trickles, each frame moves
     * the window before the acknowledgement of the PING the unmoved window asked for, so the wait goes on;
     * once it has stopped, nothing ends the stream from the client's side, the window can never be used
     * up by it, and the wait can end only through the quiet exit — a PING acknowledged on a window that
     * stayed unmoved — or the cap. The answer ends whole, then the gateway's {@code NO_ERROR} reset, after
     * every trickled frame, and less than {@value #EARLY_ANSWER_CAP_MILLIS} -
     * {@value #QUIET_EXIT_MARGIN_MILLIS} ms after the first body write: the wait cannot begin before that
     * write has crossed the relay, so a reset written at the cap would arrive later than that.
     */
    @Test
    @DisplayName("across link latency, an upload that trickles and then stops without ending its body is ended quietly, well before the cap")
    void tricklerThatStopsAcrossLinkLatencyIsEndedQuietly() throws Exception {
        int relayPort = startLatencyRelay(frontPort);
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        HttpClientRequest request = open(http2Client, relayPort, "POST", "/up" + EARLY + "-trickle-stopped");
        HttpConnection connection = request.connection();
        List<Long> goAwayCodes = new CopyOnWriteArrayList<>();
        List<Buffer> pings = new CopyOnWriteArrayList<>();
        connection.goAwayHandler(goAway -> goAwayCodes.add(goAway.getErrorCode()));
        connection.pingHandler(pings::add);
        CompletableFuture<Throwable> streamEnd = new CompletableFuture<>();
        request.exceptionHandler(streamEnd::complete);
        Future<Answer> answered = answerOf(request);
        Buffer part = Buffer.buffer(Generators.letterStrings(16, 32).next());
        CompletableFuture<Integer> trickled = new CompletableFuture<>();

        long firstWriteNanos = System.nanoTime();
        Awaits.connect(request.setChunked(true).write(part), "the first part of the body to be sent");
        trickleThenStop(request, part, streamEnd, TRICKLE_FRAMES, 0, trickled);
        int framesTrickled = Awaits.connect(trickled, "the trickled frames to be written or the stream to end");
        Answer answer = Awaits.connect(answered, "the early answer to arrive whole");
        Throwable reset = Awaits.connect(streamEnd, "the edge to reset the upload that stopped trickling");
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - firstWriteNanos);
        Answer after = sendAfter(http2Client, relayPort);

        assertAll("an upload that trickles and then stops without ending its body, across link latency",
                () -> assertEquals(TRICKLE_FRAMES, framesTrickled,
                        "the wait must go on while the client trickles: every frame is written before the reset"),
                () -> assertEquals(200, answer.response().statusCode()),
                () -> assertEquals(earlyAnswer, answer.body(), "the response must arrive whole before the reset"),
                () -> assertEquals(0L, assertInstanceOf(StreamResetException.class, reset).getCode(),
                        "the stream must be reset by the gateway with NO_ERROR"),
                () -> assertFalse(pings.isEmpty(), "the quiet exit must have been confirmed with a PING"),
                () -> assertTrue(elapsedMillis < EARLY_ANSWER_CAP_MILLIS - QUIET_EXIT_MARGIN_MILLIS,
                        () -> "a sender that stopped must be ended by the quiet exit, not the cap: the reset arrived "
                                + elapsedMillis + " ms after the first body write"),
                () -> assertTrue(goAwayCodes.isEmpty(), () -> "the edge sent GOAWAY " + goAwayCodes),
                () -> assertEquals(200, after.response().statusCode(), "a further stream is served"),
                () -> assertSame(connection, after.connection(), "the further stream reuses the connection"));
    }

    /**
     * The matched control of {@link #uploadsTricklingAcrossLinkLatencyStayOnOneConnection} for a client
     * that keeps sending as fast as flow control lets it, across the same latency relay: it uses its
     * window up, so the answer still ends whole and is followed by the gateway's {@code NO_ERROR} reset.
     */
    @Test
    @DisplayName("across link latency, an upload that keeps sending is answered whole, then reset NO_ERROR")
    void continuousSenderAcrossLinkLatencyIsAnsweredAndReset() throws Exception {
        int relayPort = startLatencyRelay(frontPort);
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        List<HttpConnection> connections = new CopyOnWriteArrayList<>();
        List<Long> goAwayCodes = new CopyOnWriteArrayList<>();

        SendingUpload upload = startSendingUpload(http2Client, relayPort, "/up" + EARLY + "-continuous", connections,
                goAwayCodes);
        upload.settle();
        Answer after = sendAfter(http2Client, relayPort);

        Answer answer = assertInstanceOf(Answer.class, upload.answer(),
                () -> "the upload must be answered: " + upload.outcome(upstreamStarted));
        assertAll("an upload that keeps sending, across link latency",
                () -> assertEquals(200, answer.response().statusCode()),
                () -> assertEquals(earlyAnswer, answer.body(), "the response must arrive whole before the reset"),
                () -> assertTrue(upload.streamEnd() instanceof StreamResetException reset && reset.getCode() == 0L,
                        () -> "the stream must be reset by the gateway with NO_ERROR: " + upload.outcome(upstreamStarted)),
                () -> assertTrue(upload.sent().get() < UPLOAD_CAP_BYTES,
                        "the upload must have been stopped by the gateway, not by its own cap"),
                () -> assertTrue(goAwayCodes.isEmpty(), () -> "the edge sent GOAWAY " + goAwayCodes),
                () -> assertEquals(200, after.response().statusCode(), "a further stream is served"),
                () -> assertSame(connections.getFirst(), after.connection(), "the further stream reuses the connection"));
    }

    /**
     * The matched control of {@link #uploadsTricklingAcrossLinkLatencyStayOnOneConnection} for a client
     * that trickles faster than the end rule's 50 ms check and never stops, across the same latency
     * relay: its window never stands still long enough for a PING to find it unmoved, so the wait runs
     * to the {@value #EARLY_ANSWER_CAP_MILLIS} ms cap, which still ends it — the answer whole, then the
     * gateway's {@code NO_ERROR} reset, no sooner than the cap and well inside cap plus margin.
     */
    @Test
    @DisplayName("across link latency, an upload trickling faster than the quiet check forever is still ended by the cap")
    void fastTricklerAcrossLinkLatencyIsEndedByTheCap() throws Exception {
        int relayPort = startLatencyRelay(frontPort);
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        HttpClientRequest request = open(http2Client, relayPort, "POST", "/up" + EARLY + "-fast-trickle");
        HttpConnection connection = request.connection();
        List<Long> goAwayCodes = new CopyOnWriteArrayList<>();
        connection.goAwayHandler(goAway -> goAwayCodes.add(goAway.getErrorCode()));
        CompletableFuture<Throwable> streamEnd = new CompletableFuture<>();
        request.exceptionHandler(streamEnd::complete);
        Future<Answer> answered = answerOf(request);
        Buffer part = Buffer.buffer(Generators.letterStrings(16, 32).next());

        long startedNanos = System.nanoTime();
        Awaits.connect(request.setChunked(true).write(part), "the first part of the body to be sent");
        trickleUntilEnded(request, part, streamEnd);
        Answer answer = Awaits.connect(answered, "the early answer to arrive whole");
        Throwable reset = Awaits.connect(streamEnd, "the edge to reset the trickling upload");
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        Answer after = sendAfter(http2Client, relayPort);

        assertAll("an upload trickling faster than the quiet check, across link latency",
                () -> assertEquals(200, answer.response().statusCode()),
                () -> assertEquals(earlyAnswer, answer.body(), "the response must arrive whole before the reset"),
                () -> assertEquals(0L, assertInstanceOf(StreamResetException.class, reset).getCode(),
                        "the stream must be reset by the gateway with NO_ERROR"),
                () -> assertTrue(elapsedMillis >= EARLY_ANSWER_CAP_MILLIS,
                        () -> "a stream that never stood still must be ended by the cap, not before: " + elapsedMillis
                                + " ms"),
                () -> assertTrue(elapsedMillis < EARLY_ANSWER_CAP_MILLIS + CAP_MARGIN_MILLIS,
                        () -> "the cap must end the wait: the reset arrived after " + elapsedMillis + " ms"),
                () -> assertTrue(goAwayCodes.isEmpty(), () -> "the edge sent GOAWAY " + goAwayCodes),
                () -> assertEquals(200, after.response().statusCode(), "a further stream is served"),
                () -> assertSame(connection, after.connection(), "the further stream reuses the connection"));
    }

    /**
     * Uploads that wait for an upstream connection must leave the ones holding one able to finish. The
     * upstream client's HTTP/1.1 pool holds {@link #upstreamPoolSize()} connections; that many uploads
     * take every one of them with only their heads sent, and one further upload, whose dispatch waits for
     * a free connection, sends one whole stream window of body the gateway does not read yet. A request
     * body the gateway is not reading returns no window, so on a connection window the size of one
     * stream that upload would use it all up: the uploads holding a connection could then not send a
     * byte of the rest of their bodies and would free the connection the further one waits for only
     * once the gateway's upstream timeout answered them {@code 504}. The order is forced, not raced.
     */
    @Test
    @DisplayName("uploads waiting for an upstream connection do not stall the ones holding one")
    void uploadsWaitingForAnUpstreamConnectionDoNotStallTheOnesHoldingOne() throws Exception {
        int port = startEdge(new EdgeHardeningOptions(), edgeServerOptions());
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        int poolSize = upstreamPoolSize();
        List<HttpClientRequest> holding = new ArrayList<>();
        for (int i = 0; i < poolSize; i++) {
            HttpClientRequest request = open(http2Client, port, "POST", "/up/holding-" + i);
            request.setChunked(true);
            Awaits.connect(request.writeHead(), "the head of the upload holding upstream connection " + i);
            holding.add(request);
        }
        HttpConnection connection = holding.getFirst().connection();
        List<Long> goAwayCodes = new CopyOnWriteArrayList<>();
        connection.goAwayHandler(goAway -> goAwayCodes.add(goAway.getErrorCode()));
        Awaits.until(() -> upstreamConnections.size() == poolSize,
                "the upstream to accept one connection per upload holding one", Awaits.CONNECT_CEILING_SECONDS);
        assertEquals(List.of(), upstreamStarted,
                "precondition: the uploads holding a connection have sent no body, so no request head reached the upstream");
        int streamWindow = new Http2Settings().getInitialWindowSize();
        HttpClientRequest waiting = open(http2Client, port, "POST", "/up/waiting");
        waiting.setChunked(true);
        Awaits.connect(waiting.write(Buffer.buffer(new byte[streamWindow])),
                "one whole stream window of the upload waiting for a connection to be sent");
        List<HttpClientRequest> uploads = new ArrayList<>(holding);
        uploads.add(waiting);
        List<Future<Answer>> answers = uploads.stream().map(GatewayEdgeEarlyResponseResetTest::answerOf).toList();
        List<String> upstreamRequests = uploads.stream()
                .map(request -> "POST " + request.path().substring(("/" + ROUTE).length()))
                .toList();

        for (HttpClientRequest request : holding) {
            request.end(Generators.letterStrings(4, 12).next());
        }
        waiting.end();
        Awaits.connect(Future.all(answers), "every upload to be answered");

        assertAll("uploads waiting for an upstream connection beside ones holding one",
                () -> assertTrue(answers.stream().allMatch(answer -> answer.result().response().statusCode() == 200
                                && "ok".equals(answer.result().body())),
                        () -> "every upload must be answered 200 ok: " + answers.stream()
                                .map(answer -> answer.result().response().statusCode() + " " + answer.result().body())
                                .toList()),
                () -> assertTrue(upstreamCompleted.containsAll(upstreamRequests),
                        () -> "the upstream must read every body whole: " + upstreamCompleted),
                () -> assertTrue(uploads.stream().allMatch(request -> request.connection() == connection),
                        "every upload must share the one connection"),
                () -> assertTrue(goAwayCodes.isEmpty(), () -> "the edge sent GOAWAY " + goAwayCodes));
    }

    /**
     * The shared body of the still-sending cases: {@link #SENDING_UPLOADS} uploads in batches of
     * {@code batchSize} kept in flight at once. Each batch starts once every upload of the previous one
     * has been answered and its stream has ended. A batch that fits the upstream pool is meant to find
     * every upload a connection; a larger batch waits for connections by design.
     */
    private void assertUploadsStillSendingWhenAnsweredStayOnOneConnection(HttpServerConfig serverOptions,
            int batchSize) throws Exception {
        int port = startEdge(new EdgeHardeningOptions(), serverOptions);
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        List<HttpConnection> connections = new CopyOnWriteArrayList<>();
        List<Long> goAwayCodes = new CopyOnWriteArrayList<>();
        List<SendingUpload> uploads = new ArrayList<>();

        for (int started = 0; started < SENDING_UPLOADS; started += batchSize) {
            List<SendingUpload> batch = new ArrayList<>();
            for (int i = 0; i < batchSize; i++) {
                batch.add(startSendingUpload(http2Client, port, "/up" + EARLY + "-sending-" + (started + i),
                        connections, goAwayCodes));
            }
            for (SendingUpload upload : batch) {
                upload.settle();
            }
            uploads.addAll(batch);
        }

        List<SendingUpload> notAnswered = uploads.stream()
                .filter(upload -> upload.answer() == null || upload.answer().response().statusCode() != 200
                        || !earlyAnswer.equals(upload.answer().body()))
                .toList();
        List<SendingUpload> notResetByGateway = uploads.stream()
                .filter(upload -> !(upload.streamEnd() instanceof StreamResetException reset && reset.getCode() == 0L))
                .toList();
        assertAll("uploads still sending when answered early",
                () -> assertEquals(SENDING_UPLOADS, uploads.size()),
                () -> assertTrue(notAnswered.isEmpty(), () -> notAnswered.size()
                        + " upload(s) were not answered whole: "
                        + notAnswered.stream().map(upload -> upload.outcome(upstreamStarted)).toList()),
                () -> assertTrue(notResetByGateway.isEmpty(), () -> notResetByGateway.size()
                        + " stream(s) did not end in the gateway's NO_ERROR reset, first: "
                        + notResetByGateway.getFirst().outcome(upstreamStarted)),
                () -> assertTrue(goAwayCodes.isEmpty(), () -> "the edge sent GOAWAY " + goAwayCodes),
                () -> assertEquals(1, connections.size(), "every upload must share the one connection"),
                () -> assertTrue(uploads.stream().allMatch(upload -> upload.sent().get() < UPLOAD_CAP_BYTES),
                        "every upload must have been stopped by the gateway, not by its own cap"),
                () -> assertEquals(0.0, errorCount(INBOUND_BODY_ABORTED),
                        "the gateway's own resets are never metered as aborted inbound bodies"));
    }

    @Test
    @DisplayName("a body that ended before the response completed is not reset")
    void endedBodyIsNotReset() throws Exception {
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        HttpClientRequest request = open(http2Client, frontPort, "POST", "/up/ended");
        CompletableFuture<Throwable> streamEnd = new CompletableFuture<>();
        request.exceptionHandler(streamEnd::complete);

        Answer answer = Awaits.connect(request.send(Generators.letterStrings(4, 12).next())
                        .compose(response -> response.body()
                                .map(body -> new Answer(response, body.toString(), request.connection()))),
                "the request to be answered");
        Answer after = sendAfter(http2Client, frontPort);

        assertAll("a body that ended before the response",
                () -> assertEquals(200, answer.response().statusCode()),
                () -> assertEquals("ok", answer.body()),
                () -> assertEquals(200, after.response().statusCode()),
                () -> assertFalse(streamEnd.isDone(), () -> "the stream must not be reset: " + streamEnd.getNow(null)),
                () -> assertTrue(upstreamCompleted.contains("POST /ended"), "the body reached the upstream whole"),
                () -> assertEquals(List.of(), upstreamAborted));
    }

    /**
     * Answers the gateway writes itself to an upload whose body is still open, each reset because the
     * body is still open. The framing rejection ends the same way; that case, with a sibling stream on
     * the connection, is {@code GatewayEdgeFramingCorpusTest.gateRejectionOnHttp2EndsOnlyTheOffendingStream}.
     */
    enum GatewayAnswer {
        UNROUTED_PROBLEM("POST", "/unrouted/upload", 404, Map.of()),
        REDIRECT("POST", "/moved/upload", 308, Map.of()),
        PREFLIGHT_SHORT_CIRCUIT("OPTIONS", "/up/upload", 204,
                Map.of("Origin", ORIGIN, "Access-Control-Request-Method", "POST"));

        private final String method;
        private final String path;
        private final int status;
        private final Map<String, String> headers;

        GatewayAnswer(String method, String path, int status, Map<String, String> headers) {
            this.method = method;
            this.path = path;
            this.status = status;
            this.headers = headers;
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(GatewayAnswer.class)
    @DisplayName("an answer the gateway writes to an open HTTP/2 upload is followed by a NO_ERROR reset")
    void gatewayWrittenAnswerIsFollowedByANoErrorReset(GatewayAnswer gatewayAnswer) throws Exception {
        HttpClient http2Client = client(HttpVersion.HTTP_2);

        Upload upload = startUpload(http2Client, frontPort, gatewayAnswer.method, gatewayAnswer.path,
                gatewayAnswer.headers);
        Answer answer = Awaits.connect(answerOf(upload.request()), "the gateway's answer to arrive whole");
        Throwable streamEnd = Awaits.connect(upload.streamEnd(), "the edge to reset the open upload stream");
        Answer after = sendAfter(http2Client, frontPort);

        assertAll(gatewayAnswer.name(),
                () -> assertEquals(gatewayAnswer.status, answer.response().statusCode(), answer.body()),
                () -> assertNull(answer.response().getHeader("Connection"),
                        "an HTTP/2 answer must not carry the connection-specific header"),
                () -> assertEquals(0L, assertInstanceOf(StreamResetException.class, streamEnd).getCode(),
                        "the stream must be reset with NO_ERROR"),
                () -> assertEquals(200, after.response().statusCode(), "a further stream is served"),
                () -> assertSame(upload.request().connection(), after.connection(),
                        "the further stream reuses the connection the answer was written on"),
                () -> assertEquals(List.of(AFTER_GET), upstreamStarted, "nothing of the upload reached the upstream"));
    }

    /**
     * The admission {@code 503} written to an upload whose body is still open, on a front server with
     * Vert.x's default single-stream connection window of 65,535 bytes. The refused upload sends one
     * whole stream window of body before it is answered, so the body the gateway no longer reads uses
     * the connection window up. The {@code NO_ERROR} reset the one end rule writes after the {@code 503}
     * closes the stream, and closing it returns that body's credit to the connection window: the upload
     * that holds the one admission permit on the same connection — only its head sent until then — can
     * afterwards send its whole body and is answered. Were the refused stream left open, no further
     * byte could be sent on the connection and the admitted upload would stall until the gateway's
     * upstream timeout answered it. The connection itself stays open: once the admitted upload has
     * given its permit back, a further stream on it is admitted and served.
     */
    @Test
    @DisplayName("an admission-refused HTTP/2 upload is reset NO_ERROR and returns the connection window its body used")
    void admissionRefusedUploadReturnsItsConnectionWindow() throws Exception {
        int port = startEdge(new EdgeHardeningOptions(new EdgeHardeningConfig(1, 1)));
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        HttpClientRequest admitted = open(http2Client, port, "POST", "/up/admitted");
        admitted.setChunked(true);
        Awaits.connect(admitted.writeHead(), "the head of the upload holding the one admission permit");
        HttpConnection connection = admitted.connection();
        List<Long> goAwayCodes = new CopyOnWriteArrayList<>();
        AtomicBoolean connectionClosed = new AtomicBoolean();
        connection.goAwayHandler(goAway -> goAwayCodes.add(goAway.getErrorCode()));
        connection.closeHandler(closed -> connectionClosed.set(true));
        Awaits.until(() -> upstreamConnections.size() == 1,
                "the admitted upload to hold an upstream connection", Awaits.CONNECT_CEILING_SECONDS);
        int connectionWindow = new Http2Settings().getInitialWindowSize();

        Upload refused = startUpload(http2Client, port, "POST", "/up/refused", Map.of(),
                Generators.letterStrings(connectionWindow, connectionWindow).next());
        Answer answer = Awaits.connect(answerOf(refused.request()), "the 503 to arrive");
        Answer admittedAnswer = Awaits.connect(
                admitted.end(Generators.letterStrings(4, 12).next()).compose(sent -> answerOf(admitted)),
                "the admitted upload to send its whole body on the connection and be answered");
        Throwable streamEnd = Awaits.connect(refused.streamEnd(), "the edge to reset the refused upload stream");
        Awaits.until(() -> probeStatus(http2Client, port) == 308,
                "the admitted upload to give its admission permit back", Awaits.ADMISSION_RELEASE_CEILING_SECONDS);
        Answer after = probe(http2Client, port);

        assertAll("an admission reject of an open HTTP/2 upload",
                () -> assertEquals(503, answer.response().statusCode()),
                () -> assertEquals(0L, assertInstanceOf(StreamResetException.class, streamEnd).getCode(),
                        "the stream must be reset with NO_ERROR"),
                () -> assertEquals(200, admittedAnswer.response().statusCode(),
                        "the admitted upload sends its body after the refused one used the connection window up"),
                () -> assertEquals("ok", admittedAnswer.body()),
                () -> assertTrue(upstreamCompleted.contains("POST /admitted"),
                        () -> "the upstream must read the admitted body whole: " + upstreamCompleted),
                () -> assertSame(connection, refused.request().connection(),
                        "the refused stream shares the connection of the admitted one"),
                () -> assertEquals(308, after.response().statusCode(), "a further stream is admitted and served"),
                () -> assertSame(connection, after.connection(), "the further stream reuses the connection"),
                () -> assertFalse(connectionClosed.get(), "the connection must stay open"),
                () -> assertTrue(goAwayCodes.isEmpty(), () -> "the edge sent GOAWAY " + goAwayCodes),
                () -> assertFalse(upstreamStarted.contains("POST /refused"),
                        "the refused upload never reaches the upstream"));
    }

    /**
     * An upload that waits for a pooled upstream connection, ended by its client before it got one. The
     * upstream client's HTTP/1.1 pool holds {@link #upstreamPoolSize()} connections; that many uploads
     * take every one of them with only their heads sent, and the admission cap leaves exactly one
     * further permit, which the waiting upload takes. Its dispatch waits for a free connection while it
     * sends one whole stream window of body the gateway does not read yet — on a front server with
     * Vert.x's default single-stream connection window that uses the connection window up. The client
     * then resets the waiting upload. Its admission permit must come back while every pooled connection
     * is still held — the edge's admission ({@code EdgeAdmission.tryAdmit()}) admits a request to another
     * route again rather than refusing it {@code 503} — and the window its body used must return to the
     * connection, so the uploads holding a connection can still send their whole bodies, which the
     * upstream reads to their end, and are answered on a connection that stays open.
     */
    @Test
    @DisplayName("an upload reset while it waits for an upstream connection returns its connection window and its admission permit")
    void uploadResetWhileWaitingForAnUpstreamConnectionReturnsItsWindowAndPermit() throws Exception {
        int poolSize = upstreamPoolSize();
        int port = startEdge(new EdgeHardeningOptions(new EdgeHardeningConfig(poolSize + 1, 1)));
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        List<HttpClientRequest> holding = new ArrayList<>();
        for (int i = 0; i < poolSize; i++) {
            HttpClientRequest request = open(http2Client, port, "POST", "/up/pooled-" + i);
            request.setChunked(true);
            Awaits.connect(request.writeHead(), "the head of the upload holding upstream connection " + i);
            holding.add(request);
        }
        HttpConnection connection = holding.getFirst().connection();
        List<Long> goAwayCodes = new CopyOnWriteArrayList<>();
        AtomicBoolean connectionClosed = new AtomicBoolean();
        connection.goAwayHandler(goAway -> goAwayCodes.add(goAway.getErrorCode()));
        connection.closeHandler(closed -> connectionClosed.set(true));
        List<Future<Answer>> answers = holding.stream().map(GatewayEdgeEarlyResponseResetTest::answerOf).toList();
        List<String> holdingUpstreamRequests = holding.stream()
                .map(request -> "POST " + request.path().substring(("/" + ROUTE).length()))
                .toList();
        Awaits.until(() -> upstreamConnections.size() == poolSize,
                "the upstream to accept one connection per upload holding one", Awaits.CONNECT_CEILING_SECONDS);
        int streamWindow = new Http2Settings().getInitialWindowSize();
        HttpClientRequest waiting = open(http2Client, port, "POST", "/up/queued");
        waiting.setChunked(true);
        Awaits.connect(waiting.write(Buffer.buffer(new byte[streamWindow])),
                "one whole stream window of the upload waiting for a connection to be sent");
        int probeWhileWaiting = probeStatus(http2Client, port);

        waiting.reset();
        Awaits.until(() -> probeStatus(http2Client, port) == 308,
                "the admission permit of the reset upload to be returned", Awaits.ADMISSION_RELEASE_CEILING_SECONDS);
        int probeAfterTheReset = probeStatus(http2Client, port);
        List<String> answeredBeforeThePermitReturned = answers.stream().filter(Future::isComplete)
                .map(answer -> answer.succeeded() ? String.valueOf(answer.result().response().statusCode())
                        : String.valueOf(answer.cause()))
                .toList();
        for (HttpClientRequest request : holding) {
            request.end(Generators.letterStrings(4, 12).next());
        }
        Awaits.connect(Future.all(answers), "every upload holding a connection to be answered");

        assertAll("an upload reset while waiting for an upstream connection",
                () -> assertEquals(503, probeWhileWaiting,
                        "precondition: the waiting upload holds the last admission permit"),
                () -> assertEquals(308, probeAfterTheReset,
                        "the permit of the reset upload is returned, so the edge admits a request again"),
                () -> assertEquals(List.of(), answeredBeforeThePermitReturned,
                        "the permit must return while every pooled connection is still held, not once an upload "
                                + "holding one has been answered"),
                () -> assertTrue(answers.stream().allMatch(answer -> answer.result().response().statusCode() == 200
                                && "ok".equals(answer.result().body())),
                        () -> "every upload holding a connection must be answered 200 ok: " + answers.stream()
                                .map(answer -> answer.result().response().statusCode() + " " + answer.result().body())
                                .toList()),
                () -> assertTrue(upstreamCompleted.containsAll(holdingUpstreamRequests),
                        () -> "the upstream must read every body of an upload holding a connection whole: "
                                + upstreamCompleted),
                () -> assertTrue(holding.stream().allMatch(request -> request.connection() == connection),
                        "every upload must share the one connection"),
                () -> assertSame(connection, waiting.connection(), "the reset upload shared it too"),
                () -> assertFalse(connectionClosed.get(), "the connection must stay open"),
                () -> assertTrue(goAwayCodes.isEmpty(), () -> "the edge sent GOAWAY " + goAwayCodes));
    }

    @Test
    @DisplayName("HTTP/1.1 — an early upstream answer is not reset and adds no Connection: close")
    void http1EarlyAnswerIsUnchanged() throws Exception {
        HttpClient http1Client = client(HttpVersion.HTTP_1_1);

        Upload upload = startUpload(http1Client, frontPort, "POST", "/up" + EARLY + "-h1", Map.of());
        Answer answer = Awaits.connect(answerOf(upload.request()), "the early answer to arrive");
        Awaits.connect(upload.request().end(), "the rest of the upload to be sent");
        Awaits.until(() -> upstreamCompleted.contains("POST " + EARLY + "-h1"),
                "the upstream to read the whole upload", Awaits.CONNECT_CEILING_SECONDS);

        assertAll("an early answer over HTTP/1.1",
                () -> assertEquals(200, answer.response().statusCode()),
                () -> assertEquals(earlyAnswer, answer.body()),
                () -> assertNull(answer.response().getHeader("Connection"),
                        "an early answer must not retire the HTTP/1.1 connection"),
                () -> assertFalse(upload.streamEnd().isDone(),
                        () -> "an HTTP/1.1 request is never reset: " + upload.streamEnd().getNow(null)),
                () -> assertEquals(List.of(), upstreamAborted, "the upstream received the upload whole"));
    }

    /**
     * A client that drops its connection mid-upload, before any answer: the gateway resets the upstream
     * request still receiving the body — the same reset an early answer makes, here caused by the client
     * — and on HTTP/1.1 that reset costs the upstream connection. That connection, too, must reach the
     * upstream as a TCP reset and not as an orderly close, so a client dropping uploads at rate holds no
     * gateway port in {@code TIME_WAIT} either.
     */
    @Test
    @DisplayName("a client dropping its upload mid-body: the upstream connection the gateway closes is reset, not closed in order")
    void droppedUploadUpstreamConnectionIsClosedByReset() throws Exception {
        String upstreamPath = HELD + "-drop-reset";
        List<String> upload = List.of("POST " + upstreamPath);
        NetSocket socket = startRawUpload(upstreamPath);

        Awaits.connect(socket.close(), "the client to drop its connection mid-upload");
        Awaits.until(() -> errorCount(INBOUND_BODY_ABORTED) == 1.0 && !connectionsCarrying(upload).isEmpty()
                        && connectionsCarrying(upload).stream().allMatch(UpstreamConnection::ended),
                "the upstream connection of the dropped upload to end", Awaits.CONNECT_CEILING_SECONDS);

        List<UpstreamConnection> connections = connectionsCarrying(upload);
        assertAll("the upstream connection of a dropped upload",
                () -> assertEquals(1, connections.size(), "the upload reached the upstream on one connection"),
                () -> assertTrue(connections.getFirst().reset(),
                        () -> "the upstream connection must end in a TCP reset: " + connections.getFirst().outcome()),
                () -> assertEquals(1.0, errorCount(INBOUND_BODY_ABORTED), "the drop is still an aborted inbound body"));
    }

    /**
     * Builds an edge over the proxied {@value #ROUTE} route and a redirect route, with a global CORS
     * policy so a preflight is short-circuited, and starts a front server for it.
     *
     * @return the port the edge listens on
     */
    private int startEdge(EdgeHardeningOptions hardening) throws Exception {
        return startEdge(hardening, singleWindowServerConfig());
    }

    /**
     * Builds the edge as {@link #startEdge(EdgeHardeningOptions)} does, on a front server started with
     * {@code serverOptions}.
     *
     * @return the port the edge listens on
     */
    private int startEdge(EdgeHardeningOptions hardening, HttpServerConfig serverOptions) throws Exception {
        Set<HttpMethod> getAndPost = Set.of(HttpMethod.GET, HttpMethod.POST);
        GatewayConfig gatewayConfig = ConfigFixtures.gateway()
                .securityHeaders(SecurityHeadersConfig.builder()
                        .cors(SecurityHeadersConfig.Cors.builder()
                                .enabled(Boolean.TRUE)
                                .allowedOrigins(List.of(ORIGIN))
                                .allowedMethods(List.of("GET", "POST"))
                                .build())
                        .build())
                .build();
        GatewayEdgeRoute edge = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                .routes(ConfigFixtures.route(ROUTE, "/" + ROUTE).effectiveAllowedMethods(getAndPost)
                                .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamServer.actualPort(), ""))
                                .build(),
                        ConfigFixtures.route("moved", "/moved").effectiveAllowedMethods(getAndPost)
                                .redirect(RedirectConfig.builder().location("/" + ROUTE + "/new-home").status(308).build())
                                .build())
                .gatewayConfig(gatewayConfig).hardening(hardening).metrics(new SheriffMetrics(meterRegistry))
                .build();
        Router router = Router.router(vertx);
        edge.registerRoutes(router);
        HttpServer frontServer = Awaits.connect(
                vertx.createHttpServer(serverOptions).requestHandler(router).listen(0, LoopbackHost.ADDRESS),
                "the edge front server to start listening");
        frontServers.add(frontServer);
        return frontServer.actualPort();
    }

    /**
     * Front-server options carrying the edge's transport bounds, applied through
     * {@link EdgeHardeningOptions#customizeHttpServer} the way Quarkus applies its customizers.
     */
    private static HttpServerConfig edgeServerOptions() {
        HttpServerConfig options = new HttpServerConfig(new HttpServerOptions());
        options.getHttp2Config().setInitialSettings(new Http2Settings());
        new EdgeHardeningOptions().customizeHttpServer(options);
        return options;
    }

    /**
     * A front server announcing the transport's 100-stream, 65,535-byte single-stream window, the
     * defaults these cases were calibrated for under Vert.x 4: the held-back bodies use up the
     * connection's own window, and retries see the same flow-control behavior.
     */
    private static HttpServerConfig singleWindowServerConfig() {
        HttpServerConfig options = new HttpServerConfig(new HttpServerOptions());
        options.getHttp2Config()
                .setInitialSettings(new Http2Settings().setMaxConcurrentStreams(100))
                .setConnectionWindowSize(Http2Settings.DEFAULT_INITIAL_WINDOW_SIZE);
        return options;
    }

    /**
     * Pins the front server's HTTP/2 reset-guard limit to {@code limit} for this test, where the
     * configured value is far above the default so the test can trip the guard quickly.
     */
    private static HttpServerConfig withRstFloodLimit(HttpServerConfig options, int limit) {
        options.getHttp2Config().setRstFloodMaxRstFramePerWindow(limit);
        return options;
    }

    /** The HTTP/1.1 connections the gateway's upstream client pools per upstream: Vert.x's default. */
    private static int upstreamPoolSize() {
        return new PoolOptions().getHttp1MaxSize();
    }

    /**
     * Opens an upload on {@code client}, records how its stream ends, and sends the first part of its
     * body without ending it — chunked, unless {@code headers} declares a length.
     */
    private Upload startUpload(HttpClient client, int port, String method, String path, Map<String, String> headers)
            throws Exception {
        return startUpload(client, port, method, path, headers, Generators.letterStrings(8, 16).next());
    }

    /**
     * Opens an upload as {@link #startUpload(HttpClient, int, String, String, Map)} does, sending
     * {@code firstPart} as the first part of its body.
     */
    private Upload startUpload(HttpClient client, int port, String method, String path, Map<String, String> headers,
            String firstPart) throws Exception {
        HttpClientRequest request = open(client, port, method, path);
        CompletableFuture<Throwable> streamEnd = new CompletableFuture<>();
        request.exceptionHandler(streamEnd::complete);
        headers.forEach(request::putHeader);
        if (!headers.containsKey(CONTENT_LENGTH)) {
            request.setChunked(true);
        }
        Awaits.connect(request.write(firstPart), "the first part of the " + method + " " + path + " body to be sent");
        return new Upload(request, streamEnd);
    }

    /**
     * Opens a raw HTTP/1.1 connection to the edge, sends a chunked {@code POST} to the {@value #ROUTE}
     * route for {@code upstreamPath} with one chunk of its body, and waits until the upstream has
     * received the request head — the upload is then in flight and never ended.
     *
     * @return the client socket, still open
     */
    private NetSocket startRawUpload(String upstreamPath) throws Exception {
        NetSocket socket = Awaits.connect(netClient.connect(frontPort, LoopbackHost.ADDRESS),
                "the raw TCP client to connect to the edge");
        socket.write("POST /" + ROUTE + upstreamPath + " HTTP/1.1" + CRLF + "Host: localhost:" + frontPort + CRLF
                + "Transfer-Encoding: chunked" + CRLF + CRLF + "5" + CRLF + "hello" + CRLF);
        Awaits.until(() -> upstreamStarted.contains("POST " + upstreamPath),
                "the upstream to receive the head of the dispatched upload", Awaits.CONNECT_CEILING_SECONDS);
        return socket;
    }

    /** The stub upstream connections that carried any of {@code requests}. */
    private List<UpstreamConnection> connectionsCarrying(List<String> requests) {
        return upstreamConnections.stream()
                .filter(connection -> connection.requests().stream().anyMatch(requests::contains))
                .toList();
    }

    /**
     * Opens an upload on {@code client} that keeps sending its body chunk after chunk — as fast as flow
     * control lets it, up to {@link #UPLOAD_CAP_BYTES} — until its stream ends, and records the first
     * GOAWAY of every connection it is sent on.
     */
    private SendingUpload startSendingUpload(HttpClient client, int port, String path,
            List<HttpConnection> connections, List<Long> goAwayCodes) throws Exception {
        HttpClientRequest request = open(client, port, "POST", path);
        HttpConnection connection = request.connection();
        if (!connections.contains(connection)) {
            connections.add(connection);
            connection.goAwayHandler(goAway -> goAwayCodes.add(goAway.getErrorCode()));
        }
        CompletableFuture<Throwable> streamEnd = new CompletableFuture<>();
        request.exceptionHandler(streamEnd::complete);
        request.setChunked(true);
        Future<Answer> answer = answerOf(request);
        AtomicLong sent = new AtomicLong();
        pump(request, Buffer.buffer(Generators.letterStrings(CHUNK_BYTES, CHUNK_BYTES).next()), streamEnd, sent);
        return new SendingUpload(request, answer, streamEnd, sent);
    }

    /**
     * Writes {@code chunk} to {@code request} while the stream accepts it and has not ended, and resumes
     * once it drains again — the way an uploading client keeps its data in flight.
     */
    private static void pump(HttpClientRequest request, Buffer chunk, CompletableFuture<Throwable> streamEnd,
            AtomicLong sent) {
        while (!streamEnd.isDone() && sent.get() < UPLOAD_CAP_BYTES && !request.writeQueueFull()) {
            request.write(chunk);
            sent.addAndGet(chunk.length());
        }
        if (!streamEnd.isDone() && sent.get() < UPLOAD_CAP_BYTES) {
            request.drainHandler(drained -> pump(request, chunk, streamEnd, sent));
        }
    }

    /**
     * Starts a TCP relay in front of {@code targetPort} that forwards everything it receives, in each
     * direction, {@value #LINK_LATENCY_MILLIS} ms late and in the order it arrived — a link with latency
     * between a client and the edge. A connection's close is forwarded the same way, behind its data.
     *
     * @return the port the relay listens on
     */
    private int startLatencyRelay(int targetPort) throws Exception {
        NetServer relay = Awaits.connect(vertx.createNetServer().connectHandler(inbound -> {
            inbound.pause();
            netClient.connect(targetPort, LoopbackHost.ADDRESS).onComplete(connected -> {
                if (connected.failed()) {
                    inbound.close();
                    return;
                }
                NetSocket outbound = connected.result();
                relayLate(inbound, outbound);
                relayLate(outbound, inbound);
                inbound.resume();
            });
        }).listen(0, LoopbackHost.ADDRESS), "the latency relay to start listening");
        latencyRelays.add(relay);
        return relay.actualPort();
    }

    /** Forwards what {@code from} receives, and its close, to {@code to} {@value #LINK_LATENCY_MILLIS} ms late. */
    private void relayLate(NetSocket from, NetSocket to) {
        // Touched only on from's event loop: its handlers and the timers they set run there.
        Deque<Runnable> pending = new ArrayDeque<>();
        from.handler(chunk -> runLate(pending, () -> to.write(chunk)));
        from.closeHandler(closed -> runLate(pending, to::close));
    }

    /**
     * Runs {@code action} {@value #LINK_LATENCY_MILLIS} ms from now, after every action queued before it:
     * each timer runs the oldest pending action, so the order holds even if two timers fire out of order.
     */
    private void runLate(Deque<Runnable> pending, Runnable action) {
        pending.addLast(action);
        vertx.setTimer(LINK_LATENCY_MILLIS, fired -> pending.removeFirst().run());
    }

    /**
     * Opens an upload on {@code client} that trickles its body: a small first part at once, then
     * {@value #TRICKLE_FRAMES} more small parts {@value #TRICKLE_GAP_MILLIS} ms apart, the last one
     * ending the body — unless its stream has ended first. Records the first GOAWAY of every connection
     * it is sent on.
     */
    private TricklingUpload startTricklingUpload(HttpClient client, int port, String path,
            List<HttpConnection> connections, List<Long> goAwayCodes) throws Exception {
        HttpClientRequest request = open(client, port, "POST", path);
        HttpConnection connection = request.connection();
        if (!connections.contains(connection)) {
            connections.add(connection);
            connection.goAwayHandler(goAway -> goAwayCodes.add(goAway.getErrorCode()));
        }
        CompletableFuture<Throwable> streamEnd = new CompletableFuture<>();
        request.exceptionHandler(streamEnd::complete);
        request.setChunked(true);
        Future<Answer> answer = answerOf(request);
        Buffer part = Buffer.buffer(Generators.letterStrings(16, 32).next());
        Awaits.connect(request.write(part), "the first part of the trickling " + path + " body to be sent");
        trickle(request, part, streamEnd, TRICKLE_FRAMES);
        return new TricklingUpload(request, answer, streamEnd);
    }

    /** Writes {@code part} to {@code request} {@value #TRICKLE_GAP_MILLIS} ms from now, the last of {@code remaining} ending the body. */
    private void trickle(HttpClientRequest request, Buffer part, CompletableFuture<Throwable> streamEnd,
            int remaining) {
        vertx.setTimer(TRICKLE_GAP_MILLIS, fired -> {
            if (streamEnd.isDone()) {
                return;
            }
            if (remaining == 1) {
                request.end(part);
            } else {
                request.write(part);
                trickle(request, part, streamEnd, remaining - 1);
            }
        });
    }

    /**
     * Writes {@code part} to {@code request} {@value #TRICKLE_GAP_MILLIS} ms from now and again after each
     * gap, {@code remaining} times in all, and then stops without ending the body. Completes
     * {@code trickled} with {@code written} plus the frames written here, which falls short of
     * {@code remaining} only when the stream ended first.
     */
    private void trickleThenStop(HttpClientRequest request, Buffer part, CompletableFuture<Throwable> streamEnd,
            int remaining, int written, CompletableFuture<Integer> trickled) {
        vertx.setTimer(TRICKLE_GAP_MILLIS, fired -> {
            if (streamEnd.isDone()) {
                trickled.complete(written);
                return;
            }
            request.write(part);
            if (remaining == 1) {
                trickled.complete(written + 1);
            } else {
                trickleThenStop(request, part, streamEnd, remaining - 1, written + 1, trickled);
            }
        });
    }

    /** Writes {@code part} to {@code request} every {@value #FAST_TRICKLE_GAP_MILLIS} ms until its stream has ended. */
    private void trickleUntilEnded(HttpClientRequest request, Buffer part, CompletableFuture<Throwable> streamEnd) {
        vertx.setTimer(FAST_TRICKLE_GAP_MILLIS, fired -> {
            if (!streamEnd.isDone()) {
                request.write(part);
                trickleUntilEnded(request, part, streamEnd);
            }
        });
    }

    /** Sends a well-framed GET on {@code client}'s connection to {@code port} and returns its answer. */
    private Answer sendAfter(HttpClient client, int port) throws Exception {
        HttpClientRequest after = open(client, port, "GET", "/up/after");
        return Awaits.connect(after.end().compose(sent -> answerOf(after)), "a further stream to be answered");
    }

    /**
     * Sends a bodyless GET to the redirect route on {@code client}'s connection to {@code port}: it is
     * answered {@code 308} when the edge admits it and {@code 503} when the admission cap is exhausted,
     * and it never reaches the upstream or waits for an upstream connection.
     *
     * @return the answer to the probe
     */
    private static Answer probe(HttpClient client, int port) throws Exception {
        HttpClientRequest probe = open(client, port, "GET", "/moved/probe");
        return Awaits.connect(probe.end().compose(sent -> answerOf(probe)), "an admission probe to be answered");
    }

    /**
     * Sends the admission {@link #probe probe}.
     *
     * @return the status the probe was answered with
     */
    private static int probeStatus(HttpClient client, int port) throws Exception {
        return probe(client, port).response().statusCode();
    }

    /** The answer to {@code request}: its response, with the body read whole. */
    private static Future<Answer> answerOf(HttpClientRequest request) {
        return request.response().compose(response -> response.body()
                .map(body -> new Answer(response, body.toString(), request.connection())));
    }

    private static HttpClientRequest open(HttpClient client, int port, String method, String path) throws Exception {
        return Awaits.connect(client.request(io.vertx.core.http.HttpMethod.valueOf(method), port,
                LoopbackHost.ADDRESS, path), "the " + method + " " + path + " request to open");
    }

    /** A client speaking {@code version} (HTTP/2 with prior knowledge), closed in {@link #tearDown()}. */
    private HttpClient client(HttpVersion version) {
        HttpClient client = vertx.createHttpClient(new HttpClientOptions()
                .setProtocolVersion(version).setHttp2ClearTextUpgrade(false));
        httpClients.add(client);
        return client;
    }

    /** The {@code sheriff_errors_total} count of the {@value #ROUTE} route for one event, {@code 0} when absent. */
    private double errorCount(String event) {
        var counter = meterRegistry.find(SheriffMetrics.ERRORS_TOTAL).tags("route", ROUTE, "event", event).counter();
        return counter == null ? 0.0 : counter.count();
    }

    /** An upload whose body is still open, and the way its stream ended once it has. */
    private record Upload(HttpClientRequest request, CompletableFuture<Throwable> streamEnd) {
    }

    /** An upload that trickles its body: its answer and, when the stream ended in a reset, that reset. */
    private record TricklingUpload(HttpClientRequest request, Future<Answer> answer,
    CompletableFuture<Throwable> streamEnd) {

        /** @return whether the answer arrived as a whole {@code 200} carrying {@code expectedBody} */
        boolean answeredWith(String expectedBody) {
            return answer.succeeded() && answer.result().response().statusCode() == 200
                    && expectedBody.equals(answer.result().body());
        }

        /** @return how this upload ended, for a failure message */
        String outcome() {
            String answered = answer.succeeded()
                    ? answer.result().response().statusCode() + " " + answer.result().body()
                    : String.valueOf(answer.cause());
            return request.path() + ": answer=" + answered + ", streamEnd=" + streamEnd.getNow(null);
        }
    }

    /** An upload that keeps sending until its stream ends: its answer, how it ended and what it sent. */
    private static final class SendingUpload {

        private final HttpClientRequest request;
        private final Future<Answer> answerFuture;
        private final CompletableFuture<Throwable> streamEndFuture;
        private final AtomicLong sent;
        private @Nullable Answer answer;
        private @Nullable Throwable streamEnd;
        private @Nullable Throwable failure;

        SendingUpload(HttpClientRequest request, Future<Answer> answer, CompletableFuture<Throwable> streamEnd,
                AtomicLong sent) {
            this.request = request;
            this.answerFuture = answer;
            this.streamEndFuture = streamEnd;
            this.sent = sent;
        }

        /** Waits for the answer and the end of the stream, recording a failure of either instead of throwing. */
        void settle() throws InterruptedException {
            try {
                answer = Awaits.connect(answerFuture, "the early answer to " + request.path() + " to arrive whole");
                streamEnd = Awaits.connect(streamEndFuture, "the stream of " + request.path() + " to end");
            } catch (ExecutionException | TimeoutException settleFailure) {
                failure = settleFailure;
            }
        }

        @Nullable
        Answer answer() {
            return answer;
        }

        @Nullable
        Throwable streamEnd() {
            return streamEnd;
        }

        AtomicLong sent() {
            return sent;
        }

        /**
         * @param upstreamStarted every request the stub upstream received a head for
         * @return how this upload ended, and whether its request head reached the upstream, for a failure
         *         message
         */
        String outcome(List<String> upstreamStarted) {
            return request.path() + ": status=" + (answer == null ? "none" : answer.response().statusCode())
                    + ", upstreamStarted="
                    + upstreamStarted.contains("POST " + request.path().substring(("/" + ROUTE).length()))
                    + ", body=" + (answer == null ? "none" : answer.body())
                    + ", streamEnd=" + streamEnd + ", failure=" + (failure == null ? null : failure.getClass().getName()
                    + ": " + failure.getMessage().lines().findFirst().orElse("")) + ", sent=" + sent.get();
        }
    }

    /**
     * One connection the stub upstream accepted: the requests it carried, and how it ended. It ended in
     * order when its close arrived with no failure before it, and in a reset when the peer's TCP reset
     * reached it first as an {@link IOException}. Both handlers run on the connection's event loop, the
     * failure before the close, so a connection seen as ended already carries its failure.
     */
    private static final class UpstreamConnection {

        private final HttpConnection connection;
        private final List<String> requests = new CopyOnWriteArrayList<>();
        private final AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();
        private final AtomicBoolean closed = new AtomicBoolean();

        UpstreamConnection(HttpConnection connection) {
            this.connection = connection;
        }

        HttpConnection connection() {
            return connection;
        }

        List<String> requests() {
            return requests;
        }

        /** Records the first failure the connection reported. */
        void failed(Throwable cause) {
            failure.compareAndSet(null, cause);
        }

        void closed() {
            closed.set(true);
        }

        boolean ended() {
            return closed.get();
        }

        /** @return whether the peer's TCP reset reached the connection before its close */
        boolean reset() {
            return closed.get() && failure.get() instanceof IOException;
        }

        /** @return how this connection ended, for a failure message */
        String outcome() {
            Throwable cause = failure.get();
            if (!closed.get()) {
                return requests + " still open";
            }
            if (cause == null) {
                return requests + " closed in order";
            }
            String kind = cause instanceof IOException ? "reset" : "failed";
            return requests + " " + kind + ": " + cause.getClass().getName() + ": " + cause.getMessage();
        }
    }

    /** The response to one client request, its body read whole, and the connection it was sent on. */
    private record Answer(HttpClientResponse response, String body, HttpConnection connection) {
    }
}
