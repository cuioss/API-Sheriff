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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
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
import io.vertx.core.http.PoolOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * {@link DispatchStage#resetUpstreamRequest} against a live HTTP/1.1 upstream and a pool of one
 * connection, so that the next caller's request necessarily travels on the connection the exchange
 * before it used.
 */
@DisplayName("DispatchStage — releasing an upstream exchange closes its connection only while the exchange owns it")
@Tag("isolated-fork")
class UpstreamRequestResetTest {

    private static final String COMPLETE = "/complete";
    private static final String NEXT = "/next";
    private static final String EARLY = "/early";

    private Vertx vertx;
    private HttpClient client;
    private HttpServer upstream;
    private final CompletableFuture<HttpConnection> completeConnection = new CompletableFuture<>();
    private final CompletableFuture<HttpServerRequest> nextRequest = new CompletableFuture<>();
    private final CompletableFuture<Void> earlyConnectionClosed = new CompletableFuture<>();

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        upstream = Awaits.connect(vertx.createHttpServer().requestHandler(this::answer).listen(0, LoopbackHost.ADDRESS),
                "the upstream to listen");
        client = vertx.createHttpClient(new HttpClientOptions().setSoLinger(0), new PoolOptions().setHttp1MaxSize(1));
    }

    @AfterEach
    void tearDown() throws Exception {
        Awaits.teardown(client.close(), "the client to close");
        Awaits.teardown(upstream.close(), "the upstream to close");
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    private void answer(HttpServerRequest request) {
        switch (request.path()) {
            case COMPLETE -> {
                completeConnection.complete(request.connection());
                request.response().end("whole");
            }
            case NEXT -> nextRequest.complete(request);
            default -> {
                // Answers at once and never reads the body the client is still sending.
                request.connection().closeHandler(closed -> earlyConnectionClosed.complete(null));
                request.response().end("early");
            }
        }
    }

    @Test
    @DisplayName("a completed exchange whose answer is still held is released without cutting the next caller on its connection")
    void completedExchangeLeavesTheReusedConnectionOpen() throws Exception {
        // Arrange — the upstream has finished its answer; the gateway holds it, unread, for a slow client
        HttpClientResponse held = Awaits.connect(client.request(HttpMethod.GET, upstream.actualPort(), LoopbackHost.ADDRESS,
                COMPLETE).compose(HttpClientRequest::send).map(UpstreamRequestResetTest::paused), "the held answer");
        // The pool has one connection: the next request can only be sent once that connection is free again
        HttpClientRequest next = Awaits.connect(
                client.request(HttpMethod.GET, upstream.actualPort(), LoopbackHost.ADDRESS, NEXT), "the next request");
        var nextAnswer = next.send().compose(HttpClientResponse::body);
        HttpServerRequest nextAtUpstream = nextRequest.get(Awaits.TEARDOWN_CEILING_SECONDS, TimeUnit.SECONDS);

        // Act — the client of the first exchange leaves; its exchange is released
        DispatchStage.resetUpstreamRequest(held.request());
        nextAtUpstream.response().end("next");

        // Assert
        Buffer answered = Awaits.connect(nextAnswer, "the answer of the next caller");
        assertAll("the next caller on the reused connection",
                () -> assertSame(completeConnection.getNow(null), nextAtUpstream.connection(),
                        "precondition: the next request travelled on the connection of the completed exchange"),
                () -> assertEquals("next", answered.toString(), "the next caller received its answer"));
    }

    @Test
    @DisplayName("an exchange answered while its request body is still being sent has its connection closed")
    void earlyAnswerWithAnOpenBodyClosesTheConnection() throws Exception {
        // Arrange — the upstream answers before it has read the body
        HttpClientRequest request = Awaits.connect(
                client.request(HttpMethod.POST, upstream.actualPort(), LoopbackHost.ADDRESS, EARLY), "the request");
        request.setChunked(true);
        DispatchStage.requestBodyOpened(request);
        Awaits.connect(request.write("part of a body that is never finished"), "the first part of the body");
        HttpClientResponse early = Awaits.connect(request.response(), "the early answer");

        // Act
        DispatchStage.resetUpstreamRequest(request);

        // Assert — HTTP/1.x cannot cancel one exchange, so the connection goes
        earlyConnectionClosed.get(Awaits.TEARDOWN_CEILING_SECONDS, TimeUnit.SECONDS);
        assertEquals(200, early.statusCode(), "the upstream had answered before the release");
    }

    private static HttpClientResponse paused(HttpClientResponse response) {
        response.pause();
        return response;
    }
}
