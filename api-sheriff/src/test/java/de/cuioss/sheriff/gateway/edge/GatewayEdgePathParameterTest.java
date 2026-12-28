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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.config.model.SecurityDefaultsConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityFilterConfig;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.RequestOptions;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A path (matrix) parameter at the public edge follows the security profile, as in cui-http (GW-01,
 * ADR-0024), driven over a live Vert.x server against an echo upstream.
 * <p>
 * <strong>The topology</strong> is the one the route-authorisation bypass needs: a protected
 * {@code /admin} route ({@code require: bearer}) beside a public catch-all {@code /} route. A request
 * for {@code /admin;x} is not under the {@code /admin} prefix — its first segment is {@code admin;x}
 * — so route selection gives it to the public route. A back end that strips path parameters, as
 * Servlet containers do, then serves {@code /admin} for it, without the authentication the
 * {@code /admin} route demands.
 * <p>
 * <strong>The rule.</strong> A {@code ;} in the path, written literally or as {@code %3B} /
 * {@code %3b}, gets one answer, and the profile gives it:
 * <ul>
 *   <li>The pre-route path check runs under the <em>gateway-wide</em> profile, so the {@code ;} passes
 *       it only where {@code security_defaults.profile} is {@code lenient}. Under {@code strict},
 *       {@code paranoid} and {@code minimal} (which takes the {@code strict} limits) every spelling is
 *       answered {@code 400} and no upstream sees the request. A route's own {@code lenient} on such a
 *       gateway admits nothing.</li>
 *   <li>On a {@code lenient} gateway every spelling selects the public route and reaches the upstream
 *       with a live {@code ;}. This is the consequence {@code lenient} accepts, pinned here so the
 *       documentation of it rests on a test.</li>
 *   <li>On a {@code lenient} gateway a route that declares {@code strict} or {@code paranoid} refuses
 *       the {@code ;} after route selection; a {@code minimal} route skips that re-check and admits
 *       it.</li>
 * </ul>
 * A refusal after route selection is raised before the trust boundary, so the default edge answers it
 * as the unrouted {@code 404}; an edge with {@code security_defaults.uniform_not_found: false} answers
 * the filter's own {@code 400}. Either way no upstream sees the request.
 * <p>
 * The spellings are literals on purpose: each is one spelling the rule is about.
 */
@DisplayName("GatewayEdgeRoute — a ';' in the path follows the security profile")
@Tag("isolated-fork")
class GatewayEdgePathParameterTest {

    /** Closes the default validator of every edge a test builds once that test is over. */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final String LENIENT = "lenient";
    private static final String STRICT = "strict";

    /** Counts the requests that actually reached the echo upstream. */
    private final AtomicInteger upstreamHits = new AtomicInteger();

    private final List<HttpServer> fronts = new ArrayList<>();

    private Vertx vertx;
    private ExecutorService virtualThreadExecutor;
    private HttpServer upstream;
    private HttpClient client;

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
        // Echo upstream: answers the raw request-target it received, so the forwarded path is
        // observable byte for byte.
        upstream = Awaits.connect(vertx.createHttpServer().requestHandler(request -> {
            upstreamHits.incrementAndGet();
            request.response().end(request.uri());
        }).listen(0, LoopbackHost.ADDRESS), "the echo upstream server to start listening");
        client = vertx.createHttpClient();
    }

    @AfterEach
    void tearDown() throws Exception {
        Awaits.teardown(client.close(), "the HTTP client to close");
        for (HttpServer front : fronts) {
            Awaits.teardown(front.close(), "the edge front server to close");
        }
        Awaits.teardown(upstream.close(), "the echo upstream server to close");
        virtualThreadExecutor.close();
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    @ParameterizedTest(name = "gateway-wide {0}: GET {1}")
    @CsvSource({
            "strict,/admin%3Bx",
            "strict,/admin%3bx/users",
            "strict,/admin;x",
            "paranoid,/admin%3Bx",
            "paranoid,/admin%3bx/users",
            "paranoid,/admin;x",
            "minimal,/admin%3Bx",
            "minimal,/admin%3bx/users",
            "minimal,/admin;x"})
    @DisplayName("strict, paranoid and minimal gateways answer every spelling 400 and reach no upstream")
    void shouldRefuseEverySpellingUnlessTheGatewayIsLenient(String gatewayProfile, String uri) throws Exception {
        HttpServer front = startEdge(gatewayProfile, null, true);

        Response response = get(front, uri);

        assertAll(gatewayProfile + " " + uri,
                () -> assertEquals(400, response.status(),
                        "the pre-route path check refuses a path parameter in either spelling"),
                () -> assertEquals(0, upstreamHits.get(), "a refused request reaches no upstream"));
    }

    @ParameterizedTest(name = "gateway-wide {0}")
    @ValueSource(strings = {STRICT, "paranoid", "minimal", LENIENT})
    @DisplayName("control: /admin/users selects the protected route, and a plain public path is forwarded")
    void shouldRouteThePlainPathsUnderEveryProfile(String gatewayProfile) throws Exception {
        // The honest edge: the default one answers a missing credential as the unrouted 404, which
        // would not tell the protected route from no route at all.
        HttpServer front = startEdge(gatewayProfile, null, false);

        Response protectedRoute = get(front, "/admin/users");
        int hitsAfterProtected = upstreamHits.get();
        Response publicRoute = get(front, "/catalog/items");

        assertAll(gatewayProfile,
                () -> assertEquals(401, protectedRoute.status(),
                        "the /admin route demands a bearer token the request does not carry"),
                () -> assertEquals(0, hitsAfterProtected, "an unauthenticated /admin request reaches no upstream"),
                () -> assertEquals(200, publicRoute.status(), "the public route forwards"),
                () -> assertEquals("/catalog/items", publicRoute.body(), "the upstream receives the path unchanged"));
    }

    @ParameterizedTest(name = "GET {0} reaches the upstream as {1}")
    @CsvSource({
            "/admin%3Bx,/admin;x",
            "/admin%3bx/users,/admin;x/users",
            "/admin;x,/admin;x"})
    @DisplayName("a lenient gateway gives every spelling to the public route, and the upstream receives a live ';'")
    void shouldAdmitEverySpellingOnALenientGateway(String uri, String forwarded) throws Exception {
        HttpServer front = startEdge(LENIENT, null, true);

        Response response = get(front, uri);

        // Accepted on purpose (operator decision of 2026-12-27, ADR-0024): 'lenient' follows the
        // cui-http preset, which admits a path parameter. The request is not under the /admin prefix,
        // so the public route forwards it without the authentication /admin demands.
        assertAll(uri,
                () -> assertEquals(200, response.status(), "the public route forwards the request"),
                () -> assertEquals(forwarded, response.body(),
                        "the gateway neither strips nor interprets the parameter, and '%3B' arrives decoded"),
                () -> assertEquals(1, upstreamHits.get(), "exactly this request reached the upstream"));
    }

    @ParameterizedTest(name = "public route {0}, uniform_not_found {1}: GET {2} is answered {3}")
    @CsvSource({
            "strict,false,/admin%3Bx,400",
            "strict,false,/admin%3bx/users,400",
            "strict,false,/admin;x,400",
            "strict,true,/admin%3Bx,404",
            "strict,true,/admin;x,404",
            "paranoid,false,/admin%3Bx,400",
            "paranoid,false,/admin;x,400"})
    @DisplayName("on a lenient gateway a route that declares strict or paranoid refuses every spelling after route selection")
    void shouldRefuseOnARouteThatDeclaresATighterProfile(String routeProfile, boolean uniformNotFound, String uri,
            int expectedStatus) throws Exception {
        HttpServer front = startEdge(LENIENT, SecurityFilterConfig.builder().profile(routeProfile).build(),
                uniformNotFound);

        Response response = get(front, uri);

        assertAll(routeProfile + " " + uri,
                () -> assertEquals(expectedStatus, response.status(),
                        "the route's own path check refuses the ';': the filter's 400, or the uniform 404 "
                                + "the default edge answers a refusal ahead of the trust boundary with"),
                () -> assertEquals(0, upstreamHits.get(), "a refused request reaches no upstream"));
    }

    @ParameterizedTest(name = "GET {0}")
    @ValueSource(strings = {"/admin%3Bx", "/admin%3bx/users", "/admin;x"})
    @DisplayName("on a lenient gateway a lenient route that declares a limit still admits the ';'")
    void shouldAdmitOnALenientRouteThatDeclaresALimit(String uri) throws Exception {
        // A declared limit makes the route's configuration a copy of the preset with one dimension
        // overridden; the copy must keep the preset's path-parameter policy.
        HttpServer front = startEdge(LENIENT, SecurityFilterConfig.builder().maxQueryParams(7).build(), false);

        Response response = get(front, uri);

        assertAll(uri,
                () -> assertEquals(200, response.status(),
                        "a limit override must not flip the route to refusing path parameters"),
                () -> assertEquals(1, upstreamHits.get(), "the request reached the upstream"));
    }

    @ParameterizedTest(name = "GET {0}")
    @ValueSource(strings = {"/admin%3Bx", "/admin;x"})
    @DisplayName("on a lenient gateway a minimal route skips the per-route re-check and admits the ';'")
    void shouldAdmitOnAMinimalRouteOfALenientGateway(String uri) throws Exception {
        HttpServer front = startEdge(LENIENT, SecurityFilterConfig.builder().profile("minimal").build(), false);

        Response response = get(front, uri);

        // Accepted on purpose (ADR-0024): 'minimal' turns the per-route pipeline re-run off, so the
        // gateway-wide verdict, here 'lenient', is the only one.
        assertAll(uri,
                () -> assertEquals(200, response.status(), "the gateway-wide lenient verdict stands"),
                () -> assertEquals(1, upstreamHits.get(), "the request reached the upstream"));
    }

    @ParameterizedTest(name = "GET {0}")
    @ValueSource(strings = {"/admin%3Bx", "/admin%3bx/users", "/admin;x"})
    @DisplayName("a route's own lenient on a strict gateway admits nothing")
    void shouldRefuseOnALenientRouteOfAStrictGateway(String uri) throws Exception {
        HttpServer front = startEdge(STRICT, SecurityFilterConfig.builder().profile(LENIENT).build(), false);

        Response response = get(front, uri);

        assertAll(uri,
                () -> assertEquals(400, response.status(),
                        "the pre-route path check runs under the gateway-wide profile, before any route is selected"),
                () -> assertEquals(0, upstreamHits.get(), "a refused request reaches no upstream"));
    }

    /**
     * Starts an edge over the two-route topology under the given gateway-wide profile.
     *
     * @param gatewayProfile  the {@code security_defaults.profile}
     * @param publicFilter    the {@code security_filter} block the public route declares, or
     *                        {@code null} for a route that declares none
     * @param uniformNotFound the {@code security_defaults.uniform_not_found} switch
     */
    private HttpServer startEdge(String gatewayProfile, @Nullable SecurityFilterConfig publicFilter,
            boolean uniformNotFound) throws Exception {
        GatewayConfig gatewayConfig = ConfigFixtures.gateway()
                .securityDefaults(SecurityDefaultsConfig.builder().profile(gatewayProfile)
                        .uniformNotFound(uniformNotFound).build())
                .build();
        ResolvedUpstream target = new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstream.actualPort(), "");
        Route protectedAdmin = ConfigFixtures.route("admin", "/admin")
                .effectiveAuth(AuthConfig.builder().require(Require.BEARER).build())
                .upstream(target)
                .build();
        Route.RouteBuilder publicRoot = ConfigFixtures.route("public", "/").upstream(target);
        if (publicFilter != null) {
            publicRoot.effectiveSecurityFilter(publicFilter);
        }
        HttpServer front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                .routes(protectedAdmin, publicRoot.build()).gatewayConfig(gatewayConfig).serve();
        fronts.add(front);
        return front;
    }

    /** Sends a credential-free {@code GET} for {@code uri}, spelled exactly as given. */
    private Response get(HttpServer front, String uri) throws Exception {
        RequestOptions options = new RequestOptions().setHost(LoopbackHost.ADDRESS)
                .setPort(front.actualPort()).setMethod(HttpMethod.GET).setURI(uri);
        CompletableFuture<Response> future = client.request(options)
                .compose(HttpClientRequest::send)
                .compose(response -> response.body().map(buffer -> new Response(response.statusCode(),
                        buffer == null ? "" : buffer.toString())))
                .toCompletionStage().toCompletableFuture();
        return Awaits.connect(future, "the edge response to GET " + uri);
    }

    /** The terminal response, captured after the streamed body completes. */
    private record Response(int status, String body) {
    }
}
