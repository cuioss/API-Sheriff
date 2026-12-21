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

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;


import de.cuioss.sheriff.gateway.bff.runtime.BffRuntime;
import de.cuioss.sheriff.gateway.bff.runtime.SessionAuthenticationStage;
import de.cuioss.sheriff.gateway.bff.session.SessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import de.cuioss.tools.logging.CuiLogger;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.http.StreamResetException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * The upstream-signalled step-up leg at the edge: {@code TerminalDispatch} hands the head of an upstream
 * answer to {@link BffRuntime#decideUpstreamAnswer} before a byte of it reaches the client, and either
 * relays it, discards it and replays the bodyless request once with a refreshed token, or discards it and
 * answers the step-up problem instead. The leg's refresh seam is scripted: it records each scope set it is
 * asked for, and either obtains that set under a new access token and a re-bind cookie or keeps the session
 * as it is.
 * <p>
 * Every case drives a real request through {@link GatewayEdgeRoute} against a scripted upstream, over a
 * server-mode session the engine-free active runtime of {@link GatewayEdgeRouteBffWiringTest} lets
 * through. The scripted upstream marks every answer with a response header and a body of its own, so a
 * relayed answer and a discarded one are told apart by what the client receives — not by the status,
 * which a relayed {@code 403} and the gateway's {@code 403} share.
 * <p>
 * The cases are matched: the same route with the key off relays the very challenge the key-on route
 * answers, and the key-on route relays an answer that carries no challenge, so an answered challenge is
 * attributable to the key and to the challenge together.
 * <p>
 * The upstream records each request whose HTTP/1.1 connection has closed. The gateway releases an upstream
 * exchange it does not relay by resetting its request, which closes that connection, so a closed connection
 * is how a case observes that a held response, or a replay nobody waits for any more, was let go — whether
 * the decision seam failed or the client left during the replay. The
 * upstream can also answer at once, before it has read a body, which is how a case answers a challenge
 * while the request body is still streaming.
 */
@EnableGeneratorController
@DisplayName("GatewayEdgeRoute — the upstream-signalled step-up leg on session routes")
@Tag("isolated-fork")
class GatewayEdgeRouteUpstreamStepUpTest {

    /** Closes the default validator of every edge a test builds once that test is over. */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final CuiLogger LOGGER = new CuiLogger(GatewayEdgeRouteUpstreamStepUpTest.class);

    private static final String KEY_ON = "/on";
    /** The HTTP/2 error code {@code CANCEL} a refused stream is reset with. */
    private static final long HTTP2_CANCEL = 0x8L;
    /** The first chunk of a request body that never ends: larger than one socket read, far below the body cap. */
    private static final int STREAMED_BODY_CHUNK_BYTES = 64 * 1024;
    private static final String KEY_OFF = "/off";
    private static final String NO_SESSION = "/open";
    private static final String UPSTREAM_MARKER_HEADER = "X-Upstream-Marker";
    private static final String WWW_AUTHENTICATE = "WWW-Authenticate";
    private static final String ORIGIN = "https://gw.example.com";
    private static final String ACR = "urn:example:upstream-gold";
    private static final String USER_AUTHENTICATION_CHALLENGE =
            "Bearer error=\"insufficient_user_authentication\", acr_values=\"" + ACR + "\"";
    private static final String CHALLENGED_SCOPE = "orders:write";
    private static final String SCOPE_CHALLENGE = "Bearer error=\"insufficient_scope\", scope=\"" + CHALLENGED_SCOPE + "\"";

    /**
     * The verbs every route of this test admits. The seed route admits {@code GET} alone, which the per-route
     * verb gate would answer for a body-bearing {@code POST} before it ever reaches the upstream; every route
     * admits the same set so the matched cases differ only in the key and the session posture.
     */
    private static final Set<de.cuioss.sheriff.gateway.config.model.HttpMethod> ROUTE_METHODS = Set.of(
            de.cuioss.sheriff.gateway.config.model.HttpMethod.GET,
            de.cuioss.sheriff.gateway.config.model.HttpMethod.POST);

    /** When the scripted upstream answers a request. */
    private enum Delivery {
        /** Once the request body has ended. */
        AFTER_BODY,
        /** At once, before a byte of the request body is read. */
        AT_ONCE,
        /**
         * Once the request body has ended, with the head and a first chunk of a body that never ends: the
         * exchange stays open until one side ends it, so a gateway that holds the answer unread and never
         * releases it leaves the upstream connection open.
         */
        UNENDED,
        /** Never: the request is received and held unanswered, so only the gateway can end its exchange. */
        HELD
    }

    /** What the scripted upstream answers the next request with, and when. */
    private record Scripted(int status, @Nullable String wwwAuthenticate, Delivery delivery) {

        /** An answer delivered once the request body has ended. */
        Scripted(int status, @Nullable String wwwAuthenticate) {
            this(status, wwwAuthenticate, Delivery.AFTER_BODY);
        }

        /** A request received and never answered. */
        static Scripted held() {
            return new Scripted(200, null, Delivery.HELD);
        }
    }

    /** What the edge answered, read off the wire in one step. */
    private record EdgeAnswer(int status, MultiMap headers, String body) {
    }

    private final AtomicReference<Scripted> script = new AtomicReference<>(new Scripted(200, null));
    /** What the scripted upstream answers every request after the first with, when set. */
    private final AtomicReference<@Nullable Scripted> laterScript = new AtomicReference<>();
    private final AtomicInteger upstreamRequests = new AtomicInteger();
    /**
     * The arrival numbers (from 1) of the upstream requests whose connection has closed. The gateway releases
     * an upstream exchange it does not relay by resetting its request, which closes the HTTP/1.1 connection it
     * was sent on; an exchange nobody released stays open.
     */
    private final Set<Integer> releasedExchanges = ConcurrentHashMap.newKeySet();
    /** The failure the step-up leg's refresh seam throws once it has recorded its call, when set. */
    private final AtomicReference<@Nullable RuntimeException> refreshFailure = new AtomicReference<>();
    /** The headers of every request the upstream received, names lower-cased, in arrival order. */
    private final List<Map<String, List<String>>> upstreamHeaders = new CopyOnWriteArrayList<>();
    /** The scope sets the step-up leg's refresh seam was asked for, in call order. */
    private final List<Set<String>> refreshCalls = new CopyOnWriteArrayList<>();
    /** Whether the step-up leg's refresh obtains the requested scopes; when not, it keeps the session as it is. */
    private final AtomicBoolean refreshObtainsScopes = new AtomicBoolean(true);

    private Vertx vertx;
    private ExecutorService virtualThreadExecutor;
    private HttpServer upstream;
    private HttpServer front;
    private HttpClient client;
    private SessionBinding binding;
    private String upstreamBody;
    private String upstreamMarker;
    private String refreshedToken;
    private String rebindCookie;

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
        upstreamBody = Generators.letterStrings(16, 32).next();
        upstreamMarker = Generators.letterStrings(8, 16).next();
        refreshedToken = Generators.letterStrings(16, 32).next();
        rebindCookie = "rebound=" + Generators.letterStrings(8, 16).next() + "; Path=/; HttpOnly";
        upstream = Awaits.connect(vertx.createHttpServer().requestHandler(request -> {
            int number = upstreamRequests.incrementAndGet();
            Map<String, List<String>> received = new TreeMap<>();
            request.headers().forEach(header -> received.computeIfAbsent(header.getKey().toLowerCase(Locale.ROOT),
                    name -> new ArrayList<>()).add(header.getValue()));
            upstreamHeaders.add(received);
            request.connection().closeHandler(closed -> releasedExchanges.add(number));
            Scripted later = laterScript.get();
            Scripted answer = number == 1 || later == null ? script.get() : later;
            switch (answer.delivery()) {
                case AFTER_BODY -> request.body().onComplete(ignored -> answer(request.response(), answer));
                case AT_ONCE -> answer(request.response(), answer);
                case UNENDED -> request.body().onComplete(ignored -> answerUnended(request.response(), answer));
                case HELD -> LOGGER.debug("Scripted upstream holds request %s unanswered", number);
            }
        }).listen(0, LoopbackHost.ADDRESS), "the scripted upstream to start listening");

        binding = GatewayEdgeRouteBffWiringTest.serverBinding(GatewayEdgeRouteBffWiringTest.newStore());
        BffRuntime runtime = GatewayEdgeRouteBffWiringTest.activeRuntime(binding,
                (session, cookieHeader, requested, now) -> {
                    refreshCalls.add(Set.copyOf(requested));
                    RuntimeException failure = refreshFailure.get();
                    if (failure != null) {
                        throw failure;
                    }
                    if (!refreshObtainsScopes.get()) {
                        return SessionAuthenticationStage.RefreshResult.mediate(
                                new SessionBinding.BoundSession(session, List.of()));
                    }
                    return SessionAuthenticationStage.RefreshResult.mediate(
                            new SessionBinding.BoundSession(refreshed(session, requested), List.of(rebindCookie)));
                });
        front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                .routes(route("on", KEY_ON, Require.SESSION, true),
                        route("off", KEY_OFF, Require.SESSION, false),
                        route("open", NO_SESSION, Require.NONE, true))
                .runtime(runtime)
                .serve();
        client = vertx.createHttpClient();
    }

    @AfterEach
    void tearDown() throws Exception {
        Awaits.teardown(client.close(), "the HTTP client to close");
        Awaits.teardown(front.close(), "the edge front server to close");
        Awaits.teardown(upstream.close(), "the scripted upstream to close");
        virtualThreadExecutor.close();
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    @Test
    @DisplayName("key off: an insufficient_user_authentication challenge is relayed verbatim")
    void shouldRelayTheChallengeVerbatimWithTheKeyOff() throws Exception {
        script.set(new Scripted(401, USER_AUTHENTICATION_CHALLENGE));

        EdgeAnswer answer = get(KEY_OFF, login());

        assertRelayed(answer, 401);
        assertEquals(List.of(USER_AUTHENTICATION_CHALLENGE), answer.headers().getAll(WWW_AUTHENTICATE),
                "the upstream's challenge reaches the client unchanged");
    }

    @Test
    @DisplayName("key on, no challenge: the upstream answer is relayed")
    void shouldRelayAnAnswerWithoutAChallengeWithTheKeyOn() throws Exception {
        script.set(new Scripted(200, null));

        EdgeAnswer answer = get(KEY_ON, login());

        assertRelayed(answer, 200);
    }

    @Test
    @DisplayName("key on, a 401 that is no step-up challenge: the upstream answer is relayed")
    void shouldRelayAnOrdinaryBearerChallengeWithTheKeyOn() throws Exception {
        script.set(new Scripted(401, "Bearer error=\"invalid_token\""));

        EdgeAnswer answer = get(KEY_ON, login());

        assertRelayed(answer, 401);
    }

    @Test
    @DisplayName("key on, insufficient_user_authentication: the client receives the step-up answer and no upstream byte")
    void shouldAnswerTheUserAuthenticationChallengeWithTheKeyOn() throws Exception {
        script.set(new Scripted(401, USER_AUTHENTICATION_CHALLENGE));

        EdgeAnswer answer = get(KEY_ON, login());

        assertAnsweredInstead(answer);
        assertEquals(1, upstreamRequests.get(),
                "the challenge goes to the browser leg directly: the upstream is not asked again");
    }

    /**
     * A body-bearing request cannot be sent to the upstream a second time, so its scope challenge is
     * answered without any refresh or replay whatever the later legs decide for a bodyless one.
     */
    @Test
    @DisplayName("key on, insufficient_scope on a body-bearing request: answered, the upstream asked once")
    void shouldAnswerTheScopeChallengeOfABodyBearingRequestWithTheKeyOn() throws Exception {
        script.set(new Scripted(403, SCOPE_CHALLENGE));
        laterScript.set(new Scripted(200, null));

        EdgeAnswer answer = send(HttpMethod.POST, KEY_ON, login(Set.of(CHALLENGED_SCOPE)),
                Generators.letterStrings(8, 16).next());

        assertAnsweredInstead(answer);
        assertAll("the granted scope is not refreshed for a request that cannot be replayed",
                () -> assertEquals(1, upstreamRequests.get(), "the body-bearing request is sent to the upstream once"),
                () -> assertTrue(refreshCalls.isEmpty(), "no refresh for a body-bearing request"));
    }

    @Test
    @DisplayName("key on, a request let through without a session: the challenge is relayed")
    void shouldRelayTheChallengeOfARequestWithoutASession() throws Exception {
        script.set(new Scripted(401, USER_AUTHENTICATION_CHALLENGE));

        EdgeAnswer answer = get(NO_SESSION, null);

        assertRelayed(answer, 401);
        assertEquals(List.of(USER_AUTHENTICATION_CHALLENGE), answer.headers().getAll(WWW_AUTHENTICATE),
                "a request the gateway let through on no session is never answered for its upstream's challenge");
    }

    /**
     * The refresh-first leg end to end: a bodyless request challenged for a scope its session was granted is
     * refreshed once and sent to the upstream a second time, and the client receives only the second answer.
     */
    @Test
    @DisplayName("key on, insufficient_scope for a granted scope on a GET: refreshed once, replayed once with only Authorization changed")
    void shouldReplayABodylessRequestOnceWithTheRefreshedToken() throws Exception {
        script.set(new Scripted(403, SCOPE_CHALLENGE));
        laterScript.set(new Scripted(200, null));

        EdgeAnswer answer = get(KEY_ON, login(Set.of(CHALLENGED_SCOPE)));

        assertAll("the client receives exactly one response — the replay's",
                () -> assertEquals(200, answer.status(), "the replayed request's status"),
                () -> assertEquals(upstreamMarker, answer.headers().get(UPSTREAM_MARKER_HEADER),
                        "the replayed response's own header"),
                () -> assertEquals(upstreamBody, answer.body(), "the replayed response's own body"),
                () -> assertTrue(answer.headers().getAll("Set-Cookie").contains(rebindCookie),
                        "the refresh's Set-Cookie rides the replayed response: " + answer.headers().getAll("Set-Cookie")),
                () -> assertEquals(List.of(Set.of(CHALLENGED_SCOPE)), refreshCalls,
                        "one refresh, for the session's active set united with the challenged scope"),
                () -> assertEquals(2, upstreamRequests.get(), "the upstream sees the request twice"));
        Map<String, List<String>> first = upstreamHeaders.getFirst();
        Map<String, List<String>> replayed = upstreamHeaders.get(1);
        assertAll("the replay differs from the first request in Authorization only",
                () -> assertEquals(List.of("Bearer " + refreshedToken), replayed.get("authorization"),
                        "the replay carries the refreshed token"),
                () -> assertNotEquals(first.get("authorization"), replayed.get("authorization"),
                        "the first request carried the session's earlier token"),
                () -> assertEquals(withoutAuthorization(first), withoutAuthorization(replayed),
                        "every other header is the same"));
    }

    /**
     * The loop guard end to end: the replayed request is challenged again for the very scope the refresh
     * obtained, so its answer is discarded too and the terminal problem answered instead — the upstream is
     * asked twice, the refresh is made once, and no third request follows.
     */
    @Test
    @DisplayName("key on, the replayed GET challenged again for the obtained scope: terminal 403, refreshed once, asked twice")
    void shouldAnswerTheTerminalProblemWhenTheReplayIsChallengedAgain() throws Exception {
        script.set(new Scripted(403, SCOPE_CHALLENGE));
        laterScript.set(new Scripted(403, SCOPE_CHALLENGE));

        EdgeAnswer answer = get(KEY_ON, login(Set.of(CHALLENGED_SCOPE)));

        assertAnsweredInstead(answer);
        assertAll("the replay's challenge is answered by the loop guard, never replayed again",
                () -> assertFalse(answer.body().contains("step_up_url"),
                        "no step_up_url: a widening cannot cure a challenge the replayed token satisfies: " + answer.body()),
                () -> assertTrue(answer.headers().getAll("Set-Cookie").contains(rebindCookie),
                        "the refresh's Set-Cookie rides the answer: " + answer.headers().getAll("Set-Cookie")),
                () -> assertEquals(1, refreshCalls.size(), "one refresh for the request"),
                () -> assertEquals(2, upstreamRequests.get(), "the first request and the one replay"));
    }

    @Test
    @DisplayName("key on, insufficient_scope the refresh does not obtain: the step-up answer, the upstream asked once")
    void shouldAnswerWhenTheRefreshDoesNotObtainTheScope() throws Exception {
        script.set(new Scripted(403, SCOPE_CHALLENGE));
        laterScript.set(new Scripted(200, null));
        refreshObtainsScopes.set(false);

        EdgeAnswer answer = get(KEY_ON, login(Set.of(CHALLENGED_SCOPE)));

        assertAnsweredInstead(answer);
        assertAll("one refresh and no replay",
                () -> assertEquals(1, refreshCalls.size(), "the refresh was tried once"),
                () -> assertEquals(1, upstreamRequests.get(), "a request whose scope was not obtained is not replayed"));
    }

    /**
     * A failure thrown out of the decision seam — here the leg's refresh seam failing — ends the request
     * without the challenged response ever being handed to the relay. That response is held paused and
     * unread while the leg decides, so the failure must still release it: otherwise its upstream exchange
     * stays open, holding an upstream connection with an answer nobody will read.
     */
    @Test
    @DisplayName("key on, the decision seam throws: the held challenged response is released")
    void shouldReleaseTheChallengedResponseWhenTheDecisionSeamThrows() throws Exception {
        script.set(new Scripted(403, SCOPE_CHALLENGE, Delivery.UNENDED));
        refreshFailure.set(new IllegalStateException("scripted refresh seam failure"));

        EdgeAnswer answer = get(KEY_ON, login(Set.of(CHALLENGED_SCOPE)));

        assertAll("the gateway answers the failure, never the held upstream answer",
                () -> assertEquals(500, answer.status(), "the failure is answered as the gateway's own error"),
                () -> assertNull(answer.headers().get(UPSTREAM_MARKER_HEADER), "no upstream response header"),
                () -> assertFalse(answer.body().contains(upstreamBody), "no upstream body byte"),
                () -> assertEquals(1, refreshCalls.size(), "the decision reached the refresh seam that threw"));
        Awaits.until(() -> releasedExchanges.contains(1), "the challenged response's upstream exchange to be released",
                Awaits.TEARDOWN_CEILING_SECONDS);
        assertTrue(releasedExchanges.contains(1),
                "the challenged response's upstream exchange (the first and only one) was released: "
                        + releasedExchanges);
    }

    /**
     * A client that leaves while the one replay waits for its upstream answer ends the replay at once: the
     * replay is handed the client's departure exactly as a first dispatch is, so its upstream exchange is
     * released instead of being held until the guard's timeout.
     */
    @Test
    @DisplayName("key on, the client leaves while the replay waits for its upstream answer: the replay is released")
    void shouldReleaseTheReplayWhenTheClientLeaves() throws Exception {
        script.set(new Scripted(403, SCOPE_CHALLENGE));
        laterScript.set(Scripted.held());
        HttpClientRequest request = Awaits.connect(client.request(options(HttpMethod.GET, KEY_ON)),
                "a connection to the edge");
        withRequestHeaders(request, login(Set.of(CHALLENGED_SCOPE)));
        Future<HttpClientResponse> response = request.send();
        Awaits.until(() -> upstreamRequests.get() == 2, "the replay to reach the upstream",
                Awaits.CONNECT_CEILING_SECONDS);

        Awaits.connect(request.connection().close(), "the client to leave");

        Awaits.until(() -> releasedExchanges.contains(2), "the replay's upstream exchange to be released",
                Awaits.TEARDOWN_CEILING_SECONDS);
        assertAll("the client left a replay that was made once and never answered",
                () -> assertEquals(1, refreshCalls.size(), "the one refresh before the replay"),
                () -> assertEquals(2, upstreamRequests.get(), "the first request and the one replay"),
                () -> assertFalse(response.succeeded(), "the client that left received no answer"));
    }

    /**
     * A body byte on the stream of a bodyless HTTP/2 request that arrives while the one replay waits for its
     * upstream answer is refused exactly as on a first dispatch: the client's stream is reset with
     * {@code CANCEL} at once, so the client learns of the refusal without waiting for the replay. That reset
     * is the gateway's own, not a client departure, so it does not end the replay: the replay's upstream
     * exchange stays open until the upstream answers or the guard's fixed per-attempt timeout ends it, and its
     * answer can no longer reach the client.
     */
    @Test
    @DisplayName("key on, HTTP/2: a body byte on the GET's stream while the replay waits: the client's stream is refused at once")
    void shouldRefuseALateBodyByteDuringTheReplayAtOnce() throws Exception {
        script.set(new Scripted(403, SCOPE_CHALLENGE));
        laterScript.set(Scripted.held());
        HttpClient h2Client = vertx.createHttpClient(new HttpClientOptions()
                .setProtocolVersion(HttpVersion.HTTP_2).setHttp2ClearTextUpgrade(false));
        try {
            HttpClientRequest request = Awaits.connect(h2Client.request(options(HttpMethod.GET, KEY_ON)),
                    "an HTTP/2 stream to the edge");
            withRequestHeaders(request, login(Set.of(CHALLENGED_SCOPE)));
            // Chunked only lifts the client's own check that a written body declares its length: HTTP/2 frames
            // the body in DATA frames and carries no Transfer-Encoding, so the GET still declares no body.
            Future<HttpClientResponse> response = request.setChunked(true).response();
            Awaits.connect(request.writeHead(), "the GET's head, its stream left open");
            Awaits.until(() -> upstreamRequests.get() == 2, "the replay to reach the upstream",
                    Awaits.CONNECT_CEILING_SECONDS);

            Awaits.connect(request.write(Buffer.buffer(Generators.letterStrings(1, 8).next())),
                    "a body byte on the bodyless GET's stream");

            ExecutionException refused = assertThrows(ExecutionException.class,
                    () -> Awaits.connect(response, "the client's stream to be refused"));

            StreamResetException reset = assertInstanceOf(StreamResetException.class, refused.getCause(),
                    "the stray byte is refused by resetting the client's stream, never answered");
            assertAll("the refusal reaches the client while the replay is still held",
                    () -> assertEquals(HTTP2_CANCEL, reset.getCode(), "the stream is reset with CANCEL"),
                    () -> assertEquals(1, refreshCalls.size(), "the one refresh before the replay"),
                    () -> assertEquals(2, upstreamRequests.get(), "the first request and the one replay"));
        } finally {
            Awaits.teardown(h2Client.close(), "the HTTP/2 client to close");
        }
    }

    /**
     * An upstream may challenge a request before it has read the whole body. When the leg answers that
     * challenge instead, the rest of the body is never read, and on HTTP/1.1 those bytes would frame the
     * next request on the connection, so the answer retires the connection exactly as a body the dispatch
     * could not finish reading does: it carries {@code Connection: close} and the connection is closed
     * once it has been written.
     */
    @Test
    @DisplayName("key on, a challenge answered while a large request body still streams: the connection is retired")
    void shouldRetireTheConnectionWhenAChallengeIsAnsweredMidBody() throws Exception {
        script.set(new Scripted(401, USER_AUTHENTICATION_CHALLENGE, Delivery.AT_ONCE));
        HttpClientRequest request = Awaits.connect(client.request(options(HttpMethod.POST, KEY_ON)),
                "a connection to the edge");
        withRequestHeaders(request, login());
        CompletableFuture<Void> connectionClosed = new CompletableFuture<>();
        request.connection().closeHandler(closed -> connectionClosed.complete(null));
        Future<HttpClientResponse> response = request.setChunked(true).response();

        Awaits.connect(request.write(Buffer.buffer(new byte[STREAMED_BODY_CHUNK_BYTES])),
                "the first chunk of a body that never ends");
        HttpClientResponse answered = Awaits.connect(response, "the edge's answer while the body still streams");
        String body = Awaits.connect(answered.body(), "the answer's body").toString();

        assertAll("the step-up answer, written before the body ended, retires the connection",
                () -> assertEquals(403, answered.statusCode(), "the step-up problem"),
                () -> assertNull(answered.getHeader(UPSTREAM_MARKER_HEADER), "no upstream response header"),
                () -> assertFalse(body.contains(upstreamBody), "no upstream body byte"),
                () -> assertEquals("close", answered.getHeader("Connection"),
                        "the unread body behind the answer must not frame a following request"));
        Awaits.connect(connectionClosed, "the edge to close the connection once the answer is written");
    }

    private void answer(HttpServerResponse response, Scripted answer) {
        withAnswerHead(response, answer).end(upstreamBody);
    }

    private void answerUnended(HttpServerResponse response, Scripted answer) {
        withAnswerHead(response, answer).setChunked(true).write(upstreamBody);
    }

    private HttpServerResponse withAnswerHead(HttpServerResponse response, Scripted answer) {
        response.setStatusCode(answer.status()).putHeader(UPSTREAM_MARKER_HEADER, upstreamMarker);
        if (answer.wwwAuthenticate() != null) {
            response.putHeader(WWW_AUTHENTICATE, answer.wwwAuthenticate());
        }
        return response;
    }

    private static Map<String, List<String>> withoutAuthorization(Map<String, List<String>> headers) {
        Map<String, List<String>> rest = new TreeMap<>(headers);
        rest.remove("authorization");
        return rest;
    }

    /** The session after a refresh that obtained {@code requested}: the refreshed token, {@code requested} active. */
    private SessionRecord refreshed(SessionRecord session, Set<String> requested) {
        return SessionRecord.builder().sessionId(session.sessionId())
                .accessToken(refreshedToken)
                .refreshToken(Generators.letterStrings(16, 32).next())
                .idToken(session.idToken())
                .sub(session.sub())
                .expiresAt(session.expiresAt())
                .activeScopes(Set.copyOf(requested))
                .grantedScopes(session.grantedScopes())
                .build();
    }

    private void assertRelayed(EdgeAnswer answer, int status) {
        assertAll("the upstream answer is relayed",
                () -> assertEquals(status, answer.status(), "the upstream status"),
                () -> assertEquals(upstreamMarker, answer.headers().get(UPSTREAM_MARKER_HEADER),
                        "the upstream's own response header"),
                () -> assertEquals(upstreamBody, answer.body(), "the upstream's own body"),
                () -> assertEquals(1, upstreamRequests.get(), "the upstream was asked once"));
    }

    private void assertAnsweredInstead(EdgeAnswer answer) {
        assertAll("the upstream answer is discarded and the step-up problem answered instead",
                () -> assertEquals(403, answer.status(), "the step-up problem"),
                () -> assertTrue(String.valueOf(answer.headers().get("Content-Type"))
                                .startsWith("application/problem+json"),
                        "a problem document: " + answer.headers().get("Content-Type")),
                () -> assertNull(answer.headers().get(UPSTREAM_MARKER_HEADER), "no upstream response header"),
                () -> assertFalse(answer.body().contains(upstreamBody), "no upstream body byte"),
                () -> assertTrue(answer.headers().getAll(WWW_AUTHENTICATE).stream()
                                .noneMatch(value -> value.contains(ACR) || value.contains("orders:write")),
                        "the upstream's challenge text is not echoed: " + answer.headers().getAll(WWW_AUTHENTICATE)));
    }

    /** Logs a server-mode session in and returns the {@code Cookie} value its browser sends back. */
    private String login() {
        return login(Set.of());
    }

    /**
     * Logs a server-mode session in whose granted scope set is {@code granted} and whose active set is empty,
     * and returns the {@code Cookie} value its browser sends back.
     */
    private String login(Set<String> granted) {
        SessionRecord session = SessionRecord.builder().sessionId(SessionRecord.newSessionId())
                .accessToken(Generators.letterStrings(16, 32).next())
                .refreshToken(Generators.letterStrings(16, 32).next())
                .idToken(Generators.letterStrings(16, 32).next())
                .sub(Generators.letterStrings(8, 16).next())
                .grantedScopes(granted)
                .expiresAt(Instant.now().plus(Duration.ofHours(1))).build();
        String setCookie = binding.bind(session, Instant.now()).setCookieHeaders().getFirst();
        return setCookie.substring(0, setCookie.indexOf(';'));
    }

    private EdgeAnswer get(String pathPrefix, @Nullable String cookie) throws Exception {
        return send(HttpMethod.GET, pathPrefix, cookie, null);
    }

    /**
     * Sends one API-shaped request ({@code Accept: application/json}) to the edge, from the trusted origin
     * so an unsafe method passes the session routes' CSRF defence, with {@code body} when it is not
     * {@code null}.
     */
    private EdgeAnswer send(HttpMethod method, String pathPrefix, @Nullable String cookie, @Nullable String body)
            throws Exception {
        return Awaits.connect(client.request(options(method, pathPrefix)).compose(request -> {
                    withRequestHeaders(request, cookie);
                    return body == null ? request.send() : request.send(body);
                }).compose(response -> response.body().map(received ->
                        new EdgeAnswer(response.statusCode(), response.headers(), received.toString()))),
                "the edge's answer to " + method + " " + pathPrefix);
    }

    /** The options of one request to the edge's front server, for the resource under {@code pathPrefix}. */
    private RequestOptions options(HttpMethod method, String pathPrefix) {
        return new RequestOptions()
                .setHost(LoopbackHost.ADDRESS).setPort(front.actualPort())
                .setMethod(method).setURI(pathPrefix + "/resource");
    }

    /**
     * Makes {@code request} API-shaped ({@code Accept: application/json}) and sent from the trusted origin, so
     * an unsafe method passes the session routes' CSRF defence, carrying {@code cookie} when it is not
     * {@code null}.
     */
    private static void withRequestHeaders(HttpClientRequest request, @Nullable String cookie) {
        request.putHeader("Accept", "application/json").putHeader("Origin", ORIGIN);
        if (cookie != null) {
            request.putHeader("Cookie", cookie);
        }
    }

    private Route route(String id, String pathPrefix, Require require, boolean upstreamStepUp) {
        return ConfigFixtures.route(id, pathPrefix)
                .effectiveAllowedMethods(ROUTE_METHODS)
                .effectiveAuth(AuthConfig.builder().require(require).upstreamStepUp(upstreamStepUp).build())
                .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstream.actualPort(), ""))
                .build();
    }
}
