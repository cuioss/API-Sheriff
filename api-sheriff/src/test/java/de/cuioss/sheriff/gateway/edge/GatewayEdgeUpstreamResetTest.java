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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;


import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.Protocol;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpConnection;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.PoolOptions;
import io.vertx.core.http.RequestOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Calls a caller gives up, over a live edge, in front of a gRPC upstream that counts the resets each of
 * its connections carries — as an upstream does that ends a connection for too many of them, and with it
 * every other caller's call.
 */
@DisplayName("GatewayEdgeRoute — cancelled gRPC calls do not wear out the connection other calls share")
@Tag("isolated-fork")
class GatewayEdgeUpstreamResetTest {

    /** Closes the default validator of every edge a test builds once that test is over. */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final int RESETS_PER_CONNECTION = 100;
    private static final String SERVICE = "/orders.OrderService";
    private static final String HELD = SERVICE + "/Held";
    private static final String CANCELLED = SERVICE + "/Cancelled";
    private static final String ANSWERED = SERVICE + "/Answered";
    /** One empty gRPC message. */
    private static final Buffer MESSAGE = Buffer.buffer(new byte[5]);

    /** The resets every upstream connection carried; an entry for each connection ever opened. */
    private final Map<HttpConnection, AtomicInteger> resetsByConnection = new ConcurrentHashMap<>();
    private final Set<HttpConnection> openConnections = ConcurrentHashMap.newKeySet();
    private final List<HttpServerRequest> held = new CopyOnWriteArrayList<>();
    private final AtomicInteger cancelledArrived = new AtomicInteger();

    private Vertx vertx;
    private ExecutorService virtualThreadExecutor;
    private HttpServer upstream;
    private HttpServer front;
    private HttpClient client;

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
        upstream = Awaits.connect(vertx.createHttpServer()
                .connectionHandler(connection -> {
                    resetsByConnection.put(connection, new AtomicInteger());
                    openConnections.add(connection);
                    connection.closeHandler(_ -> openConnections.remove(connection));
                })
                .requestHandler(this::answer).listen(0, LoopbackHost.ADDRESS), "the h2c upstream to start listening");
        front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor).routes(
                ConfigFixtures.route("grpc", SERVICE).protocol(Protocol.GRPC)
                        .effectiveAllowedMethods(Set.of(HttpMethod.POST))
                        .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstream.actualPort(), SERVICE))
                        .build()).serve();
        client = newClient();
    }

    private HttpClient newClient() {
        return vertx.createHttpClient(new HttpClientOptions().setProtocolVersion(HttpVersion.HTTP_2)
                .setHttp2ClearTextUpgrade(false).setHttp2MultiplexingLimit(50), new PoolOptions().setHttp2MaxSize(8));
    }

    private void answer(HttpServerRequest request) {
        switch (request.path()) {
            case HELD -> held.add(request);
            case CANCELLED -> {
                // Never answered, so its stream closes only by the gateway's reset.
                request.response().closeHandler(_ -> resetsByConnection.get(request.connection()).incrementAndGet());
                cancelledArrived.incrementAndGet();
            }
            default -> request.body().onSuccess(_ -> request.response().end("answered"));
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        Awaits.teardown(client.close(), "the client to close");
        Awaits.teardown(front.close(), "the edge front server to close");
        Awaits.teardown(upstream.close(), "the upstream to close");
        virtualThreadExecutor.close();
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    @Test
    @DisplayName("calls cancelled one after the other move to a further connection, and a call in flight on the first one ends normally")
    void cancelledCallsMoveOn() throws Exception {
        HttpClientRequest inFlight = open(HELD);
        Future<Buffer> inFlightAnswer = answerOf(inFlight.send(MESSAGE));
        Awaits.until(() -> held.size() == 1, "the held call to reach the upstream", 30);

        cancelInSequence(2 * RESETS_PER_CONNECTION + 50);

        List<Integer> resets = resetsByConnection.values().stream().map(AtomicInteger::get).sorted().toList();
        assertEquals(List.of(50, RESETS_PER_CONNECTION, RESETS_PER_CONNECTION), resets,
                "no connection carries more resets than the bound");
        Awaits.until(() -> openConnections.size() == 2, "the retired connection without a call in flight to close", 30);
        assertTrue(openConnections.contains(held.getFirst().connection()), "the call in flight keeps its connection");
        held.getFirst().response().end("held to its end");
        assertEquals("held to its end", body(inFlightAnswer));
        Awaits.until(() -> openConnections.size() == 1, "the retired connection to close after its last call", 30);
        assertFalse(openConnections.contains(held.getFirst().connection()), "the connection in use is another one");
    }

    @Test
    @DisplayName("control: fewer cancelled calls, and any number of answered ones, stay on one connection")
    void fewerCancelledCallsStayOnOneConnection() throws Exception {
        cancelInSequence(RESETS_PER_CONNECTION / 2);
        for (int call = 0; call < 2 * RESETS_PER_CONNECTION; call++) {
            assertEquals("answered", body(answerOf(open(ANSWERED).send(MESSAGE))));
        }
        cancelInSequence(RESETS_PER_CONNECTION / 2 - 1);

        assertEquals(List.of(RESETS_PER_CONNECTION - 1),
                resetsByConnection.values().stream().map(AtomicInteger::get).toList());
    }

    @Test
    @DisplayName("calls whose first message is still to come are answered although their connection was taken out of use meanwhile")
    void callsWithoutAMessageYetSurviveTheRetirement() throws Exception {
        List<HttpClientRequest> late = new ArrayList<>();
        for (int call = 0; call < 20; call++) {
            HttpClientRequest request = open(ANSWERED);
            request.setChunked(true);
            Awaits.connect(request.writeHead(), "the head of a call");
            late.add(request);
        }

        // Five waves of cancelled calls at once, each with as many calls that are answered.
        List<Future<Buffer>> answered = new ArrayList<>();
        for (int wave = 1; wave <= 5; wave++) {
            List<HttpClientRequest> cancelled = new ArrayList<>();
            for (int call = 0; call < 50; call++) {
                HttpClientRequest request = open(CANCELLED);
                request.send(MESSAGE);
                cancelled.add(request);
                answered.add(answerOf(open(ANSWERED).send(MESSAGE)));
            }
            int arrived = wave * 50;
            Awaits.until(() -> cancelledArrived.get() == arrived, "the wave to reach the upstream", 30);
            cancelled.forEach(HttpClientRequest::reset);
        }
        Awaits.until(() -> totalResets() == 250, "every reset to reach the upstream", 30);

        for (HttpClientRequest request : late) {
            Future<Buffer> answer = answerOf(request.response());
            request.end(MESSAGE);
            assertEquals("answered", body(answer));
        }
        for (Future<Buffer> answer : answered) {
            assertEquals("answered", body(answer));
        }
        assertTrue(resetsByConnection.size() > 1, "precondition: connections were taken out of use");
        assertTrue(resetsByConnection.values().stream().allMatch(resets -> resets.get() < 2 * RESETS_PER_CONNECTION),
                resetsByConnection.values().toString());
    }

    private int totalResets() {
        return resetsByConnection.values().stream().mapToInt(AtomicInteger::get).sum();
    }

    /**
     * Each call reaches the upstream and is cancelled before the next one starts. Every fifty come from a
     * caller of their own: the edge's listener ends the connection of a caller that resets 200 calls.
     */
    private void cancelInSequence(int calls) throws Exception {
        HttpClient caller = newClient();
        for (int call = 0; call < calls; call++) {
            if (call > 0 && call % 50 == 0) {
                Awaits.teardown(caller.close(), "the caller to leave");
                caller = newClient();
            }
            int reached = cancelledArrived.get() + 1;
            int reset = totalResets() + 1;
            HttpClientRequest request = open(caller, CANCELLED);
            request.send(MESSAGE);
            Awaits.until(() -> cancelledArrived.get() == reached, "the call to reach the upstream", 30);
            request.reset();
            Awaits.until(() -> totalResets() == reset, "the reset to reach the upstream", 30);
        }
        Awaits.teardown(caller.close(), "the caller to leave");
    }

    private HttpClientRequest open(String uri) throws Exception {
        return open(client, uri);
    }

    private HttpClientRequest open(HttpClient caller, String uri) throws Exception {
        return Awaits.connect(caller.request(new RequestOptions().setMethod(io.vertx.core.http.HttpMethod.POST)
                .setHost(LoopbackHost.ADDRESS).setPort(front.actualPort()).setURI(uri)
                .putHeader("Content-Type", "application/grpc").putHeader("TE", "trailers")), "a call to open");
    }

    /** The body of an answer, read as it arrives. */
    private static Future<Buffer> answerOf(Future<HttpClientResponse> answer) {
        return answer.compose(HttpClientResponse::body);
    }

    private static String body(Future<Buffer> answer) throws Exception {
        return Awaits.connect(answer, "the answer of a call").toString();
    }
}
