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

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;


import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import io.vertx.core.Context;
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
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.RequestOptions;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * {@link UpstreamConnectionRetirement} against a live h2c upstream: the window the resets are counted in,
 * the bound on the retired connections still open, and a request that meets a retirement between the
 * pool and its send.
 */
@DisplayName("UpstreamConnectionRetirement — a connection is taken out of use before its resets wear it out")
@Tag("isolated-fork")
class UpstreamConnectionRetirementTest {

    private static final int LIMIT = UpstreamConnectionRetirement.RESETS_PER_CONNECTION;
    private static final String HELD = "/held";
    private static final String ANSWERED = "/answered";

    private final Map<HttpConnection, AtomicInteger> connections = new ConcurrentHashMap<>();
    private final List<HttpServerRequest> held = new CopyOnWriteArrayList<>();
    private final AtomicInteger arrived = new AtomicInteger();
    private final AtomicLong nanos = new AtomicLong();
    private final CountDownLatch resetSeen = new CountDownLatch(1);

    private Vertx vertx;
    private HttpServer upstream;
    private HttpClient client;

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        upstream = Awaits.connect(vertx.createHttpServer().connectionHandler(connection -> {
            connections.put(connection, new AtomicInteger());
            connection.closeHandler(_ -> connections.remove(connection));
        }).requestHandler(request -> {
            switch (request.path()) {
                case HELD -> {
                    request.response().closeHandler(_ -> resetSeen.countDown());
                    held.add(request);
                }
                case ANSWERED -> request.body().onSuccess(_ -> request.response().end("answered"));
                default -> arrived.incrementAndGet();
            }
        }).listen(0, LoopbackHost.ADDRESS), "the upstream to listen");
    }

    @AfterEach
    void tearDown() throws Exception {
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    private void clientRetiringAtMost(int maxRetiring) {
        watch(new UpstreamConnectionRetirement(maxRetiring, nanos::get, UpstreamConnectionRetirement.MAX_ACQUISITIONS));
    }

    private void watch(UpstreamConnectionRetirement retirement) {
        client = retirement.watch(vertx.createHttpClient(new HttpClientOptions()
                .setProtocolVersion(HttpVersion.HTTP_2).setHttp2ClearTextUpgrade(false)));
    }

    @Test
    @DisplayName("resets older than the window no longer count")
    void countsTheResetsOfTheWindowOnly() throws Exception {
        clientRetiringAtMost(1);
        HttpConnection first = cancel(LIMIT - 1);

        nanos.addAndGet(UpstreamConnectionRetirement.RESET_WINDOW.toNanos() + 1);
        HttpConnection afterTheWindow = cancel(LIMIT - 1);
        HttpConnection lastWithin = cancel(1);
        HttpConnection next = cancel(1);

        assertAll(
                () -> assertSame(first, afterTheWindow, "the first resets have left the window"),
                () -> assertSame(first, lastWithin),
                () -> assertNotSame(first, next, "control: as many within one window retire the connection"));
    }

    @Test
    @DisplayName("past the bound the connection retired longest ago is closed, and the later one keeps its call")
    void closesTheOldestPastTheBound() throws Exception {
        clientRetiringAtMost(1);
        Future<Buffer> firstCall = hold(1);
        cancel(LIMIT);
        Future<Buffer> secondCall = hold(2);
        assertFalse(firstCall.isComplete(), "one retired connection is within the bound");

        cancel(LIMIT);

        assertThrows(ExecutionException.class, () -> Awaits.connect(firstCall, "the call on the oldest to end"));
        held.get(1).response().end("second");
        assertEquals("second", body(secondCall));
        Awaits.until(connections::isEmpty, "every retired connection to close", 30);
        assertTrue(connections.isEmpty(), "no retired connection stays open");
    }

    @Test
    @DisplayName("a connection retired while a request stands before its send is shut down only after it")
    void waitsForARequestBeforeItsSend() throws Exception {
        clientRetiringAtMost(1);
        HttpClientRequest leased = acquire(ANSWERED);

        cancel(LIMIT);
        Future<HttpClientRequest> refused = client.request(options(ANSWERED));
        boolean waiting = !refused.isComplete();
        Future<Buffer> answer = sendEnded(leased);
        HttpClientRequest again = Awaits.connect(refused, "the request obtained after the retirement");

        assertEquals("answered", body(answer), "the request obtained before the retirement is served");
        assertAll(
                () -> assertTrue(waiting, "a request obtained after the retirement is not given the connection"),
                () -> assertNotSame(leased.connection(), again.connection()),
                () -> assertEquals("answered", body(sendEnded(again))));
    }

    @Test
    @DisplayName("a request obtained again reaches its send on the context its answer arrives on")
    void obtainsAgainOnTheContextOfTheRequest() throws Exception {
        clientRetiringAtMost(1);
        HttpClientRequest leased = acquire(ANSWERED);
        cancel(LIMIT);
        AtomicReference<@Nullable Context> sending = new AtomicReference<>();
        AtomicReference<@Nullable Context> answering = new AtomicReference<>();
        Future<Buffer> again = client.request(options(ANSWERED))
                .compose(UpstreamConnectionRetirement.leavingAfter(request -> {
                    sending.set(Vertx.currentContext());
                    return request.send().compose(answer -> {
                        answering.set(Vertx.currentContext());
                        return answer.body();
                    });
                }));

        sendEnded(leased);

        assertEquals("answered", body(again));
        assertAll(
                () -> assertNotNull(sending.get()),
                () -> assertSame(sending.get(), answering.get(),
                        "a pause registered by the send therefore precedes the answer"));
    }

    @Test
    @DisplayName("the wait for a connection in place of a retired one ends with the connect timeout of the call")
    void boundsTheWaitForAnotherConnection() throws Exception {
        clientRetiringAtMost(1);
        HttpClientRequest leased = acquire(ANSWERED);
        cancel(LIMIT);

        Future<HttpClientRequest> waiting = client.request(options(ANSWERED).setConnectTimeout(200));

        ExecutionException expired = assertThrows(ExecutionException.class,
                () -> Awaits.connect(waiting, "the wait to end"));
        assertInstanceOf(TimeoutException.class, expired.getCause());
        assertEquals("answered", body(sendEnded(leased)), "the call on the retired connection is not affected");
    }

    @Test
    @DisplayName("the last attempt to obtain a request fails on a retired connection instead of using it")
    void failsTheLastAttempt() throws Exception {
        watch(new UpstreamConnectionRetirement(1, nanos::get, 1));
        HttpClientRequest leased = acquire(ANSWERED);
        cancel(LIMIT);

        Future<HttpClientRequest> refused = client.request(options(ANSWERED));

        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> Awaits.connect(refused, "the only attempt to end"));
        assertInstanceOf(TimeoutException.class, failure.getCause());
        assertEquals("answered", body(sendEnded(leased)), "the call obtained before is served");
    }

    @Test
    @DisplayName("a reset is counted before it is sent, so no call takes its stream uncounted")
    void countsAResetBeforeItIsSent() throws Exception {
        AtomicReference<@Nullable Boolean> sentBeforeCount = new AtomicReference<>();
        watch(new UpstreamConnectionRetirement(1, () -> {
            sentBeforeCount.set(reachedTheUpstream());
            return 0L;
        }, UpstreamConnectionRetirement.MAX_ACQUISITIONS));
        HttpClientRequest request = acquire(HELD);
        sendEnded(request);
        Awaits.until(() -> held.size() == 1, "the call to reach the upstream", 30);

        UpstreamConnectionRetirement.reset(request);

        assertEquals(Boolean.FALSE, sentBeforeCount.get(), "the upstream saw no reset while it was being counted");
        Awaits.connect(resetSeen, "the reset to reach the upstream");
    }

    @Test
    @DisplayName("a request reset again while its reset is being counted counts once")
    void countsAResetAskedForTwiceAtOnce() throws Exception {
        AtomicReference<@Nullable HttpClientRequest> beingReset = new AtomicReference<>();
        watch(new UpstreamConnectionRetirement(1, () -> {
            // The clock is read between the claim of a reset and its send: where a second thread can arrive.
            HttpClientRequest request = beingReset.get();
            if (request != null) {
                UpstreamConnectionRetirement.reset(request);
            }
            return 0L;
        }, UpstreamConnectionRetirement.MAX_ACQUISITIONS));
        HttpConnection first = null;
        for (int call = 0; call < LIMIT; call++) {
            HttpClientRequest request = send();
            first = request.connection();
            beingReset.set(request);
            UpstreamConnectionRetirement.reset(request);
        }

        assertNotSame(first, send().connection(), "every one of the resets counted");
    }

    /** Gives a reset that was sent already the time to arrive. */
    private boolean reachedTheUpstream() {
        try {
            return resetSeen.await(500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }

    @Test
    @DisplayName("a reset of a call that has ended already sends nothing and does not count")
    void doesNotCountAResetOfAnEndedCall() throws Exception {
        clientRetiringAtMost(1);
        HttpConnection first = null;
        for (int call = 0; call < LIMIT; call++) {
            HttpClientRequest ended = acquire(ANSWERED);
            first = ended.connection();
            body(sendEnded(ended));
            UpstreamConnectionRetirement.reset(ended);
        }

        assertSame(first, cancel(1));
    }

    @Test
    @DisplayName("a request whose body has not begun is served although its connection carries nothing else")
    void opensTheStreamOfAnUnsentRequest() throws Exception {
        clientRetiringAtMost(1);
        HttpClientRequest unsent = acquire(ANSWERED);
        UpstreamConnectionRetirement.leavingAfter(request -> {
            request.setChunked(true);
            return Future.succeededFuture();
        }).apply(unsent);

        cancel(LIMIT);
        HttpConnection next = cancel(1);
        Future<Buffer> answer = unsent.response().compose(HttpClientResponse::body);
        unsent.end("late");

        assertAll(
                () -> assertNotSame(unsent.connection(), next, "precondition: the connection was retired"),
                () -> assertEquals("answered", body(answer)));
    }

    @Test
    @DisplayName("a request reset twice counts once")
    void countsARequestOnce() throws Exception {
        clientRetiringAtMost(1);
        HttpConnection first = null;
        for (int call = 0; call < LIMIT - 1; call++) {
            HttpClientRequest request = send();
            first = request.connection();
            UpstreamConnectionRetirement.reset(request);
            UpstreamConnectionRetirement.reset(request);
        }

        assertSame(first, cancel(1));
    }

    private Future<Buffer> hold(int number) throws Exception {
        Future<Buffer> answer = sendEnded(acquire(HELD));
        Awaits.until(() -> held.size() == number, "the held call to reach the upstream", 30);
        return answer;
    }

    /** Cancels {@code calls} calls one after the other and returns the connection the last one was on. */
    private HttpConnection cancel(int calls) throws Exception {
        HttpConnection last = null;
        for (int call = 0; call < calls; call++) {
            HttpClientRequest request = send();
            last = request.connection();
            UpstreamConnectionRetirement.reset(request);
        }
        return last;
    }

    private HttpClientRequest send() throws Exception {
        int reached = arrived.get() + 1;
        HttpClientRequest request = acquire("/cancelled");
        sendEnded(request);
        Awaits.until(() -> arrived.get() == reached, "the call to reach the upstream", 30);
        return request;
    }

    private HttpClientRequest acquire(String uri) throws Exception {
        return Awaits.connect(client.request(options(uri)), "a request to " + uri);
    }

    private RequestOptions options(String uri) {
        return new RequestOptions().setMethod(HttpMethod.POST).setHost(LoopbackHost.ADDRESS)
                .setPort(upstream.actualPort()).setURI(uri);
    }

    /** Sends {@code request} and reads its answer as it arrives. */
    private static Future<Buffer> sendEnded(HttpClientRequest request) {
        return UpstreamConnectionRetirement.<Buffer>leavingAfter(
                sent -> sent.send().compose(HttpClientResponse::body)).apply(request);
    }

    private static String body(Future<Buffer> answer) throws Exception {
        return Awaits.connect(answer, "the answer").toString();
    }
}
