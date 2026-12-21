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

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;


import de.cuioss.sheriff.gateway.bff.runtime.BffRuntime;
import de.cuioss.sheriff.gateway.config.model.AccessLevel;
import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.OidcConfig;
import de.cuioss.sheriff.gateway.config.model.PortalConfig;
import de.cuioss.sheriff.gateway.config.model.Protocol;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.ResolvedAsset;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.config.model.SecurityDefaultsConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityFilterConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityHeadersConfig;
import de.cuioss.sheriff.gateway.config.model.TlsConfig;
import de.cuioss.sheriff.gateway.pipeline.SecurityHeadersStage;
import de.cuioss.sheriff.gateway.portal.ErrorPageClassifier;
import de.cuioss.sheriff.gateway.portal.PortalCatalog;
import de.cuioss.sheriff.gateway.portal.PortalEndpoint;
import de.cuioss.sheriff.gateway.portal.PortalRenderer;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.gateway.routing.RouteTable;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import de.cuioss.sheriff.gateway.testsupport.UnreachablePort;
import de.cuioss.sheriff.token.validation.TokenValidator;
import de.cuioss.sheriff.token.validation.test.TestTokenHolder;
import de.cuioss.sheriff.token.validation.test.generator.TestTokenGenerators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.net.SocketAddress;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Negotiated HTML error pages at the edge, driven over a live Vert.x server against a local stub
 * upstream. Every {@code HTML_ELIGIBLE} gateway-originated error class is sent three times — with an
 * explicit {@code Accept: text/html}, with {@code Accept: application/json} and with {@code Accept: *}{@code /*}
 * — and once more to an identical edge whose {@code portal.error_pages} is off: only the first answers
 * the portal's HTML error page, and all four answer the <em>same</em> status. A response relayed from
 * the origin, a keep-shape rejection and a gRPC trailers-only rejection are never negotiated.
 * <p>
 * A rejection raised after route selection and before the trust boundary — the verb gate, the route's
 * body cap, the session CSRF defence, the bearer branch — is answered to the untrusted caller as the
 * unrouted {@code 404}, so it negotiates exactly as an unrouted address does, a gRPC route included. A
 * third edge with error pages on and {@code security_defaults.uniform_not_found: false} pins each
 * stage's own status.
 */
@EnableGeneratorController
@DisplayName("GatewayEdgeRoute — negotiated HTML error pages for gateway-originated errors")
@Tag("isolated-fork")
class GatewayEdgeErrorPageTest {

    /** Closes every validator a test builds once that test is over. */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final String OIDC_HOST = "gw.example.com";
    private static final String CALLBACK_PATH = "/auth/callback";
    private static final String USER_INFO_PATH = "/auth/userinfo";
    /** The reserved passthrough hostname a terminated request must not reach by {@code Host}. */
    private static final String PASSTHROUGH_SNI = "backend.internal.example";
    /** A policy distinct from the portal's, so the served CSP names which writer answered. */
    private static final String GLOBAL_POLICY = "default-src 'none'";
    private static final String CSP = "Content-Security-Policy";
    private static final String CONTENT_TYPE = "Content-Type";
    private static final String PROBLEM_JSON = "application/problem+json";
    private static final String TEXT_HTML = "text/html";
    private static final String NEVER_GRANTED_SCOPE = "sheriff-error-page-never-granted";
    private static final String CAPPED_BODY = "x".repeat(64);
    /** The breaker's request-volume threshold (see {@code UpstreamGuards.guardFor}). */
    private static final int BREAKER_VOLUME = 20;

    @TempDir
    Path assetDirectory;

    private Vertx vertx;
    private ExecutorService virtualThreadExecutor;
    private HttpServer upstreamServer;
    private HttpServer enabledFront;
    private HttpServer disabledFront;
    /** Error pages on, {@code security_defaults.uniform_not_found: false}: every stage's own status. */
    private HttpServer honestFront;
    private HttpClient client;
    private String validBearerToken;

    /** How an error class answers when it is not negotiated to HTML. */
    private enum Shape {
        /** The RFC 9457 {@code application/problem+json} body. */
        PROBLEM,
        /** The exit's own bare shape (a failed callback, a directory-asset miss). */
        BARE
    }

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
        // The stub origin answers /status/<code> with that status and a fixed plain-text body, so a
        // relayed origin error is observable byte-for-byte.
        upstreamServer = Awaits.connect(vertx.createHttpServer().requestHandler(request ->
                request.body().onComplete(ignored -> {
                    String path = request.path();
                    int status = path.startsWith("/status/") ? Integer.parseInt(path.substring(8)) : 200;
                    request.response().setStatusCode(status).putHeader(CONTENT_TYPE, "text/plain")
                            .end("origin-" + status);
                })).listen(0, LoopbackHost.ADDRESS), "the stub upstream server to start listening");
        TestTokenHolder tokenHolder = TestTokenGenerators.accessTokens().next();
        validBearerToken = tokenHolder.getRawToken();
        TokenValidator tokenValidator =
                VALIDATORS.register(TokenValidator.builder().issuerConfig(tokenHolder.getIssuerConfig()).build());
        // Below the ephemeral range: a released ephemeral probe port could be handed to an edge itself,
        // which then proxies /dead into itself and relays its own 400 instead of answering 502.
        int[] unreachable = UnreachablePort.pick(4);
        int deadPort = unreachable[0];
        // Each edge gets its own breaker target. Each edge builds its own guard, and the breaker is
        // identified by that guard and registered nowhere (ADR-0087), so the edges share no breaker either
        // way; a target of its own keeps each edge's breaker name in the log apart from the others'.
        enabledFront = startFront(routes(deadPort, unreachable[1]), tokenValidator, true, true);
        disabledFront = startFront(routes(deadPort, unreachable[2]), tokenValidator, false, true);
        honestFront = startFront(routes(deadPort, unreachable[3]), tokenValidator, true, false);
        client = vertx.createHttpClient();
    }

    private RouteTable routes(int deadPort, int breakerPort) {
        return new RouteTable(List.of(
                proxyRoute("echo", "/echo", upstreamServer.actualPort()).build(),
                // Covers the reserved client JWKS path, so that path's 404 cannot be an unrouted one.
                proxyRoute("auth", "/auth", upstreamServer.actualPort()).build(),
                proxyRoute("capped", "/capped", upstreamServer.actualPort())
                        .effectiveAllowedMethods(Set.of(HttpMethod.POST))
                        .effectiveSecurityFilter(SecurityFilterConfig.builder().maxBodyBytes(16).build()).build(),
                proxyRoute("scoped", "/scoped", upstreamServer.actualPort())
                        .effectiveAuth(AuthConfig.builder().require(Require.BEARER).build())
                        .neededScopes(Set.of(NEVER_GRANTED_SCOPE)).build(),
                proxyRoute("dead", "/dead", deadPort).build(),
                proxyRoute("breaker", "/breaker", breakerPort).build(),
                proxyRoute("session", "/s", upstreamServer.actualPort())
                        .effectiveAuth(AuthConfig.builder().require(Require.SESSION).build())
                        .effectiveAllowedMethods(Set.of(HttpMethod.POST)).build(),
                proxyRoute("grpc", "/grpc", upstreamServer.actualPort()).protocol(Protocol.GRPC)
                        .effectiveAuth(AuthConfig.builder().require(Require.BEARER).build())
                        .effectiveAllowedMethods(Set.of(HttpMethod.POST)).build(),
                ConfigFixtures.route("assets", "/assets")
                        .securityHeaders(globalHeaders())
                        .asset(ResolvedAsset.directory(assetDirectory.toString(), AccessLevel.PUBLIC, null, null))
                        .build()));
    }

    @AfterEach
    void tearDown() throws Exception {
        Awaits.teardown(client.close(), "the HTTP client to close");
        Awaits.teardown(enabledFront.close(), "the enabled edge front server to close");
        Awaits.teardown(disabledFront.close(), "the disabled edge front server to close");
        Awaits.teardown(honestFront.close(), "the honest edge front server to close");
        Awaits.teardown(upstreamServer.close(), "the stub upstream server to close");
        virtualThreadExecutor.close();
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    @Test
    @DisplayName("an unrouted address negotiates 404")
    void unroutedAddress() throws Exception {
        assertNegotiates(404, Shape.PROBLEM, io.vertx.core.http.HttpMethod.GET, "/nowhere", Map.of(), null, null);
    }

    @Test
    @DisplayName("a method the route does not allow negotiates the unrouted 404")
    void methodNotAllowed() throws Exception {
        assertNegotiates(404, Shape.PROBLEM, io.vertx.core.http.HttpMethod.DELETE, "/echo/resource", Map.of(), null,
                null);
    }

    @Test
    @DisplayName("switch off: a method the route does not allow negotiates its own 405")
    void methodNotAllowedSwitchOff() throws Exception {
        assertHonestNegotiates(405, io.vertx.core.http.HttpMethod.DELETE, "/echo/resource", Map.of(), null);
    }

    /**
     * A terminated request whose {@code Host} names the reserved passthrough hostname. It must
     * negotiate exactly as the unrouted address above does: a {@code 404} that kept
     * {@code problem+json} for a navigation would tell a smuggled host from an address no route
     * serves by body shape alone.
     */
    @Test
    @DisplayName("a smuggled passthrough Host negotiates 404 exactly as an unrouted address does")
    void smuggledPassthroughHost() throws Exception {
        assertNegotiates(404, Shape.PROBLEM, io.vertx.core.http.HttpMethod.GET, "/nowhere", Map.of(), null,
                PASSTHROUGH_SNI);
    }

    @Test
    @DisplayName("the HTML error page renders nothing request-derived: two differing unrouted requests get one body")
    void htmlErrorPageEchoesNothingFromTheRequest() throws Exception {
        List<String> firstMarkers = List.of("mkhosta1", "mkpatha2", "mkquerya3", "mkheadera4");
        List<String> secondMarkers = List.of("mkhostb5", "mkpathb6", "mkqueryb7", "mkheaderb8");

        Response first = sendMarked(firstMarkers);
        Response second = sendMarked(secondMarkers);

        assertHtmlPage(first, 404);
        assertHtmlPage(second, 404);
        assertEquals(first.body(), second.body(), "the page is fixed per status and carries no request input");
        for (String marker : List.of("mkhost", "mkpath", "mkquery", "mkheader")) {
            assertFalse(first.body().contains(marker), () -> "the error page echoed '%s'".formatted(marker));
        }
    }

    /** Sends an unrouted navigation whose Host, path, query and a custom header each carry one marker. */
    private Response sendMarked(List<String> markers) throws Exception {
        return send(enabledFront, io.vertx.core.http.HttpMethod.GET,
                "/" + markers.get(1) + "?probe=" + markers.get(2),
                Map.of("Accept", TEXT_HTML, "X-Probe", markers.get(3)), null, markers.get(0) + ".example");
    }

    /**
     * The user-info endpoint is an API boundary, not a navigation target: its no-session answer keeps
     * one status, content type and body whatever the request accepts, and never redirects.
     */
    @Test
    @DisplayName("/auth/userinfo answers the same status, content type and body for text/html as for */*")
    void userInfoIsNeverNegotiated() throws Exception {
        Response html = send(enabledFront, io.vertx.core.http.HttpMethod.GET, USER_INFO_PATH,
                Map.of("Accept", TEXT_HTML), null, OIDC_HOST);
        Response wildcard = send(enabledFront, io.vertx.core.http.HttpMethod.GET, USER_INFO_PATH,
                Map.of("Accept", "*/*"), null, OIDC_HOST);

        assertAll("user-info boundary",
                () -> assertEquals(401, wildcard.status(), "the user-info handler's own no-session answer"),
                () -> assertEquals(wildcard.status(), html.status()),
                () -> assertEquals(wildcard.headers().get(CONTENT_TYPE), html.headers().get(CONTENT_TYPE)),
                () -> assertEquals(wildcard.body(), html.body()),
                () -> assertFalse(html.body().contains("<!DOCTYPE html>"), html.body()),
                () -> assertFalse(html.headers().containsKey("Location"), "user-info never redirects"),
                () -> assertFalse(wildcard.headers().containsKey("Location"), "user-info never redirects"));
    }

    /**
     * The runtime of this fixture carries the client JWKS endpoint in its withheld form — it holds no
     * client key — and its {@code oidc} block declares no {@code jwks_path}, so the default path is
     * reserved. That path must negotiate exactly as the unrouted address above does: an answer that
     * kept a shape of its own for {@code Accept: text/html} would tell a client-secret gateway from
     * one that does not know the path.
     * <p>
     * The {@code /auth} proxy route of the fixture covers the path. Were the path not reserved, the
     * stub origin would answer {@code 200} and every leg below would fail, so the {@code 404} is the
     * reserved endpoint's and not a path that merely matches no route.
     */
    @Test
    @DisplayName("the withheld client JWKS path negotiates 404 exactly as an unrouted address does")
    void withheldClientJwksPath() throws Exception {
        assertNegotiates(404, Shape.PROBLEM, io.vertx.core.http.HttpMethod.GET,
                OidcConfig.ClientAuthenticationSettings.DEFAULT_JWKS_PATH, Map.of(), null, null);
    }

    @Test
    @DisplayName("a bearer token lacking a needed scope negotiates 403")
    void missingScope() throws Exception {
        assertNegotiates(403, Shape.PROBLEM, io.vertx.core.http.HttpMethod.GET, "/scoped/data",
                Map.of("Authorization", "Bearer " + validBearerToken), null, null);
    }

    @Test
    @DisplayName("a cross-origin unsafe request on a session route negotiates the unrouted 404")
    void csrfRejection() throws Exception {
        assertNegotiates(404, Shape.PROBLEM, io.vertx.core.http.HttpMethod.POST, "/s/submit",
                Map.of("Origin", "https://evil.example"), "payload", null);
    }

    @Test
    @DisplayName("switch off: a cross-origin unsafe request on a session route negotiates the CSRF 403")
    void csrfRejectionSwitchOff() throws Exception {
        assertHonestNegotiates(403, io.vertx.core.http.HttpMethod.POST, "/s/submit",
                Map.of("Origin", "https://evil.example"), "payload");
    }

    @Test
    @DisplayName("a body over the route cap negotiates the unrouted 404")
    void bodyOverCap() throws Exception {
        assertNegotiates(404, Shape.PROBLEM, io.vertx.core.http.HttpMethod.POST, "/capped/upload", Map.of(),
                CAPPED_BODY, null);
    }

    @Test
    @DisplayName("switch off: a body over the route cap negotiates 413")
    void bodyOverCapSwitchOff() throws Exception {
        assertHonestNegotiates(413, io.vertx.core.http.HttpMethod.POST, "/capped/upload", Map.of(), CAPPED_BODY);
    }

    @Test
    @DisplayName("an unreachable upstream negotiates 502")
    void unreachableUpstream() throws Exception {
        assertNegotiates(502, Shape.PROBLEM, io.vertx.core.http.HttpMethod.GET, "/dead/x", Map.of(), null, null);
    }

    @Test
    @DisplayName("an open circuit breaker negotiates 503")
    void openCircuit() throws Exception {
        tripBreaker(enabledFront);
        tripBreaker(disabledFront);

        assertNegotiates(503, Shape.PROBLEM, io.vertx.core.http.HttpMethod.GET, "/breaker/x", Map.of(), null, null);
    }

    /**
     * Drives failing dispatches through {@code front}'s breaker route until it answers {@code 503},
     * bounded so a breaker that never opens fails the test instead of spinning.
     */
    private void tripBreaker(HttpServer front) throws Exception {
        int status = 0;
        for (int attempt = 0; attempt < 3 * BREAKER_VOLUME && status != 503; attempt++) {
            status = send(front, io.vertx.core.http.HttpMethod.GET, "/breaker/x", Map.of(), null, null).status();
        }
        assertEquals(503, status, "the breaker opens after its request-volume threshold of failures");
    }

    @Test
    @DisplayName("a failed OIDC callback negotiates its error status, keeping its bare shape otherwise")
    void failedCallback() throws Exception {
        assertNegotiates(400, Shape.BARE, io.vertx.core.http.HttpMethod.GET, CALLBACK_PATH, Map.of(), null, OIDC_HOST);
    }

    @Test
    @DisplayName("a directory-asset miss negotiates 404, keeping its governed shape otherwise")
    void directoryAssetMiss() throws Exception {
        assertNegotiates(404, Shape.BARE, io.vertx.core.http.HttpMethod.GET, "/assets/missing.html", Map.of(), null,
                null);
    }

    @Test
    @DisplayName("a pre-trust bearer 401 is answered as the unrouted 404 and negotiates its HTML page")
    void preTrustBearerRejectionNegotiatesTheUnrouted404() throws Exception {
        assertNegotiates(404, Shape.PROBLEM, io.vertx.core.http.HttpMethod.GET, "/scoped/data", Map.of(), null,
                null);
    }

    @Test
    @DisplayName("switch off: a keep-shape rejection (the bearer 401) is never negotiated")
    void keepShapeRejectionStaysProblem() throws Exception {
        Response response = send(honestFront, io.vertx.core.http.HttpMethod.GET, "/scoped/data",
                Map.of("Accept", TEXT_HTML), null, null);

        assertProblem(response, 401);
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 500, 503})
    @DisplayName("an error relayed from the origin passes through byte-for-byte, whatever the Accept header")
    void relayedOriginErrorPassesThrough(int status) throws Exception {
        Response response = send(enabledFront, io.vertx.core.http.HttpMethod.GET, "/echo/status/" + status,
                Map.of("Accept", TEXT_HTML), null, null);

        assertAll("relayed origin " + status,
                () -> assertEquals(status, response.status()),
                () -> assertEquals("origin-" + status, response.body(), "the origin body is never replaced"),
                () -> assertEquals("text/plain", response.headers().get(CONTENT_TYPE)),
                () -> assertEquals(GLOBAL_POLICY, response.headers().get(CSP), "the portal CSP is never applied"));
    }

    @Test
    @DisplayName("a pre-trust gRPC route rejection is the unrouted HTTP 404, never a trailers-only status")
    void preTrustGrpcRejectionIsTheUnroutedHttp404() throws Exception {
        Response response = send(enabledFront, io.vertx.core.http.HttpMethod.POST, "/grpc/Svc/Call",
                Map.of("Accept", TEXT_HTML, CONTENT_TYPE, "application/grpc"), null, null);

        assertAll(
                () -> assertHtmlPage(response, 404),
                () -> assertFalse(response.headers().containsKey("grpc-status"), "no trailers-only status"));
    }

    @Test
    @DisplayName("switch off: a gRPC route rejection stays trailers-only even for an explicit text/html")
    void grpcRejectionStaysTrailersOnly() throws Exception {
        Response response = send(honestFront, io.vertx.core.http.HttpMethod.POST, "/grpc/Svc/Call",
                Map.of("Accept", TEXT_HTML, CONTENT_TYPE, "application/grpc"), null, null);

        assertAll(
                () -> assertEquals(200, response.status(), "a gRPC rejection is an HTTP 200 trailers-only response"),
                () -> assertEquals("16", response.headers().get("grpc-status")),
                () -> assertFalse(response.body().contains("<!DOCTYPE html>"), response.body()));
    }

    /**
     * Sends the same request with an explicit {@code text/html}, with {@code application/json} and with
     * a wildcard, and with {@code text/html} to the edge whose error pages are off; asserts that only
     * the first answers HTML and all four answer {@code status}.
     */
    private void assertNegotiates(int status, Shape shape, io.vertx.core.http.HttpMethod method, String uri,
            Map<String, String> headers, @Nullable String body, @Nullable String host) throws Exception {
        Response html = send(enabledFront, method, uri, withAccept(headers, "text/html,application/xhtml+xml"), body,
                host);
        Response json = send(enabledFront, method, uri, withAccept(headers, "application/json"), body, host);
        Response wildcard = send(enabledFront, method, uri, withAccept(headers, "*/*"), body, host);
        Response disabled = send(disabledFront, method, uri, withAccept(headers, TEXT_HTML), body, host);

        assertHtmlPage(html, status);
        assertCurrentShape(json, status, shape);
        assertCurrentShape(wildcard, status, shape);
        assertCurrentShape(disabled, status, shape);
    }

    /**
     * On the edge whose {@code security_defaults.uniform_not_found} is off: an explicit {@code text/html}
     * answers the HTML page and {@code application/json} the problem document, both with {@code status}.
     */
    private void assertHonestNegotiates(int status, io.vertx.core.http.HttpMethod method, String uri,
            Map<String, String> headers, @Nullable String body) throws Exception {
        Response html = send(honestFront, method, uri, withAccept(headers, "text/html,application/xhtml+xml"), body,
                null);
        Response json = send(honestFront, method, uri, withAccept(headers, "application/json"), body, null);

        assertHtmlPage(html, status);
        assertProblem(json, status);
    }

    private static void assertHtmlPage(Response response, int status) {
        assertAll("HTML error page " + status,
                () -> assertEquals(status, response.status(), "the status is preserved"),
                () -> assertTrue(response.headers().getOrDefault(CONTENT_TYPE, "").startsWith(TEXT_HTML),
                        String.valueOf(response.headers())),
                () -> assertEquals(SecurityHeadersStage.PORTAL_CONTENT_SECURITY_POLICY, response.headers().get(CSP)),
                () -> assertEquals("nosniff", response.headers().get("X-Content-Type-Options")),
                () -> assertEquals("no-store", response.headers().get("Cache-Control")),
                () -> assertTrue(response.body().startsWith("<!DOCTYPE html>"), response.body()),
                () -> assertTrue(response.body().contains(status + " " + ErrorPageClassifier.titleFor(status)),
                        response.body()),
                () -> assertFalse(response.body().contains("\"type\""), "no problem detail reaches the page"));
    }

    private static void assertCurrentShape(Response response, int status, Shape shape) {
        if (shape == Shape.PROBLEM) {
            assertProblem(response, status);
            return;
        }
        assertAll("bare shape " + status,
                () -> assertEquals(status, response.status(), "the status is identical"),
                () -> assertFalse(response.body().contains("<!DOCTYPE html>"), response.body()),
                () -> assertNotEquals(SecurityHeadersStage.PORTAL_CONTENT_SECURITY_POLICY, response.headers().get(CSP)));
    }

    private static void assertProblem(Response response, int status) {
        assertAll("problem+json " + status,
                () -> assertEquals(status, response.status(), "the status is identical"),
                () -> assertEquals(PROBLEM_JSON, response.headers().get(CONTENT_TYPE)),
                () -> assertTrue(response.body().contains("\"status\":" + status), response.body()),
                () -> assertNotEquals(SecurityHeadersStage.PORTAL_CONTENT_SECURITY_POLICY, response.headers().get(CSP)));
    }

    private static Map<String, String> withAccept(Map<String, String> headers, String accept) {
        Map<String, String> merged = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        merged.putAll(headers);
        merged.put("Accept", accept);
        return merged;
    }

    private HttpServer startFront(RouteTable routes, TokenValidator tokenValidator, boolean errorPages,
            boolean uniformNotFound) throws Exception {
        OidcConfig oidc = OidcConfig.builder().redirectUri("https://" + OIDC_HOST + CALLBACK_PATH)
                .userInfo(OidcConfig.UserInfo.builder().path(USER_INFO_PATH).build()).build();
        GatewayConfig gatewayConfig = ConfigFixtures.gateway().securityHeaders(globalHeaders()).oidc(oidc)
                .tls(TlsConfig.builder().passthroughSni(Map.of(PASSTHROUGH_SNI, "backend")).build())
                .securityDefaults(SecurityDefaultsConfig.builder().uniformNotFound(uniformNotFound).build())
                .build();
        PortalConfig portal = PortalConfig.builder().path("/portal").title("Portal").errorPages(errorPages).build();
        BffRuntime runtime = GatewayEdgeRouteBffWiringTest.activeRuntime(
                GatewayEdgeRouteBffWiringTest.serverBinding(GatewayEdgeRouteBffWiringTest.newStore()));
        PortalEndpoint portalEndpoint = PortalEndpoint.of(portal, new PortalCatalog(List.of()),
                PortalRenderer.builtIn(), runtime::sessionIdentity, oidc, true, "/");
        return EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor).routes(routes).gatewayConfig(gatewayConfig)
                .tokenValidator(tokenValidator).runtime(runtime).portal(portalEndpoint).serve();
    }

    private Response send(HttpServer front, io.vertx.core.http.HttpMethod method, String uri,
            Map<String, String> requestHeaders, @Nullable String body, @Nullable String host) throws Exception {
        RequestOptions options = new RequestOptions()
                .setServer(SocketAddress.inetSocketAddress(front.actualPort(), LoopbackHost.ADDRESS))
                .setHost(host != null ? host : LoopbackHost.ADDRESS).setPort(front.actualPort())
                .setMethod(method).setURI(uri);
        CompletableFuture<Response> future = client.request(options)
                .compose(request -> {
                    requestHeaders.forEach(request::putHeader);
                    return body == null ? request.send() : request.send(Buffer.buffer(body));
                })
                .compose(response -> {
                    Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                    response.headers().forEach(entry -> headers.putIfAbsent(entry.getKey(), entry.getValue()));
                    return response.body().map(buffer -> new Response(response.statusCode(), headers,
                            buffer == null ? "" : buffer.toString()));
                })
                .toCompletionStage().toCompletableFuture();
        return Awaits.connect(future, "the edge response to " + method + " " + uri);
    }

    private static SecurityHeadersConfig globalHeaders() {
        return SecurityHeadersConfig.builder().contentSecurityPolicy(GLOBAL_POLICY).build();
    }

    private static Route.RouteBuilder proxyRoute(String id, String pathPrefix, int upstreamPort) {
        return ConfigFixtures.route(id, pathPrefix)
                .securityHeaders(globalHeaders())
                .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamPort, ""));
    }

    /** The terminal response, captured once its body has fully arrived. */
    private record Response(int status, Map<String, String> headers, String body) {
    }
}
