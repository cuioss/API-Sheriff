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

import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import de.cuioss.sheriff.gateway.config.model.CookiesConfig;
import de.cuioss.sheriff.gateway.edge.end.ResponseEnds;
import de.cuioss.sheriff.gateway.http.GatewayCookies;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import io.vertx.core.AsyncResult;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.Http2Settings;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.HttpVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The relay against a client that stops reading its response. Such a client keeps its admission permit
 * and its upstream exchange for as long as the relay waits for it, so the relay bounds that wait: an HTTP
 * relay by the time the client takes no byte, a gRPC relay by its stream-idle bound, which has to end the
 * call also when nothing can be written to the client any more.
 * <p>
 * The clients are raw sockets: a client of a library reads on its own.
 */
@DisplayName("ResponseStage — a client that stops reading its response")
@Tag("isolated-fork")
class ResponseStageStalledClientTest {

    private static final GatewayCookies RESERVED_ONLY = GatewayCookies.of(ConfigFixtures.gateway().build());

    /** The read-stall bound of the stage under test, short so that a test can wait for it. */
    private static final long STALL_MILLIS = 500L;

    /** The stream-idle bound of the gRPC relay under test. */
    private static final long IDLE_MILLIS = 500L;

    /** More than the socket buffers between the relay and a client that reads nothing can take. */
    private static final int LARGE_ANSWER_BYTES = 32 * 1024 * 1024;

    /** An answer the HTTP/2 upstream can send whole into the window the relay's client grants it. */
    private static final int WINDOWED_ANSWER_BYTES = 16 * 1024 * 1024;

    private static final int UPSTREAM_STREAM_WINDOW_BYTES = 32 * 1024 * 1024;

    private static final int UPSTREAM_CONNECTION_WINDOW_BYTES = 64 * 1024 * 1024;

    /** A small receive buffer, so that a client that reads nothing takes next to nothing. */
    private static final int SMALL_SOCKET_BUFFER_BYTES = 8 * 1024;

    private static final String GRPC = "/grpc";

    private Vertx vertx;
    private HttpClient upstreamClient;
    private HttpServer upstream;
    private HttpServer front;
    private Promise<AsyncResult<Void>> relayed;
    private Promise<HttpServerResponse> clientResponse;
    private Promise<Void> upstreamSentAll;

    @BeforeEach
    void setUp() {
        vertx = Vertx.vertx();
        relayed = Promise.promise();
        clientResponse = Promise.promise();
        upstreamSentAll = Promise.promise();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (front != null) {
            Awaits.teardown(front.close(), "the relaying front server to close");
        }
        if (upstream != null) {
            Awaits.teardown(upstream.close(), "the upstream to close");
        }
        if (upstreamClient != null) {
            Awaits.teardown(upstreamClient.close(), "the upstream client to close");
        }
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    @Test
    @DisplayName("an HTTP relay ends the exchange of a client that takes no byte for the read-stall bound")
    void clientThatReadsNothingIsCutOff() throws Exception {
        // Arrange
        startHttp1Upstream(LARGE_ANSWER_BYTES);
        startFront();

        // Act
        try (SocketChannel client = request("/", SMALL_SOCKET_BUFFER_BYTES)) {
            AsyncResult<Void> outcome = Awaits.connect(relayed.future(), "the relay to give the client up");
            HttpServerResponse response = Awaits.connect(clientResponse.future(), "the client response");
            Awaits.until(response::closed, "the client response to close", 10);

            // Assert
            assertAll("a client that reads nothing",
                    () -> assertTrue(outcome.failed(), "the relay failed"),
                    () -> assertInstanceOf(ResponseStage.ClientReadStalled.class, outcome.cause()),
                    () -> assertTrue(response.closed(), "the client response was reset"),
                    () -> assertTrue(client.isOpen(), "the client itself never left"));
        }
    }

    @Test
    @DisplayName("an HTTP relay lets a client finish that reads slowly for longer than the read-stall bound")
    void clientThatReadsSlowlyIsServed() throws Exception {
        // Arrange
        startHttp1Upstream(LARGE_ANSWER_BYTES);
        startFront();
        ByteBuffer sink = ByteBuffer.allocate(256 * 1024);
        long read = 0;

        // Act — a quarter of a mebibyte every ten milliseconds, until the relay has ended the response
        long started = System.nanoTime();
        try (SocketChannel client = request("/", 0)) {
            client.configureBlocking(false);
            boolean open = true;
            while (open && (!relayed.future().isComplete() || read < LARGE_ANSWER_BYTES)
                    && System.nanoTime() - started <= TimeUnit.SECONDS.toNanos(60)) {
                sink.clear();
                int count = client.read(sink);
                open = count >= 0;
                if (open) {
                    read += count;
                    Awaits.connect(pause(10), "the gap before the next read");
                }
            }
        }
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        AsyncResult<Void> outcome = Awaits.connect(relayed.future(), "the relay to end");
        long received = read;

        // Assert
        assertAll("a client that reads slowly",
                () -> assertTrue(outcome.succeeded(), "the relay ended the response: " + outcome.cause()),
                () -> assertTrue(received >= LARGE_ANSWER_BYTES, "the whole answer arrived, " + received + " bytes"),
                () -> assertTrue(elapsedMillis > STALL_MILLIS, "the response took longer than the read-stall "
                        + "bound, " + elapsedMillis + " ms, so the bound was not what let it pass"));
    }

    @Test
    @DisplayName("a gRPC relay ends an idle call whose upstream has finished and whose client reads nothing")
    void idleGrpcCallOfAFinishedUpstreamIsEnded() throws Exception {
        // Arrange — an upstream that sends its whole answer and ends its stream: nothing is left to reset
        upstreamClient = vertx.createHttpClient(new HttpClientOptions().setProtocolVersion(HttpVersion.HTTP_2)
                .setHttp2ClearTextUpgrade(false).setHttp2ConnectionWindowSize(UPSTREAM_CONNECTION_WINDOW_BYTES)
                .setInitialSettings(new Http2Settings().setInitialWindowSize(UPSTREAM_STREAM_WINDOW_BYTES)));
        Buffer answer = Buffer.buffer(new byte[WINDOWED_ANSWER_BYTES]);
        upstream = Awaits.connect(vertx.createHttpServer()
                .requestHandler(request -> request.response().end(answer).onComplete(upstreamSentAll))
                .listen(0, LoopbackHost.ADDRESS), "the h2c upstream to listen");
        startFront();

        // Act
        try (SocketChannel client = request(GRPC, SMALL_SOCKET_BUFFER_BYTES)) {
            Awaits.connect(upstreamSentAll.future(), "the upstream to finish its answer");
            Awaits.connect(relayed.future(), "the relay to end the idle call");
            HttpServerResponse response = Awaits.connect(clientResponse.future(), "the client response");
            Awaits.until(response::closed, "the client response to close", 10);

            // Assert
            assertAll("an idle call nothing can be written to",
                    () -> assertTrue(response.closed(), "the client response was reset"),
                    () -> assertTrue(client.isOpen(), "the client itself never left"));
        }
    }

    /** A future completed once {@code millis} have passed: the pace of a client that reads slowly. */
    private CompletableFuture<Void> pause(long millis) {
        CompletableFuture<Void> passed = new CompletableFuture<>();
        vertx.setTimer(millis, _ -> passed.complete(null));
        return passed;
    }

    private void startHttp1Upstream(int answerBytes) throws Exception {
        upstreamClient = vertx.createHttpClient();
        Buffer answer = Buffer.buffer(new byte[answerBytes]);
        upstream = Awaits.connect(vertx.createHttpServer()
                .requestHandler(request -> request.response().end(answer))
                .listen(0, LoopbackHost.ADDRESS), "the upstream to listen");
    }

    /** The relaying server: the stage under test between {@link #upstream} and the client. */
    private void startFront() throws Exception {
        ResponseStage stage = new ResponseStage(RESERVED_ONLY, STALL_MILLIS);
        int upstreamPort = upstream.actualPort();
        front = Awaits.connect(vertx.createHttpServer(
                new HttpServerOptions().setSendBufferSize(SMALL_SOCKET_BUFFER_BYTES)).requestHandler(request -> {
            HttpServerResponse response = request.response();
            clientResponse.tryComplete(response);
            upstreamClient.request(HttpMethod.POST, upstreamPort, LoopbackHost.ADDRESS, "/")
                    .compose(HttpClientRequest::send)
                    .compose(answer -> relay(stage, request.path(), answer, response))
                    .onComplete(outcome -> {
                        // What the dispatch does with a relay that gave its client up.
                        if (outcome.cause() instanceof ResponseStage.ClientReadStalled) {
                            ResponseEnds.abortResponse(request);
                        }
                        relayed.tryComplete(outcome);
                    });
        }).listen(0, LoopbackHost.ADDRESS), "the relaying front server to listen");
    }

    private Future<Void> relay(ResponseStage stage, String path, HttpClientResponse answer,
            HttpServerResponse response) {
        return GRPC.equals(path)
                ? stage.relayWithTrailers(answer, response, false, CookiesConfig.NONE, false, Map.of(), Map.of(),
                Supplier::get, ResponseStage.GrpcStreamIdleBound.withTimeout(vertx, IDLE_MILLIS))
                : stage.relay(answer, response, false, null, CookiesConfig.NONE, false, Map.of(), Map.of(),
                Supplier::get);
    }

    /**
     * Opens a raw connection to the front server and sends one request.
     *
     * @param receiveBufferBytes the receive buffer of the socket, {@code 0} for the default of the system
     */
    private SocketChannel request(String path, int receiveBufferBytes) throws Exception {
        SocketChannel client = SocketChannel.open();
        if (receiveBufferBytes > 0) {
            client.setOption(StandardSocketOptions.SO_RCVBUF, receiveBufferBytes);
        }
        client.connect(new InetSocketAddress(LoopbackHost.ADDRESS, front.actualPort()));
        client.write(ByteBuffer.wrap(("POST " + path + " HTTP/1.1\r\nHost: relay.test\r\nContent-Length: 0\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1)));
        return client;
    }
}
