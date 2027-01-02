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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;


import de.cuioss.sheriff.gateway.config.model.ForwardConfig;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.MatchConfig;
import de.cuioss.sheriff.gateway.config.model.MatchConfig.HeaderMatcher;
import de.cuioss.sheriff.gateway.config.model.Protocol;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.net.NetClient;
import io.vertx.core.net.NetSocket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * A header a route of the table matches on reaches the upstream with the one value route selection
 * judged, driven over a live Vert.x server against an upstream that records what it receives.
 * <p>
 * The table holds two routes at one prefix: {@code beta} matches {@code X-Variant: beta}, and
 * {@code any} takes every other request. Selection reads the first line of a header. A second line, or
 * another spelling of the name, is a value the gateway did not judge.
 */
@DisplayName("GatewayEdgeRoute — a header a route matches on crosses as the value route selection judged")
@Tag("isolated-fork")
class GatewayEdgeMatchedHeaderTest {

    /** Closes the default validator of every edge a test builds once that test is over. */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final String MATCHED = "X-Variant";
    private static final String UNMATCHED = "X-List";
    private static final String SUBPROTOCOL = "Sec-WebSocket-Protocol";

    private final List<MultiMap> upstreamRequests = new CopyOnWriteArrayList<>();

    private Vertx vertx;
    private ExecutorService virtualThreadExecutor;
    private HttpServer upstream;
    private HttpServer front;
    private HttpClient client;
    private NetClient netClient;

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
        upstream = Awaits.connect(vertx.createHttpServer(new HttpServerOptions()
                .setWebSocketSubProtocols(List.of("chat", "admin")))
                .webSocketHandler(socket -> upstreamRequests.add(MultiMap.caseInsensitiveMultiMap()
                        .addAll(socket.headers())))
                .requestHandler(request -> {
                    upstreamRequests.add(MultiMap.caseInsensitiveMultiMap().addAll(request.headers()));
                    request.response().end();
                }).listen(0, LoopbackHost.ADDRESS), "the recording upstream to start listening");
        ResolvedUpstream target = new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstream.actualPort(), "");
        ForwardConfig forwardAll = ForwardConfig.builder().build();
        front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor).routes(
                matching("beta", "/api", new HeaderMatcher(MATCHED, null, "beta")).upstream(target)
                        .effectiveForward(forwardAll).build(),
                ConfigFixtures.route("any", "/api").upstream(target).effectiveForward(forwardAll).build(),
                matching("chat", "/ws", new HeaderMatcher(SUBPROTOCOL, null, "chat")).upstream(target)
                        .protocol(Protocol.WEBSOCKET).effectiveForward(forwardAll).build()).serve();
        client = vertx.createHttpClient();
        netClient = vertx.createNetClient();
    }

    private static Route.RouteBuilder matching(String id, String prefix, HeaderMatcher matcher) {
        return ConfigFixtures.route(id, prefix)
                .match(MatchConfig.builder().pathPrefix(prefix).headers(List.of(matcher)).build())
                .effectiveAllowedMethods(Set.of(HttpMethod.GET));
    }

    @AfterEach
    void tearDown() throws Exception {
        Awaits.teardown(client.close(), "the HTTP client to close");
        Awaits.teardown(netClient.close(), "the raw client to close");
        Awaits.teardown(front.close(), "the edge front server to close");
        Awaits.teardown(upstream.close(), "the recording upstream to close");
        virtualThreadExecutor.close();
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    @Test
    @DisplayName("sent on two lines, the matched header crosses as its judged first line alone")
    void matchedHeaderCrossesAsItsJudgedLine() throws Exception {
        MultiMap onMatchingRoute = forwarded(Map.of(MATCHED, List.of("beta", "admin"), UNMATCHED, List.of("a", "b")));
        MultiMap onFallbackRoute = forwarded(Map.of(MATCHED, List.of("stable", "beta"), UNMATCHED, List.of("a", "b")));

        assertAll("whichever route the first line selected",
                () -> assertEquals(List.of("beta"), onMatchingRoute.getAll(MATCHED)),
                () -> assertEquals(List.of("stable"), onFallbackRoute.getAll(MATCHED),
                        "the request was not routed as 'beta', so the upstream must not read 'beta'"),
                () -> assertEquals(List.of("a, b"), onMatchingRoute.getAll(UNMATCHED),
                        "control: a header no route matches on crosses with every line"),
                () -> assertEquals(List.of("a, b"), onFallbackRoute.getAll(UNMATCHED)));
    }

    @Test
    @DisplayName("another '-'/'_' spelling of the matched header does not cross")
    void otherSpellingOfTheMatchedHeaderDoesNotCross() throws Exception {
        MultiMap received = forwarded(Map.of("X_Variant", List.of("beta"), "X_List", List.of("a")));

        assertAll("route selection saw no X-Variant, so the upstream must see none under any spelling",
                () -> assertFalse(received.contains("X_Variant"), received.toString()),
                () -> assertEquals("a", received.get("X_List"), "control: an unmatched name keeps its spelling"));
    }

    @Test
    @DisplayName("a WebSocket subprotocol a route matches on is offered upstream as the judged line alone")
    void matchedSubprotocolIsOfferedAsJudged() throws Exception {
        // Written by hand: the WebSocket client joins its subprotocols into one line.
        CompletableFuture<String> answer = new CompletableFuture<>();
        NetSocket socket = Awaits.connect(netClient.connect(front.actualPort(), LoopbackHost.ADDRESS),
                "the raw connection to the edge");
        socket.handler(chunk -> answer.complete(chunk.toString(StandardCharsets.ISO_8859_1)));
        socket.write("GET /ws/room HTTP/1.1\r\nHost: " + LoopbackHost.ADDRESS + "\r\nConnection: Upgrade\r\n"
                + "Upgrade: websocket\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
                + SUBPROTOCOL + ": chat\r\n" + SUBPROTOCOL + ": admin\r\n\r\n");

        String head = Awaits.connect(Future.fromCompletionStage(answer), "the edge's answer to the handshake");

        assertAll(
                () -> assertTrue(head.startsWith("HTTP/1.1 101"), head),
                () -> assertEquals(List.of("chat"), upstreamRequests.getFirst().getAll(SUBPROTOCOL)));
    }

    private MultiMap forwarded(Map<String, List<String>> headers) throws Exception {
        List<MultiMap> before = new ArrayList<>(upstreamRequests);
        RequestOptions options = new RequestOptions().setHost(LoopbackHost.ADDRESS).setPort(front.actualPort())
                .setURI("/api/orders");
        int status = Awaits.connect(client.request(options).compose(request -> {
            headers.forEach(request::putHeader);
            return request.send();
        }).compose(response -> response.end().map(_ -> response.statusCode())), "the edge response");
        assertEquals(200, status);
        return upstreamRequests.get(before.size());
    }
}
