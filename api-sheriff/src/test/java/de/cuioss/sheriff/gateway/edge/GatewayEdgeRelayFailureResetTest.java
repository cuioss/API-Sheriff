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

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;


import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.edge.terminal.TerminalDispatch;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import de.cuioss.test.juli.LogAsserts;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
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
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.PoolOptions;
import io.vertx.core.net.NetClient;
import io.vertx.core.net.NetSocket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * A client that leaves after the gateway handed the upstream response over for relay frees the upstream
 * connection that response held, driven over a live Vert.x edge against a loopback stub upstream.
 * <p>
 * <strong>Why it matters.</strong> When a client leaves mid-body — an HTTP/1.1 client closing its
 * connection, an HTTP/2 client resetting its stream — the write side of the relay pipe fails. A Vert.x
 * pipe whose destination fails resumes its source with no handler on it, so without a reset the upstream
 * body would be read and discarded to its end, and the pooled upstream connection would stay leased until
 * the upstream finished. An upstream whose body never ends would hold the connection for the life of the
 * process, and a few such requests would exhaust the pool for every client of the route. The terminal
 * dispatch therefore resets the upstream exchange when the relay fails after the hand-over.
 * <p>
 * <strong>What the stub upstream does.</strong> It is HTTP/1.1 only, as the gateway's default upstream
 * client is. A request under {@value #ENDLESS} is answered at once with a chunked {@code 200} head and a
 * first chunk, then one chunk every {@value #CHUNK_INTERVAL_MILLIS} ms until its response is closed or
 * fails — which is how it observes the gateway resetting the upstream request, the reset closing the
 * HTTP/1.1 upstream connection. A request under {@value #QUIET} is answered with the same head and first
 * chunk and then nothing at all: the upstream goes quiet without ending its body. Every other request is
 * answered {@code ok} at once.
 * <p>
 * <strong>Why the quiet upstream is its own case.</strong> While the upstream keeps sending, the relay's
 * next write to a client that has gone fails, and that write failure fails the relay. A quiet upstream
 * gives the relay nothing to write, so the only signal that the client has gone is the close of the client
 * response itself — and the relay pipe does not turn that close into a failure on its own: run against a
 * terminal dispatch that waited for the relay alone, the HTTP/1.1 quiet case found the upstream request
 * still open 30 s after its client had closed. The terminal dispatch therefore observes the client
 * response closing before it ended and fails the relay outcome itself, which reaches its single reset
 * site. The quiet cases pin that property for an HTTP/1.1 client closing its connection and for an HTTP/2
 * client resetting its stream.
 * <p>
 * <strong>How the release shows.</strong> Every connection the upstream client pools — the Vert.x default
 * HTTP/1.1 pool size of a fresh {@link PoolOptions}, which the gateway does not change and no fixture seam
 * reaches — is taken by an endless or quiet answer whose client leaves once it has read the response head.
 * Each upstream request must be reset within {@value #RESET_BOUND_MILLIS} ms of its client leaving, and a
 * request that follows on the same route must then be served within the same bound. Without the reset no
 * upstream request is reset, and the request that follows waits on the exhausted pool.
 * <p>
 * <strong>A client that leaves once the answer has been relayed whole.</strong> An HTTP/2 upload the
 * upstream answered before reading its body has the end of its relayed answer held back by the one end
 * rule (ADR-0066) until request data stops arriving. The upload of these cases keeps sending one byte every
 * {@value #TRICKLE_INTERVAL_MILLIS} ms — far inside the wait's 50 ms check, after which the rule would send
 * the PING whose acknowledgement on an unmoved window ends the wait — so the wait is still running when
 * the client, having read the whole answer, resets its stream. The relay itself succeeded; the
 * client leaving during the wait for its end must not be answered as a failed relay, whose failure path
 * would end the response a second time. A {@code DEBUG} record of the terminal dispatch names every relay
 * it answers as failed, and none may appear. A control without the reset pins that the record does not
 * appear for a wait that ends normally either.
 */
@EnableTestLogger(debug = TerminalDispatch.class)
@DisplayName("GatewayEdgeRoute — a relay that fails after the hand-over resets the upstream exchange")
@Tag("isolated-fork")
class GatewayEdgeRelayFailureResetTest {

    /** Closes the default validator of every edge a test builds once that test is over. */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    /** The route every request of this fixture takes; the prefix is stripped upstream. */
    private static final String ROUTE = "up";
    /** The upstream path prefix the stub answers with a body that never ends. */
    private static final String ENDLESS = "/endless";
    /** The upstream path prefix the stub answers with a head and a first chunk, then silence. */
    private static final String QUIET = "/quiet";
    /** How often the stub upstream sends one chunk of an endless body. */
    private static final long CHUNK_INTERVAL_MILLIS = 20L;
    /**
     * How soon after its client left an upstream request must be reset, and how soon the request that
     * follows must be served. A reset on loopback takes milliseconds; the bound leaves room for a loaded
     * machine while staying far below anything an exhausted pool would answer within.
     */
    private static final long RESET_BOUND_MILLIS = 2_000L;
    private static final String CRLF = "\r\n";
    private static final String CHUNK = "x";
    private static final String ANSWER = "ok";
    /** The upstream path prefix of an upload the stub answers {@value #ANSWER} at once, before its body. */
    private static final String EARLY = "/early";
    /**
     * How often an upload whose answer arrived early sends one more body byte: a fifth of the 50 ms check
     * after which the one end rule sends the PING that confirms request data has stopped arriving — the
     * window never stands still that long, so no PING goes out and the wait keeps running.
     */
    private static final long TRICKLE_INTERVAL_MILLIS = 10L;
    /** The start of the {@code DEBUG} record the terminal dispatch writes for every relay it answers as failed. */
    private static final String RELAY_FAILED = "Response relay failed";
    /** The start of the {@code DEBUG} record written when a client leaves while the end of its answer waits. */
    private static final String LEFT_DURING_THE_WAIT = "Client left while the end of its relayed response waited";

    private Vertx vertx;
    private ExecutorService virtualThreadExecutor;
    private HttpServer upstreamServer;
    private HttpServer frontServer;
    private NetClient netClient;
    private final List<HttpClient> httpClients = new CopyOnWriteArrayList<>();

    /** Every request the stub upstream received a head for, as {@code METHOD path}. */
    private final List<String> upstreamStarted = new CopyOnWriteArrayList<>();
    /** Per endless or quiet upstream path, completed with the time its response was closed or failed. */
    private final Map<String, CompletableFuture<Long>> upstreamReset = new ConcurrentHashMap<>();

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
        upstreamServer = Awaits.connect(vertx.createHttpServer(new HttpServerOptions().setHttp2ClearTextEnabled(false))
                .requestHandler(this::handleUpstreamRequest)
                .listen(0, LoopbackHost.ADDRESS), "the stub upstream server to start listening");
        ResolvedUpstream upstream = new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamServer.actualPort(), "");
        // GET for the relayed answers, POST for the uploads the upstream answers early: the fixture seed
        // allows GET alone, and the verb gate answers any other method as an unrouted 404.
        frontServer = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                .routes(ConfigFixtures.route(ROUTE, "/" + ROUTE).upstream(upstream)
                        .effectiveAllowedMethods(EnumSet.of(de.cuioss.sheriff.gateway.config.model.HttpMethod.GET,
                                de.cuioss.sheriff.gateway.config.model.HttpMethod.POST))
                        .build())
                .serve();
        netClient = vertx.createNetClient();
    }

    @AfterEach
    void tearDown() throws Exception {
        for (HttpClient client : httpClients) {
            Awaits.teardown(client.close(), "an HTTP client to close");
        }
        Awaits.teardown(netClient.close(), "the raw TCP client to close");
        Awaits.teardown(frontServer.close(), "the edge front server to close");
        Awaits.teardown(upstreamServer.close(), "the stub upstream server to close");
        virtualThreadExecutor.close();
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    private void handleUpstreamRequest(HttpServerRequest request) {
        upstreamStarted.add(request.method() + " " + request.path());
        HttpServerResponse response = request.response();
        boolean quiet = request.path().startsWith(QUIET);
        if (!quiet && !request.path().startsWith(ENDLESS)) {
            if (request.path().startsWith(EARLY)) {
                // The gateway resets this unfinished request only once it holds back the end of the relayed answer.
                request.connection().closeHandler(closed ->
                        upstreamReset(request.path()).complete(System.nanoTime()));
            }
            response.end(ANSWER);
            return;
        }
        CompletableFuture<Long> reset = upstreamReset(request.path());
        response.closeHandler(closed -> reset.complete(System.nanoTime()));
        response.exceptionHandler(failure -> reset.complete(System.nanoTime()));
        // The first chunk is what makes the gateway send the response head on to its client.
        response.setChunked(true).write(CHUNK);
        if (quiet) {
            return;
        }
        vertx.setPeriodic(CHUNK_INTERVAL_MILLIS, timer -> {
            if (reset.isDone() || response.closed()) {
                vertx.cancelTimer(timer);
            } else {
                response.write(CHUNK);
            }
        });
    }

    @Test
    @DisplayName("HTTP/1.1 — clients closing after the response head free every pooled upstream connection")
    void http1ClientClosingAfterTheHeadResetsTheUpstreamExchange() throws Exception {
        int pooled = new PoolOptions().getHttp1MaxSize();
        List<Long> leftNanos = new ArrayList<>();
        for (int i = 0; i < pooled; i++) {
            leftNanos.add(readHeadThenClose(ENDLESS + "-" + i));
        }

        assertEachUpstreamResetAndTheRouteServes(ENDLESS, pooled, leftNanos);
    }

    @Test
    @DisplayName("HTTP/1.1 — clients closing after the head of a quiet upstream free every pooled upstream connection")
    void http1ClientClosingAfterTheHeadOfAQuietUpstreamResetsTheUpstreamExchange() throws Exception {
        int pooled = new PoolOptions().getHttp1MaxSize();
        List<Long> leftNanos = new ArrayList<>();
        for (int i = 0; i < pooled; i++) {
            leftNanos.add(readHeadThenClose(QUIET + "-" + i));
        }

        assertEachUpstreamResetAndTheRouteServes(QUIET, pooled, leftNanos);
    }

    @Test
    @DisplayName("HTTP/2 — clients resetting their stream after the response head free every pooled upstream connection")
    void http2ClientResettingAfterTheHeadResetsTheUpstreamExchange() throws Exception {
        int pooled = new PoolOptions().getHttp1MaxSize();
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        List<Long> leftNanos = new ArrayList<>();
        for (int i = 0; i < pooled; i++) {
            leftNanos.add(readHeadThenReset(http2Client, ENDLESS + "-" + i));
        }

        assertEachUpstreamResetAndTheRouteServes(ENDLESS, pooled, leftNanos);
    }

    @Test
    @DisplayName("HTTP/2 — streams reset after the head of a quiet upstream free every pooled upstream connection")
    void http2ClientResettingAfterTheHeadOfAQuietUpstreamResetsTheUpstreamExchange() throws Exception {
        int pooled = new PoolOptions().getHttp1MaxSize();
        HttpClient http2Client = client(HttpVersion.HTTP_2);
        List<Long> leftNanos = new ArrayList<>();
        for (int i = 0; i < pooled; i++) {
            leftNanos.add(readHeadThenReset(http2Client, QUIET + "-" + i));
        }

        assertEachUpstreamResetAndTheRouteServes(QUIET, pooled, leftNanos);
    }

    @Test
    @DisplayName("HTTP/2 — a client resetting its upload while the end of its whole relayed answer waits is no failed relay")
    void http2ResetDuringTheEarlyEndWaitOfAWholeAnswerIsNoFailedRelay() throws Exception {
        HttpClient http2Client = client(HttpVersion.HTTP_2);

        EarlyAnswer early = uploadAnsweredEarly(http2Client, EARLY + "-reset", true);
        Answer after = followUp(http2Client);

        assertAll("an upload whose client left once the whole early answer was relayed",
                () -> assertEquals(200, early.status(), "the upstream's answer was relayed"),
                () -> assertEquals(ANSWER, early.body(), "the whole answer was relayed before the client left"),
                () -> assertFalse(early.endReached(), "the client left before the end of the answer reached it"),
                () -> assertEquals(200, after.response().statusCode(), "the request that follows is served"),
                () -> assertSame(early.connection(), after.response().request().connection(),
                        "the request that follows shares the connection, so the reset was handled before it"),
                () -> LogAsserts.assertLogMessagePresentContaining(TestLogLevel.DEBUG, LEFT_DURING_THE_WAIT),
                () -> LogAsserts.assertNoLogMessagePresent(TestLogLevel.DEBUG, RELAY_FAILED));
    }

    @Test
    @DisplayName("control: HTTP/2 — an upload whose whole early answer ends normally is no failed relay")
    void http2EarlyAnswerEndingNormallyIsNoFailedRelay() throws Exception {
        HttpClient http2Client = client(HttpVersion.HTTP_2);

        EarlyAnswer early = uploadAnsweredEarly(http2Client, EARLY + "-ends", false);
        Answer after = followUp(http2Client);

        assertAll("an upload whose early answer ends once its body stops arriving",
                () -> assertEquals(200, early.status()),
                () -> assertEquals(ANSWER, early.body()),
                () -> assertTrue(early.endReached(), "the answer ends once the client stops sending"),
                () -> assertEquals(200, after.response().statusCode(), "the request that follows is served"),
                () -> LogAsserts.assertNoLogMessagePresent(TestLogLevel.DEBUG, RELAY_FAILED));
    }

    /**
     * Opens an HTTP/2 upload to {@code /up{path}}, sends its head with a first body byte — which carries the
     * upstream request head, so the stub answers {@value #ANSWER} at once — and then one byte every
     * {@value #TRICKLE_INTERVAL_MILLIS} ms, never ending the body. Without {@code resetOnceRelayed} the trickle
     * stops once the whole answer has been read, and the end of the answer is awaited. With it the stream is
     * reset once the gateway holds back the end of the answer, which the stub sees as the reset of the upstream
     * request. Reading the whole answer is not enough: its bytes reach the client before the gateway has seen the
     * upstream response end, and a client that leaves in between does leave a relay that failed.
     */
    private EarlyAnswer uploadAnsweredEarly(HttpClient client, String path, boolean resetOnceRelayed) throws Exception {
        HttpClientRequest upload = Awaits.connect(client.request(HttpMethod.POST, frontServer.actualPort(),
                LoopbackHost.ADDRESS, "/" + ROUTE + path), "the POST " + path + " upload to open");
        upload.exceptionHandler(GatewayEdgeRelayFailureResetTest::ignoreOwnReset);
        AtomicBoolean trickling = new AtomicBoolean(true);
        CompletableFuture<String> relayed = new CompletableFuture<>();
        CompletableFuture<Void> endReached = new CompletableFuture<>();
        CompletableFuture<Integer> status = new CompletableFuture<>();
        upload.response().onSuccess(response -> {
            status.complete(response.statusCode());
            response.exceptionHandler(GatewayEdgeRelayFailureResetTest::ignoreOwnReset);
            Buffer body = Buffer.buffer();
            response.handler(chunk -> {
                body.appendBuffer(chunk);
                if (body.length() >= ANSWER.length() && !relayed.isDone()) {
                    if (!resetOnceRelayed) {
                        trickling.set(false);
                    }
                    relayed.complete(body.toString());
                }
            });
            response.endHandler(ended -> endReached.complete(null));
        });

        Awaits.connect(upload.setChunked(true).write(CHUNK), "the head and first body byte of " + path + " to be sent");
        vertx.setPeriodic(TRICKLE_INTERVAL_MILLIS, timer -> {
            if (trickling.get()) {
                upload.write(CHUNK);
            } else {
                vertx.cancelTimer(timer);
            }
        });
        String body = Awaits.connect(relayed, "the whole early answer to " + path + " to be relayed");
        if (resetOnceRelayed) {
            // Run by the event loop that sees the upstream request reset, not by this thread: a pause here would
            // let the wait end first.
            Awaits.connect(upstreamReset(path).thenRun(() -> {
                upload.reset();
                trickling.set(false);
            }), "the gateway to hold back the end of the answer to " + path);
        } else {
            Awaits.connect(endReached, "the early answer to " + path + " to end");
        }
        return new EarlyAnswer(Awaits.connect(status, "the status of " + path), body, endReached.isDone(),
                upload.connection());
    }

    /** Sends {@code GET /up/after} on {@code client} and awaits its whole answer. */
    private Answer followUp(HttpClient client) throws Exception {
        HttpClientRequest after = Awaits.connect(client.request(HttpMethod.GET, frontServer.actualPort(),
                LoopbackHost.ADDRESS, "/" + ROUTE + "/after"), "the follow-up request to open");
        return Awaits.connect(after.end().compose(sent -> answerOf(after)), "the follow-up request to be answered");
    }

    /**
     * Awaits the reset of every upstream request under {@code prefix}, then sends a request that follows on
     * the same route, and asserts that each reset and the answer came within {@link #RESET_BOUND_MILLIS}.
     */
    private void assertEachUpstreamResetAndTheRouteServes(String prefix, int pooled, List<Long> leftNanos)
            throws Exception {
        List<Long> resetMillis = new ArrayList<>();
        for (int i = 0; i < pooled; i++) {
            long reset = Awaits.connect(upstreamReset(prefix + "-" + i),
                    "the upstream request of " + prefix + " answer " + i + " to be reset after its client left");
            resetMillis.add(TimeUnit.NANOSECONDS.toMillis(reset - leftNanos.get(i)));
        }
        HttpClient http1Client = client(HttpVersion.HTTP_1_1);
        long followUpNanos = System.nanoTime();
        HttpClientRequest after = Awaits.connect(http1Client.request(HttpMethod.GET, frontServer.actualPort(),
                LoopbackHost.ADDRESS, "/" + ROUTE + "/after"), "the follow-up request to open");
        Answer answer = Awaits.connect(after.end().compose(sent -> answerOf(after)),
                "the follow-up request to be answered");
        long followUpMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - followUpNanos);

        assertAll("clients leaving after the hand-over on a route whose pooled upstream connections they held",
                () -> assertTrue(resetMillis.stream().allMatch(millis -> millis <= RESET_BOUND_MILLIS),
                        () -> "every upstream request is reset promptly after its client left: " + resetMillis + " ms"),
                () -> assertEquals(200, answer.response().statusCode(), "the follow-up request is served"),
                () -> assertEquals(ANSWER, answer.body()),
                () -> assertTrue(followUpMillis <= RESET_BOUND_MILLIS,
                        () -> "the follow-up request is served on a freed connection, not after the pool waits: "
                                + followUpMillis + " ms"),
                () -> assertTrue(upstreamStarted.contains("GET /after"), "the follow-up request reached the upstream"));
    }

    /**
     * Sends {@code GET /up{path}} over a raw HTTP/1.1 connection, waits for the response head and closes
     * the connection.
     *
     * @return the time the client left, in {@link System#nanoTime()} units
     */
    private long readHeadThenClose(String path) throws Exception {
        NetSocket socket = Awaits.connect(netClient.connect(frontServer.actualPort(), LoopbackHost.ADDRESS),
                "the raw TCP client to connect to the edge");
        Buffer received = Buffer.buffer();
        CompletableFuture<String> head = new CompletableFuture<>();
        socket.handler(chunk -> {
            received.appendBuffer(chunk);
            if (received.toString().contains(CRLF + CRLF)) {
                head.complete(received.toString());
            }
        });
        socket.write("GET /" + ROUTE + path + " HTTP/1.1" + CRLF + "Host: localhost:" + frontServer.actualPort()
                + CRLF + CRLF);
        String exchange = Awaits.connect(head, "the response head of " + path + " to arrive");
        assertTrue(exchange.startsWith("HTTP/1.1 200 "), () -> "the answer head of " + path + " is relayed: " + exchange);
        awaitUpstreamStarted(path);
        Awaits.connect(socket.close(), "the client of " + path + " to close its connection");
        return System.nanoTime();
    }

    /**
     * Sends {@code GET /up{path}} on an HTTP/2 stream, waits for the response head and resets the stream.
     *
     * @return the time the client left, in {@link System#nanoTime()} units
     */
    private long readHeadThenReset(HttpClient client, String path) throws Exception {
        HttpClientRequest request = Awaits.connect(client.request(HttpMethod.GET, frontServer.actualPort(),
                LoopbackHost.ADDRESS, "/" + ROUTE + path), "the GET " + path + " request to open");
        request.exceptionHandler(GatewayEdgeRelayFailureResetTest::ignoreOwnReset);
        HttpClientResponse response = Awaits.connect(request.end().compose(sent -> request.response()),
                "the response head of " + path + " to arrive");
        response.exceptionHandler(GatewayEdgeRelayFailureResetTest::ignoreOwnReset);
        assertEquals(200, response.statusCode(), () -> "the answer head of " + path + " is relayed");
        awaitUpstreamStarted(path);
        request.reset();
        return System.nanoTime();
    }

    /** The stream a client resets fails its own request and response; there is nothing to observe there. */
    private static void ignoreOwnReset(Throwable failure) {
        // intentionally empty: the reset is this client's own doing
    }

    private void awaitUpstreamStarted(String path) throws Exception {
        Awaits.until(() -> upstreamStarted.contains("GET " + path), "the upstream to receive " + path,
                Awaits.CONNECT_CEILING_SECONDS);
    }

    private CompletableFuture<Long> upstreamReset(String path) {
        return upstreamReset.computeIfAbsent(path, key -> new CompletableFuture<>());
    }

    /** The answer to {@code request}: its response, with the body read whole. */
    private static Future<Answer> answerOf(HttpClientRequest request) {
        return request.response().compose(response -> response.body()
                .map(body -> new Answer(response, body.toString())));
    }

    /** A client speaking {@code version} (HTTP/2 with prior knowledge), closed in {@link #tearDown()}. */
    private HttpClient client(HttpVersion version) {
        HttpClient client = vertx.createHttpClient(new HttpClientOptions()
                .setProtocolVersion(version).setHttp2ClearTextUpgrade(false));
        httpClients.add(client);
        return client;
    }

    /** The response to one client request, its body read whole. */
    private record Answer(HttpClientResponse response, String body) {
    }

    /**
     * What the client of an early-answered upload saw: the status, the relayed body, whether the end of the
     * answer reached it, and the connection the upload was sent on.
     */
    private record EarlyAnswer(int status, String body, boolean endReached, HttpConnection connection) {
    }
}
