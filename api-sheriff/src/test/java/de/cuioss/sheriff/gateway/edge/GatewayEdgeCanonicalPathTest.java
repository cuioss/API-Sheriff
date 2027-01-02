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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;


import de.cuioss.http.security.config.SecurityConfiguration;
import de.cuioss.http.security.core.UrlSecurityFailureType;
import de.cuioss.sheriff.gateway.config.model.AccessLevel;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.MatchConfig;
import de.cuioss.sheriff.gateway.config.model.Protocol;
import de.cuioss.sheriff.gateway.config.model.ResolvedAsset;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.config.model.SecurityDefaultsConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityFilterConfig;
import de.cuioss.sheriff.gateway.quarkus.SheriffMetrics;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.http.WebSocket;
import io.vertx.core.http.WebSocketClient;
import io.vertx.core.http.WebSocketConnectOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The two forms of one request path, driven over a live Vert.x server: the gateway routes, authorizes
 * and confines on the decoded form and puts the wire form on the upstream request line.
 * <p>
 * The upstream echoes the request target it received, so what the gateway forwarded is observable
 * byte for byte on every dispatch path: HTTP, gRPC, WebSocket and the upstream asset source. The
 * spellings are literals on purpose: each is one spelling the rule is about.
 */
@DisplayName("GatewayEdgeRoute — routes on the decoded path and forwards the wire form")
@Tag("isolated-fork")
class GatewayEdgeCanonicalPathTest {

    /** Closes the default validator of every edge a test builds once that test is over. */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final String STRICT = "strict";
    private static final String LENIENT = "lenient";
    /** Longer than the strict path limit and within the lenient one. */
    private static final int OVER_STRICT_LENGTH = SecurityConfiguration.strict().maxPathLength() + 1;
    private static final String GRPC_ROUTE = "/orders.OrderService";

    /** The request targets the upstream received, in order. */
    private final List<String> upstreamTargets = new CopyOnWriteArrayList<>();
    private final List<HttpServer> fronts = new ArrayList<>();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private Vertx vertx;
    private ExecutorService virtualThreadExecutor;
    private HttpServer upstream;
    private HttpClient client;
    private HttpClient http2Client;
    private WebSocketClient webSocketClient;

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
        upstream = Awaits.connect(vertx.createHttpServer()
                .webSocketHandler(socket -> {
                    upstreamTargets.add(socket.uri());
                    socket.textMessageHandler(socket::writeTextMessage);
                })
                .requestHandler(request -> {
                    upstreamTargets.add(request.uri());
                    request.body().onComplete(_ -> request.response().end(request.uri()));
                }).listen(0, LoopbackHost.ADDRESS), "the echo upstream server to start listening");
        client = vertx.createHttpClient();
        http2Client = vertx.createHttpClient(new HttpClientOptions()
                .setProtocolVersion(HttpVersion.HTTP_2).setHttp2ClearTextUpgrade(false));
        webSocketClient = vertx.createWebSocketClient();
    }

    @AfterEach
    void tearDown() throws Exception {
        Awaits.teardown(client.close(), "the HTTP client to close");
        Awaits.teardown(http2Client.close(), "the HTTP/2 client to close");
        Awaits.teardown(webSocketClient.close(), "the WebSocket client to close");
        for (HttpServer front : fronts) {
            Awaits.teardown(front.close(), "the edge front server to close");
        }
        Awaits.teardown(upstream.close(), "the echo upstream server to close");
        virtualThreadExecutor.close();
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    @Nested
    @DisplayName("HTTP")
    class Http {

        @ParameterizedTest(name = "GET {0}")
        @ValueSource(strings = {
                "/files/plain",
                "/files/a%20b",
                "/files/100%25",
                "/files/J%C3%BCrgen",
                "/files/a%7Cb"})
        @DisplayName("an escaped character reaches the upstream as the client escaped it")
        void forwardsTheWireForm(String uri) throws Exception {
            HttpServer front = startEdge(STRICT, http("files", "/files").build());

            Response response = get(front, uri);

            assertAll(uri,
                    () -> assertEquals(200, response.status()),
                    () -> assertEquals(uri, response.body(), "the upstream's request line carries the wire form"));
        }

        @ParameterizedTest(name = "GET {0}")
        @ValueSource(strings = {"/files/a%3Fb", "/files/a%23b", "/files/a%2Fb", "/files/a%2541"})
        @DisplayName("a character that means something else once decoded is refused, never forwarded")
        void refusesWhatTheDecodedPathCannotHold(String uri) throws Exception {
            HttpServer front = startEdge(STRICT, http("files", "/files").build());

            Response response = get(front, uri);

            assertAll(uri,
                    () -> assertEquals(400, response.status()),
                    () -> assertEquals(List.of(), upstreamTargets));
        }

        @Test
        @DisplayName("an escaped space leaves the pooled upstream connection usable for the requests after it")
        void escapedSpaceDoesNotPoisonThePool() throws Exception {
            HttpServer front = startEdge(STRICT, http("files", "/files").build());

            for (int request = 0; request < 6; request++) {
                assertEquals(200, get(front, "/files/a%20b").status(), "request " + request + " with a space");
            }
            Response plain = get(front, "/files/plain");

            assertAll("the route's upstream is still served",
                    () -> assertEquals(200, plain.status()),
                    () -> assertEquals("/files/plain", plain.body()));
        }

        @ParameterizedTest(name = "{0} gateway: GET {1} is forwarded as {2}")
        @CsvSource({
                "strict,/files/%7Euser,/files/~user",
                "strict,/files/a%2Bb,/files/a+b",
                "strict,/files/j%c3%bcrgen,/files/j%C3%BCrgen",
                "strict,/files/./a//b,/files/a/b",
                "strict,/files/%EF%BD%81dmin,/files/admin",
                "paranoid,/files/%EF%BD%81dmin,/files/admin",
                "lenient,/files/%EF%BD%81dmin,/files/%EF%BD%81dmin"})
        @DisplayName("the wire form is rebuilt from the decoded path: one spelling per character, and the Unicode fold of strict and paranoid")
        void wireFormIsRebuiltFromTheDecodedPath(String profile, String uri, String forwarded) throws Exception {
            HttpServer front = startEdge(profile, http("files", "/files").build());

            Response response = get(front, uri);

            assertAll(uri,
                    () -> assertEquals(200, response.status()),
                    () -> assertEquals(forwarded, response.body()));
        }

        @Test
        @DisplayName("a path whose wire form outgrows the length limit is refused, though the path as sent is within it")
        void refusesAPathWhoseWireFormIsTooLong() throws Exception {
            HttpServer front = startEdge(STRICT, http("files", "/files").build());
            // U+FDFA is nine characters escaped and folds to eighteen characters, ninety-nine on the wire.
            String ligature = "%EF%B7%BA";

            Response one = get(front, "/files/" + ligature);
            Response eleven = get(front, "/files/" + ligature.repeat(11));

            assertAll(
                    () -> assertEquals(200, one.status(), "control: one of them fits"),
                    () -> assertEquals(400, eleven.status(), "eleven of them exceed the limit on the wire only"),
                    () -> assertEquals(1, upstreamTargets.size(), "the refused request reaches no upstream"));
        }

        @Test
        @DisplayName("routes on the decoded form: a match key with a space is stripped from the wire form whole")
        void stripsAMatchKeyThatIsEscapedOnTheWire() throws Exception {
            Route spaced = http("spaced", "/my files/ü")
                    .upstream(upstreamAt("/base")).build();
            HttpServer front = startEdge(STRICT, spaced);

            Response below = get(front, "/my%20files/%C3%BC/a%20b");
            Response key = get(front, "/my%20files/%C3%BC");

            assertAll(
                    () -> assertEquals("/base/a%20b", below.body()),
                    () -> assertEquals("/base", key.body()));
        }

        @Test
        @DisplayName("an escape in the topology alias's base path reaches the upstream as configured")
        void forwardsAnEscapedBasePath() throws Exception {
            Route route = http("files", "/files").upstream(upstreamAt("/base%20dir")).build();
            HttpServer front = startEdge(STRICT, route);

            assertEquals("/base%20dir/a%20b", get(front, "/files/a%20b").body());
        }

        @Test
        @DisplayName("an exact route forwards its upstream path alone")
        void exactRouteForwardsNoRemainder() throws Exception {
            Route exact = http("exact", "/unused").match(MatchConfig.builder().path("/one file").build())
                    .upstream(upstreamAt("/target")).build();
            HttpServer front = startEdge(STRICT, exact);

            assertEquals("/target", get(front, "/one%20file").body());
        }
    }

    @Nested
    @DisplayName("a route whose security_filter differs from the gateway's validates the path once more")
    class PerRouteReRun {

        @ParameterizedTest(name = "GET {0}")
        @ValueSource(strings = {"/files/a%20b", "/files/J%C3%BCrgen", "/files/100%25", "/files/a%7Cb", "/files/plain"})
        @DisplayName("on the raw path, so an ordinary escaped path passes")
        void admitsAnEscapedPath(String uri) throws Exception {
            HttpServer front = startEdge(STRICT, http("files", "/files")
                    .effectiveSecurityFilter(SecurityFilterConfig.builder().maxQueryParams(7).build()).build());

            Response response = get(front, uri);

            assertAll(uri,
                    () -> assertEquals(200, response.status()),
                    () -> assertEquals(uri, response.body()));
        }

        @ParameterizedTest(name = "GET {0}")
        @MethodSource("de.cuioss.sheriff.gateway.edge.GatewayEdgeCanonicalPathTest#refusedByStrictAlone")
        @DisplayName("and a strict route of a lenient gateway still refuses what only strict refuses")
        void refusesWhatTheRouteProfileRefuses(String uri) throws Exception {
            HttpServer front = startEdge(LENIENT, http("files", "/files")
                    .effectiveSecurityFilter(SecurityFilterConfig.builder().profile(STRICT).build()).build());

            Response refused = get(front, uri);
            Response admitted = get(front, "/files/a%20b");

            assertAll(uri,
                    () -> assertEquals(404, refused.status(), "the uniform answer to a refusal after route selection"),
                    () -> assertEquals(200, admitted.status(), "control: the same route serves an ordinary path"),
                    () -> assertEquals(List.of("/files/a%20b"), upstreamTargets));
        }

        @Test
        @DisplayName("on the path that is forwarded too: a strict route refuses one its own Unicode fold would change")
        void refusesAPathTheRouteProfileWouldFold() throws Exception {
            HttpServer front = startEdge(LENIENT,
                    http("strict", "/strict")
                            .effectiveSecurityFilter(SecurityFilterConfig.builder().profile(STRICT).build()).build(),
                    http("lenient", "/lenient").build());

            Response refused = get(front, "/strict/%EF%BD%81dmin");
            Response admitted = get(front, "/lenient/%EF%BD%81dmin");

            assertAll("U+FF41 folds to the letter a",
                    () -> assertEquals(404, refused.status()),
                    () -> assertEquals(200, admitted.status(), "control: the lenient route takes the path as it is"),
                    () -> assertEquals(List.of("/lenient/%EF%BD%81dmin"), upstreamTargets));
        }

        @Test
        @DisplayName("and a lenient route of a strict gateway forwards the path the gateway folded")
        void lenientRouteForwardsTheFoldedPath() throws Exception {
            HttpServer front = startEdge(STRICT, http("files", "/files")
                    .effectiveSecurityFilter(SecurityFilterConfig.builder().profile(LENIENT).build()).build());

            Response response = get(front, "/files/%EF%BD%81dmin");

            assertAll(
                    () -> assertEquals(200, response.status()),
                    () -> assertEquals(List.of("/files/admin"), upstreamTargets));
        }
    }

    @Nested
    @DisplayName("gRPC and WebSocket")
    class OtherProtocols {

        @ParameterizedTest(name = "POST {0}")
        @ValueSource(strings = {GRPC_ROUTE + "/List", GRPC_ROUTE + "/List%20All", GRPC_ROUTE + "/100%25"})
        @DisplayName("a gRPC call is dispatched with the wire form")
        void grpcForwardsTheWireForm(String uri) throws Exception {
            HttpServer front = startEdge(STRICT, http("grpc", GRPC_ROUTE).protocol(Protocol.GRPC)
                    .effectiveAllowedMethods(Set.of(HttpMethod.POST)).build());

            Response response = send(http2Client, front, io.vertx.core.http.HttpMethod.POST, uri,
                    Map.of("Content-Type", "application/grpc", "TE", "trailers"), Buffer.buffer(new byte[5]));

            assertAll(uri,
                    () -> assertEquals(200, response.status()),
                    () -> assertEquals(List.of(uri), upstreamTargets));
        }

        @ParameterizedTest(name = "upgrade {0}")
        @ValueSource(strings = {"/ws/room", "/ws/a%20b", "/ws/100%25", "/ws/a%7Cb", "/ws/J%C3%BCrgen"})
        @DisplayName("a WebSocket is dialed with the wire form, so the dial completes and the relay carries frames")
        void webSocketDialsTheWireForm(String uri) throws Exception {
            HttpServer front = startEdge(STRICT, http("ws", "/ws").protocol(Protocol.WEBSOCKET).build());

            WebSocket socket = Awaits.connect(webSocketClient.connect(new WebSocketConnectOptions()
                    .setHost(LoopbackHost.ADDRESS).setPort(front.actualPort()).setURI(uri)), "the upgrade of " + uri);
            CompletableFuture<String> echoed = new CompletableFuture<>();
            socket.textMessageHandler(echoed::complete);
            socket.writeTextMessage("frame");

            assertAll(uri,
                    () -> assertEquals("frame", Awaits.connect(echoed, "the echoed frame")),
                    () -> assertEquals(List.of(uri), upstreamTargets));
        }
    }

    @Nested
    @DisplayName("asset routes")
    class Assets {

        @TempDir
        Path directory;

        private Route.RouteBuilder directoryAssets() {
            return ConfigFixtures.route("assets", "/assets")
                    .asset(ResolvedAsset.directory(directory.toString(), AccessLevel.PUBLIC, null, null));
        }

        private Route.RouteBuilder upstreamAssets() {
            return ConfigFixtures.route("assets", "/assets")
                    .asset(ResolvedAsset.upstream(upstreamAt("/cdn%20root"), AccessLevel.PUBLIC));
        }

        private void file(String name) throws Exception {
            Files.writeString(directory.resolve(name), name, StandardCharsets.UTF_8);
        }

        @ParameterizedTest(name = "GET {0} serves {1}")
        @CsvSource({
                "/assets/plain.js,plain.js",
                "/assets/my%20app.js,my app.js",
                "/assets/gr%C3%BC%C3%9Fe.js,grüße.js",
                "/assets/100%25.js,100%.js"})
        @DisplayName("a directory source serves a file whose name needs an escape")
        void directoryServesAFileWhoseNameNeedsAnEscape(String uri, String name) throws Exception {
            file(name);
            HttpServer front = startEdge(STRICT, directoryAssets().build());

            Response response = get(front, uri);

            assertAll(uri,
                    () -> assertEquals(200, response.status()),
                    () -> assertEquals(name, response.body()));
        }

        @ParameterizedTest(name = "GET {0}")
        @ValueSource(strings = {"/assets/plain.js", "/assets/my%20app.js", "/assets/gr%C3%BC%C3%9Fe.js",
                "/assets/100%25.js"})
        @DisplayName("an upstream source requests the wire form, escaped once")
        void upstreamIsAskedForTheWireForm(String uri) throws Exception {
            HttpServer front = startEdge(STRICT, upstreamAssets().build());

            Response response = get(front, uri);

            assertAll(uri,
                    () -> assertEquals(200, response.status()),
                    () -> assertEquals(List.of("/cdn%20root" + uri.substring("/assets".length())), upstreamTargets));
        }

        @ParameterizedTest(name = "GET {0}")
        @ValueSource(strings = {"/assets/app;v=1.js", "/assets/app%3Bv=1.js"})
        @DisplayName("a lenient gateway admits a path parameter on both sources")
        void lenientAdmitsAPathParameter(String uri) throws Exception {
            file("app;v=1.js");

            Response fromDirectory = get(startEdge(LENIENT, directoryAssets().build()), uri);
            Response fromUpstream = get(startEdge(LENIENT, upstreamAssets().build()), uri);

            assertAll(uri,
                    () -> assertEquals(200, fromDirectory.status()),
                    () -> assertEquals("app;v=1.js", fromDirectory.body()),
                    () -> assertEquals(200, fromUpstream.status()),
                    () -> assertEquals(List.of("/cdn%20root/app;v=1.js"), upstreamTargets));
        }

        @Test
        @DisplayName("a lenient gateway serves no path the Unicode fold turns into that of a narrower route")
        void lenientServesNoFoldedPath() throws Exception {
            Files.createDirectory(directory.resolve("internal"));
            file("internal/secret.js");
            Route assets = directoryAssets().build();
            Route guarded = ConfigFixtures.route("internal", "/assets/internal")
                    .asset(ResolvedAsset.directory(directory.resolve("internal").toString(), AccessLevel.PUBLIC,
                            null, null))
                    .effectiveAllowedMethods(Set.of(HttpMethod.POST)).build();
            HttpServer front = startEdge(LENIENT, guarded, assets);

            Response folded = get(front, "/assets/%EF%BD%89nternal/secret.js");
            Response remote = get(startEdge(LENIENT, upstreamAssets().build()), "/assets/%EF%BD%89nternal/secret.js");

            assertAll("U+FF49 folds to the letter i",
                    () -> assertEquals(404, folded.status()),
                    () -> assertFalse(folded.body().contains("secret.js"), folded.body()),
                    () -> assertEquals(404, remote.status()),
                    () -> assertEquals(List.of(), upstreamTargets, "the origin is never asked"));
        }

        @ParameterizedTest(name = "gateway {0}, route {1}")
        @CsvSource({"strict,", "strict,lenient", "lenient,strict"})
        @DisplayName("a path parameter is refused on both sources where the gateway or the route refuses it")
        void refusesAPathParameterElsewhere(String gatewayProfile, String routeProfile) throws Exception {
            file("app;v=1.js");
            SecurityFilterConfig filter = routeProfile == null ? null
                    : SecurityFilterConfig.builder().profile(routeProfile).build();

            Response fromDirectory = get(startEdge(gatewayProfile,
                    directoryAssets().effectiveSecurityFilter(filter).build()), "/assets/app;v=1.js");
            Response fromUpstream = get(startEdge(gatewayProfile,
                    upstreamAssets().effectiveSecurityFilter(filter).build()), "/assets/app;v=1.js");

            assertAll(
                    () -> assertTrue(fromDirectory.status() >= 400, "directory: " + fromDirectory),
                    () -> assertTrue(fromUpstream.status() >= 400, "upstream: " + fromUpstream),
                    () -> assertEquals(List.of(), upstreamTargets, "no origin is asked"));
        }

        @Test
        @DisplayName("a minimal route of a lenient gateway follows the gateway's verdict")
        void minimalRouteFollowsTheGateway() throws Exception {
            file("app;v=1.js");
            HttpServer front = startEdge(LENIENT, directoryAssets()
                    .effectiveSecurityFilter(SecurityFilterConfig.builder().profile("minimal").build()).build());

            assertEquals(200, get(front, "/assets/app;v=1.js").status());
        }

        @Test
        @DisplayName("an asset path the confinement alone refuses is counted on the edge's own event counter")
        void countsARejectedAssetPath() throws Exception {
            // A long path passes the lenient path check and is refused by the confinement, which stays at
            // strict for everything but the path parameter.
            HttpServer front = startEdge(LENIENT, upstreamAssets().build());
            double before = tooLongCount();

            Response response = get(front, "/assets/" + "a".repeat(OVER_STRICT_LENGTH));

            assertAll(
                    () -> assertEquals(404, response.status()),
                    () -> assertEquals(List.of(), upstreamTargets, "the origin is not asked"),
                    () -> assertEquals(before + 1, tooLongCount(), "counted where an operator reads it"));
        }

        private double tooLongCount() {
            return meters.getMeters().stream()
                    .filter(meter -> meter.getId().getTags().stream().anyMatch(tag -> tag.getValue()
                            .equalsIgnoreCase(UrlSecurityFailureType.PATH_TOO_LONG.name())))
                    .mapToDouble(meter -> meter.measure().iterator().next().getValue()).sum();
        }
    }

    static Stream<String> refusedByStrictAlone() {
        return Stream.of("/files/a%3Bx", "/files/" + "a".repeat(OVER_STRICT_LENGTH));
    }

    private Route.RouteBuilder http(String id, String pathPrefix) {
        return ConfigFixtures.route(id, pathPrefix).upstream(upstreamAt(pathPrefix));
    }

    private ResolvedUpstream upstreamAt(String basePath) {
        return new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstream.actualPort(), basePath);
    }

    private HttpServer startEdge(String gatewayProfile, Route... routes) throws Exception {
        HttpServer front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                .routes(routes).metrics(new SheriffMetrics(meters))
                .gatewayConfig(ConfigFixtures.gateway()
                        .securityDefaults(SecurityDefaultsConfig.builder().profile(gatewayProfile).build()).build())
                .serve();
        fronts.add(front);
        return front;
    }

    /** Sends a {@code GET} for {@code uri}, spelled exactly as given. */
    private Response get(HttpServer front, String uri) throws Exception {
        return send(client, front, io.vertx.core.http.HttpMethod.GET, uri, Map.of(), Buffer.buffer());
    }

    private static Response send(HttpClient through, HttpServer front, io.vertx.core.http.HttpMethod method,
            String uri, Map<String, String> headers, Buffer body) throws Exception {
        RequestOptions options = new RequestOptions().setHost(LoopbackHost.ADDRESS)
                .setPort(front.actualPort()).setMethod(method).setURI(uri);
        headers.forEach(options::addHeader);
        return Awaits.connect(through.request(options)
                        .compose(request -> request.send(body))
                        .compose(response -> response.body().map(buffer -> new Response(response.statusCode(),
                                buffer == null ? "" : buffer.toString(StandardCharsets.UTF_8)))),
                "the edge response to " + method + " " + uri);
    }

    /** The terminal response, captured after the streamed body completes. */
    private record Response(int status, String body) {
    }
}
