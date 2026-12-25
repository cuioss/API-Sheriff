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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;


import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.ForwardConfig;
import de.cuioss.sheriff.gateway.config.model.Protocol;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.edge.EdgeFixtures;
import de.cuioss.sheriff.gateway.edge.GatewayEdgeRoute;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpConnection;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.WebSocket;
import io.vertx.core.http.WebSocketClient;
import io.vertx.core.http.WebSocketConnectOptions;
import io.vertx.ext.web.Router;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Proves that a client connection gives its slot under the connection cap back when it closes after a
 * WebSocket upgrade. The front servers here count their connections as Quarkus does for
 * {@code quarkus.http.limits.max-connections}: one up when a connection is accepted, one down in the
 * close handler set on it there. {@code WebSocketProxyIT} proves the same against the native gateway
 * with a real cap.
 */
@EnableGeneratorController
@DisplayName("UpgradedConnectionClose — an upgraded connection gives its connection slot back")
@Tag("isolated-fork")
class UpgradedConnectionCloseTest {

    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final int SEQUENTIAL_UPGRADES = 5;

    private Vertx vertx;
    private ExecutorService virtualThreadExecutor;
    private WebSocketClient wsClient;
    private HttpClient httpClient;
    private final AtomicInteger accepted = new AtomicInteger();
    private final AtomicInteger released = new AtomicInteger();

    @BeforeEach
    void setUp() {
        vertx = Vertx.vertx();
        virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
        wsClient = vertx.createWebSocketClient();
        httpClient = vertx.createHttpClient();
    }

    @AfterEach
    void tearDown() throws Exception {
        virtualThreadExecutor.close();
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    @Test
    @DisplayName("every relayed WebSocket gives its slot back once it closes")
    void relayedWebSocketsReleaseTheirSlots() throws Exception {
        // Arrange
        HttpServer upstream = Awaits.connect(vertx.createHttpServer()
                .webSocketHandler(ws -> ws.textMessageHandler(ws::writeTextMessage))
                .listen(0, LoopbackHost.ADDRESS), "the echo upstream to start listening");
        GatewayEdgeRoute edge = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                .routes(ConfigFixtures.route("ws", "/ws")
                        .protocol(Protocol.WEBSOCKET)
                        .effectiveAuth(AuthConfig.builder().require(Require.NONE).build())
                        .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstream.actualPort(), ""))
                        .effectiveAllowedOrigins(Set.of())
                        .effectiveForward(ForwardConfig.builder().headersAllow(List.of()).build())
                        .build())
                .build();
        Router router = Router.router(vertx);
        edge.registerRoutes(router);
        HttpServer front = countingServer(router);

        // Act
        for (int upgrade = 1; upgrade <= SEQUENTIAL_UPGRADES; upgrade++) {
            WebSocket socket = connect(front);
            CompletableFuture<String> echoed = new CompletableFuture<>();
            socket.textMessageHandler(echoed::complete);
            socket.writeTextMessage("relay-" + upgrade);
            assertEquals("relay-" + upgrade, Awaits.connect(echoed, "the echo of relay " + upgrade));
            Awaits.connect(socket.close(), "relay " + upgrade + " to close");
        }

        // Assert
        assertEachConnectionReleasedOnce(SEQUENTIAL_UPGRADES);
    }

    @Test
    @DisplayName("a connection that is not upgraded after all gives back one slot, not two")
    void connectionWithoutUpgradeReleasesOnce() throws Exception {
        HttpServer front = countingServer(request -> {
            UpgradedConnectionClose.retain(request.connection());
            request.response().end();
        });

        HttpConnection connection = requestOnce(front);
        Awaits.connect(connection.close(), "the client connection to close");

        assertEachConnectionReleasedOnce(1);
    }

    @Test
    @DisplayName("a repeated call on one connection does not release its slot twice")
    void repeatedRetainReleasesOnce() throws Exception {
        HttpServer front = countingServer(request -> {
            UpgradedConnectionClose.retain(request.connection());
            UpgradedConnectionClose.retain(request.connection());
            request.toWebSocket();
        });

        Awaits.connect(connect(front).close(), "the WebSocket to close");

        assertEachConnectionReleasedOnce(1);
    }

    @Test
    @DisplayName("a connection without a close handler is upgraded as before")
    void connectionWithoutCloseHandlerIsLeftAlone() throws Exception {
        HttpServer front = listen(vertx.createHttpServer().requestHandler(request -> {
            UpgradedConnectionClose.retain(request.connection());
            request.toWebSocket().onSuccess(ws -> ws.textMessageHandler(ws::writeTextMessage));
        }));
        WebSocket socket = connect(front);
        CompletableFuture<String> echoed = new CompletableFuture<>();
        socket.textMessageHandler(echoed::complete);

        socket.writeTextMessage("uncounted");

        assertEquals("uncounted", Awaits.connect(echoed, "the echo on the uncounted connection"));
    }

    /** Waits for every slot to come back, then a little longer, so a second release would show. */
    private void assertEachConnectionReleasedOnce(int connections) throws Exception {
        Awaits.until(() -> released.get() >= connections, "every closed connection to give its slot back",
                Awaits.CONNECT_CEILING_SECONDS);
        // Both paths report the close of one channel within the same few event-loop turns.
        CompletableFuture<Void> drained = new CompletableFuture<>();
        vertx.setTimer(100, id -> drained.complete(null));
        Awaits.connect(drained, "the event loops to run what the closes queued");
        assertAll(
                () -> assertEquals(connections, accepted.get(), "connections accepted"),
                () -> assertEquals(connections, released.get(), "slots given back, one per connection"));
    }

    /** A server that counts its connections the way Quarkus's {@code VertxHttpRecorder} does. */
    private HttpServer countingServer(Handler<HttpServerRequest> requestHandler) throws Exception {
        return listen(vertx.createHttpServer().connectionHandler(connection -> {
            accepted.incrementAndGet();
            connection.closeHandler(closed -> released.incrementAndGet());
        }).requestHandler(requestHandler));
    }

    private static HttpServer listen(HttpServer server) throws Exception {
        return Awaits.connect(server.listen(0, LoopbackHost.ADDRESS), "the front server to start listening");
    }

    private WebSocket connect(HttpServer front) throws Exception {
        return Awaits.connect(wsClient.connect(new WebSocketConnectOptions().setHost(LoopbackHost.ADDRESS)
                .setPort(front.actualPort()).setURI("/ws")), "the WebSocket upgrade");
    }

    private HttpConnection requestOnce(HttpServer front) throws Exception {
        return Awaits.connect(httpClient.request(HttpMethod.GET, front.actualPort(), LoopbackHost.ADDRESS, "/")
                        .compose(request -> request.send()
                                .compose(response -> response.body().map(body -> request.connection()))),
                "the plain request to be answered");
    }
}
