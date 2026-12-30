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

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import de.cuioss.sheriff.gateway.config.model.AccessLevel;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.ResolvedAsset;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.config.model.SecurityHeadersConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityHeadersConfig.HeaderMode;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import de.cuioss.test.generator.Generators;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.StreamResetException;
import io.vertx.core.net.NetServer;
import io.vertx.core.net.NetSocket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * What a client — and a shared cache in front of it — can rely on in an answer of the assembled
 * edge: that an answer which ends is whole, that a refusal is not stored, that {@code Vary} names
 * everything the answer varies on, and that an asset origin does not speak for the gateway's host.
 * <p>
 * Each case drives the edge over a real listener against a stub upstream, and each has a matched
 * control beside it: the same request shape whose answer must stay as it was.
 */
@DisplayName("The integrity of an answer of the assembled edge")
@Tag("isolated-fork")
class GatewayEdgeAnswerIntegrityTest {

    /** Closes the default validator of every edge a test builds once that test is over. */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final String ORIGIN = "https://app.example";
    private static final String CACHE_CONTROL = "Cache-Control";
    private static final String NO_STORE = "no-store";
    private static final String VARY = "Vary";
    private static final String CONTENT_SECURITY_POLICY = "Content-Security-Policy";
    private static final String FRAME_OPTIONS = "X-Frame-Options";
    private static final String HSTS = "Strict-Transport-Security";
    private static final String ALLOW_ORIGIN = "Access-Control-Allow-Origin";
    private static final String GATEWAY_CSP = "default-src 'self'";
    private static final String CRLF = "\r\n";
    /** The body length the cut-off upstream answers announce. */
    private static final int ANNOUNCED_LENGTH = 100;
    /** How long a client waits for a cut-off answer to fail before the case counts it as hanging. */
    private static final long CUT_OFF_CEILING_SECONDS = 10;
    private static final long HTTP2_CANCEL = 8L;

    private Vertx vertx;
    private ExecutorService virtualThreadExecutor;
    private HttpServer upstreamServer;
    private NetServer rawUpstream;
    /** The part of its body the raw upstream sends before the test drops its connection. */
    private String sentPart;
    /** The raw upstream's connection of a cut-off request, once the part of its body is written. */
    private final CompletableFuture<NetSocket> rawConnection = new CompletableFuture<>();
    private final List<HttpServer> frontServers = new CopyOnWriteArrayList<>();
    private final List<HttpClient> httpClients = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
        sentPart = Generators.letterStrings(20, 20).next();
        upstreamServer = Awaits.connect(vertx.createHttpServer(new HttpServerOptions().setHttp2ClearTextEnabled(false))
                .requestHandler(this::handleUpstreamRequest)
                .listen(0, LoopbackHost.ADDRESS), "the stub upstream server to start listening");
        rawUpstream = Awaits.connect(vertx.createNetServer().connectHandler(this::handleRawUpstream)
                .listen(0, LoopbackHost.ADDRESS), "the raw stub upstream to start listening");
    }

    @AfterEach
    void tearDown() throws Exception {
        for (HttpClient client : httpClients) {
            Awaits.teardown(client.close(), "an HTTP client to close");
        }
        for (HttpServer frontServer : frontServers) {
            Awaits.teardown(frontServer.close(), "an edge front server to close");
        }
        Awaits.teardown(rawUpstream.close(), "the raw stub upstream to close");
        Awaits.teardown(upstreamServer.close(), "the stub upstream server to close");
        virtualThreadExecutor.close();
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    /** The well-behaved stub: every answer is whole. The path selects the response headers. */
    private void handleUpstreamRequest(HttpServerRequest request) {
        var response = request.response();
        String path = request.path();
        if (path.endsWith("/varied")) {
            response.putHeader(VARY, "Accept-Encoding, Cookie");
        } else if (path.endsWith("/varies-on-everything")) {
            response.putHeader(VARY, "*");
        } else if (path.endsWith("/cacheable")) {
            response.putHeader(CACHE_CONTROL, "public, max-age=60");
        } else if (path.startsWith("/assets/gone")) {
            response.setStatusCode(404)
                    .putHeader(CACHE_CONTROL, "public, max-age=600")
                    .putHeader("CDN-Cache-Control", "max-age=600")
                    .putHeader("Surrogate-Control", "max-age=600")
                    .putHeader("Expires", "Thu, 31 Dec 2099 23:59:59 GMT")
                    .putHeader("X-Asset-Trace", "kept");
        } else if (path.startsWith("/assets/refused")) {
            response.setStatusCode(405).putHeader("Allow", "POST, DELETE, PURGE");
        } else if (path.startsWith("/assets/hostile")) {
            response.putHeader(CONTENT_SECURITY_POLICY, "default-src *")
                    .putHeader(FRAME_OPTIONS, "ALLOWALL")
                    .putHeader(HSTS, "max-age=0")
                    .putHeader(ALLOW_ORIGIN, "*")
                    .putHeader("X-Asset-Trace", "kept");
        }
        response.end("ok");
    }

    /**
     * The stub that speaks HTTP/1.1 by hand, so it can stop inside a body: it answers the request it
     * reads with a head that announces more than the part it sends, and hands its connection to the
     * test, which drops it. {@code /whole} is the control and sends the terminating chunk.
     */
    private void handleRawUpstream(NetSocket socket) {
        Buffer received = Buffer.buffer();
        socket.handler(chunk -> {
            received.appendBuffer(chunk);
            String head = received.toString();
            if (!head.contains(CRLF + CRLF)) {
                return;
            }
            String requestLine = head.substring(0, head.indexOf(CRLF));
            String chunk20 = Integer.toHexString(sentPart.length()) + CRLF + sentPart + CRLF;
            if (requestLine.contains("/whole")) {
                socket.write("HTTP/1.1 200 OK" + CRLF + "Transfer-Encoding: chunked" + CRLF + CRLF
                        + chunk20 + "0" + CRLF + CRLF);
            } else if (requestLine.contains("/length")) {
                socket.write("HTTP/1.1 200 OK" + CRLF + "Content-Length: " + ANNOUNCED_LENGTH + CRLF
                        + "Cache-Control: public, max-age=600" + CRLF + CRLF + sentPart)
                        .onSuccess(_ -> rawConnection.complete(socket));
            } else {
                socket.write("HTTP/1.1 200 OK" + CRLF + "Transfer-Encoding: chunked" + CRLF
                        + "Cache-Control: public, max-age=600" + CRLF + CRLF + chunk20)
                        .onSuccess(_ -> rawConnection.complete(socket));
            }
        });
    }

    private int startEdge(HeaderMode mode) throws Exception {
        Set<HttpMethod> getAndPost = Set.of(HttpMethod.GET, HttpMethod.POST);
        SecurityHeadersConfig headers = SecurityHeadersConfig.builder()
                .hsts(SecurityHeadersConfig.Hsts.builder().maxAge(31_536_000).build())
                .frameDeny(Boolean.TRUE)
                .contentSecurityPolicy(GATEWAY_CSP)
                .headerModes(SecurityHeadersConfig.HeaderModes.builder()
                        .hsts(mode).frameDeny(mode).contentSecurityPolicy(mode).contentTypeNosniff(mode).build())
                .cors(SecurityHeadersConfig.Cors.builder()
                        .enabled(Boolean.TRUE)
                        .allowedOrigins(List.of(ORIGIN))
                        .allowedMethods(List.of("GET", "POST"))
                        .build())
                .build();
        GatewayConfig gatewayConfig = ConfigFixtures.gateway().securityHeaders(headers).build();
        ResolvedUpstream upstream = new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamServer.actualPort(), "");
        HttpServer front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                .routes(ConfigFixtures.route("up", "/up").effectiveAllowedMethods(getAndPost)
                                .securityHeaders(headers).upstream(upstream).build(),
                        ConfigFixtures.route("cut", "/cut").effectiveAllowedMethods(getAndPost)
                                .securityHeaders(headers)
                                .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, rawUpstream.actualPort(), ""))
                                .build(),
                        ConfigFixtures.route("pub", "/pub").effectiveAllowedMethods(Set.of(HttpMethod.GET))
                                .securityHeaders(headers)
                                .asset(ResolvedAsset.upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS,
                                        upstreamServer.actualPort(), "/assets"), AccessLevel.PUBLIC))
                                .build(),
                        ConfigFixtures.route("pubpost", "/pubpost").effectiveAllowedMethods(getAndPost)
                                .securityHeaders(headers)
                                .asset(ResolvedAsset.upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS,
                                        upstreamServer.actualPort(), "/assets"), AccessLevel.PUBLIC))
                                .build())
                .gatewayConfig(gatewayConfig)
                .serve();
        frontServers.add(front);
        return front.actualPort();
    }

    private HttpClient client(HttpVersion version) {
        HttpClient client = vertx.createHttpClient(new HttpClientOptions()
                .setProtocolVersion(version).setHttp2ClearTextUpgrade(false));
        httpClients.add(client);
        return client;
    }

    private static Future<HttpClientResponse> get(HttpClient client, int port, String path, Map<String, String> headers) {
        return client.request(io.vertx.core.http.HttpMethod.GET, port, LoopbackHost.ADDRESS, path)
                .compose(request -> {
                    headers.forEach(request::putHeader);
                    return request.send();
                });
    }

    private static Answer answer(HttpClient client, int port, String path, Map<String, String> headers)
            throws Exception {
        return Awaits.connect(get(client, port, path, headers)
                        .compose(response -> response.body().map(body -> new Answer(response, body.toString()))),
                "the answer to GET " + path);
    }

    private record Answer(HttpClientResponse response, String body) {

        String header(String name) {
            return response.getHeader(name);
        }
    }

    @Nested
    @DisplayName("QR-015 — an upstream that fails mid-body")
    class UpstreamFailingMidBody {

        /**
         * Sends the request, waits for the relayed head, drops the upstream connection and returns how
         * the client saw the body end.
         */
        private Throwable bodyFailureOf(HttpVersion version, String path) throws Exception {
            int port = startEdge(HeaderMode.SET);
            Future<HttpClientResponse> head = get(client(version), port, path, Map.of());
            Future<Buffer> body = head.compose(HttpClientResponse::body);
            HttpClientResponse response = Awaits.connect(head, "the relayed response head to arrive");
            assertEquals(200, response.statusCode(), "the head the relay wrote before the failure is a 200");
            NetSocket upstream = Awaits.connect(rawConnection, "the upstream to write a part of its body");
            Awaits.connect(upstream.close(), "the upstream to drop its connection mid-body");
            try {
                Buffer whole = body.toCompletionStage().toCompletableFuture().get(CUT_OFF_CEILING_SECONDS, TimeUnit.SECONDS);
                return fail("the cut-off answer ended as if it were whole, with " + whole.length() + " of "
                        + ANNOUNCED_LENGTH + " announced bytes");
            } catch (ExecutionException failed) {
                return failed.getCause();
            } catch (TimeoutException _) {
                return fail("the client of the cut-off answer was left waiting for bytes that never come");
            }
        }

        @Test
        @DisplayName("a chunked HTTP/1.1 answer cut off mid-body does not end with a terminating chunk")
        void chunkedAnswerCutOffIsNotEndedAsWhole() throws Exception {
            Throwable failure = bodyFailureOf(HttpVersion.HTTP_1_1, "/cut/chunked");

            assertNotNull(failure, "the client must see the body fail, not end");
        }

        @Test
        @DisplayName("an HTTP/1.1 answer with Content-Length cut off mid-body closes instead of hanging")
        void lengthFramedAnswerCutOffIsClosed() throws Exception {
            Throwable failure = bodyFailureOf(HttpVersion.HTTP_1_1, "/cut/length");

            assertNotNull(failure, "the client must see the body fail, not wait for bytes that never come");
        }

        @Test
        @DisplayName("an HTTP/2 answer cut off mid-body is reset with CANCEL and the connection lives on")
        void http2AnswerCutOffIsResetWithAnError() throws Exception {
            Throwable failure = bodyFailureOf(HttpVersion.HTTP_2, "/cut/chunked");
            Answer after = answer(httpClients.getLast(), frontServers.getLast().actualPort(), "/up/after", Map.of());

            assertAll("an HTTP/2 relay failing mid-body",
                    () -> assertEquals(HTTP2_CANCEL,
                            assertInstanceOf(StreamResetException.class, failure).getCode(),
                            "the stream must be reset with CANCEL: not ended, not reset with NO_ERROR, and not with a code the "
                                    + "transport counts against its bound on sent resets"),
                    () -> assertEquals(200, after.response().statusCode(),
                            "the connection's next stream is served"));
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = HttpVersion.class, names = {"HTTP_1_1", "HTTP_2"})
        @DisplayName("control: an upstream answer that is whole ends whole")
        void wholeAnswerEndsWhole(HttpVersion version) throws Exception {
            int port = startEdge(HeaderMode.SET);

            Answer whole = answer(client(version), port, "/cut/whole", Map.of());

            assertAll("an answer the upstream completed",
                    () -> assertEquals(200, whole.response().statusCode()),
                    () -> assertEquals(sentPart, whole.body(), "the whole body arrives and the answer ends"));
        }
    }

    @Nested
    @DisplayName("QR-034 — a gateway-made refusal is not storable")
    class RefusalIsNotStorable {

        @Test
        @DisplayName("the unrouted 404 problem document carries Cache-Control: no-store")
        void unroutedNotFoundCarriesNoStore() throws Exception {
            int port = startEdge(HeaderMode.SET);

            Answer notFound = answer(client(HttpVersion.HTTP_1_1), port,
                    "/" + Generators.letterStrings(8, 16).next(), Map.of());

            assertAll("the uniform 404",
                    () -> assertEquals(404, notFound.response().statusCode()),
                    () -> assertEquals("application/problem+json", notFound.header("Content-Type")),
                    () -> assertEquals(NO_STORE, notFound.header(CACHE_CONTROL),
                            "a 404 is heuristically cacheable, so the refusal must forbid storing it"));
        }

        @Test
        @DisplayName("the refusal of a method the route does not allow carries Cache-Control: no-store")
        void methodRefusalCarriesNoStore() throws Exception {
            int port = startEdge(HeaderMode.SET);
            HttpClient http = client(HttpVersion.HTTP_1_1);

            HttpClientResponse refused = Awaits.connect(
                    http.request(io.vertx.core.http.HttpMethod.DELETE, port, LoopbackHost.ADDRESS, "/up/x")
                            .compose(HttpClientRequest::send), "the refusal of a method the route does not allow");

            assertAll("a method the route does not allow",
                    () -> assertEquals(404, refused.statusCode(), "the refusal is shown as the uniform 404: " + refused.statusCode()),
                    () -> assertEquals(NO_STORE, refused.getHeader(CACHE_CONTROL)));
        }

        @Test
        @DisplayName("an asset 405 names in Allow only the verbs the route admits as well")
        void assetMethodRefusalNamesOnlyWhatTheRouteAdmits() throws Exception {
            // Arrange — the route admits GET and POST; the asset source serves GET and HEAD
            int port = startEdge(HeaderMode.SET);
            HttpClient http = client(HttpVersion.HTTP_1_1);

            // Act — POST passes the verb gate and is refused by the asset source
            HttpClientResponse refused = Awaits.connect(
                    http.request(io.vertx.core.http.HttpMethod.POST, port, LoopbackHost.ADDRESS, "/pubpost/plain.txt")
                            .compose(HttpClientRequest::send), "the asset source's refusal of POST");

            // Assert
            assertAll("the asset source's 405 on a route that admits GET and POST",
                    () -> assertEquals(405, refused.statusCode()),
                    () -> assertEquals("GET", refused.getHeader("Allow"),
                            "HEAD is served by the source and refused by this route's verb gate"),
                    () -> assertEquals(NO_STORE, refused.getHeader(CACHE_CONTROL)));
        }

        @Test
        @DisplayName("a 405 of the asset origin keeps only the verbs its origin named and the route admits")
        void originMethodRefusalKeepsTheOriginsVerbs() throws Exception {
            // Arrange — the route admits GET and POST; the origin refuses GET and names POST, DELETE, PURGE
            int port = startEdge(HeaderMode.SET);

            // Act
            Answer refused = answer(client(HttpVersion.HTTP_1_1), port, "/pubpost/refused.txt", Map.of());

            // Assert
            assertAll("a 405 the asset origin answered",
                    () -> assertEquals(405, refused.response().statusCode()),
                    () -> assertEquals("POST", refused.header("Allow"),
                            "GET is not added to what the origin named, and DELETE and PURGE are not admitted here"),
                    () -> assertEquals(NO_STORE, refused.header(CACHE_CONTROL)));
        }

        @Test
        @DisplayName("control: a relayed upstream answer keeps the Cache-Control its upstream sent")
        void relayedAnswerKeepsItsCacheControl() throws Exception {
            int port = startEdge(HeaderMode.SET);

            Answer relayed = answer(client(HttpVersion.HTTP_1_1), port, "/up/cacheable", Map.of());

            assertAll("an answer the upstream made",
                    () -> assertEquals(200, relayed.response().statusCode()),
                    () -> assertEquals("public, max-age=60", relayed.header(CACHE_CONTROL),
                            "no-store is for the gateway's refusals, not for what an upstream answers"));
        }
    }

    @Nested
    @DisplayName("QR-051 — Vary on a relayed answer")
    class VaryOnARelayedAnswer {

        private static List<String> fieldsOf(String vary) {
            return vary == null ? List.of() : Arrays.stream(vary.split(",")).map(String::strip).toList();
        }

        @Test
        @DisplayName("the gateway's Vary joins the upstream's instead of replacing it")
        void gatewayVaryJoinsTheUpstreams() throws Exception {
            int port = startEdge(HeaderMode.SET);

            Answer varied = answer(client(HttpVersion.HTTP_1_1), port, "/up/varied", Map.of("Origin", ORIGIN));

            assertEquals(List.of("Accept-Encoding", "Cookie", "Origin"), fieldsOf(varied.header(VARY)),
                    "the upstream's field names stay and the gateway's Origin is appended");
        }

        @Test
        @DisplayName("an upstream Vary: * stands as it is")
        void upstreamWildcardStands() throws Exception {
            int port = startEdge(HeaderMode.SET);

            Answer varied = answer(client(HttpVersion.HTTP_1_1), port, "/up/varies-on-everything",
                    Map.of("Origin", ORIGIN));

            assertEquals(List.of("*"), fieldsOf(varied.header(VARY)), "a wildcard is stronger than any name list");
        }

        @Test
        @DisplayName("control: without an upstream Vary the gateway's stands alone")
        void gatewayVaryAloneWithoutAnUpstreamVary() throws Exception {
            int port = startEdge(HeaderMode.SET);

            Answer plain = answer(client(HttpVersion.HTTP_1_1), port, "/up/plain", Map.of("Origin", ORIGIN));

            assertEquals(List.of("Origin"), fieldsOf(plain.header(VARY)));
        }
    }

    @Nested
    @DisplayName("QR-031 — an asset origin does not speak for the gateway's host")
    class AssetOriginHeaders {

        @ParameterizedTest(name = "header_modes: {0}")
        @EnumSource(HeaderMode.class)
        @DisplayName("a hostile asset origin's security headers never replace the configured ones")
        void hostileOriginDoesNotOverrideTheConfiguredHeaders(HeaderMode mode) throws Exception {
            int port = startEdge(mode);

            Answer asset = answer(client(HttpVersion.HTTP_1_1), port, "/pub/hostile.txt", Map.of());

            assertAll("an asset served from a hostile secondary origin",
                    () -> assertEquals(200, asset.response().statusCode()),
                    () -> assertEquals(GATEWAY_CSP, asset.header(CONTENT_SECURITY_POLICY),
                            "the configured Content-Security-Policy stands"),
                    () -> assertEquals("DENY", asset.header(FRAME_OPTIONS), "the configured X-Frame-Options stands"),
                    () -> assertTrue(String.valueOf(asset.header(HSTS)).startsWith("max-age=31536000"),
                            "the configured Strict-Transport-Security stands: " + asset.header(HSTS)),
                    () -> assertNull(asset.header(ALLOW_ORIGIN),
                            "the origin grants no cross-origin read of the gateway's host"),
                    () -> assertEquals("kept", asset.header("X-Asset-Trace"),
                            "control: a header the gateway has no opinion about still crosses"));
        }

        @Test
        @DisplayName("an error status of a public asset's origin keeps no field a cache would store it by")
        void originErrorOfAPublicAssetIsUnstorable() throws Exception {
            int port = startEdge(HeaderMode.SET);

            Answer asset = answer(client(HttpVersion.HTTP_1_1), port, "/pub/gone.txt", Map.of());

            assertAll("a 404 a secondary origin sent for a public asset",
                    () -> assertEquals(404, asset.response().statusCode()),
                    () -> assertEquals(NO_STORE, asset.header(CACHE_CONTROL)),
                    () -> assertNull(asset.header("CDN-Cache-Control"),
                            "a cache this field targets never reads Cache-Control"),
                    () -> assertNull(asset.header("Surrogate-Control")),
                    () -> assertNull(asset.header("Expires")),
                    () -> assertEquals("kept", asset.header("X-Asset-Trace"),
                            "control: a header that says nothing about storing is kept"));
        }

        @Test
        @DisplayName("control: an asset from a well-behaved origin carries the configured headers")
        void wellBehavedOriginCarriesTheConfiguredHeaders() throws Exception {
            int port = startEdge(HeaderMode.SET);

            Answer asset = answer(client(HttpVersion.HTTP_1_1), port, "/pub/plain.txt", Map.of());

            assertAll("an asset served from a secondary origin that sends no security header",
                    () -> assertEquals(200, asset.response().statusCode()),
                    () -> assertEquals("ok", asset.body()),
                    () -> assertEquals(GATEWAY_CSP, asset.header(CONTENT_SECURITY_POLICY)),
                    () -> assertEquals("DENY", asset.header(FRAME_OPTIONS)));
        }
    }
}
