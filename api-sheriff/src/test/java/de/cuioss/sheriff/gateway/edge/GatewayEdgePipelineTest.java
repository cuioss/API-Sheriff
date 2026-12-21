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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;


import de.cuioss.sheriff.gateway.config.model.AccessLevel;
import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.Protocol;
import de.cuioss.sheriff.gateway.config.model.RedirectConfig;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.ResolvedAsset;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.config.model.SecurityDefaultsConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityFilterConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityHeadersConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityProfile;
import de.cuioss.sheriff.gateway.quarkus.SheriffMetrics;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.gateway.routing.RouteTable;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import de.cuioss.sheriff.token.validation.TokenValidator;
import de.cuioss.sheriff.token.validation.test.TestTokenHolder;
import de.cuioss.sheriff.token.validation.test.generator.TestTokenGenerators;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.RequestOptions;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end serving contract of the public data-plane edge, driven over a live Vert.x HTTP server
 * against a local stub upstream — no Docker, no Quarkus. A real request crosses the whole fixed
 * pipeline (stages 0-7): response-header prep + CORS preflight, the baseline security filter, route
 * selection and the verb gate, the per-route thorough checks, bearer authentication, streamed
 * upstream dispatch, and the streamed response relay. These complement the boot-time and lifecycle
 * assertions in {@link GatewayEdgeRouteTest}.
 * <p>
 * Two edges serve the same route table: the default one, on which a rejection raised after route
 * selection and before the trust boundary is answered to the untrusted caller as the unrouted
 * {@code 404}, and an <em>honest</em> one built with {@code security_defaults.uniform_not_found: false},
 * on which the same rejection keeps its own status. A case that asserts what a stage decided reads it
 * on the honest edge; each such case is paired with the uniform {@code 404} the default edge answers.
 */
@EnableGeneratorController
@DisplayName("GatewayEdgeRoute — end-to-end request pipeline over a live Vert.x server")
@Tag("isolated-fork")
class GatewayEdgePipelineTest {

    /** Closes every validator a test builds once that test is over. */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final String ORIGIN = "https://app.example";
    /** The {@code max_body_bytes} the {@code profile: minimal} route declares, retained under that mode. */
    private static final int MINIMAL_ROUTE_BODY_CAP = 1024;
    /** The status every redirect route of this fixture answers with. */
    private static final int REDIRECT_STATUS = 308;
    /** The gateway path every redirect route of this fixture points at. */
    private static final String REDIRECT_LOCATION = "/echo/new-home";
    /** The HSTS max-age the fixture's global security_headers block declares. */
    private static final int GLOBAL_HSTS_MAX_AGE = 31536000;
    private static final String GLOBAL_HSTS_VALUE = "max-age=" + GLOBAL_HSTS_MAX_AGE;
    /** The Content-Security-Policy the fixture's global security_headers block declares. */
    private static final String GLOBAL_POLICY = "default-src 'self'";
    private static final String HSTS = "Strict-Transport-Security";
    private static final String FRAME_OPTIONS = "X-Frame-Options";
    private static final String NOSNIFF = "X-Content-Type-Options";
    private static final String CSP = "Content-Security-Policy";
    private static final String CACHE_CONTROL = "Cache-Control";
    /** The status the stub upstream refuses every WebSocket upgrade with. */
    private static final int UPGRADE_REFUSED_STATUS = 403;
    /**
     * The headers of a valid WebSocket opening handshake (RFC 6455 §4.1). A request on a websocket route
     * that does not carry them is refused by the edge's upgrade gate before the upstream is dialed, so
     * the upstream's own refusal is reached only through a valid handshake.
     */
    private static final Map<String, String> WEBSOCKET_HANDSHAKE = Map.of("Upgrade", "websocket",
            "Connection", "Upgrade", "Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==", "Sec-WebSocket-Version", "13");
    /** The gRPC status a trailers-only rejection of a missing bearer token carries. */
    private static final String GRPC_UNAUTHENTICATED = "16";
    private static final String ASSET_FILE = "index.html";
    private static final String FRONTEND_ANCHOR = "frontend";
    /** How many distinct unparsed method tokens the bounded-method-label case sends. */
    private static final int UNPARSED_METHOD_SAMPLES = 6;

    /** Counts the requests that actually reached the stub upstream. */
    private final AtomicInteger upstreamHits = new AtomicInteger();

    @TempDir
    Path assetDirectory;

    private Vertx vertx;
    private ExecutorService virtualThreadExecutor;
    private TokenValidator tokenValidator;
    private RouteTable routeTable;
    private HttpServer upstreamServer;
    private HttpServer frontServer;
    /** The same routes behind an edge with {@code security_defaults.uniform_not_found: false}. */
    private HttpServer honestServer;
    private HttpClient client;
    private int frontPort;
    private int honestPort;
    /** A bearer token the fixture's validator accepts, so a {@code require: bearer} route can be reached. */
    private String validBearerToken;
    /** Held rather than discarded so a test can read back the labels the edge metered a request under. */
    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() throws Exception {
        meterRegistry = new SimpleMeterRegistry();
        vertx = Vertx.vertx();
        virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();

        // Stub upstream: echoes the received method, URI, and body so the forward path is observable.
        // It refuses every WebSocket upgrade outright, so a websocket route's handshake fails
        // deterministically and the gateway's handshake-failure response becomes observable.
        upstreamHits.set(0);
        upstreamServer = Awaits.connect(vertx.createHttpServer().requestHandler(request ->
                request.body().onComplete(body -> {
                    upstreamHits.incrementAndGet();
                    if ("websocket".equalsIgnoreCase(request.getHeader("Upgrade"))) {
                        request.response().setStatusCode(UPGRADE_REFUSED_STATUS).end();
                        return;
                    }
                    String payload = body.succeeded() && body.result() != null ? body.result().toString() : "";
                    request.response()
                            .putHeader("X-Upstream-Echo", "hit")
                            .end(request.method().name() + " " + request.uri() + " body=" + payload);
                }))
                .listen(0, LoopbackHost.ADDRESS), "the stub upstream server to start listening");
        int upstreamPort = upstreamServer.actualPort();
        Files.writeString(assetDirectory.resolve(ASSET_FILE), "<html><body>asset</body></html>");

        // The holder is retained rather than inlined: the raw token it carries is what lets a
        // require:bearer route be reached, and it must come from the SAME holder whose issuer config
        // the validator trusts. Assigns the field main introduced — a local would shadow it and leave
        // the field null for every test that reads it.
        TestTokenHolder tokenHolder = TestTokenGenerators.accessTokens().next();
        validBearerToken = tokenHolder.getRawToken();
        tokenValidator = VALIDATORS.register(TokenValidator.builder()
                .issuerConfig(tokenHolder.getIssuerConfig()).build());

        routeTable = new RouteTable(List.of(
                route("secure", "/secure", Require.BEARER, upstreamPort, HttpMethod.GET),
                route("echo", "/echo", Require.NONE, upstreamPort, HttpMethod.GET, HttpMethod.POST),
                minimalModeRoute(upstreamPort),
                redirectRoute("moved", "/moved", Require.NONE),
                redirectRoute("secure-moved", "/secure-moved", Require.BEARER),
                assetRoute("assets", "/assets", null),
                grpcRoute("grpc", "/grpc", upstreamPort, null),
                webSocketRoute("ws", "/ws", upstreamPort, null),
                anchoredRoute("frontend-open", "/frontend-open", Require.NONE, upstreamPort),
                anchoredRoute("frontend-secure", "/frontend-secure", Require.BEARER, upstreamPort),
                anchored(redirectRoute("frontend-moved", "/frontend-moved", Require.NONE)),
                assetRoute("frontend-assets", "/frontend-assets", FRONTEND_ANCHOR),
                grpcRoute("frontend-grpc", "/frontend-grpc", upstreamPort, FRONTEND_ANCHOR),
                webSocketRoute("frontend-ws", "/frontend-ws", upstreamPort, FRONTEND_ANCHOR)));

        frontServer = startFront(ConfigFixtures.gateway().securityHeaders(globalHeaders()).build());
        frontPort = frontServer.actualPort();
        honestServer = startFront(ConfigFixtures.gateway().securityHeaders(globalHeaders())
                .securityDefaults(SecurityDefaultsConfig.builder().uniformNotFound(false).build()).build());
        honestPort = honestServer.actualPort();

        client = vertx.createHttpClient();
    }

    /** Boots a real edge over the shared route table for {@code gatewayConfig} on its own front server. */
    private HttpServer startFront(GatewayConfig gatewayConfig) throws Exception {
        return EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor).routes(routeTable).gatewayConfig(gatewayConfig)
                .tokenValidator(tokenValidator).metrics(new SheriffMetrics(meterRegistry)).serve();
    }

    @AfterEach
    void tearDown() throws Exception {
        Awaits.teardown(client.close(), "the HTTP client to close");
        Awaits.teardown(frontServer.close(), "the edge front server to close");
        Awaits.teardown(honestServer.close(), "the honest edge front server to close");
        Awaits.teardown(upstreamServer.close(), "the stub upstream server to close");
        virtualThreadExecutor.close();
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    @Test
    @DisplayName("forwards a matched GET to the upstream and relays the streamed response body")
    void forwardsHappyPathGet() throws Exception {
        // Act
        Response response = send(io.vertx.core.http.HttpMethod.GET, "/echo/orders", Map.of(), null);

        // Assert — the prefix is stripped and the remainder is forwarded; the relay preserves the body
        assertEquals(200, response.status());
        assertEquals("hit", response.headers().get("X-Upstream-Echo"),
                "the upstream response headers relay back to the client");
        assertTrue(response.body().contains("GET /orders"),
                "the forwarded request reaches the upstream with the prefix-stripped path: " + response.body());
    }

    @Test
    @DisplayName("streams a POST request body through to the upstream")
    void forwardsPostBody() throws Exception {
        // Act
        Response response = send(io.vertx.core.http.HttpMethod.POST, "/echo/submit", Map.of(), "hello-upstream");

        // Assert
        assertEquals(200, response.status());
        assertTrue(response.body().contains("POST /submit"), response.body());
        assertTrue(response.body().contains("body=hello-upstream"),
                "the streamed request body reaches the upstream: " + response.body());
    }

    @Test
    @DisplayName("answers a verb outside the route's allowed_methods as the unrouted 404, without an Allow header")
    void answersDisallowedVerbAsTheUnrouted404() throws Exception {
        // Act — the echo route allows GET and POST, never DELETE
        Response response = send(io.vertx.core.http.HttpMethod.DELETE, "/echo/orders", Map.of(), null);
        Response unrouted = send(io.vertx.core.http.HttpMethod.DELETE, "/nowhere", Map.of(), null);

        // Assert
        assertAll("an untrusted caller cannot tell the refused verb from an absent route",
                () -> assertEquals(404, response.status()),
                () -> assertNull(response.headers().get("Allow"), "no Allow header discloses the route's verbs"),
                () -> assertEquals(unrouted.body(), response.body(), "the body is the unrouted problem document"),
                () -> assertEquals(0, upstreamHits.get(), "the refused verb never reaches the upstream"));
    }

    @Test
    @DisplayName("switch off: rejects a verb outside the route's allowed_methods 405 with an Allow header")
    void rejectsDisallowedVerb() throws Exception {
        // Act — the echo route allows GET and POST, never DELETE
        Response response = send(honestPort, io.vertx.core.http.HttpMethod.DELETE, "/echo/orders", Map.of(), null);

        // Assert
        assertEquals(405, response.status());
        // The route declares GET and POST, so the permitted set is assertable exactly. Presence alone
        // would be satisfied by an Allow header naming the very verb that was just refused.
        assertEquals("GET, POST", response.headers().get("Allow"),
                "a 405 names the route's permitted verbs — and only those — in the Allow header");
    }

    @Test
    @DisplayName("meters a verb-gate refusal under the selected route, not under <no-route>")
    void metersDisallowedVerbUnderItsRoute() throws Exception {
        // Act — same refusal as above, read through the meter rather than the response; the caller is
        // shown the unrouted 404, the server-side series keeps the route
        assertEquals(404, send(io.vertx.core.http.HttpMethod.DELETE, "/echo/orders", Map.of(), null).status());
        // The edge meters from RoutingContext.addEndHandler, which runs asynchronously with respect to
        // the client receiving the response, so wait for it; find(..) keeps the poll read-only.
        Awaits.until(() -> {
            var counter = meterRegistry.find(SheriffMetrics.REQUESTS_TOTAL)
                    .tags("route", "echo", "method", "DELETE", "status_family", "4xx").counter();
            return counter != null && counter.count() >= 1.0;
        }, "the edge end handler to meter the refusal under route echo", Awaits.CONNECT_CEILING_SECONDS);

        // Assert — the route WAS selected; the verb gate refused afterwards. Metering that under
        // <no-route> would hide it from the per-route view an operator uses to find a client calling a
        // route with the wrong verb, and would contradict the label's own contract ("the id stashed at
        // route selection").
        assertEquals(1.0, meterRegistry.counter(SheriffMetrics.REQUESTS_TOTAL,
                        "route", "echo", "method", "DELETE", "status_family", "4xx").count(),
                "a verb refused after route selection is metered under that route");
        assertNull(meterRegistry.find(SheriffMetrics.REQUESTS_TOTAL)
                        .tag("route", SheriffMetrics.NO_ROUTE).counter(),
                "no request in this test is unrouted, so the <no-route> series must not exist at all");
    }

    @Test
    @DisplayName("rejects a verb outside the gateway's method model 405 before any stage runs")
    void rejectsUnmodelledVerb() throws Exception {
        // Act — TRACE is a valid HTTP verb the gateway deliberately does not model, so it is refused at
        // the pipeline entry, before route selection ever runs
        Response response = send(io.vertx.core.http.HttpMethod.TRACE, "/echo/orders", Map.of(), null);

        // Assert
        assertEquals(405, response.status());
        assertNull(response.headers().get("X-Upstream-Echo"),
                "an unmodelled verb must never reach the upstream");
    }

    @Test
    @DisplayName("meters a method the gateway does not parse under the OTHER placeholder, never under its token")
    void metersUnparsedMethodUnderThePlaceholder() throws Exception {
        // Arrange — TRACE (a real verb outside the method model) plus generated tokens no HttpMethod
        // constant carries; each is a distinct label value the request would mint if the token leaked.
        Set<String> modelled = Arrays.stream(HttpMethod.values()).map(HttpMethod::name).collect(Collectors.toSet());
        Set<String> tokens = new LinkedHashSet<>();
        tokens.add("TRACE");
        while (tokens.size() < UNPARSED_METHOD_SAMPLES) {
            String token = Generators.letterStrings(6, 12).next();
            if (!modelled.contains(token)) {
                tokens.add(token);
            }
        }

        // Act
        for (String token : tokens) {
            assertEquals(405, send(io.vertx.core.http.HttpMethod.valueOf(token), "/echo/orders", Map.of(), null)
                    .status(), "a method outside the model is refused 405: " + token);
        }
        // The edge meters from RoutingContext.addEndHandler, asynchronously to the client receiving the
        // response, so wait until every refusal has been counted.
        Awaits.until(() -> {
            var counter = meterRegistry.find(SheriffMetrics.REQUESTS_TOTAL)
                    .tags("method", SheriffMetrics.METHOD_OTHER).counter();
            return counter != null && counter.count() >= tokens.size();
        }, "the edge end handler to meter every 405 under the placeholder", Awaits.CONNECT_CEILING_SECONDS);

        // Assert
        var counters = meterRegistry.find(SheriffMetrics.REQUESTS_TOTAL).counters();
        Set<String> methodLabels = counters.stream().map(counter -> counter.getId().getTag("method"))
                .collect(Collectors.toSet());
        assertAll("bounded method label",
                () -> assertEquals(tokens.size(), meterRegistry.counter(SheriffMetrics.REQUESTS_TOTAL,
                                "route", SheriffMetrics.NO_ROUTE, "method", SheriffMetrics.METHOD_OTHER,
                                "status_family", "4xx").count(),
                        "every unparsed method moves the one placeholder series"),
                () -> assertEquals(Set.of(SheriffMetrics.METHOD_OTHER), methodLabels,
                        "no method token may become a label value: " + methodLabels),
                () -> assertTrue(tokens.stream().noneMatch(methodLabels::contains),
                        "no series may carry a raw method token: " + methodLabels));
    }

    @Test
    @DisplayName("enforces the resolved security_defaults baseline cap exactly, not the bare cui-http default")
    void rejectsExcessiveParameters() throws Exception {
        // Arrange — this fixture's GatewayConfig declares no security_defaults block, so the
        // gateway-wide baseline resolves to SecurityProfile.DEFAULT_PROFILE's preset. Bracketing the
        // cap (at the limit passes, one over fails) pins the baseline actually in force, so a
        // regression back to the looser SecurityConfiguration.defaults() would fail this test rather
        // than pass it silently.
        int cap = SecurityProfile.DEFAULT_PROFILE.preset().maxParameterCount();

        // Act
        Response atCap = send(io.vertx.core.http.HttpMethod.GET, queryWithParameters(cap), Map.of(), null);
        Response overCap = send(io.vertx.core.http.HttpMethod.GET, queryWithParameters(cap + 1), Map.of(), null);

        // Assert
        assertEquals(200, atCap.status(), "a request exactly at the resolved cap is served");
        assertEquals(400, overCap.status(), "one parameter beyond the resolved cap trips the pre-route floor");
    }

    private static String queryWithParameters(int count) {
        StringJoiner query = new StringJoiner("&", "/echo/orders?", "");
        for (int i = 0; i < count; i++) {
            query.add("p" + i + "=1");
        }
        return query.toString();
    }

    @Test
    @DisplayName("answers a bearer route without a token as the unrouted 404, without WWW-Authenticate")
    void answersMissingBearerTokenAsTheUnrouted404() throws Exception {
        // Act
        Response response = send(io.vertx.core.http.HttpMethod.GET, "/secure/data", Map.of(), null);

        // Assert
        assertAll("an untrusted caller is not told the route exists",
                () -> assertEquals(404, response.status()),
                () -> assertNull(response.headers().get("WWW-Authenticate"), "no challenge discloses the route"));
    }

    @Test
    @DisplayName("answers a bearer route with an invalid token as the unrouted 404")
    void answersInvalidBearerTokenAsTheUnrouted404() throws Exception {
        // Act — a syntactically-bogus token is rejected offline by the validator
        Response response = send(io.vertx.core.http.HttpMethod.GET, "/secure/data",
                Map.of("Authorization", "Bearer not-a-real-token"), null);

        // Assert
        assertEquals(404, response.status());
    }

    @Test
    @DisplayName("switch off: rejects a bearer route without a token 401 carrying WWW-Authenticate")
    void rejectsMissingBearerToken() throws Exception {
        // Act
        Response response = send(honestPort, io.vertx.core.http.HttpMethod.GET, "/secure/data", Map.of(), null);

        // Assert
        assertEquals(401, response.status());
        assertEquals("Bearer", response.headers().get("WWW-Authenticate"),
                "a missing bearer token challenges with WWW-Authenticate: Bearer");
    }

    @Test
    @DisplayName("switch off: rejects a bearer route with an invalid token 401")
    void rejectsInvalidBearerToken() throws Exception {
        // Act — a syntactically-bogus token is rejected offline by the validator
        Response response = send(honestPort, io.vertx.core.http.HttpMethod.GET, "/secure/data",
                Map.of("Authorization", "Bearer not-a-real-token"), null);

        // Assert
        assertEquals(401, response.status());
    }

    @Test
    @DisplayName("answers an allow-listed CORS preflight 204 at stage 0 without reaching the upstream")
    void answersCorsPreflight() throws Exception {
        // Act — an OPTIONS preflight from an allow-listed origin short-circuits before route selection
        Response response = send(io.vertx.core.http.HttpMethod.OPTIONS, "/echo/orders",
                Map.of("Origin", ORIGIN, "Access-Control-Request-Method", "GET"), null);

        // Assert
        assertEquals(204, response.status());
        assertEquals(ORIGIN, response.headers().get("Access-Control-Allow-Origin"),
                "the preflight reflects the allow-listed origin");
        // The fixture's CORS block declares GET and POST, so what is advertised is assertable exactly.
        // Presence alone would be satisfied by a preflight advertising a verb the policy never allowed.
        assertEquals("GET, POST", response.headers().get("Access-Control-Allow-Methods"),
                "the preflight advertises the configured allowed methods, and only those");
    }

    @Test
    @DisplayName("security_defaults.allow_extended_ascii admits a non-ASCII header value the strict baseline rejects")
    void extendedAsciiOptInAdmitsHeaderValueTheStrictBaselineRejects() throws Exception {
        // Arrange — two edges over the same routes, differing in the declared key alone. The strict
        // baseline rejects the value at the pre-route floor, before route selection, which is why the
        // key is gateway-wide: a per-route relaxation could never reach this check.
        Map<String, String> nonAsciiHeader = Map.of("X-Display-Name", "José");
        HttpServer optedInFront = startFront(ConfigFixtures.gateway()
                .securityHeaders(globalHeaders())
                .securityDefaults(SecurityDefaultsConfig.builder().allowExtendedAscii(true).build())
                .build());
        try {
            // Act
            Response onStrictBaseline = send(frontPort, io.vertx.core.http.HttpMethod.GET, "/echo/orders",
                    nonAsciiHeader, null);
            Response onOptedIn = send(optedInFront.actualPort(), io.vertx.core.http.HttpMethod.GET,
                    "/echo/orders", nonAsciiHeader, null);

            // Assert
            assertEquals(400, onStrictBaseline.status(), "the strict baseline rejects a non-ASCII header value");
            assertEquals(200, onOptedIn.status(), "the opted-in gateway admits and forwards the same value");
        } finally {
            Awaits.teardown(optedInFront.close(), "the opted-in edge front server to close");
        }
    }

    @Test
    @DisplayName("profile: minimal is still governed by the whole pre-route floor")
    void minimalRouteIsStillGovernedByThePreRouteFloor() throws Exception {
        // Arrange — the floor runs before route selection and no profile can switch it off
        int paramCap = SecurityProfile.DEFAULT_PROFILE.preset().maxParameterCount();
        int headerCap = SecurityProfile.DEFAULT_PROFILE.preset().maxHeaderValueLength();
        StringJoiner overCapQuery = new StringJoiner("&", "/open/allowed?", "");
        for (int i = 0; i <= paramCap; i++) {
            overCapQuery.add("p" + i + "=1");
        }

        // Act
        Response overCapParameters = send(io.vertx.core.http.HttpMethod.GET, overCapQuery.toString(), Map.of(), null);
        Response encodedSeparator = send(io.vertx.core.http.HttpMethod.GET, "/open/allowed%2Fx", Map.of(), null);
        Response oversizedHeader = send(io.vertx.core.http.HttpMethod.GET, "/open/allowed",
                Map.of("X-Custom", "a".repeat(headerCap + 1)), null);

        // Assert
        assertEquals(400, overCapParameters.status(), "the parameter-count cap still applies under 'minimal'");
        assertEquals(400, encodedSeparator.status(), "the canonical-path guard still applies under 'minimal'");
        assertEquals(400, oversizedHeader.status(), "header-value validation still applies under 'minimal'");
    }

    @Test
    @DisplayName("profile: minimal still enforces max_body_bytes and allowed_paths")
    void minimalRouteStillEnforcesBodyCapAndAllowedPaths() throws Exception {
        // Arrange — the two per-route enforcements the operator deliberately retained under 'minimal'

        // Act — read on the honest edge, where each stage's own status reaches the caller
        Response overCapBody = send(honestPort, io.vertx.core.http.HttpMethod.POST, "/open/allowed", Map.of(),
                "a".repeat(MINIMAL_ROUTE_BODY_CAP + 1));
        Response outsideAllowlist = send(honestPort, io.vertx.core.http.HttpMethod.GET, "/open/elsewhere",
                Map.of(), null);
        Response insideAllowlist = send(honestPort, io.vertx.core.http.HttpMethod.GET, "/open/allowed",
                Map.of(), null);
        Response overCapBodyUniform = send(io.vertx.core.http.HttpMethod.POST, "/open/allowed", Map.of(),
                "a".repeat(MINIMAL_ROUTE_BODY_CAP + 1));
        Response outsideAllowlistUniform = send(io.vertx.core.http.HttpMethod.GET, "/open/elsewhere",
                Map.of(), null);

        // Assert — the body cap is the gateway's own 413, the allowlist miss a 400; 'minimal' changes neither
        assertEquals(413, overCapBody.status(), "'minimal' is a validation statement, never a limits statement");
        assertEquals(400, outsideAllowlist.status(), "the path allowlist survives 'minimal'");
        assertEquals(200, insideAllowlist.status(),
                "a benign in-allowlist request on the minimal route is served");
        assertAll("on the default edge both refusals are answered to the untrusted caller as the unrouted 404",
                () -> assertEquals(404, overCapBodyUniform.status()),
                () -> assertEquals(404, outsideAllowlistUniform.status()),
                () -> assertEquals(1, upstreamHits.get(), "only the in-allowlist request reached the upstream"));
    }

    @Test
    @DisplayName("answers a redirect route at the gateway with status, Location and stage headers, never contacting the upstream")
    void answersRedirectRouteWithoutUpstreamContact() throws Exception {
        Response response = send(io.vertx.core.http.HttpMethod.GET, "/moved/old-page?lang=de",
                Map.of("Origin", ORIGIN), null);

        assertEquals(REDIRECT_STATUS, response.status(), "the configured redirect status is answered");
        assertEquals(REDIRECT_LOCATION + "?lang=de", response.headers().get("Location"),
                "the configured location is written verbatim with the kept raw query");
        assertEquals(ORIGIN, response.headers().get("Access-Control-Allow-Origin"),
                "the stage-0 headers accumulated on the request ride on the redirect");
        assertNull(response.headers().get(CACHE_CONTROL),
                "a public redirect carrying no cookie stays ordinary cacheable configuration");
        assertTrue(response.body().isEmpty(), "a redirect answer carries no body: " + response.body());
        assertEquals(0, upstreamHits.get(), "a redirect route must never contact the upstream");
    }

    @Test
    @DisplayName("serves an authenticated redirect answer no-store so no shared cache stores and replays it")
    void answersAuthenticatedRedirectRouteUncacheable() throws Exception {
        // The /secure-moved route answers 308 — cacheable by default under RFC 9111 heuristic
        // freshness — and is reached only with a valid bearer, so its answer is one caller's.
        Response response = send(io.vertx.core.http.HttpMethod.GET, "/secure-moved/old-page",
                Map.of("Authorization", "Bearer " + validBearerToken), null);

        assertAll("an authenticated redirect answer is served but never stored",
                () -> assertEquals(REDIRECT_STATUS, response.status(),
                        "the authenticated caller receives the configured redirect"),
                () -> assertEquals(REDIRECT_LOCATION, response.headers().get("Location"),
                        "the configured location is disclosed to the authenticated caller"),
                () -> assertEquals("no-store", response.headers().get(CACHE_CONTROL),
                        "an authenticated redirect must carry Cache-Control: no-store"),
                () -> assertEquals(0, upstreamHits.get(), "a redirect route must never contact the upstream"));
    }

    @Test
    @DisplayName("challenges an unauthenticated request on an authenticated redirect route before disclosing the location")
    void challengesAuthenticatedRedirectRouteBeforeRedirecting() throws Exception {
        Response response = send(honestPort, io.vertx.core.http.HttpMethod.GET, "/secure-moved/old-page",
                Map.of(), null);
        Response uniform = send(io.vertx.core.http.HttpMethod.GET, "/secure-moved/old-page", Map.of(), null);

        assertEquals(401, response.status(), "the authentication stage runs before the redirect terminal");
        assertEquals("Bearer", response.headers().get("WWW-Authenticate"),
                "the missing bearer token is challenged");
        assertNull(response.headers().get("Location"), "the location must not be disclosed before authentication");
        assertAll("on the default edge the challenge is the unrouted 404",
                () -> assertEquals(404, uniform.status()),
                () -> assertNull(uniform.headers().get("WWW-Authenticate")),
                () -> assertNull(uniform.headers().get("Location"), "the location is still not disclosed"));
        assertEquals(0, upstreamHits.get(), "a challenged redirect route never contacts the upstream");
    }

    // --- security_headers after route selection (ADR-0007) -------------------------------------------

    @Test
    @DisplayName("applies the anchor security_headers block wholesale to a routed response, keeping global CORS")
    void appliesAnchorBlockToRoutedResponse() throws Exception {
        Response response = send(io.vertx.core.http.HttpMethod.GET, "/frontend-open/page",
                Map.of("Origin", ORIGIN), null);

        assertAll("a routed response under the anchor carries the anchor block, not the global one",
                () -> assertEquals(200, response.status()),
                () -> assertEquals("nosniff", response.headers().get(NOSNIFF),
                        "the anchor block's content_type_nosniff is applied"),
                () -> assertEquals("DENY", response.headers().get(FRAME_OPTIONS),
                        "the anchor block's frame_deny is applied"),
                () -> assertNull(response.headers().get(HSTS),
                        "the global HSTS is replaced wholesale, not merged into the anchor block"),
                () -> assertNull(response.headers().get(CSP),
                        "the global content_security_policy is dropped by an anchor block that omits it"),
                () -> assertEquals(ORIGIN, response.headers().get("Access-Control-Allow-Origin"),
                        "CORS stays global and is untouched by the route block"));
    }

    @Test
    @DisplayName("keeps the global security_headers block on a routed response of an unanchored route")
    void keepsGlobalBlockOnUnanchoredRoute() throws Exception {
        Response response = send(io.vertx.core.http.HttpMethod.GET, "/echo/orders", Map.of(), null);

        assertAll("THE CONTROL: an unanchored route resolves the global block",
                () -> assertEquals(200, response.status()),
                () -> assertEquals(GLOBAL_HSTS_VALUE, response.headers().get(HSTS)),
                () -> assertEquals(GLOBAL_POLICY, response.headers().get(CSP)),
                () -> assertNull(response.headers().get(FRAME_OPTIONS),
                        "the anchor-only frame_deny does not leak onto a route outside the anchor"),
                () -> assertNull(response.headers().get(NOSNIFF),
                        "the anchor-only nosniff does not leak onto a route outside the anchor"));
    }

    @Test
    @DisplayName("keeps the global security_headers block on a pre-route 404")
    void keepsGlobalBlockOnPreRouteRejection() throws Exception {
        Response response = send(io.vertx.core.http.HttpMethod.GET, "/nowhere", Map.of(), null);

        assertAll("no route is selected, so the global block is the only one that can apply",
                () -> assertEquals(404, response.status()),
                () -> assertEquals(GLOBAL_HSTS_VALUE, response.headers().get(HSTS)),
                () -> assertEquals(GLOBAL_POLICY, response.headers().get(CSP)),
                () -> assertNull(response.headers().get(FRAME_OPTIONS)),
                () -> assertNull(response.headers().get(NOSNIFF)));
    }

    @Test
    @DisplayName("switch off: applies the anchor block to route-scoped rejections: the verb gate 405 and the bearer 401")
    void appliesAnchorBlockToRouteScopedRejections() throws Exception {
        Response verbRejected = send(honestPort, io.vertx.core.http.HttpMethod.DELETE, "/frontend-open/page",
                Map.of(), null);
        Response challenged = send(honestPort, io.vertx.core.http.HttpMethod.GET, "/frontend-secure/data",
                Map.of(), null);

        assertAll("every response after route selection carries the route's block",
                () -> assertEquals(405, verbRejected.status()),
                () -> assertEquals("DENY", verbRejected.headers().get(FRAME_OPTIONS),
                        "the verb gate runs after stage 2a, so its 405 is route-scoped"),
                () -> assertNull(verbRejected.headers().get(HSTS)),
                () -> assertEquals(401, challenged.status()),
                () -> assertEquals("DENY", challenged.headers().get(FRAME_OPTIONS),
                        "the authentication challenge carries the route's block"),
                () -> assertNull(challenged.headers().get(CSP)),
                () -> assertEquals("Bearer", challenged.headers().get("WWW-Authenticate"),
                        "the non-security challenge header is untouched by stage 2a"));
    }

    @Test
    @DisplayName("answers the route-scoped rejections under the anchor with the unrouted header set: the global block, no challenge")
    void answersRouteScopedRejectionsUnderTheAnchorWithTheUnroutedHeaders() throws Exception {
        Response verbRejected = send(io.vertx.core.http.HttpMethod.DELETE, "/frontend-open/page", Map.of(), null);
        Response challenged = send(io.vertx.core.http.HttpMethod.GET, "/frontend-secure/data", Map.of(), null);
        Response unrouted = send(io.vertx.core.http.HttpMethod.GET, "/nowhere", Map.of(), null);

        assertAll("the uniform 404 carries what an unrouted address is answered with, not the route's block",
                () -> assertEquals(404, verbRejected.status()),
                () -> assertEquals(404, challenged.status()),
                () -> assertEquals(unrouted.headers().keySet(), verbRejected.headers().keySet(),
                        "the verb refusal carries exactly the unrouted header names"),
                () -> assertEquals(unrouted.headers().keySet(), challenged.headers().keySet(),
                        "the bearer refusal carries exactly the unrouted header names"),
                () -> assertEquals(GLOBAL_HSTS_VALUE, challenged.headers().get(HSTS),
                        "the global block of the unrouted answer is restored"),
                () -> assertNull(challenged.headers().get(FRAME_OPTIONS), "the anchor block does not survive"),
                () -> assertNull(challenged.headers().get("WWW-Authenticate"), "no challenge discloses the route"),
                () -> assertNull(verbRejected.headers().get("Allow"), "no Allow discloses the route's verbs"));
    }

    @Test
    @DisplayName("switch off: applies the anchor frame_deny to every response kind under the anchor: proxy, asset, redirect, rejection, gRPC trailers-only and WebSocket handshake failure")
    void appliesAnchorFrameDenyToEveryResponseKindUnderTheAnchor() throws Exception {
        Map<String, Response> responses = new LinkedHashMap<>();
        responses.put("proxy", send(honestPort, io.vertx.core.http.HttpMethod.GET, "/frontend-open/page",
                Map.of(), null));
        responses.put("asset", send(honestPort, io.vertx.core.http.HttpMethod.GET,
                "/frontend-assets/" + ASSET_FILE, Map.of(), null));
        responses.put("redirect", send(honestPort, io.vertx.core.http.HttpMethod.GET, "/frontend-moved/old",
                Map.of(), null));
        responses.put("rejection", send(honestPort, io.vertx.core.http.HttpMethod.GET, "/frontend-secure/data",
                Map.of(), null));
        responses.put("grpc-trailers-only", send(honestPort, io.vertx.core.http.HttpMethod.POST,
                "/frontend-grpc/Svc/Call", Map.of("Content-Type", "application/grpc"), null));
        responses.put("websocket-handshake-failure", send(honestPort, io.vertx.core.http.HttpMethod.GET,
                "/frontend-ws/socket", WEBSOCKET_HANDSHAKE, null));

        assertExpectedStatuses(responses);
        assertAll("every response produced after selecting an anchored route carries the anchor block",
                responses.entrySet().stream().map(entry -> (Executable) () -> assertAll(entry.getKey(),
                        () -> assertEquals("DENY", entry.getValue().headers().get(FRAME_OPTIONS),
                                entry.getKey() + ": the anchor's frame_deny is applied"),
                        () -> assertNull(entry.getValue().headers().get(HSTS),
                                entry.getKey() + ": the global HSTS is replaced wholesale"),
                        () -> assertNull(entry.getValue().headers().get(CSP),
                                entry.getKey() + ": the global policy does not survive the anchor block"))));
    }

    @Test
    @DisplayName("switch off: keeps frame_deny off every response kind outside the anchor, which carries the global block instead")
    void keepsFrameDenyOffEveryResponseKindOutsideTheAnchor() throws Exception {
        Map<String, Response> responses = new LinkedHashMap<>();
        responses.put("proxy", send(honestPort, io.vertx.core.http.HttpMethod.GET, "/echo/orders", Map.of(), null));
        responses.put("asset", send(honestPort, io.vertx.core.http.HttpMethod.GET, "/assets/" + ASSET_FILE,
                Map.of(), null));
        responses.put("redirect", send(honestPort, io.vertx.core.http.HttpMethod.GET, "/moved/old", Map.of(), null));
        responses.put("rejection", send(honestPort, io.vertx.core.http.HttpMethod.GET, "/secure/data",
                Map.of(), null));
        responses.put("grpc-trailers-only", send(honestPort, io.vertx.core.http.HttpMethod.POST, "/grpc/Svc/Call",
                Map.of("Content-Type", "application/grpc"), null));
        responses.put("websocket-handshake-failure", send(honestPort, io.vertx.core.http.HttpMethod.GET,
                "/ws/socket", WEBSOCKET_HANDSHAKE, null));

        assertExpectedStatuses(responses);
        assertAll("THE CONTROL: the identical response kinds outside the anchor never carry its frame_deny",
                responses.entrySet().stream().map(entry -> (Executable) () -> assertAll(entry.getKey(),
                        () -> assertNull(entry.getValue().headers().get(FRAME_OPTIONS),
                                entry.getKey() + ": the anchor-only frame_deny does not leak outside the anchor"),
                        () -> assertEquals(GLOBAL_HSTS_VALUE, entry.getValue().headers().get(HSTS),
                                entry.getKey() + ": the global HSTS applies"),
                        () -> assertEquals(GLOBAL_POLICY, entry.getValue().headers().get(CSP),
                                entry.getKey() + ": the global policy is served verbatim"))));
    }

    /**
     * Pins each response kind to the terminal path that produced it, so the header assertions that
     * follow cannot pass on a response that took a different path (for example a problem response
     * standing in for the gRPC trailers-only rejection).
     */
    private static void assertExpectedStatuses(Map<String, Response> responses) {
        assertAll("each response kind was produced by its own terminal path",
                () -> assertEquals(200, responses.get("proxy").status(), "proxy relay"),
                () -> assertEquals(200, responses.get("asset").status(), "governed asset response"),
                () -> assertEquals(REDIRECT_STATUS, responses.get("redirect").status(), "redirect answer"),
                () -> assertEquals(401, responses.get("rejection").status(), "problem rejection"),
                () -> assertEquals(200, responses.get("grpc-trailers-only").status(),
                        "a gRPC rejection is an HTTP 200 trailers-only response"),
                () -> assertEquals(GRPC_UNAUTHENTICATED, responses.get("grpc-trailers-only").headers().get("grpc-status"),
                        "the trailers-only response names the missing bearer token"),
                () -> assertEquals(UPGRADE_REFUSED_STATUS, responses.get("websocket-handshake-failure").status(),
                        "the upstream's upgrade refusal is relayed as the handshake-failure response"));
    }

    @Test
    @DisplayName("answers a CORS preflight on an authenticated anchored route 204 with the global block, never reaching authentication")
    void preflightOnAuthenticatedAnchoredRouteNeverReachesAuthentication() throws Exception {
        Response response = send(io.vertx.core.http.HttpMethod.OPTIONS, "/frontend-secure/data",
                Map.of("Origin", ORIGIN, "Access-Control-Request-Method", "GET"), null);

        assertAll("the preflight is answered at stage 0, before route selection and authentication",
                () -> assertEquals(204, response.status(),
                        "a preflight on a bearer route is not challenged — it never reaches authentication"),
                () -> assertNull(response.headers().get("WWW-Authenticate")),
                () -> assertEquals(ORIGIN, response.headers().get("Access-Control-Allow-Origin")),
                () -> assertEquals(GLOBAL_HSTS_VALUE, response.headers().get(HSTS),
                        "no route was selected for the preflight, so it keeps the global block"),
                () -> assertNull(response.headers().get(NOSNIFF),
                        "the anchor block is not applied to a request answered before route selection"),
                () -> assertEquals(0, upstreamHits.get(), "a preflight never reaches the upstream"));
    }

    private Response send(io.vertx.core.http.HttpMethod method, String uri, Map<String, String> requestHeaders,
            String body) throws Exception {
        return send(frontPort, method, uri, requestHeaders, body);
    }

    private Response send(int port, io.vertx.core.http.HttpMethod method, String uri,
            Map<String, String> requestHeaders, String body) throws Exception {
        RequestOptions options = new RequestOptions()
                .setHost(LoopbackHost.ADDRESS).setPort(port).setMethod(method).setURI(uri);
        CompletableFuture<Response> future = client.request(options)
                .compose(request -> {
                    requestHeaders.forEach(request::putHeader);
                    return body == null ? request.send() : request.send(Buffer.buffer(body));
                })
                .compose(response -> {
                    int status = response.statusCode();
                    // Header names are case-insensitive (RFC 9110 §5.1); the gRPC mapper, for one, writes
                    // them lower-cased, so an exact-case lookup would miss a header that is present.
                    Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                    response.headers().forEach(entry -> headers.putIfAbsent(entry.getKey(), entry.getValue()));
                    return response.body().map(buffer -> new Response(status, headers,
                            buffer == null ? "" : buffer.toString()));
                })
                .toCompletionStage().toCompletableFuture();
        return Awaits.connect(future, "the edge response to " + method + " " + uri);
    }

    /**
     * The global {@code security_headers} block: HSTS and a {@code content_security_policy} plus the
     * global CORS policy, and deliberately no {@code frame_deny}, so an {@code X-Frame-Options} header
     * on a response can only have come from the anchor block. Every unanchored route of this fixture
     * resolves it, exactly as {@code RouteTableBuilder} resolves the gateway block for a route without
     * an anchor block.
     */
    private static SecurityHeadersConfig globalHeaders() {
        SecurityHeadersConfig.Cors cors = SecurityHeadersConfig.Cors.builder()
                .enabled(Boolean.TRUE)
                .allowedOrigins(List.of(ORIGIN))
                .allowedMethods(List.of("GET", "POST"))
                .allowedHeaders(List.of("authorization"))
                .build();
        return SecurityHeadersConfig.builder()
                .hsts(new SecurityHeadersConfig.Hsts(GLOBAL_HSTS_MAX_AGE, false))
                .contentSecurityPolicy(GLOBAL_POLICY)
                .cors(cors)
                .build();
    }

    /**
     * The {@value #FRONTEND_ANCHOR} anchor's {@code security_headers} block declaring
     * {@code content_type_nosniff} and {@code frame_deny} only: it replaces the global block wholesale
     * for its routes, so they carry both and neither the global HSTS nor the global
     * {@code Content-Security-Policy}.
     */
    private static SecurityHeadersConfig anchorHeaders() {
        return SecurityHeadersConfig.builder().contentTypeNosniff(true).frameDeny(true).build();
    }

    /** The headers block a route resolves: its anchor's block under an anchor, the global one otherwise. */
    private static SecurityHeadersConfig resolvedHeaders(@Nullable String anchor) {
        return anchor == null ? globalHeaders() : anchorHeaders();
    }

    private static Route anchoredRoute(String id, String pathPrefix, Require require, int upstreamPort) {
        return ConfigFixtures.route(id, pathPrefix)
                .anchor(FRONTEND_ANCHOR)
                .effectiveAuth(AuthConfig.builder().require(require).build())
                .securityHeaders(anchorHeaders())
                .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamPort, ""))
                .build();
    }

    /** Re-homes an unanchored fixture route under the {@value #FRONTEND_ANCHOR} anchor. */
    private static Route anchored(Route route) {
        return route.toBuilder().anchor(FRONTEND_ANCHOR).securityHeaders(anchorHeaders()).build();
    }

    /** A public directory asset route serving {@value #ASSET_FILE} from the fixture's temporary directory. */
    private Route assetRoute(String id, String pathPrefix, @Nullable String anchor) {
        return ConfigFixtures.route(id, pathPrefix)
                .anchor(anchor)
                .securityHeaders(resolvedHeaders(anchor))
                .asset(ResolvedAsset.directory(assetDirectory.toString(), AccessLevel.PUBLIC, null, null))
                .build();
    }

    /**
     * A bearer-protected gRPC route: a call without a token is refused at stage 4 and rendered as a
     * trailers-only gRPC status, so it never dials the (HTTP/1.1) stub upstream.
     */
    private static Route grpcRoute(String id, String pathPrefix, int upstreamPort, @Nullable String anchor) {
        return ConfigFixtures.route(id, pathPrefix)
                .protocol(Protocol.GRPC)
                .anchor(anchor)
                .effectiveAuth(AuthConfig.builder().require(Require.BEARER).build())
                .effectiveAllowedMethods(Set.of(HttpMethod.POST))
                .securityHeaders(resolvedHeaders(anchor))
                .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamPort, ""))
                .build();
    }

    /**
     * A public WebSocket route without an Origin allowlist, dialing the stub upstream — which refuses
     * the upgrade, so every valid handshake on it ({@link #WEBSOCKET_HANDSHAKE}) ends in the
     * handshake-failure response.
     */
    private static Route webSocketRoute(String id, String pathPrefix, int upstreamPort,
            @Nullable String anchor) {
        return ConfigFixtures.route(id, pathPrefix)
                .protocol(Protocol.WEBSOCKET)
                .anchor(anchor)
                .securityHeaders(resolvedHeaders(anchor))
                .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamPort, ""))
                .build();
    }

    /**
     * A {@code profile: minimal} route carrying both retained per-route enforcements — a
     * {@code max_body_bytes} cap and an {@code allowed_paths} allowlist — so the partial-disable
     * semantics are executable rather than merely documented.
     */
    private static Route minimalModeRoute(int upstreamPort) {
        SecurityFilterConfig filter = SecurityFilterConfig.builder()
                .profile("minimal")
                .allowedPaths(List.of("/open/allowed"))
                .maxBodyBytes(MINIMAL_ROUTE_BODY_CAP)
                .build();
        return ConfigFixtures.route("open", "/open")
                .effectiveAllowedMethods(Set.of(HttpMethod.GET, HttpMethod.POST))
                // The allowed_paths whitelist is read off this filter by the route itself.
                .effectiveSecurityFilter(filter)
                // Resolved, not omitted. A route whose securityHeaders is null makes stage 2a
                // remove the gateway-owned names and reseed nothing — correct per ADR-0007, but it is
                // the shape a route takes only when NEITHER its anchor NOR the gateway declares a
                // block. This fixture's gateway does declare one, so a null here modelled a topology
                // the suite never runs and left every response through /open without the global HSTS
                // and CSP the other routes carry.
                .securityHeaders(globalHeaders())
                .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamPort, ""))
                .build();
    }

    /**
     * A redirect route answering {@value #REDIRECT_STATUS} towards {@value #REDIRECT_LOCATION} with
     * {@code keep_query} on; it resolves no upstream, so any upstream contact is a defect.
     */
    private static Route redirectRoute(String id, String pathPrefix, Require require) {
        return ConfigFixtures.route(id, pathPrefix)
                .effectiveAuth(AuthConfig.builder().require(require).build())
                .securityHeaders(globalHeaders())
                .redirect(RedirectConfig.builder()
                        .location(REDIRECT_LOCATION)
                        .status(REDIRECT_STATUS)
                        .keepQuery(true)
                        .build())
                .build();
    }

    private static Route route(String id, String pathPrefix, Require require, int upstreamPort,
            HttpMethod... methods) {
        return ConfigFixtures.route(id, pathPrefix)
                .effectiveAuth(AuthConfig.builder().require(require).build())
                .effectiveAllowedMethods(Set.of(methods))
                .securityHeaders(globalHeaders())
                .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamPort, ""))
                .build();
    }

    /** A record capturing the terminal response for assertions after the streamed body completes. */
    private record Response(int status, Map<String, String> headers, String body) {
    }
}
