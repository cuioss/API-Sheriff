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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import de.cuioss.sheriff.gateway.config.model.CookiesConfig;
import de.cuioss.sheriff.gateway.edge.relay.ResponseStage;
import de.cuioss.sheriff.gateway.http.GatewayCookies;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.ext.web.Router;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The dispatch's answer to a relay that gave its client up ({@link ResponseStage.ClientReadStalled}): the
 * request ends — its end handlers run, and the admission permit is returned by one of them — and the
 * upstream exchange is released, although the client neither reads nor leaves.
 */
@DisplayName("TerminalDispatch — a relay whose client stopped reading")
@Tag("isolated-fork")
class TerminalDispatchStalledClientTest {

    private static final GatewayCookies RESERVED_ONLY = GatewayCookies.of(ConfigFixtures.gateway().build());

    /** The read-stall bound of the relay under test, short so that the test can wait for it. */
    private static final long STALL_MILLIS = 500L;

    /** More than the socket buffers between the relay and a client that reads nothing can take. */
    private static final int ANSWER_BYTES = 32 * 1024 * 1024;

    private static final int SMALL_SOCKET_BUFFER_BYTES = 8 * 1024;

    private Vertx vertx;
    private HttpClient upstreamClient;
    private HttpServer upstream;
    private HttpServer front;
    private Promise<Void> requestEnded;
    private Promise<Void> upstreamExchangeClosed;

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        upstreamClient = vertx.createHttpClient();
        requestEnded = Promise.promise();
        upstreamExchangeClosed = Promise.promise();
        Buffer answer = Buffer.buffer(new byte[ANSWER_BYTES]);
        upstream = Awaits.connect(vertx.createHttpServer().requestHandler(request -> {
            // The answer is handed to the transport whole, so the response counts as ended at once: what
            // shows the release is the connection the gateway closes under it.
            request.connection().closeHandler(closed -> upstreamExchangeClosed.tryComplete());
            request.response().end(answer);
        }).listen(0, LoopbackHost.ADDRESS), "the upstream to listen");
        int upstreamPort = upstream.actualPort();
        ResponseStage stage = new ResponseStage(RESERVED_ONLY, STALL_MILLIS);
        Router router = Router.router(vertx);
        router.route().handler(ctx -> {
            // Where the edge returns the admission permit.
            ctx.addEndHandler(ended -> requestEnded.tryComplete());
            upstreamClient.request(HttpMethod.POST, upstreamPort, LoopbackHost.ADDRESS, "/")
                    .compose(HttpClientRequest::send)
                    .onSuccess(answered -> TerminalDispatch.relayOnEventLoop(ctx, List.of(), answered,
                            end -> stage.relay(answered, ctx.response(), false, null, CookiesConfig.NONE, false,
                                    Map.of(), Map.of(), end)))
                    .onFailure(ctx::fail);
        });
        front = Awaits.connect(vertx.createHttpServer(
                new HttpServerOptions().setSendBufferSize(SMALL_SOCKET_BUFFER_BYTES)).requestHandler(router)
                .listen(0, LoopbackHost.ADDRESS), "the front server to listen");
    }

    @AfterEach
    void tearDown() throws Exception {
        Awaits.teardown(front.close(), "the front server to close");
        Awaits.teardown(upstream.close(), "the upstream to close");
        Awaits.teardown(upstreamClient.close(), "the upstream client to close");
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    @Test
    @DisplayName("the request ends and the upstream exchange is released while the client still holds its connection")
    void stalledClientIsGivenUp() throws Exception {
        // Arrange
        try (SocketChannel client = SocketChannel.open()) {
            client.setOption(StandardSocketOptions.SO_RCVBUF, SMALL_SOCKET_BUFFER_BYTES);
            client.connect(new InetSocketAddress(LoopbackHost.ADDRESS, front.actualPort()));

            // Act — one request, and not a byte of its answer is read
            client.write(ByteBuffer.wrap("POST / HTTP/1.1\r\nHost: relay.test\r\nContent-Length: 0\r\n\r\n"
                    .getBytes(StandardCharsets.ISO_8859_1)));
            Awaits.connect(requestEnded.future(), "the request to end");
            Awaits.connect(upstreamExchangeClosed.future(), "the upstream exchange to be released");

            // Assert
            assertAll("a client that reads nothing",
                    () -> assertTrue(requestEnded.future().succeeded(), "the end handlers of the request ran"),
                    () -> assertTrue(upstreamExchangeClosed.future().succeeded(), "the upstream exchange was released"),
                    () -> assertTrue(client.isOpen(), "the client itself never left"));
        }
    }
}
