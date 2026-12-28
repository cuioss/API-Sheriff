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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import javax.crypto.spec.SecretKeySpec;


import com.fasterxml.jackson.databind.ObjectMapper;
import de.cuioss.http.forwarded.ForwardedHeaderResolver;
import de.cuioss.http.forwarded.ForwardedResolverConfig;
import de.cuioss.http.security.config.SecurityConfiguration;
import de.cuioss.http.security.monitoring.SecurityEventCounter;
import de.cuioss.sheriff.gateway.auth.AuthBranch;
import de.cuioss.sheriff.gateway.bff.challenge.UpstreamStepUp;
import de.cuioss.sheriff.gateway.bff.client.ClientSigningKey;
import de.cuioss.sheriff.gateway.bff.cookie.CookieSessionBinding;
import de.cuioss.sheriff.gateway.bff.cookie.SealedSessionCookieCodec;
import de.cuioss.sheriff.gateway.bff.cookie.SessionActivityCookieCodec;
import de.cuioss.sheriff.gateway.bff.csrf.CsrfDefence;
import de.cuioss.sheriff.gateway.bff.login.LoginFlow;
import de.cuioss.sheriff.gateway.bff.login.ReturnTargetScopes;
import de.cuioss.sheriff.gateway.bff.login.SessionWidening;
import de.cuioss.sheriff.gateway.bff.logout.BackchannelLogoutReceiver;
import de.cuioss.sheriff.gateway.bff.logout.LogoutTokenReplayGuard;
import de.cuioss.sheriff.gateway.bff.logout.LogoutTokenValidator;
import de.cuioss.sheriff.gateway.bff.logout.RpInitiatedLogout;
import de.cuioss.sheriff.gateway.bff.pending.BindingCookieCodec;
import de.cuioss.sheriff.gateway.bff.pending.InMemoryPendingAuthorizationStore;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationStore;
import de.cuioss.sheriff.gateway.bff.refresh.StepUpCoordinator;
import de.cuioss.sheriff.gateway.bff.reserved.BackchannelLogoutEndpoint;
import de.cuioss.sheriff.gateway.bff.reserved.CallbackEndpoint;
import de.cuioss.sheriff.gateway.bff.reserved.ClaimAllowlistFilter;
import de.cuioss.sheriff.gateway.bff.reserved.ClientJwksEndpoint;
import de.cuioss.sheriff.gateway.bff.reserved.LoginInitiationEndpoint;
import de.cuioss.sheriff.gateway.bff.reserved.LogoutEndpoint;
import de.cuioss.sheriff.gateway.bff.reserved.ReservedPathRegistry;
import de.cuioss.sheriff.gateway.bff.reserved.ReservedPathRegistry.ReservedEndpoint;
import de.cuioss.sheriff.gateway.bff.reserved.StepUpCompletionPage;
import de.cuioss.sheriff.gateway.bff.reserved.StepUpEndpoint;
import de.cuioss.sheriff.gateway.bff.reserved.UserInfoEndpoint;
import de.cuioss.sheriff.gateway.bff.runtime.BffRuntime;
import de.cuioss.sheriff.gateway.bff.runtime.GatewayJson;
import de.cuioss.sheriff.gateway.bff.runtime.PendingQuotaKeys;
import de.cuioss.sheriff.gateway.bff.runtime.SessionAuthenticationStage;
import de.cuioss.sheriff.gateway.bff.session.InMemorySessionStore;
import de.cuioss.sheriff.gateway.bff.session.ServerSessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionCookieCodec;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.bff.session.SessionRelayRegistry;
import de.cuioss.sheriff.gateway.bff.session.SessionStore;
import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.OidcConfig;
import de.cuioss.sheriff.gateway.config.model.Protocol;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.config.model.SecurityDefaultsConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityFilterConfig;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.forward.TcpPeerGate;
import de.cuioss.sheriff.gateway.http.PathParameterPolicy;
import de.cuioss.sheriff.gateway.quarkus.SheriffMetrics;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.gateway.routing.RouteTable;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import de.cuioss.sheriff.gateway.tls.RelayedPeerRegistry;
import de.cuioss.sheriff.token.client.flow.AuthorizationCodeFlow;
import de.cuioss.sheriff.token.client.flow.FlowContext;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser.StepUpChallenge;
import de.cuioss.sheriff.token.client.flow.StepUpResultVerifier;
import de.cuioss.sheriff.token.client.logout.EndSessionFlow;
import de.cuioss.sheriff.token.client.logout.PostLogoutRedirectValidator;
import de.cuioss.sheriff.token.validation.TokenValidator;
import de.cuioss.sheriff.token.validation.domain.claim.ClaimName;
import de.cuioss.sheriff.token.validation.domain.claim.ClaimValue;
import de.cuioss.sheriff.token.validation.domain.token.AccessTokenContent;
import de.cuioss.sheriff.token.validation.domain.token.IdTokenContent;
import de.cuioss.sheriff.token.validation.test.TestTokenHolder;
import de.cuioss.sheriff.token.validation.test.generator.TestTokenGenerators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import de.cuioss.test.juli.LogAsserts;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.json.JsonObject;
import io.vertx.core.net.NetClient;
import io.vertx.core.net.NetSocket;
import io.vertx.core.net.SocketAddress;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Covers the D16 edge wiring of the server-mode BFF runtime: the {@link ReservedPathRegistry} now
 * registers the {@code user_info} and {@code login} folds, the {@link GatewayEdgeRoute} assembles the
 * session-aware authentication stage when an active runtime is wired, and {@link BffRuntime#dispatch}
 * routes each reserved path to its handler rather than the pre-wiring {@code NO_ROUTE_MATCHED} 404.
 * The live per-request serving over a Vert.x server (and the engine round-trips) is exercised by the
 * Keycloak integration tests; these deterministic module tests stay container- and IdP-free.
 */
@EnableGeneratorController
@DisplayName("GatewayEdgeRoute — server-mode BFF runtime edge wiring (D16)")
@Tag("isolated-fork")
// NOSONAR java:S5786 — public only so edge.relay.WebSocketRelayStageTest, outside this package, can reach
// the shared activeRuntime(SessionBinding) and gatewayJson() fixtures without duplicating their assembly.
@SuppressWarnings("java:S5786")
public class GatewayEdgeRouteBffWiringTest {

    /** An issuer check that passes every identity-provider error response. */
    private static final CallbackEndpoint.IssuerCheck PASSING_ISSUER_CHECK = _ -> {
        // every error response passes
    };

    /** Closes every validator a test or a nested class's set-up builds once that scope is over. */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final String OIDC_HOST = "gw.example.com";
    private static final String ORIGIN = "https://gw.example.com";
    /** The fixture's configured fallback — the resolved {@code oidc.login.default_return_url} when unset. */
    private static final String ROOT_RETURN_TARGET = "/";
    private static final String CALLBACK_PATH = "/auth/callback";
    private static final String LOGOUT_PATH = "/auth/logout";
    private static final String LOGOUT_RETURN_PATH = "/auth/logout/return";
    private static final String BACKCHANNEL_PATH = "/auth/backchannel";
    private static final String USER_INFO_PATH = "/auth/userinfo";
    private static final String LOGIN_PATH = "/auth/login";
    private static final String STEP_UP_PATH = "/auth/step-up";
    /** The id of {@link #sessionRoute()}, the {@code route} tag its metered failures carry. */
    private static final String SESSION_ROUTE_ID = "s";
    /** The quota key a directly-dispatched reserved request carries (the edge derives it from the peer). */
    private static final String QUOTA_KEY = "192.0.2.10";
    /** Where the engine-free session stage redirects an unauthenticated navigation. */
    private static final String LOGIN_CHALLENGE_LOCATION = "/login";
    /** Where the engine-free session stage redirects a navigation whose session needs widening. */
    private static final String WIDENING_CHALLENGE_LOCATION = "/widen";
    /**
     * The idle timeout of the fixture stores. It is longer than any fixture session lives, so the
     * absolute lifetime is the only deadline in play unless a case sets its own.
     */
    static final Duration NO_IDLE_EFFECT = Duration.ofHours(8);
    /**
     * The scope-driven refresh seam of the engine-free fixtures: it hands the session back unchanged, so a
     * session short of a scope is never refreshed into one that carries it. The session stage and the
     * upstream-signalled step-up leg share it, as they share the coordinator's leg in production.
     */
    private static final SessionAuthenticationStage.ScopeRefresh UNCHANGED_SCOPE_REFRESH =
            (session, cookieHeader, requestedScopes, instant) -> SessionAuthenticationStage.RefreshResult.mediate(
                    new SessionBinding.BoundSession(session, List.of()));
    /**
     * The already-satisfied check of the engine-free upstream-signalled step-up leg: no session satisfies
     * an RFC 9470 challenge, so every such challenge takes the browser leg.
     */
    private static final StepUpCoordinator.SilentSatisfaction NEVER_SATISFIED =
            (session, challenge, instant) -> Optional.empty();

    /**
     * A fixture store: sixteen sessions, no per-subject bound a fixture reaches, and nobody told of
     * the sessions it ends. A case that looks at what ends with a session builds its own store.
     */
    static InMemorySessionStore newStore() {
        return new InMemorySessionStore(16, NO_IDLE_EFFECT, Integer.MAX_VALUE, sessionId -> {
        });
    }

    /** A cookie handle for a session a fixture stores directly — an opaque value, never the session id. */
    private static String newCookieHandle() {
        return "handle-" + SessionRecord.newSessionId();
    }

    @Nested
    @DisplayName("ReservedPathRegistry registers the user_info, login and step-up folds")
    class RegistryFolds {

        private final ReservedPathRegistry registry = ReservedPathRegistry.from(fullOidc());

        @Test
        @DisplayName("Should register the user_info fold path as USER_INFO")
        void shouldRegisterUserInfo() {
            assertEquals(Optional.of(ReservedEndpoint.USER_INFO), registry.match(OIDC_HOST, USER_INFO_PATH));
        }

        @Test
        @DisplayName("Should register the step-up path as STEP_UP")
        void shouldRegisterStepUp() {
            assertEquals(Optional.of(ReservedEndpoint.STEP_UP), registry.match(OIDC_HOST, STEP_UP_PATH));
        }

        @Test
        @DisplayName("Should register the login fold path as LOGIN")
        void shouldRegisterLogin() {
            assertEquals(Optional.of(ReservedEndpoint.LOGIN), registry.match(OIDC_HOST, LOGIN_PATH));
        }

        @Test
        @DisplayName("Should keep the original four reserved paths")
        void shouldKeepOriginalReserved() {
            assertEquals(Optional.of(ReservedEndpoint.CALLBACK), registry.match(OIDC_HOST, CALLBACK_PATH));
            assertEquals(Optional.of(ReservedEndpoint.LOGOUT), registry.match(OIDC_HOST, LOGOUT_PATH));
            assertEquals(Optional.of(ReservedEndpoint.LOGOUT_RETURN), registry.match(OIDC_HOST, LOGOUT_RETURN_PATH));
            assertEquals(Optional.of(ReservedEndpoint.BACKCHANNEL_LOGOUT), registry.match(OIDC_HOST, BACKCHANNEL_PATH));
        }
    }

    @Nested
    @DisplayName("GatewayEdgeRoute assembles the session-aware stage when the runtime is active")
    class EdgeAssembly {

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;

        @BeforeEach
        void setUp() {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
        }

        @AfterEach
        void tearDown() {
            virtualThreadExecutor.close();
            vertx.close();
        }

        /**
         * The control legs drive the same route through an edge with no active runtime, whose
         * {@code AuthenticationStage} carries no session stage and fails internally. That failure is
         * raised after route selection and before the trust boundary, so the default edge answers it as
         * the floored unrouted {@code 404} and counts it under
         * {@link EventType#PRE_TRUST_INTERNAL_FAILURE}; the edge with
         * {@code security_defaults.uniform_not_found: false} keeps the opaque {@code 500}. The counted
         * event, not the status alone, is what pins the uniform leg to that failure: an unrouted path
         * is a {@code 404} too.
         */
        @Test
        @DisplayName("Should boot a require:session route through the session-aware AuthenticationStage")
        void shouldBootSessionRouteWithActiveRuntime() throws Exception {
            RouteTable sessionTable = new RouteTable(List.of(sessionRoute()));
            GatewayConfig uniform = ConfigFixtures.gateway().build();
            GatewayConfig honest = ConfigFixtures.gateway()
                    .securityDefaults(SecurityDefaultsConfig.builder().uniformNotFound(false).build()).build();
            SimpleMeterRegistry unwiredMeters = new SimpleMeterRegistry();

            // Not throwing at construction distinguishes nothing: the bearer assembly builds silently
            // too, and so would a constructor that ignored the runtime outright — both fail only once
            // a request arrives. The observable that IS specific to the session-aware assembly is the
            // wired SessionAuthenticationStage's own login challenge on an unauthenticated navigation.
            HttpClientResponse challenged = serveUnauthenticatedNavigation(sessionTable,
                    activeRuntime(serverBinding(newStore())), uniform, new SimpleMeterRegistry());
            HttpClientResponse unwired = serveUnauthenticatedNavigation(sessionTable, BffRuntime.inert(),
                    uniform, unwiredMeters);
            HttpClientResponse unwiredHonest = serveUnauthenticatedNavigation(sessionTable, BffRuntime.inert(),
                    honest, new SimpleMeterRegistry());

            assertAll("the session-aware assembly, against the same route without an active runtime",
                    () -> assertEquals(302, challenged.statusCode(),
                            "the wired session stage answers an unauthenticated HTML navigation with a redirect"),
                    () -> assertEquals("/login", challenged.getHeader("Location"),
                            "and the target is that stage's own login challenge, not a bearer 401"),
                    () -> assertEquals(404, unwired.statusCode(),
                            "control: without an active runtime the same route reaches an AuthenticationStage "
                                    + "carrying no session stage, whose pre-trust failure is answered as the "
                                    + "unrouted 404, so the assertions above are attributable to the wiring"),
                    () -> assertEquals(1.0, preTrustInternalFailureCount(unwiredMeters),
                            "control: that 404 is the counted pre-trust internal failure, not an unrouted path"),
                    () -> assertEquals(500, unwiredHonest.statusCode(),
                            "control: with the uniform 404 switched off the same failure keeps the opaque 500"));
        }

        /**
         * The {@code sheriff_errors_total} count of {@link EventType#PRE_TRUST_INTERNAL_FAILURE} on the
         * session route, failing the test when the series was never registered — an absent series is not
         * a zero count.
         */
        private double preTrustInternalFailureCount(SimpleMeterRegistry meters) {
            Counter counter = meters.find(SheriffMetrics.ERRORS_TOTAL)
                    .tags("route", SESSION_ROUTE_ID, "event", EventType.PRE_TRUST_INTERNAL_FAILURE.name()).counter();
            assertNotNull(counter, "no " + SheriffMetrics.ERRORS_TOTAL + " series for the pre-trust internal failure");
            return counter.count();
        }

        /**
         * Drives one unauthenticated HTML navigation at the {@code require: session} route through a
         * freshly-assembled edge and returns the edge's own answer. {@code Accept: text/html} is what
         * selects the session stage's redirect branch over its API-shaped 401.
         */
        private HttpClientResponse serveUnauthenticatedNavigation(RouteTable table, BffRuntime runtime,
                GatewayConfig gatewayConfig, SimpleMeterRegistry meters) throws Exception {
            HttpServer front = EdgeFixtures.serve(vertx, EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                    .routes(table).gatewayConfig(gatewayConfig).metrics(new SheriffMetrics(meters))
                    .runtime(runtime).build());
            HttpClient client = vertx.createHttpClient();
            try {
                RequestOptions options = new RequestOptions()
                        .setServer(SocketAddress.inetSocketAddress(front.actualPort(), LoopbackHost.ADDRESS))
                        .setHost(OIDC_HOST).setPort(front.actualPort())
                        .setMethod(io.vertx.core.http.HttpMethod.GET).setURI("/s/page");
                return Awaits.connect(
                        client.request(options).compose(request ->
                                request.putHeader("Accept", "text/html").send()),
                        "the edge response to GET /s/page");
            } finally {
                Awaits.teardown(client.close(), "the HTTP client to close");
                Awaits.teardown(front.close(), "the edge front server to close");
            }
        }
    }

    /**
     * The ADR-0019 reserved-path relaxation is now <strong>structural</strong>. It used to be a
     * {@code reservedPathMatcher} predicate handed to {@code BasicChecksStage}; with the
     * url-parameter pipeline relocated into the post-route {@code ThoroughChecksStage}, a reserved
     * path simply terminates in {@code handleReservedPath} before route selection and therefore never
     * reaches that stage at all. The proxy route below is deliberately rigged to reject everything it
     * sees ({@code allowed_paths} matching nothing), so any response other than the reserved
     * handler's own proves the request fell through to route selection.
     */
    @Nested
    @DisplayName("reserved paths bypass ThoroughChecksStage structurally (ADR-0019, amended)")
    class StructuralReservedPathBypass {

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;
        private HttpServer front;
        /** The same route behind an edge with {@code security_defaults.uniform_not_found: false}. */
        private HttpServer honestFront;
        private HttpClient client;

        @BeforeEach
        void setUp() throws Exception {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
            front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor).routes(rejectEverythingRoute())
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc()).build())
                    .runtime(activeRuntime(serverBinding(newStore()))).serve();
            honestFront = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor).routes(rejectEverythingRoute())
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc())
                            .securityDefaults(SecurityDefaultsConfig.builder().uniformNotFound(false).build()).build())
                    .runtime(activeRuntime(serverBinding(newStore()))).serve();
            client = vertx.createHttpClient();
        }

        @AfterEach
        void tearDown() throws Exception {
            Awaits.teardown(client.close(), "the HTTP client to close");
            Awaits.teardown(front.close(), "the edge front server to close");
            Awaits.teardown(honestFront.close(), "the honest edge front server to close");
            virtualThreadExecutor.close();
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        @Test
        @DisplayName("a reserved path is served by its handler and never reaches the route's allowed_paths gate")
        void reservedPathNeverReachesThoroughChecks() throws Exception {
            // Act — a reserved user-info request under the same /auth prefix the proxy route claims,
            // carrying an arbitrary query parameter the url-parameter pipeline would reject. The
            // parameter NAME is incidental here — it is not a login parameter and carries no contract.
            int status = statusOf(USER_INFO_PATH + "?return_to=%3Chome");

            // Assert — 401 is the user-info handler's own no-session answer. A 400 would mean the
            // request reached route selection and then the route's allowed_paths gate.
            assertEquals(401, status,
                    "the reserved path terminates before route selection, so ThoroughChecksStage never runs");
        }

        @Test
        @DisplayName("a non-reserved path under the same prefix IS routed and hits the allowed_paths gate")
        void nonReservedPathStillReachesThoroughChecks() throws Exception {
            // Act — the control case that makes the assertion above meaningful. The allowed_paths refusal
            // is pre-trust, so the default edge answers it as the unrouted 404; the honest edge names it.
            int honest = statusOf(honestFront, "/auth/not-reserved");
            int uniform = statusOf(front, "/auth/not-reserved");

            // Assert
            assertAll("the ordinary path is routed and refused by the route's allowed_paths",
                    () -> assertEquals(400, honest, "the honest edge reports the allowed_paths refusal"),
                    () -> assertEquals(404, uniform, "the untrusted caller is shown the unrouted 404"));
        }

        private int statusOf(String uri) throws Exception {
            return statusOf(front, uri);
        }

        private int statusOf(HttpServer target, String uri) throws Exception {
            // Connect to the local front server but present the OIDC host in the authority: the
            // reserved-path registry is keyed on (host, canonicalPath).
            RequestOptions options = new RequestOptions()
                    .setServer(SocketAddress.inetSocketAddress(target.actualPort(), LoopbackHost.ADDRESS))
                    .setHost(OIDC_HOST).setPort(target.actualPort())
                    .setMethod(io.vertx.core.http.HttpMethod.GET).setURI(uri);
            return Awaits.connect(client.request(options).compose(HttpClientRequest::send),
                    "the edge response to GET " + uri).statusCode();
        }

        private static Route rejectEverythingRoute() {
            SecurityFilterConfig filter = SecurityFilterConfig.builder()
                    .allowedPaths(List.of("/auth/never-matches")).build();
            return ConfigFixtures.route("auth-proxy", "/auth")
                    // The allowed_paths whitelist is read off this filter by the route itself.
                    .effectiveSecurityFilter(filter)
                    .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, 1, ""))
                    .build();
        }
    }

    /**
     * Pins the <strong>wire name</strong> of the login return-URL query parameter to {@code returnUrl}.
     * <p>
     * The name is a browser-facing contract shared by the demo SPA, the Playwright helper and
     * {@link LoginInitiationEndpoint}'s own documented surface, but the only place it is actually read
     * is the edge's reserved dispatch — so a rename there silently breaks the whole login flow with no
     * compile error anywhere: every internal identifier on the path is already {@code returnUrl}, and a
     * value the edge fails to extract simply degrades to the configured default return URL
     * ({@link LoginFlow#defaultReturnUrl()}, {@code /} in this fixture). That
     * degradation is invisible to a type checker and to every test that does not drive a real request
     * through the edge, which is why these two run over a live Vert.x server rather than calling
     * {@link BffRuntime#dispatch} directly.
     * <p>
     * The pair is deliberately a matched positive/negative control: the accepted spelling must reach
     * the login fold, and the retired {@code return_to} spelling must NOT. Asserting only the positive
     * case would still pass if the edge accepted both.
     */
    @Nested
    @DisplayName("login initiation reads the returnUrl wire parameter — and only that spelling")
    class LoginReturnUrlWireName {

        private static final String RETURN_TARGET = "/dashboard";
        private static final String ENCODED_RETURN_TARGET = "%2Fdashboard";

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;
        private HttpServer front;
        private HttpClient client;
        private String sessionCookie;

        @BeforeEach
        void setUp() throws Exception {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();

            // A live session makes login initiation take the already-authenticated short-circuit, whose
            // redirect Location IS the return URL the edge extracted — the cleanest observable for the
            // wire name, and one that never reaches the IdP engine.
            SessionStore store = newStore();
            String sessionId = SessionRecord.newSessionId();
            String cookieHandle = newCookieHandle();
            store.create(SessionRecord.builder().sessionId(sessionId).accessToken("a").idToken("i").sub("sub")
                    .expiresAt(Instant.now().plus(Duration.ofHours(1))).build(), cookieHandle, Instant.now());
            sessionCookie = SessionCookieCodec.DEFAULT_COOKIE_NAME + "=" + cookieHandle;

            front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc()).build())
                    .runtime(activeRuntime(serverBinding(store))).serve();
            client = vertx.createHttpClient();
        }

        @AfterEach
        void tearDown() throws Exception {
            Awaits.teardown(client.close(), "the HTTP client to close");
            Awaits.teardown(front.close(), "the edge front server to close");
            virtualThreadExecutor.close();
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        @Test
        @DisplayName("returnUrl reaches the login fold and becomes the short-circuit redirect target")
        void shouldReadReturnUrlParameter() throws Exception {
            // Arrange — see setUp: a live session and a same-origin relative return target

            // Act
            HttpClientResponse response = login("?returnUrl=" + ENCODED_RETURN_TARGET);

            // Assert
            assertEquals(302, response.statusCode(), "the live-session login short-circuit is a 302");
            assertEquals(RETURN_TARGET, response.getHeader("Location"),
                    "returnUrl is the login wire parameter, so its value must reach the login fold");
        }

        @Test
        @DisplayName("the retired return_to spelling is ignored and degrades to the default return URL")
        void shouldIgnoreRetiredReturnToSpelling() throws Exception {
            // Arrange — see setUp: identical request except for the parameter spelling

            // Act
            HttpClientResponse response = login("?return_to=" + ENCODED_RETURN_TARGET);

            // Assert — the regression pin. If the wire name ever reverts to return_to, this request
            // would be honoured and the Location would be RETURN_TARGET instead of the default.
            assertEquals(302, response.statusCode(), "the live-session login short-circuit is a 302");
            assertEquals(ROOT_RETURN_TARGET, response.getHeader("Location"),
                    "return_to is not the login wire parameter, so it must not reach the login fold");
        }

        private HttpClientResponse login(String query) throws Exception {
            // Connect to the local front server but present the OIDC host in the authority: the
            // reserved-path registry is keyed on (host, canonicalPath).
            RequestOptions options = new RequestOptions()
                    .setServer(SocketAddress.inetSocketAddress(front.actualPort(), LoopbackHost.ADDRESS))
                    .setHost(OIDC_HOST).setPort(front.actualPort())
                    .setMethod(io.vertx.core.http.HttpMethod.GET).setURI(LOGIN_PATH + query);
            return Awaits.connect(client.request(options)
                            .compose(request -> request.putHeader("Cookie", sessionCookie).send()),
                    "the login response for " + query);
        }
    }

    /**
     * Drives the step-up path through a live edge: the reserved registry resolves it to
     * {@link ReservedEndpoint#STEP_UP} ahead of route selection, and the edge hands the decoded
     * {@code returnUrl} to the step-up endpoint exactly as it does for login initiation. With a live
     * session the fixture's endpoint answers a direct redirect whose {@code Location} IS the extracted
     * return URL — the observable that proves the parameter arrived — and without one it answers
     * {@code 401}.
     */
    @Nested
    @DisplayName("step-up path reaches the STEP_UP dispatch with its returnUrl")
    class StepUpOverEdge {

        private static final String RETURN_TARGET = "/dashboard";
        private static final String ENCODED_RETURN_TARGET = "%2Fdashboard";

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;
        private HttpServer front;
        private HttpClient client;
        private String sessionCookie;

        @BeforeEach
        void setUp() throws Exception {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();

            SessionStore store = newStore();
            String sessionId = SessionRecord.newSessionId();
            String cookieHandle = newCookieHandle();
            store.create(SessionRecord.builder().sessionId(sessionId).accessToken("a").idToken("i").sub("sub")
                    .expiresAt(Instant.now().plus(Duration.ofHours(1))).build(), cookieHandle, Instant.now());
            sessionCookie = SessionCookieCodec.DEFAULT_COOKIE_NAME + "=" + cookieHandle;

            front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc()).build())
                    .runtime(activeRuntime(serverBinding(store))).serve();
            client = vertx.createHttpClient();
        }

        @AfterEach
        void tearDown() throws Exception {
            Awaits.teardown(client.close(), "the HTTP client to close");
            Awaits.teardown(front.close(), "the edge front server to close");
            virtualThreadExecutor.close();
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        @Test
        @DisplayName("returnUrl reaches the step-up endpoint and becomes the redirect target")
        void shouldHandReturnUrlToStepUp() throws Exception {
            HttpClientResponse response = stepUp("?returnUrl=" + ENCODED_RETURN_TARGET, sessionCookie);

            assertEquals(302, response.statusCode(), "a live session is answered with a redirect");
            assertEquals(RETURN_TARGET, response.getHeader("Location"),
                    "the decoded returnUrl must reach the STEP_UP dispatch");
        }

        @Test
        @DisplayName("a retired return_to spelling is ignored and degrades to the default return URL")
        void shouldIgnoreRetiredSpelling() throws Exception {
            HttpClientResponse response = stepUp("?return_to=" + ENCODED_RETURN_TARGET, sessionCookie);

            assertEquals(ROOT_RETURN_TARGET, response.getHeader("Location"),
                    "only returnUrl is the wire parameter, so the positive case above is about the name");
        }

        @Test
        @DisplayName("without a session the step-up path answers 401 and never redirects")
        void shouldAnswer401WithoutSession() throws Exception {
            HttpClientResponse response = stepUp("?returnUrl=" + ENCODED_RETURN_TARGET, null);

            assertEquals(401, response.statusCode());
            assertNull(response.getHeader("Location"), "no IdP redirect without a live session");
        }

        private HttpClientResponse stepUp(String query, @Nullable String cookie) throws Exception {
            RequestOptions options = new RequestOptions()
                    .setServer(SocketAddress.inetSocketAddress(front.actualPort(), LoopbackHost.ADDRESS))
                    .setHost(OIDC_HOST).setPort(front.actualPort())
                    .setMethod(io.vertx.core.http.HttpMethod.GET).setURI(STEP_UP_PATH + query);
            return Awaits.connect(client.request(options).compose(request -> {
                if (cookie != null) {
                    request.putHeader("Cookie", cookie);
                }
                return request.send();
            }), "the step-up response for " + query);
        }
    }

    /**
     * The edge hand-over of the Fetch Metadata headers to the logout leg's proof, driven over a live
     * Vert.x server against a live server-mode session. {@code CsrfDefenceTest} and
     * {@code LogoutEndpointTest} build {@link CsrfDefence.FetchMetadata} by hand and the
     * {@link ReservedDispatch} cases call {@link BffRuntime#dispatch} directly, so only a request through
     * the edge shows that {@code Sec-Fetch-Mode}, {@code Sec-Fetch-Dest}, {@code Sec-Purpose} and
     * {@code Sec-Fetch-Site} reach the proof under the names a browser sends.
     * <p>
     * Every refused request comes from the trusted {@code Origin}. Apart from the same-origin image, each
     * differs from a top-level document navigation in exactly one header, and every other header it
     * carries is either absent or a value the proof admits — so each of those refusals rests on that one
     * header reaching the proof: were the edge to drop it, the request would end the session. The
     * matched control is a top-level document navigation, which does end the session, from the trusted
     * {@code Origin} and, with {@code Origin} absent, on {@code Sec-Fetch-Site: same-origin} alone.
     */
    @Nested
    @DisplayName("logout over the edge: the Fetch Metadata headers reach the logout proof")
    class LogoutFetchMetadataOverEdge {

        /** The end-session endpoint the fixture's logout leg redirects a proven logout to. */
        private static final String END_SESSION_ENDPOINT = "https://idp.example.com/logout";
        private static final String SAME_ORIGIN = "same-origin";

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;
        private SessionStore store;
        private HttpServer front;
        private HttpClient client;
        private String cookieHandle;

        /** What the edge answered to the logout request, read off the wire in one step. */
        private record EdgeAnswer(int status, @Nullable String location, List<String> setCookies, String body) {
        }

        @BeforeEach
        void setUp() throws Exception {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
            store = newStore();
            cookieHandle = newCookieHandle();
            store.create(SessionRecord.builder().sessionId(SessionRecord.newSessionId()).accessToken("a")
                            .idToken("i").sub("sub").expiresAt(Instant.now().plus(Duration.ofHours(1))).build(),
                    cookieHandle, Instant.now());
            front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc()).build())
                    .runtime(activeRuntime(serverBinding(store))).serve();
            client = vertx.createHttpClient();
        }

        @AfterEach
        void tearDown() throws Exception {
            Awaits.teardown(client.close(), "the HTTP client to close");
            Awaits.teardown(front.close(), "the edge front server to close");
            virtualThreadExecutor.close();
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(nullValues = "-", value = {
                "a same-origin image,no-cors,image,-",
                "a subresource from a browser that sends Sec-Fetch-Mode without Sec-Fetch-Dest,no-cors,-,-",
                "a same-origin frame,navigate,iframe,-",
                "a prefetched top-level navigation,navigate,document,prefetch"})
        @DisplayName("a trusted same-origin request that is no top-level document navigation leaves the session and is answered the confirmation page")
        void shouldKeepTheSessionWithoutADocumentNavigation(String request, @Nullable String mode,
                @Nullable String dest, @Nullable String purpose) throws Exception {
            EdgeAnswer answer = logout(ORIGIN, mode, dest, purpose);

            assertAll(request + " is no logout",
                    () -> assertEquals(200, answer.status(), "the confirmation page is answered"),
                    () -> assertTrue(answer.body().contains("method=\"POST\""), "the body is the confirmation form"),
                    () -> assertEquals(List.of(), answer.setCookies(), "no cookie is set or cleared"),
                    () -> assertTrue(sessionLives(), "the session survives"));
        }

        /**
         * A browser that predates {@code Sec-Purpose} marks a prefetch with a legacy header instead:
         * {@code Purpose: prefetch} or {@code X-Moz: prefetch}. Each case is the top-level document navigation
         * from the trusted {@code Origin} that the control below answers by ending the session, plus that one
         * legacy header and no {@code Sec-Purpose}, so the refusal rests on the legacy marker reaching the proof.
         */
        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource({"Purpose,prefetch", "X-Moz,prefetch"})
        @DisplayName("a trusted top-level document navigation marked as a prefetch by a legacy header alone leaves the session and is answered the confirmation page")
        void shouldKeepTheSessionOnALegacyPrefetchMarker(String header, String value) throws Exception {
            EdgeAnswer answer = logout(ORIGIN, "navigate", "document", null, Map.of(header, List.of(value)));

            assertAll(header + ": " + value + " marks a speculative load, which is no logout",
                    () -> assertEquals(200, answer.status(), "the confirmation page is answered"),
                    () -> assertTrue(answer.body().contains("method=\"POST\""), "the body is the confirmation form"),
                    () -> assertEquals(List.of(), answer.setCookies(), "no cookie is set or cleared"),
                    () -> assertTrue(sessionLives(), "the session survives"));
        }

        /**
         * A legacy marker header sent twice marks a prefetch when any of its values is {@code prefetch}, not
         * only its first: each case is the top-level document navigation of the control below with the
         * legacy header carrying a non-prefetch value first and {@code prefetch} second, on two header lines,
         * and no {@code Sec-Purpose}. Were only the first value read, the request would end the session.
         */
        @ParameterizedTest(name = "{0}: {1}, {2}")
        @CsvSource({"Purpose,other,prefetch", "X-Moz,other,PREFETCH"})
        @DisplayName("a trusted top-level document navigation whose repeated legacy header carries prefetch after another value leaves the session")
        void shouldKeepTheSessionOnALaterRepeatedLegacyPrefetchValue(String header, String first, String second)
                throws Exception {
            EdgeAnswer answer = logout(ORIGIN, "navigate", "document", null, Map.of(header, List.of(first, second)));

            assertAll(header + ": " + first + " then " + second + " marks a speculative load, which is no logout",
                    () -> assertEquals(200, answer.status(), "the confirmation page is answered"),
                    () -> assertTrue(answer.body().contains("method=\"POST\""), "the body is the confirmation form"),
                    () -> assertEquals(List.of(), answer.setCookies(), "no cookie is set or cleared"),
                    () -> assertTrue(sessionLives(), "the session survives"));
        }

        @ParameterizedTest(name = "Origin {0}")
        @CsvSource(nullValues = "-", value = {ORIGIN, "-"})
        @DisplayName("control: a top-level document navigation from the trusted origin ends the session and redirects to the end-session endpoint")
        void shouldEndTheSessionOnATopLevelDocumentNavigation(@Nullable String origin) throws Exception {
            EdgeAnswer answer = logout(origin, "navigate", "document", null);

            assertAll("a proven logout",
                    () -> assertEquals(302, answer.status(), "a proven logout is a redirect"),
                    () -> assertTrue(String.valueOf(answer.location()).startsWith(END_SESSION_ENDPOINT + "?"),
                            "to the identity provider's end-session endpoint, not the confirmation page: "
                                    + answer.location()),
                    () -> assertFalse(sessionLives(), "the session is ended"));
        }

        /** Whether the fixture's session still resolves from its cookie handle. */
        private boolean sessionLives() {
            return store.resolve(cookieHandle, Instant.now()).isPresent();
        }

        /**
         * Sends {@code GET} on the logout path with the session cookie, {@code Sec-Fetch-Site: same-origin}
         * and each given header that is not {@code null}.
         */
        private EdgeAnswer logout(@Nullable String origin, @Nullable String mode, @Nullable String dest,
                @Nullable String purpose) throws Exception {
            return logout(origin, mode, dest, purpose, Map.of());
        }

        /**
         * As {@link #logout(String, String, String, String)}, with {@code further} headers added — each value
         * of a {@code further} header is sent on a header line of its own.
         */
        private EdgeAnswer logout(@Nullable String origin, @Nullable String mode, @Nullable String dest,
                @Nullable String purpose, Map<String, List<String>> further) throws Exception {
            Map<String, String> headers = new HashMap<>();
            headers.put("Cookie", SessionCookieCodec.DEFAULT_COOKIE_NAME + "=" + cookieHandle);
            headers.put("Sec-Fetch-Site", SAME_ORIGIN);
            putIfPresent(headers, "Origin", origin);
            putIfPresent(headers, "Sec-Fetch-Mode", mode);
            putIfPresent(headers, "Sec-Fetch-Dest", dest);
            putIfPresent(headers, "Sec-Purpose", purpose);
            RequestOptions options = new RequestOptions()
                    .setServer(SocketAddress.inetSocketAddress(front.actualPort(), LoopbackHost.ADDRESS))
                    .setHost(OIDC_HOST).setPort(front.actualPort())
                    .setMethod(io.vertx.core.http.HttpMethod.GET).setURI(LOGOUT_PATH);
            return Awaits.connect(client.request(options).compose(request -> {
                        headers.forEach(request::putHeader);
                        further.forEach((name, values) -> values.forEach(value -> request.headers().add(name, value)));
                        return request.send();
                    }).compose(response -> response.body().map(body -> new EdgeAnswer(response.statusCode(),
                            response.getHeader("Location"), response.headers().getAll("Set-Cookie"), body.toString()))),
                    "the edge response to GET " + LOGOUT_PATH);
        }

        private static void putIfPresent(Map<String, String> headers, String name, @Nullable String value) {
            if (value != null) {
                headers.put(name, value);
            }
        }
    }

    @Nested
    @DisplayName("BffRuntime.dispatch routes each reserved path to its handler (not NO_ROUTE_MATCHED)")
    class ReservedDispatch {

        private final SessionStore store = newStore();
        private final BffRuntime runtime = activeRuntime(serverBinding(store));
        private final Instant now = Instant.parse("2026-07-25T10:00:00Z");

        @Test
        @DisplayName("USER_INFO with no session cookie yields 401 from the user-info handler")
        void shouldDispatchUserInfo() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.USER_INFO,
                    request(null, null), now);
            assertEquals(401, response.status());
        }

        @Test
        @DisplayName("CALLBACK with a stateless query yields 400 from the callback handler")
        void shouldDispatchCallback() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.CALLBACK,
                    new BffRuntime.ReservedHttpRequest("", null, null, null, null, null, null, null, null, "GET",
                            QUOTA_KEY),
                    now);
            assertEquals(400, response.status());
        }

        @Test
        @DisplayName("LOGOUT with same-origin proof and without a live session redirects (302) to final_redirect")
        void shouldDispatchLogout() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.LOGOUT,
                    new BffRuntime.ReservedHttpRequest("", null, null,
                            new CsrfDefence.FetchMetadata("same-origin", "navigate", "document", null), null, null,
                            null, null, null, "GET", QUOTA_KEY), now);
            assertEquals(302, response.status());
        }

        @Test
        @DisplayName("LOGOUT without same-origin proof answers the 200 HTML confirmation page through the dispatch")
        void shouldDispatchLogoutConfirmation() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.LOGOUT,
                    new BffRuntime.ReservedHttpRequest("", null, null,
                            new CsrfDefence.FetchMetadata("cross-site", "navigate", "document", null), null, null,
                            null, null, null, "GET", QUOTA_KEY), now);

            assertAll("the confirmation page through the dispatch",
                    () -> assertEquals(200, response.status()),
                    () -> assertEquals("text/html; charset=utf-8", response.headers().get("Content-Type")),
                    () -> assertEquals("no-store", response.headers().get("Cache-Control")),
                    () -> assertEquals("DENY", response.headers().get("X-Frame-Options")),
                    () -> assertTrue(response.bodyOptional().orElseThrow().contains("method=\"POST\""),
                            "the body is the confirmation form"));
        }

        @Test
        @DisplayName("LOGOUT_RETURN without a logout-state cookie yields 400")
        void shouldDispatchLogoutReturn() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.LOGOUT_RETURN,
                    request(null, null), now);
            assertEquals(400, response.status());
        }

        @Test
        @DisplayName("BACKCHANNEL_LOGOUT with no form body yields 400 and is uncacheable")
        void shouldDispatchBackchannel() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.BACKCHANNEL_LOGOUT,
                    new BffRuntime.ReservedHttpRequest("", null, null, null, null, null, null, null, null, "POST",
                            QUOTA_KEY),
                    now);
            assertEquals(400, response.status());
            assertEquals("no-store", response.headers().get("Cache-Control"));
        }

        @Test
        @DisplayName("LOGIN with a live session short-circuits (302) to the validated return URL")
        void shouldDispatchLogin() {
            String sessionId = SessionRecord.newSessionId();
            String cookieHandle = newCookieHandle();
            store.create(SessionRecord.builder().sessionId(sessionId).accessToken("a").idToken("i").sub("sub")
                    .expiresAt(now.plus(Duration.ofHours(1))).build(), cookieHandle, now);
            String cookie = SessionCookieCodec.DEFAULT_COOKIE_NAME + "=" + cookieHandle;
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.LOGIN,
                    new BffRuntime.ReservedHttpRequest("", cookie, null, null, null, "/home", null, null, null,
                            "GET", QUOTA_KEY), now);
            BffRuntime.ReservedHttpResponse crossOrigin = runtime.dispatch(ReservedEndpoint.LOGIN,
                    new BffRuntime.ReservedHttpRequest("", cookie, null, null, null, "https://evil.example.com/home",
                            null, null, null, "GET", QUOTA_KEY), now);

            assertEquals(302, response.status());
            // "The validated return URL" is a value, not a presence: asserting only that SOME Location
            // is set would pass for a short-circuit to any target at all, including the attacker's.
            assertEquals(Optional.of("/home"), response.locationOptional(),
                    "the short-circuit goes to the requested same-origin return URL");
            // "/" is this fixture's configured default return URL (no oidc.login.default_return_url).
            assertEquals(Optional.of("/"), crossOrigin.locationOptional(),
                    "control: a cross-origin return URL is refused and replaced by the default, which is "
                            + "what makes the assertion above one about validation rather than about "
                            + "there being any Location header at all");
        }

        @Test
        @DisplayName("CLIENT_JWKS reaches the client JWKS handler — 404 from this fixture's withheld form, no header, no JSON body")
        void shouldDispatchClientJwks() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.CLIENT_JWKS,
                    request(null, null), now);

            assertAll("the withheld form through the dispatch",
                    () -> assertEquals(404, response.status()),
                    () -> assertEquals(Map.of(), response.headers(),
                            "the dispatch adds no header: the edge answers this outcome as an unrouted path"),
                    () -> assertEquals(Optional.empty(), response.bodyOptional(),
                            "an absent document stays absent rather than being serialized as the JSON literal null"));
        }

        @Test
        @DisplayName("STEP_UP without a session yields 401 problem+json and no redirect")
        void shouldDispatchStepUpWithoutSession() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.STEP_UP,
                    new BffRuntime.ReservedHttpRequest("", null, null, null, null, "/home", null, null, null, "GET",
                            QUOTA_KEY), now);

            assertAll(
                    () -> assertEquals(401, response.status()),
                    () -> assertEquals("application/problem+json", response.headers().get("Content-Type")),
                    () -> assertTrue(response.locationOptional().isEmpty(), "no IdP redirect without a session"),
                    () -> assertTrue(response.setCookieHeaders().isEmpty()));
        }

        @Test
        @DisplayName("STEP_UP with a scope parameter is the upstream trigger: no session answers the refused completion page")
        void shouldDispatchTheUpstreamTriggerToTheCompletionPage() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.STEP_UP,
                    new BffRuntime.ReservedHttpRequest("scope=orders%3Awrite", null, null,
                            new CsrfDefence.FetchMetadata("same-origin", "navigate", "iframe", null), null, null,
                            new StepUpEndpoint.UpstreamTrigger("orders:write", null, null), null, null, "GET",
                            QUOTA_KEY), now);

            assertAll("the completion page through the dispatch",
                    () -> assertEquals(200, response.status()),
                    () -> assertEquals("text/html; charset=utf-8", response.headers().get("Content-Type")),
                    () -> assertEquals("SAMEORIGIN", response.headers().get("X-Frame-Options"),
                            "a same-origin hidden iframe may host the page"),
                    () -> assertTrue(response.headers().get("Content-Security-Policy").contains("frame-ancestors 'self'")),
                    () -> assertTrue(response.locationOptional().isEmpty(), "no IdP redirect without a session"),
                    () -> assertTrue(response.setCookieHeaders().isEmpty()),
                    () -> assertTrue(response.bodyOptional().orElseThrow().contains("\"outcome\": \"refused\""),
                            "the body is the completion page reporting the refusal"));
        }

        @Test
        @DisplayName("STEP_UP with a live session redirects (302) to the validated return URL")
        void shouldDispatchStepUpWithSession() {
            String sessionId = SessionRecord.newSessionId();
            String cookieHandle = newCookieHandle();
            store.create(SessionRecord.builder().sessionId(sessionId).accessToken("a").idToken("i").sub("sub")
                    .expiresAt(now.plus(Duration.ofHours(1))).build(), cookieHandle, now);
            String cookie = SessionCookieCodec.DEFAULT_COOKIE_NAME + "=" + cookieHandle;

            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.STEP_UP,
                    new BffRuntime.ReservedHttpRequest("", cookie, null, null, null, "/home", null, null, null,
                            "GET", QUOTA_KEY), now);
            BffRuntime.ReservedHttpResponse crossOrigin = runtime.dispatch(ReservedEndpoint.STEP_UP,
                    new BffRuntime.ReservedHttpRequest("", cookie, null, null, null, "https://evil.example.com/home",
                            null, null, null, "GET", QUOTA_KEY), now);

            assertEquals(302, response.status());
            assertEquals(Optional.of("/home"), response.locationOptional(),
                    "a target whose route needs nothing outside the granted set is answered straight back");
            assertEquals(Optional.of(ROOT_RETURN_TARGET), crossOrigin.locationOptional(),
                    "control: a cross-origin return URL is replaced by the default, never followed");
        }

        private BffRuntime.ReservedHttpRequest request(String cookie, String claims) {
            return new BffRuntime.ReservedHttpRequest("", cookie, null, null, claims, null, null, null, null, "GET",
                    QUOTA_KEY);
        }
    }

    /**
     * The callback leg one layer out from {@link CallbackEndpoint}: through
     * {@link BffRuntime#dispatch}, whose {@code callbackParameters} selects WHICH raw string the
     * endpoint parses.
     * <p>
     * That selection is the reason this coverage exists separately from
     * {@code CallbackEndpointTest}. The endpoint is source-neutral — it parses whatever string it is
     * handed — so an endpoint-level duplicate-parameter test proves the parse rejects duplicates, but
     * NOT that the runtime hands it the genuinely raw, uncollapsed query. Under
     * {@code response_mode=query} the {@code code}/{@code state} arrive in the query string, so the
     * rawQuery selection path is now the live one and its BFF-13 duplicate-parameter defence (the
     * Keycloak CVE-2026-9689 class) is asserted HERE, at the seam that could silently collapse it.
     */
    @Nested
    @DisplayName("Query-mode callback dispatch (GET /auth/callback, raw-query code/state)")
    class QueryCallbackDispatch {

        private static final String RETURN_URL = "/dashboard";
        private static final String RAW_ACCESS_TOKEN = "raw-access-token";
        private static final String RAW_ID_TOKEN = "raw-id-token";
        private static final String SUBJECT = "user-sub-1";
        private final Instant now = Instant.parse("2026-07-25T10:00:00Z");

        private InMemoryPendingAuthorizationStore pendingStore;
        private BindingCookieCodec bindingCodec;
        private SessionBinding sessionBinding;
        private BffRuntime runtime;
        private String state;
        private String bindingCookieHeader;

        @BeforeEach
        void setUp() {
            pendingStore = new InMemoryPendingAuthorizationStore(16, _ -> {
            });
            bindingCodec = new BindingCookieCodec(PendingAuthorizationRecord.FIXED_TTL);
            sessionBinding = serverBinding(newStore());

            FlowContext flow = FlowContext.create(ORIGIN + CALLBACK_PATH);
            state = flow.state();
            PendingAuthorizationRecord pending = PendingAuthorizationRecord.create(flow, RETURN_URL, List.of("openid"),
                    QUOTA_KEY, now);
            pendingStore.store(pending, now);
            bindingCookieHeader = bindingCodec.toSetCookieHeader(pending.id(), null).split(";", 2)[0];

            runtime = callbackRuntime();
        }

        /** A {@code response_mode=query} callback: GET, {@code code}/{@code state} in the raw query, no body. */
        private BffRuntime.ReservedHttpRequest queryCallback(String rawQuery) {
            return new BffRuntime.ReservedHttpRequest(rawQuery, bindingCookieHeader, null, null, null, null, null,
                    null, null, "GET", QUOTA_KEY);
        }

        @Test
        @DisplayName("GET query with code+state resolves the pending record and creates the session (302 + session cookie)")
        void shouldCompleteQueryModeLogin() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.CALLBACK,
                    queryCallback("code=auth-code&state=" + state), now);

            assertEquals(302, response.status(), "the query-mode code exchange completes the login");
            assertEquals(Optional.of(RETURN_URL), response.locationOptional());
            assertTrue(response.setCookieHeaders().stream()
                            .anyMatch(cookie -> cookie.startsWith(SessionCookieCodec.DEFAULT_COOKIE_NAME + "=")),
                    "the session cookie is set from the query-mode callback");
        }

        @Test
        @DisplayName("The 302 that sets the session cookie carries Cache-Control: no-store and no other header")
        void shouldMarkCompletedLoginUncacheable() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.CALLBACK,
                    queryCallback("code=auth-code&state=" + state), now);

            assertAll("the answer that hands the browser its session cookie",
                    () -> assertEquals(302, response.status(), "precondition: the login completed"),
                    () -> assertTrue(response.setCookieHeaders().stream()
                                    .anyMatch(cookie -> cookie.startsWith(SessionCookieCodec.DEFAULT_COOKIE_NAME + "=")),
                            "precondition: it sets the session cookie"),
                    () -> assertEquals(Map.of("Cache-Control", "no-store"), response.headers(),
                            "a response carrying a session cookie must not be stored"));
        }

        @Test
        @DisplayName("A duplicate code in the RAW QUERY is rejected 400 (BFF-13 defence survives the mode switch)")
        void shouldRejectDuplicateCodeInRawQuery() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.CALLBACK,
                    queryCallback("code=first&code=second&state=" + state), now);

            assertEquals(400, response.status(),
                    "a duplicated code reaches parse() uncollapsed and is rejected — a first-value-wins "
                            + "projection anywhere between the edge and the endpoint would have let it through");
            assertTrue(pendingStore.consume(bindingCodec.readBindings(bindingCookieHeader).getFirst().recordId(), state,
                    now).isPresent(), "the record is untouched — parse fails before binding resolution");
        }

        @Test
        @DisplayName("A duplicate state in the RAW QUERY is rejected 400 (BFF-13 defence survives the mode switch)")
        void shouldRejectDuplicateStateInRawQuery() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.CALLBACK,
                    queryCallback("code=auth-code&state=" + state + "&state=attacker-supplied"), now);

            assertEquals(400, response.status(),
                    "a duplicated state is rejected too — state is the parameter the binding check compares, "
                            + "so a collapsed map choosing either occurrence would be exploitable");
            assertTrue(pendingStore.consume(bindingCodec.readBindings(bindingCookieHeader).getFirst().recordId(), state,
                    now).isPresent(), "the record is untouched — parse fails before binding resolution");
        }

        /**
         * The fail-closed counterpart: the edge no longer buffers a body for the callback, so a stray
         * POST to that path arrives with no body at all. It must be an honest {@code 400}, never a
         * {@code 500} from a null body reaching the parse.
         */
        @Test
        @DisplayName("A stray POST to the callback arrives bodyless and is rejected 400, never 500")
        void shouldRejectStrayPostBodyless() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.CALLBACK,
                    new BffRuntime.ReservedHttpRequest("", bindingCookieHeader, null, null, null, null, null, null,
                            null, "POST", QUOTA_KEY), now);

            assertEquals(400, response.status(),
                    "an absent form body normalizes to the empty string and fails for a missing state");
        }

        /**
         * The RFC 9470 result check through the edge: a step-up callback dispatched by the assembled runtime
         * is verified against the {@code acr_values} / {@code max_age} on its pending record before it is
         * merged. Removing the callback's call of the engine's check turns both refusals green-for-merge and
         * therefore red here; the satisfying grant is their matched control.
         */
        @Nested
        @EnableTestLogger
        @DisplayName("RFC 9470 step-up result verified at the callback")
        class StepUpResultAtTheCallback {

            private static final String DEMANDED_ACR = "urn:acr:gold";
            private static final String LIVE_ACR = "urn:acr:silver";

            private SessionRecord live;
            private String sessionCookie;
            private String stepUpState;
            private String stepUpBindingCookie;

            @BeforeEach
            void pendStepUp() {
                SessionBinding.BoundSession bound = sessionBinding.bind(SessionRecord.builder()
                        .sessionId(SessionRecord.newSessionId()).accessToken("live-access").idToken("live-id")
                        .sub(SUBJECT).acr(LIVE_ACR).authTime(now.minusSeconds(7200))
                        .expiresAt(now.plus(Duration.ofHours(1)))
                        .activeScopes(Set.of("openid")).grantedScopes(Set.of("openid")).build(), now);
                live = bound.session();
                sessionCookie = bound.setCookieHeaders().getFirst().split(";", 2)[0];
                FlowContext flow = FlowContext.create(ORIGIN + CALLBACK_PATH);
                stepUpState = flow.state();
                PendingAuthorizationRecord stepUp = PendingAuthorizationRecord.createWidening(flow, RETURN_URL,
                        List.of("openid"), new PendingAuthorizationRecord.Widening(SUBJECT,
                                PendingAuthorizationRecord.Widening.Attempt.INTERACTIVE,
                                PendingAuthorizationRecord.Widening.Landing.OPENER,
                                PendingAuthorizationRecord.Widening.Purpose.AUTHENTICATION,
                                new StepUpChallenge(DEMANDED_ACR, 60)),
                        QUOTA_KEY, now);
                pendingStore.store(stepUp, now);
                stepUpBindingCookie = bindingCodec.toSetCookieHeader(stepUp.id(), null).split(";", 2)[0];
            }

            private BffRuntime.ReservedHttpResponse stepUpCallback(String acr, Instant authTime) {
                BffRuntime stepUpRuntime = callbackRuntime(grantWithIdClaims(Map.of("acr", acr,
                        "auth_time", Long.toString(authTime.getEpochSecond()))));
                return stepUpRuntime.dispatch(ReservedEndpoint.CALLBACK, new BffRuntime.ReservedHttpRequest(
                        "code=step-up-code&state=" + stepUpState, stepUpBindingCookie + "; " + sessionCookie, null,
                        null, null, null, null, null, null, "GET", QUOTA_KEY), now);
            }

            private void assertRefusedAndUnchanged(BffRuntime.ReservedHttpResponse response) {
                assertAll("the step-up result is refused and nothing is merged",
                        () -> assertEquals(200, response.status(), "the opener learns of the refusal from the page"),
                        () -> assertTrue(response.body().contains("\"outcome\": \"refused\""), response.body()),
                        () -> assertTrue(response.setCookieHeaders().stream().noneMatch(
                                        cookie -> cookie.startsWith(SessionCookieCodec.DEFAULT_COOKIE_NAME + "=")),
                                "no session cookie is re-issued"),
                        () -> assertEquals(Optional.of(live), sessionBinding.resolve(sessionCookie, now),
                                "the live session is unchanged and still resolves from the cookie it had"));
                LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, "ApiSheriff-131");
                LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, "(step-up-not-satisfied)");
            }

            @Test
            @DisplayName("A step-up whose new ID token carries a non-demanded acr is refused, the session unchanged")
            void shouldRefuseANonSatisfyingAcr() {
                assertRefusedAndUnchanged(stepUpCallback(LIVE_ACR, now));
            }

            @Test
            @DisplayName("A step-up whose new ID token carries an auth_time older than max_age is refused")
            void shouldRefuseAStaleAuthTime() {
                assertRefusedAndUnchanged(stepUpCallback(DEMANDED_ACR, now.minusSeconds(600)));
            }

            @Test
            @DisplayName("A step-up whose new ID token satisfies the demand is merged into the live session")
            void shouldMergeASatisfyingResult() {
                Instant freshAuthTime = now.minusSeconds(5);

                BffRuntime.ReservedHttpResponse response = stepUpCallback(DEMANDED_ACR, freshAuthTime);

                assertEquals(200, response.status());
                assertTrue(response.body().contains("\"outcome\": \"completed\""), response.body());
                String reissued = response.setCookieHeaders().stream()
                        .filter(cookie -> cookie.startsWith(SessionCookieCodec.DEFAULT_COOKIE_NAME + "="))
                        .findFirst().orElseThrow().split(";", 2)[0];
                SessionRecord merged = sessionBinding.resolve(reissued, now).orElseThrow();
                assertAll("merged into the live session",
                        () -> assertEquals(live.sessionId(), merged.sessionId(), "the same session"),
                        () -> assertEquals(DEMANDED_ACR, merged.acr(), "the stronger acr is taken"),
                        () -> assertEquals(freshAuthTime, merged.authTime(), "the fresh auth_time is taken"));
                LogAsserts.assertNoLogMessagePresent(TestLogLevel.WARN, "ApiSheriff-131");
            }
        }

        /**
         * The exchange this fixture's callback is bound to: a grant for {@link #SUBJECT} whose ID token
         * carries {@code idClaims} beside the subject. It grants no refresh token — this fixture asserts
         * edge dispatch, never the refresh path — the shape an authorization server that issues none
         * produces, and the one that keeps this runtime's session inert.
         */
        private CallbackEndpoint.CodeExchange grantWithIdClaims(Map<String, String> idClaims) {
            return (context, params) -> {
                Map<String, ClaimValue> accessClaims = new HashMap<>();
                accessClaims.put(ClaimName.SUBJECT.getName(), ClaimValue.forPlainString(SUBJECT));
                AccessTokenContent access = new AccessTokenContent(accessClaims, RAW_ACCESS_TOKEN);
                Map<String, ClaimValue> claims = new HashMap<>();
                claims.put(ClaimName.SUBJECT.getName(), ClaimValue.forPlainString(SUBJECT));
                idClaims.forEach((name, value) -> claims.put(name, ClaimValue.forPlainString(value)));
                IdTokenContent id = new IdTokenContent(claims, RAW_ID_TOKEN);
                return new AuthorizationCodeFlow.AuthenticationResult(access, id, null);
            };
        }

        private BffRuntime callbackRuntime() {
            return callbackRuntime(grantWithIdClaims(Map.of()));
        }

        /**
         * The engine-free runtime over this fixture's stores, whose callback exchanges through
         * {@code exchange} and judges a step-up result with the engine's check at this fixture's instant.
         */
        private BffRuntime callbackRuntime(CallbackEndpoint.CodeExchange exchange) {
            SessionWidening widening = engineFreeSessionWidening(pendingStore, bindingCodec);
            CallbackEndpoint callback = new CallbackEndpoint(exchange, PASSING_ISSUER_CHECK, pendingStore, bindingCodec, sessionBinding,
                    Duration.ofHours(1), widening, new StepUpCompletionPage(ORIGIN),
                    new StepUpResultVerifier(Clock.fixed(now, ZoneOffset.UTC), Duration.ZERO));

            SessionAuthenticationStage sessionStage = engineFreeSessionStage(sessionBinding);
            StepUpCoordinator stepUp = new StepUpCoordinator(
                    (session, challenge, instant) -> Optional.empty(),
                    challenge -> {
                        throw new AssertionError("engine step-up must not be reached");
                    },
                    pendingStore, bindingCodec, ROOT_RETURN_TARGET, List.of(), Clock.systemUTC());
            LoginFlow loginFlow = new LoginFlow(scopes -> {
                throw new AssertionError("engine authorize must not be reached");
            }, pendingStore, bindingCodec, ORIGIN, PathParameterPolicy.REFUSE, ROOT_RETURN_TARGET, Clock.systemUTC());
            BackchannelLogoutEndpoint backchannel = new BackchannelLogoutEndpoint(new BackchannelLogoutReceiver(
                            rawToken -> {
                                throw new AssertionError("engine verify must not be reached");
                            },
                            new LogoutTokenValidator(ORIGIN, "client", Duration.ofMinutes(2)), sessionBinding,
                            new LogoutTokenReplayGuard(16)),
                    sessionBinding);
            UserInfoEndpoint userInfo = new UserInfoEndpoint(sessionBinding,
                    new ClaimAllowlistFilter(List.of("sub"), List.of("sub")),
                    session -> Map.of("sub", session.sub()));
            LoginInitiationEndpoint login = new LoginInitiationEndpoint(loginFlow, sessionBinding, ORIGIN, PathParameterPolicy.REFUSE,
                    engineFreeReturnTargetScopes());

            return new BffRuntime(sessionStage, new CsrfDefence(Set.of(ORIGIN)), stepUp, callback,
                    () -> logoutEndpoint(sessionBinding), backchannel, userInfo, login,
                    engineFreeStepUpEndpoint(widening, sessionBinding, stepUp), ClientJwksEndpoint.withheld(),
                    gatewayJson(), new SessionRelayRegistry(16, Clock.systemUTC()), sessionId -> true,
                    untrustingQuotaKeys(), new UpstreamStepUp(sessionBinding, UNCHANGED_SCOPE_REFRESH,
                            NEVER_SATISFIED, STEP_UP_PATH, Clock.systemUTC()));
        }
    }

    /**
     * The client JWKS endpoint at the edge, driven over a live Vert.x server against a stub upstream.
     * <p>
     * Three properties are only observable here, one layer out from {@link ClientJwksEndpoint} and
     * {@link ReservedPathRegistry}: the path is answered on a host that is <em>not</em> the OIDC host,
     * it is answered to a request carrying no credential at all, and it is answered <em>ahead of</em> the
     * route table — the proxy route below claims the whole {@code /bff} prefix on every host, so a
     * request the carve-out missed would reach the stub upstream and be counted there.
     * <p>
     * Each form is a matched pair with the control request beside it: the same edge forwards an
     * ordinary {@code /bff} path to the upstream, so an upstream count of zero for the JWKS path is
     * attributable to the carve-out rather than to a route that forwards nothing.
     */
    @Nested
    @DisplayName("client JWKS endpoint: answered on every host, ahead of the route table, without a credential")
    class ClientJwksAtTheEdge {

        /** The path the endpoint is reserved at when {@code jwks_path} is omitted — {@link #fullOidc()} omits it. */
        private static final String DEFAULT_JWKS_PATH = "/bff/jwks";
        private static final String ROUTED_CONTROL_PATH = "/bff/not-reserved";
        /** A path outside the {@code /bff} route that nothing reserves: the gateway does not know it. */
        private static final String UNKNOWN_PATH = "/not-a-route";
        /** A host the identity provider might dial that is not the host of {@code oidc.redirect_uri}. */
        private static final String FOREIGN_HOST = "gateway.internal";

        /** Counts the requests that actually reached the stub upstream. */
        private final AtomicInteger upstreamHits = new AtomicInteger();

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;
        private HttpServer upstream;
        private HttpServer publishingFront;
        private HttpServer withheldFront;
        private HttpClient client;
        private ClientSigningKey signingKey;

        /** What the edge answered: the status, the response headers and the body as text. */
        private record EdgeAnswer(int status, MultiMap headers, String body) {
        }

        @BeforeEach
        void setUp() throws Exception {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
            upstream = Awaits.connect(vertx.createHttpServer().requestHandler(request ->
                    request.body().onComplete(_ -> {
                        upstreamHits.incrementAndGet();
                        request.response().end("upstream");
                    })).listen(0, LoopbackHost.ADDRESS), "the stub upstream server to start listening");
            signingKey = ClientSigningKey.resolve(null, ClientSigningKey.Purpose.CLIENT_AUTHENTICATION);
            publishingFront = startEdge(new ClientJwksEndpoint(signingKey.publicJwk()));
            withheldFront = startEdge(ClientJwksEndpoint.withheld());
            client = vertx.createHttpClient();
        }

        @AfterEach
        void tearDown() throws Exception {
            Awaits.teardown(client.close(), "the HTTP client to close");
            Awaits.teardown(publishingFront.close(), "the publishing edge front server to close");
            Awaits.teardown(withheldFront.close(), "the withheld edge front server to close");
            Awaits.teardown(upstream.close(), "the stub upstream server to close");
            virtualThreadExecutor.close();
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        @Test
        @DisplayName("GET on a foreign host without a credential is answered 200 with the key set, and never proxied")
        void shouldPublishOnAForeignHostWithoutACredential() throws Exception {
            EdgeAnswer answer = get(publishingFront, FOREIGN_HOST, DEFAULT_JWKS_PATH);

            assertAll("the published client key set",
                    () -> assertEquals(200, answer.status()),
                    () -> assertEquals("no-store", answer.headers().get("Cache-Control")),
                    () -> assertEquals("application/json", answer.headers().get("Content-Type")),
                    () -> assertEquals(Map.of("keys", List.of(signingKey.publicJwk())),
                            new JsonObject(answer.body()).getMap(),
                            "the body is the key set holding exactly the one public key the runtime was built with"),
                    () -> assertEquals(0, upstreamHits.get(),
                            "the /bff proxy route never sees the reserved path"));
        }

        @Test
        @DisplayName("GET on the OIDC host is answered the same key set")
        void shouldPublishOnTheOidcHost() throws Exception {
            EdgeAnswer onOidcHost = get(publishingFront, OIDC_HOST, DEFAULT_JWKS_PATH);
            EdgeAnswer onForeignHost = get(publishingFront, FOREIGN_HOST, DEFAULT_JWKS_PATH);

            assertAll("one key set whatever host it is fetched on",
                    () -> assertEquals(200, onOidcHost.status()),
                    () -> assertEquals(onForeignHost.body(), onOidcHost.body()),
                    () -> assertEquals(0, upstreamHits.get(), "neither request is proxied"));
        }

        @Test
        @DisplayName("control: an ordinary path under the same prefix on the foreign host IS proxied")
        void shouldProxyAnOrdinaryPathUnderTheSamePrefix() throws Exception {
            EdgeAnswer answer = get(publishingFront, FOREIGN_HOST, ROUTED_CONTROL_PATH);

            assertAll("the /bff proxy route serves the foreign host",
                    () -> assertEquals(200, answer.status()),
                    () -> assertEquals("upstream", answer.body()),
                    () -> assertEquals(1, upstreamHits.get(),
                            "so the zero upstream count for the JWKS path is the carve-out's doing"));
        }

        @Test
        @DisplayName("a method other than GET is answered 405 with Allow: GET by the endpoint, and never proxied")
        void shouldRefuseAnotherMethodAtTheEndpoint() throws Exception {
            EdgeAnswer answer = send(publishingFront, io.vertx.core.http.HttpMethod.POST, FOREIGN_HOST,
                    DEFAULT_JWKS_PATH);

            assertAll("POST on the JWKS path — a method the /bff proxy route itself allows",
                    () -> assertEquals(405, answer.status()),
                    () -> assertEquals("GET", answer.headers().get("Allow")),
                    () -> assertEquals("", answer.body()),
                    () -> assertEquals(0, upstreamHits.get(), "the reserved path is not handed to the route"));
        }

        /**
         * The withheld form must not be told apart from a path the gateway does not know: an anonymous
         * caller who could tell would read the client-authentication mode off the JWKS path. So the
         * answer is compared with the answer the same edge gives, to the same method on the same host,
         * for {@link #UNKNOWN_PATH} — a real unrouted request, not a restated literal. The comparison
         * covers every header line in both directions, so a header the unknown path does not carry
         * ({@code Cache-Control}, {@code Allow}) fails it as surely as a differing media type.
         * <p>
         * The three leading assertions are the control: they pin the reference to the route table's own
         * {@code 404} problem document, so two answers that agreed on some other shape would not pass.
         * The upstream count is what keeps the equality from being bought by releasing the path — the
         * {@code /bff} proxy route covers the JWKS path and allows both methods, and still sees
         * nothing.
         */
        @ParameterizedTest(name = "{1} on host {0}")
        @CsvSource({OIDC_HOST + ",GET", OIDC_HOST + ",POST", FOREIGN_HOST + ",GET", FOREIGN_HOST + ",POST"})
        @DisplayName("the withheld form is answered exactly as a path the gateway does not know, and the path still does not proxy")
        void shouldAnswerTheWithheldFormAsAnUnknownPath(String host, String methodName) throws Exception {
            io.vertx.core.http.HttpMethod method = io.vertx.core.http.HttpMethod.valueOf(methodName);

            EdgeAnswer unknown = send(withheldFront, method, host, UNKNOWN_PATH);
            EdgeAnswer withheld = send(withheldFront, method, host, DEFAULT_JWKS_PATH);

            Map<String, Object> unknownProblem = new JsonObject(unknown.body()).getMap();
            assertAll("the JWKS path in its withheld form",
                    () -> assertEquals(404, unknown.status(), "control: the reference is the unrouted 404"),
                    () -> assertEquals("application/problem+json", unknown.headers().get("Content-Type"),
                            "control: in the route table's problem media type"),
                    () -> assertEquals(Set.of("type", "title", "status"), unknownProblem.keySet(),
                            "control: carrying the route table's problem document"),
                    () -> assertEquals(unknown.status(), withheld.status(), "the same status"),
                    () -> assertEquals(headerLines(unknown), headerLines(withheld),
                            "the same header lines, media type included, and none the unknown path does not carry"),
                    () -> assertEquals(unknownProblem, new JsonObject(withheld.body()).getMap(),
                            "the same problem document, member for member"),
                    () -> assertEquals(unknown.body(), withheld.body(), "and the same bytes"),
                    () -> assertEquals(0, upstreamHits.get(),
                            "the path stays reserved: the route that covers it is never reached"));
        }

        @Test
        @DisplayName("control: the withheld edge proxies an ordinary path under the same prefix")
        void shouldProxyAnOrdinaryPathOnTheWithheldEdge() throws Exception {
            EdgeAnswer answer = get(withheldFront, FOREIGN_HOST, ROUTED_CONTROL_PATH);

            assertAll("the /bff proxy route is live on the withheld edge too",
                    () -> assertEquals(200, answer.status()),
                    () -> assertEquals(1, upstreamHits.get(),
                            "so the 404 above cannot be a route that reaches no upstream"));
        }

        private HttpServer startEdge(ClientJwksEndpoint jwksEndpoint) throws Exception {
            return EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor).routes(bffPrefixRoute(upstream.actualPort()))
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc()).build())
                    .runtime(activeRuntime(serverBinding(newStore()), jwksEndpoint)).serve();
        }

        private EdgeAnswer get(HttpServer front, String host, String uri) throws Exception {
            return send(front, io.vertx.core.http.HttpMethod.GET, host, uri);
        }

        /** Sends a request carrying no {@code Authorization} and no {@code Cookie} — no credential of any kind. */
        private EdgeAnswer send(HttpServer front, io.vertx.core.http.HttpMethod method, String host, String uri)
                throws Exception {
            RequestOptions options = new RequestOptions()
                    .setServer(SocketAddress.inetSocketAddress(front.actualPort(), LoopbackHost.ADDRESS))
                    .setHost(host).setPort(front.actualPort())
                    .setMethod(method).setURI(uri);
            return Awaits.connect(client.request(options).compose(request -> request.send()
                            .compose(response -> response.body().map(body ->
                                    new EdgeAnswer(response.statusCode(), response.headers(), body.toString())))),
                    "the edge response to " + method + " " + uri + " on host " + host);
        }

        /**
         * Every response header line as lower-cased name to values, so two answers compare as whole
         * sets: a header present on one side only is a difference, whichever side it is on.
         */
        private static Map<String, List<String>> headerLines(EdgeAnswer answer) {
            Map<String, List<String>> lines = new TreeMap<>();
            for (String name : answer.headers().names()) {
                lines.put(name.toLowerCase(Locale.ROOT), answer.headers().getAll(name));
            }
            return lines;
        }

        /** A credential-free proxy route claiming the whole {@code /bff} prefix on every host. */
        private static Route bffPrefixRoute(int upstreamPort) {
            return ConfigFixtures.route("bff-proxy", "/bff")
                    .effectiveAllowedMethods(Set.of(HttpMethod.GET, HttpMethod.POST))
                    .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamPort, ""))
                    .build();
        }
    }

    /**
     * What a request reaches when the client JWKS path is one the boot refuses as non-canonical.
     * <p>
     * The configuration validator refuses such a path, so no booted gateway carries one. The edge is
     * handed the {@code oidc} block directly here, which stages the state the refusal prevents: a
     * publishing key-set endpoint reserved at the non-canonical path, next to a proxy route that claims
     * the {@code /keys} prefix. Each request is answered in one of three ways, told apart by the answer
     * itself — the key set, the stub upstream, or the {@code 400} of the pre-route floor.
     * <p>
     * Two findings are pinned, each under the {@code strict} and the {@code lenient} baseline:
     * <ul>
     *   <li><strong>A path carrying a percent-encoded character is reached by no spelling.</strong> The
     *       request spelled as configured decodes to the canonical spelling, which is not reserved and
     *       is proxied; a spelling that would decode to the configured string is refused as double
     *       encoding.</li>
     *   <li><strong>A path carrying a matrix parameter follows the gateway-wide profile, and its
     *       spellings get one answer.</strong> Under {@code strict} the pre-route path check refuses
     *       the {@code ;} written literally and as {@code %3B} / {@code %3b}, so no spelling reaches
     *       the key set. Under {@code lenient} that check admits all three, the canonical path carries
     *       a live {@code ;} and the registry matches it, so every spelling reaches the key set. The
     *       boot refuses such a path under both profiles: it is matched by exact equality, and a hop
     *       that strips path parameters would ask for another path (ADR-0089).</li>
     * </ul>
     * The paths and the request spellings are literals on purpose: each is the one spelling the claim
     * is about.
     */
    @Nested
    @DisplayName("a client JWKS path the boot refuses as non-canonical: which request spellings reach the key set")
    class NonCanonicalClientJwksPath {

        private static final String CANONICAL_PATH = "/keys/client";
        private static final String PERCENT_ENCODED_PATH = "/keys/%63lient";
        private static final String MATRIX_PARAMETER_PATH = "/keys/client;v=1";
        /** The host an identity provider dials: the client JWKS path is matched on every host. */
        private static final String FOREIGN_HOST = "gateway.internal";
        private static final String UPSTREAM_BODY = "upstream";

        /** How the edge answered one request. */
        enum Answered {

            /** The key-set endpoint answered with the published key set. */
            KEY_SET,

            /** The request was routed to the {@code /keys} proxy route and reached the stub upstream. */
            PROXIED,

            /** The pre-route floor refused the request with {@code 400}. */
            REFUSED
        }

        private final List<HttpServer> fronts = new ArrayList<>();

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;
        private HttpServer upstream;
        private HttpClient client;
        private ClientSigningKey signingKey;

        @BeforeEach
        void setUp() throws Exception {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
            upstream = Awaits.connect(vertx.createHttpServer().requestHandler(request ->
                    request.body().onComplete(_ -> request.response().end(UPSTREAM_BODY)))
                    .listen(0, LoopbackHost.ADDRESS), "the stub upstream server to start listening");
            signingKey = ClientSigningKey.resolve(null, ClientSigningKey.Purpose.CLIENT_AUTHENTICATION);
            client = vertx.createHttpClient();
        }

        @AfterEach
        void tearDown() throws Exception {
            Awaits.teardown(client.close(), "the HTTP client to close");
            for (HttpServer front : fronts) {
                Awaits.teardown(front.close(), "the edge front server to close");
            }
            Awaits.teardown(upstream.close(), "the stub upstream server to close");
            virtualThreadExecutor.close();
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        @ParameterizedTest(name = "profile {0}")
        @ValueSource(strings = {"strict", "lenient"})
        @DisplayName("control: a canonical path is answered with the key set, and a sibling path is proxied")
        void shouldAnswerACanonicalPathWithTheKeySet(String profile) throws Exception {
            HttpServer front = startEdge(profile, CANONICAL_PATH);

            assertAll("the fixture tells the three answers apart",
                    () -> assertEquals(Answered.KEY_SET, answered(front, CANONICAL_PATH),
                            "the reserved path is answered by the key-set endpoint"),
                    () -> assertEquals(Answered.PROXIED, answered(front, "/keys/other"),
                            "an unreserved path under the same prefix reaches the upstream"));
        }

        @ParameterizedTest(name = "profile {0}: GET {1} is {2}")
        @CsvSource({
                "strict,/keys/%63lient,PROXIED",
                "strict,/keys/%2563lient,REFUSED",
                "strict,/keys/%25%36%33lient,REFUSED",
                "lenient,/keys/%63lient,PROXIED",
                "lenient,/keys/%2563lient,REFUSED",
                "lenient,/keys/%25%36%33lient,REFUSED"})
        @DisplayName("a path with a percent-encoded character: neither the configured spelling nor a double-encoded one reaches the key set")
        void shouldReachAPercentEncodedPathWithNoSpelling(String profile, String requestUri, Answered expected)
                throws Exception {
            HttpServer front = startEdge(profile, PERCENT_ENCODED_PATH);

            assertEquals(expected, answered(front, requestUri),
                    "the request path is decoded once and a second encoding layer is refused, so no "
                            + "canonical request path carries the '%' the configured path does");
        }

        @ParameterizedTest(name = "profile {0}: GET {1} is {2}")
        @CsvSource({
                "strict,/keys/client;v=1,REFUSED",
                "strict,/keys/client%3Bv=1,REFUSED",
                "strict,/keys/client%3bv=1,REFUSED",
                "lenient,/keys/client;v=1,KEY_SET",
                "lenient,/keys/client%3Bv=1,KEY_SET",
                "lenient,/keys/client%3bv=1,KEY_SET"})
        @DisplayName("a path with a matrix parameter: strict refuses every spelling of the ';', lenient lets every spelling reach the key set")
        void shouldGiveEverySpellingOfAMatrixParameterPathTheAnswerOfTheProfile(String profile, String requestUri,
                Answered expected) throws Exception {
            HttpServer front = startEdge(profile, MATRIX_PARAMETER_PATH);

            assertEquals(expected, answered(front, requestUri),
                    "the pre-route path check decides the ';' under the gateway-wide profile, and gives the "
                            + "literal and the percent-encoded spelling one answer");
        }

        /**
         * Starts an edge whose {@code oidc} block reserves {@code jwksPath} verbatim, under the given
         * {@code security_defaults.profile}, with a publishing key-set endpoint and the {@code /keys}
         * proxy route. The block is handed to the edge without passing the configuration validator.
         */
        private HttpServer startEdge(String profile, String jwksPath) throws Exception {
            OidcConfig oidc = OidcConfig.builder()
                    .redirectUri(ORIGIN + CALLBACK_PATH)
                    .clientAuthentication(OidcConfig.ClientAuthenticationSettings.builder().jwksPath(jwksPath).build())
                    .build();
            GatewayConfig gatewayConfig = ConfigFixtures.gateway().oidc(oidc)
                    .securityDefaults(SecurityDefaultsConfig.builder().profile(profile).build()).build();
            HttpServer front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                    .routes(keysPrefixRoute(upstream.actualPort())).gatewayConfig(gatewayConfig)
                    .runtime(activeRuntime(serverBinding(newStore()), new ClientJwksEndpoint(signingKey.publicJwk())))
                    .serve();
            fronts.add(front);
            return front;
        }

        /** Sends a credential-free {@code GET} for {@code uri}, spelled exactly as given, and classifies the answer. */
        private Answered answered(HttpServer front, String uri) throws Exception {
            RequestOptions options = new RequestOptions()
                    .setServer(SocketAddress.inetSocketAddress(front.actualPort(), LoopbackHost.ADDRESS))
                    .setHost(FOREIGN_HOST).setPort(front.actualPort())
                    .setMethod(io.vertx.core.http.HttpMethod.GET).setURI(uri);
            return Awaits.connect(client.request(options).compose(request -> request.send()
                            .compose(response -> response.body().map(body ->
                                    classify(uri, response.statusCode(), body.toString())))),
                    "the edge response to GET " + uri);
        }

        private Answered classify(String uri, int status, String body) {
            if (status == 400) {
                return Answered.REFUSED;
            }
            if (status == 200 && UPSTREAM_BODY.equals(body)) {
                return Answered.PROXIED;
            }
            if (status == 200 && Map.of("keys", List.of(signingKey.publicJwk())).equals(new JsonObject(body).getMap())) {
                return Answered.KEY_SET;
            }
            throw new AssertionError("GET " + uri + " was answered " + status + ", which is none of the three "
                    + "answers this fixture produces");
        }

        /** A credential-free proxy route claiming the whole {@code /keys} prefix on every host. */
        private static Route keysPrefixRoute(int upstreamPort) {
            return ConfigFixtures.route("keys-proxy", "/keys")
                    .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamPort, ""))
                    .build();
        }
    }

    /**
     * The edge half of {@code session_fallback}, driven over a live Vert.x server against a stub
     * upstream: the fixed CSRF defence and the {@code sheriff_auth_branch_total} meter both key off the
     * {@link AuthBranch} resolved once per request, never off the route's declared {@code require}
     * posture. A {@code session_fallback} route therefore runs the CSRF defence on its
     * {@code Authorization}-less session branch only — the bearer branch carries no ambient credential
     * and is not a CSRF surface — and meters every branch it selects, while a plain
     * {@code require: bearer} route beside it never produces a series.
     * <p>
     * The CSRF assertions are a matched pair: the same live-session unsafe request is rejected
     * {@code 403} under a foreign {@code Origin} and forwarded under the trusted one, so the rejection is
     * attributable to the CSRF defence rather than to anything else on the session branch.
     */
    @Nested
    @DisplayName("session_fallback: CSRF gates the session branch only, and the branch is metered")
    class SessionFallbackBranching {

        private static final String FALLBACK_ROUTE = "fallback";
        private static final String PLAIN_BEARER_ROUTE = "plain-bearer";
        private static final String FOREIGN_ORIGIN = "https://evil.example.com";
        private static final String ROUTE_TAG = "route";
        private static final String BRANCH_TAG = "branch";
        private static final int CSRF_REJECTED = 403;
        /** What an untrusted caller is shown for a pre-trust refusal: the unrouted answer. */
        private static final int UNIFORM_NOT_FOUND = 404;

        /** Counts the requests that actually reached the stub upstream. */
        private final AtomicInteger upstreamHits = new AtomicInteger();

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;
        private SimpleMeterRegistry meterRegistry;
        private HttpServer upstream;
        private HttpServer front;
        private HttpClient client;
        /** A bearer token the edge's validator accepts — issued by the holder whose issuer config it trusts. */
        private String validBearerToken;
        private String sessionCookie;

        @BeforeEach
        void setUp() throws Exception {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
            meterRegistry = new SimpleMeterRegistry();
            upstream = Awaits.connect(vertx.createHttpServer().requestHandler(request ->
                    request.body().onComplete(body -> {
                        upstreamHits.incrementAndGet();
                        request.response().end("upstream");
                    })).listen(0, LoopbackHost.ADDRESS), "the stub upstream server to start listening");

            TestTokenHolder tokenHolder = TestTokenGenerators.accessTokens().next();
            validBearerToken = tokenHolder.getRawToken();

            SessionStore store = newStore();
            String sessionId = SessionRecord.newSessionId();
            String cookieHandle = newCookieHandle();
            store.create(SessionRecord.builder().sessionId(sessionId).accessToken("a").idToken("i").sub("sub")
                    .expiresAt(Instant.now().plus(Duration.ofHours(1))).build(), cookieHandle, Instant.now());
            sessionCookie = SessionCookieCodec.DEFAULT_COOKIE_NAME + "=" + cookieHandle;

            int upstreamPort = upstream.actualPort();
            front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                    .routes(bearerRoute(FALLBACK_ROUTE, "/fallback", Boolean.TRUE, upstreamPort),
                            bearerRoute(PLAIN_BEARER_ROUTE, "/plain", null, upstreamPort))
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc()).build())
                    .tokenValidator(VALIDATORS.register(
                            TokenValidator.builder().issuerConfig(tokenHolder.getIssuerConfig()).build()))
                    .metrics(new SheriffMetrics(meterRegistry)).runtime(activeRuntime(serverBinding(store)))
                    .serve();
            client = vertx.createHttpClient();
        }

        @AfterEach
        void tearDown() throws Exception {
            Awaits.teardown(client.close(), "the HTTP client to close");
            Awaits.teardown(front.close(), "the edge front server to close");
            Awaits.teardown(upstream.close(), "the stub upstream server to close");
            virtualThreadExecutor.close();
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        @Test
        @DisplayName("an unsafe request with a valid bearer and a foreign Origin takes the bearer branch and is not CSRF-rejected")
        void bearerBranchSkipsCsrfDefence() throws Exception {
            HttpClientResponse response = send(io.vertx.core.http.HttpMethod.POST, "/fallback/orders",
                    Map.of("Authorization", "Bearer " + validBearerToken, "Origin", FOREIGN_ORIGIN));

            assertAll(
                    () -> assertEquals(200, response.statusCode(),
                            "the bearer branch carries no ambient credential, so the CSRF defence does not run"),
                    () -> assertEquals(1, upstreamHits.get(), "the validated request is forwarded upstream"),
                    () -> assertEquals(1.0, branchCount(FALLBACK_ROUTE, AuthBranch.BEARER),
                            "the selected bearer branch is metered once"));
        }

        @Test
        @DisplayName("an unsafe request without Authorization, with a live session and a foreign Origin is CSRF-rejected")
        void sessionBranchEnforcesCsrfDefence() throws Exception {
            HttpClientResponse response = send(io.vertx.core.http.HttpMethod.POST, "/fallback/orders",
                    Map.of("Cookie", sessionCookie, "Origin", FOREIGN_ORIGIN));

            assertAll(
                    () -> assertEquals(UNIFORM_NOT_FOUND, response.statusCode(),
                            "the session branch carries an ambient credential, so the CSRF defence runs and its "
                                    + "pre-trust refusal is answered as the unrouted 404"),
                    () -> assertEquals(0, upstreamHits.get(), "a CSRF rejection never reaches the upstream"),
                    () -> assertEquals(1.0, branchCount(FALLBACK_ROUTE, AuthBranch.SESSION),
                            "the branch is metered before the CSRF defence decides, so a rejection is counted too"),
                    () -> assertEquals(1.0, csrfRejectionCount(),
                            "the true CSRF event is metered, so the 404 is the CSRF defence's own"));
        }

        @Test
        @DisplayName("switch off: the same session-branch request is refused with the honest CSRF 403")
        void sessionBranchEnforcesCsrfDefenceSwitchOff() throws Exception {
            HttpServer honest = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                    .routes(bearerRoute(FALLBACK_ROUTE, "/fallback", Boolean.TRUE, upstream.actualPort()))
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc())
                            .securityDefaults(SecurityDefaultsConfig.builder().uniformNotFound(false).build()).build())
                    .tokenValidator(EdgeFixtures.tokenValidator(VALIDATORS))
                    .runtime(activeRuntime(serverBinding(newStore()))).serve();
            try {
                HttpClientResponse response = send(honest, io.vertx.core.http.HttpMethod.POST, "/fallback/orders",
                        Map.of("Cookie", sessionCookie, "Origin", FOREIGN_ORIGIN));

                assertAll(
                        () -> assertEquals(CSRF_REJECTED, response.statusCode()),
                        () -> assertEquals(0, upstreamHits.get(), "a CSRF rejection never reaches the upstream"));
            } finally {
                Awaits.teardown(honest.close(), "the honest edge front server to close");
            }
        }

        /**
         * QR-030: the back-channel logout path needs no credential and its rejection {@code WARN} is
         * latched per reason, so the log says nothing about how often it is refused. Every refusal is
         * counted on {@code sheriff_errors_total} under {@code LOGOUT_TOKEN_INVALID}, the second as
         * well as the first.
         */
        @Test
        @DisplayName("a refused back-channel logout is counted under LOGOUT_TOKEN_INVALID, every time (QR-030)")
        void refusedBackchannelLogoutIsMetered() throws Exception {
            Map<String, String> form = Map.of("Content-Type", "application/x-www-form-urlencoded");

            int first = send(io.vertx.core.http.HttpMethod.POST, BACKCHANNEL_PATH, form).statusCode();
            double afterFirst = logoutTokenInvalidCount();
            int second = send(io.vertx.core.http.HttpMethod.POST, BACKCHANNEL_PATH, form).statusCode();

            assertAll(
                    () -> assertEquals(List.of(400, 400), List.of(first, second),
                            "a back-channel logout without a logout_token is refused 400"),
                    () -> assertEquals(1.0, afterFirst, "the first refusal is counted"),
                    () -> assertEquals(2.0, logoutTokenInvalidCount(),
                            "the second refusal is counted too: the metric carries the rate the latched WARN cannot"));
        }

        @Test
        @DisplayName("control: a 400 of another reserved endpoint is not counted under LOGOUT_TOKEN_INVALID")
        void anotherReservedRefusalIsNotMeteredAsALogoutRefusal() throws Exception {
            int callback = send(io.vertx.core.http.HttpMethod.GET, CALLBACK_PATH + "?code=abc", Map.of()).statusCode();

            assertAll(
                    () -> assertEquals(400, callback, "a callback without a state is refused 400"),
                    () -> assertTrue(meterRegistry.find(SheriffMetrics.ERRORS_TOTAL)
                                    .tag("event", EventType.LOGOUT_TOKEN_INVALID.name()).counters().isEmpty(),
                            "only a refused back-channel logout produces the LOGOUT_TOKEN_INVALID series"));
        }

        /** The {@code sheriff_errors_total} count of {@code LOGOUT_TOKEN_INVALID}, over every route label. */
        private double logoutTokenInvalidCount() {
            return meterRegistry.find(SheriffMetrics.ERRORS_TOTAL)
                    .tag("event", EventType.LOGOUT_TOKEN_INVALID.name()).counters().stream()
                    .mapToDouble(Counter::count).sum();
        }

        /** The {@code sheriff_errors_total} count of the CSRF event on the session_fallback route. */
        private double csrfRejectionCount() {
            Counter counter = meterRegistry.find(SheriffMetrics.ERRORS_TOTAL)
                    .tags(ROUTE_TAG, FALLBACK_ROUTE, "event", EventType.CSRF_REJECTED.name()).counter();
            assertNotNull(counter, "no " + SheriffMetrics.ERRORS_TOTAL + " series for the CSRF event");
            return counter.count();
        }

        @Test
        @DisplayName("control: the same live-session unsafe request under the trusted Origin is forwarded")
        void sessionBranchWithTrustedOriginPasses() throws Exception {
            HttpClientResponse response = send(io.vertx.core.http.HttpMethod.POST, "/fallback/orders",
                    Map.of("Cookie", sessionCookie, "Origin", ORIGIN));

            assertAll(
                    () -> assertEquals(200, response.statusCode(),
                            "the session branch serves the request, so the 403 above is the CSRF defence's own"),
                    () -> assertEquals(1, upstreamHits.get(), "the session-authenticated request is forwarded"));
        }

        @Test
        @DisplayName("a navigation without Authorization and without a session is redirected into the login")
        void sessionBranchChallengesUnauthenticatedNavigation() throws Exception {
            HttpClientResponse response = send(io.vertx.core.http.HttpMethod.GET, "/fallback/page",
                    Map.of("Accept", "text/html"));

            assertAll(
                    () -> assertEquals(302, response.statusCode(),
                            "an Authorization-less request takes the session branch, whose challenge is a redirect"),
                    () -> assertEquals("/login", response.getHeader("Location"),
                            "the target is the session stage's own login challenge, not a bearer 401"),
                    () -> assertEquals(0, upstreamHits.get(), "an unauthenticated request never reaches the upstream"));
        }

        @Test
        @DisplayName("sheriff_auth_branch_total carries both branches of the session_fallback route and no plain bearer series")
        void metersBothBranchesAndNothingForPlainBearerRoute() throws Exception {
            Map<String, String> bearer = Map.of("Authorization", "Bearer " + validBearerToken);

            int fallbackBearer = send(io.vertx.core.http.HttpMethod.GET, "/fallback/a", bearer).statusCode();
            int fallbackSession = send(io.vertx.core.http.HttpMethod.GET, "/fallback/b",
                    Map.of("Cookie", sessionCookie)).statusCode();
            int plainBearer = send(io.vertx.core.http.HttpMethod.GET, "/plain/c", bearer).statusCode();

            assertAll(
                    () -> assertEquals(List.of(200, 200, 200), List.of(fallbackBearer, fallbackSession, plainBearer),
                            "every request is served, so each one reached the metering point"),
                    () -> assertEquals(1.0, branchCount(FALLBACK_ROUTE, AuthBranch.BEARER),
                            "the bearer branch of the session_fallback route is metered"),
                    () -> assertEquals(1.0, branchCount(FALLBACK_ROUTE, AuthBranch.SESSION),
                            "the session branch of the session_fallback route is metered"),
                    () -> assertTrue(meterRegistry.find(SheriffMetrics.AUTH_BRANCH_TOTAL)
                                    .tag(ROUTE_TAG, PLAIN_BEARER_ROUTE).counters().isEmpty(),
                            "a route without session_fallback never produces an auth-branch series"));
        }

        /**
         * The count of the {@code sheriff_auth_branch_total} series for the route and branch, failing
         * the test when the series was never registered — an absent series is not a zero count.
         */
        private double branchCount(String route, AuthBranch branch) {
            Counter counter = meterRegistry.find(SheriffMetrics.AUTH_BRANCH_TOTAL)
                    .tags(ROUTE_TAG, route, BRANCH_TAG, branch.label()).counter();
            assertNotNull(counter, "no " + SheriffMetrics.AUTH_BRANCH_TOTAL + " series for route=" + route
                    + ", branch=" + branch.label());
            return counter.count();
        }

        private HttpClientResponse send(io.vertx.core.http.HttpMethod method, String uri, Map<String, String> headers)
                throws Exception {
            return send(front, method, uri, headers);
        }

        private HttpClientResponse send(HttpServer target, io.vertx.core.http.HttpMethod method, String uri,
                Map<String, String> headers) throws Exception {
            RequestOptions options = new RequestOptions()
                    .setServer(SocketAddress.inetSocketAddress(target.actualPort(), LoopbackHost.ADDRESS))
                    .setHost(OIDC_HOST).setPort(target.actualPort())
                    .setMethod(method).setURI(uri);
            return Awaits.connect(client.request(options).compose(request -> {
                headers.forEach(request::putHeader);
                return request.send();
            }), "the edge response to " + method + " " + uri);
        }

        private static Route bearerRoute(String id, String pathPrefix, @Nullable Boolean sessionFallback,
                int upstreamPort) {
            return ConfigFixtures.route(id, pathPrefix)
                    .effectiveAuth(AuthConfig.builder().require(Require.BEARER).sessionFallback(sessionFallback).build())
                    .effectiveAllowedMethods(Set.of(HttpMethod.GET, HttpMethod.POST))
                    .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamPort, ""))
                    .build();
        }
    }

    /**
     * The session-route scope enforcement end to end, over a live Vert.x server against a stub
     * upstream: the stage's {@code 403} reaches the client as {@code application/problem+json} carrying
     * the stage's extension members, and the request never reaches the upstream.
     * <p>
     * The first two tests are a matched pair. The same API call on the same route is refused for a
     * session that lacks the route's scope and forwarded for one that carries it, so the refusal is
     * attributable to the scope comparison and to nothing else on the session path.
     */
    @Nested
    @DisplayName("session route: an under-scoped session is refused before any upstream contact")
    class SessionScopeEnforcement {

        private static final String NEEDED_SCOPE = "orders:read";

        /** Counts the requests that actually reached the stub upstream. */
        private final AtomicInteger upstreamHits = new AtomicInteger();

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;
        private HttpServer upstream;
        private HttpServer front;
        private HttpClient client;
        private String underScopedCookie;
        private String coveringCookie;

        @BeforeEach
        void setUp() throws Exception {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
            upstream = Awaits.connect(vertx.createHttpServer().requestHandler(request ->
                    request.body().onComplete(body -> {
                        upstreamHits.incrementAndGet();
                        request.response().end("upstream");
                    })).listen(0, LoopbackHost.ADDRESS), "the stub upstream server to start listening");

            SessionStore store = newStore();
            underScopedCookie = createSession(store, Set.of());
            coveringCookie = createSession(store, Set.of(NEEDED_SCOPE));

            Route scopedRoute = ConfigFixtures.route("scoped", "/scoped")
                    .effectiveAuth(AuthConfig.builder().require(Require.SESSION).build())
                    .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstream.actualPort(), ""))
                    .neededScopes(Set.of(NEEDED_SCOPE))
                    .build();
            front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor).routes(scopedRoute)
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc()).build())
                    .runtime(activeRuntime(serverBinding(store))).serve();
            client = vertx.createHttpClient();
        }

        @AfterEach
        void tearDown() throws Exception {
            Awaits.teardown(client.close(), "the HTTP client to close");
            Awaits.teardown(front.close(), "the edge front server to close");
            Awaits.teardown(upstream.close(), "the stub upstream server to close");
            virtualThreadExecutor.close();
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        @Test
        @DisplayName("an API call missing a needed scope answers 403 problem+json with the extension members and no upstream contact")
        void underScopedApiCallIsRefusedWithProblemMembers() throws Exception {
            EdgeAnswer answer = get("/scoped/orders?tab=a", underScopedCookie, "application/json");

            assertAll("the stage's refusal is rendered by the edge and never forwarded",
                    () -> assertEquals(403, answer.status(), "an under-scoped session is refused"),
                    () -> assertEquals("application/problem+json", answer.contentType(),
                            "the refusal is an RFC 9457 problem"),
                    () -> assertEquals("""
                            {"type":"urn:api-sheriff:problem:authorization","title":"Authorization","status":403,\
                            "missing_scopes":["orders:read"],\
                            "step_up_url":"/auth/step-up?returnUrl=%2Fscoped%2Forders"}""", answer.body(),
                            "the body names the missing scope and the step-up URL for the refused path, "
                                    + "without the request's query"),
                    () -> assertNull(answer.wwwAuthenticate(), "a session refusal carries no bearer challenge"),
                    () -> assertEquals(0, upstreamHits.get(), "the request never reaches the upstream"));
        }

        @Test
        @DisplayName("control: the same API call with a session carrying the scope is forwarded")
        void coveringSessionIsForwarded() throws Exception {
            EdgeAnswer answer = get("/scoped/orders?tab=a", coveringCookie, "application/json");

            assertAll("the refusal above is the scope comparison's own",
                    () -> assertEquals(200, answer.status(), "a session covering the scope is served"),
                    () -> assertEquals(1, upstreamHits.get(), "the request is forwarded upstream"));
        }

        @Test
        @DisplayName("a navigation missing a needed scope is redirected into the widening with no upstream contact")
        void underScopedNavigationIsRedirectedIntoWidening() throws Exception {
            EdgeAnswer answer = get("/scoped/orders", underScopedCookie, "text/html");

            assertAll("a browser navigation is widened rather than refused",
                    () -> assertEquals(302, answer.status(), "the navigation is redirected"),
                    () -> assertEquals(WIDENING_CHALLENGE_LOCATION, answer.location(),
                            "the target is the session stage's widening challenge, not its login challenge"),
                    () -> assertEquals(0, upstreamHits.get(), "the request never reaches the upstream"));
        }

        /** Creates a live session whose active and granted scope sets are {@code scopes}; returns its cookie. */
        private static String createSession(SessionStore store, Set<String> scopes) {
            String sessionId = SessionRecord.newSessionId();
            String cookieHandle = newCookieHandle();
            store.create(SessionRecord.builder().sessionId(sessionId).accessToken("a").idToken("i").sub("sub")
                    .expiresAt(Instant.now().plus(Duration.ofHours(1)))
                    .activeScopes(scopes).grantedScopes(scopes).build(), cookieHandle, Instant.now());
            return SessionCookieCodec.DEFAULT_COOKIE_NAME + "=" + cookieHandle;
        }

        private EdgeAnswer get(String uri, String cookie, String accept) throws Exception {
            RequestOptions options = new RequestOptions()
                    .setServer(SocketAddress.inetSocketAddress(front.actualPort(), LoopbackHost.ADDRESS))
                    .setHost(OIDC_HOST).setPort(front.actualPort())
                    .setMethod(io.vertx.core.http.HttpMethod.GET).setURI(uri);
            return Awaits.connect(client.request(options)
                            .compose(request -> request.putHeader("Cookie", cookie).putHeader("Accept", accept).send())
                            .compose(response -> response.body().map(body -> new EdgeAnswer(response.statusCode(),
                                    response.getHeader("Content-Type"), response.getHeader("WWW-Authenticate"),
                                    response.getHeader("Location"), body.toString()))),
                    "the edge response to GET " + uri);
        }

        /** The parts of an edge response these tests assert, read off the wire in one step. */
        private record EdgeAnswer(int status, @Nullable String contentType, @Nullable String wwwAuthenticate,
        @Nullable String location, String body) {
        }
    }

    /**
     * Cookie mode over a live Vert.x server against a stub upstream: the activity cookie the session
     * stage hands to the response cookies is on the head of the proxied response, and the request the
     * upstream receives carries no {@code Cookie} header.
     * <p>
     * The stub upstream answers its head and a first body chunk and then holds the rest of the body
     * until the test releases it. The client therefore reads the activity cookie off a response whose
     * body is still open, which is what shows the cookie travels on the head and that the edge does not
     * wait for the upstream body to end before it writes it.
     */
    @Nested
    @DisplayName("cookie mode: the activity cookie is on the head of a proxied response and no Cookie reaches the upstream")
    class CookieModeActivityCookie {

        private static final String ACTIVITY_COOKIE_PREFIX = SessionCookieCodec.DEFAULT_COOKIE_NAME + "-activity=";
        private static final Duration SESSION_TTL = Duration.ofHours(1);
        private static final Duration IDLE_TIMEOUT = Duration.ofMinutes(30);
        /** The path prefix of the {@code protocol: grpc} session route. */
        private static final String GRPC_PREFIX = "/orders.OrderService";

        /** The {@code Cookie} header values the stub upstream received, one entry per request; empty string for none. */
        private final List<String> upstreamCookieHeaders = new CopyOnWriteArrayList<>();
        /** Completed by the test to let the stub upstream finish the response body it is holding open. */
        private final CompletableFuture<Void> releaseUpstreamBody = new CompletableFuture<>();

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;
        private HttpServer upstream;
        private HttpServer front;
        private HttpClient client;
        private CookieSessionBinding binding;

        @BeforeEach
        void setUp() throws Exception {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
            upstream = Awaits.connect(vertx.createHttpServer().requestHandler(request -> {
                String cookie = request.getHeader("Cookie");
                upstreamCookieHeaders.add(cookie == null ? "" : cookie);
                request.response().setChunked(true);
                request.response().write("first-");
                // The rest of the body is written on this connection's own context: the release arrives
                // on the test thread, and a response must not be written from a foreign thread.
                Context connectionContext = Vertx.currentContext();
                releaseUpstreamBody.whenComplete((released, failure) ->
                        connectionContext.runOnContext(ignored -> request.response().end("second")));
            }).listen(0, LoopbackHost.ADDRESS), "the stub upstream server to start listening");

            byte[] key = new byte[32];
            Arrays.fill(key, (byte) 0x11);
            byte[] salt = new byte[32];
            Arrays.fill(salt, (byte) 0x22);
            byte[] activityKey = new byte[32];
            Arrays.fill(activityKey, (byte) 0x44);
            binding = new CookieSessionBinding(
                    new SealedSessionCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME, "https://idp.example.test", "test-client", SESSION_TTL,
                            SealedSessionCookieCodec.DEFAULT_COOKIE_VALUE_BUDGET, new SecretKeySpec(key, "AES"),
                            (byte) 1),
                    salt,
                    new SessionActivityCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME,
                            new SecretKeySpec(activityKey, "AES"), (byte) 2),
                    IDLE_TIMEOUT);

            Route sessionRoute = ConfigFixtures.route("cookie-session", "/app")
                    .effectiveAuth(AuthConfig.builder().require(Require.SESSION).build())
                    .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstream.actualPort(), ""))
                    .build();
            Route grpcSessionRoute = ConfigFixtures.route("cookie-session-grpc", GRPC_PREFIX)
                    .protocol(Protocol.GRPC)
                    .effectiveAuth(AuthConfig.builder().require(Require.SESSION).build())
                    .effectiveAllowedMethods(Set.of(HttpMethod.POST))
                    .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstream.actualPort(), ""))
                    .build();
            OidcConfig cookieModeOidc = OidcConfig.builder()
                    .redirectUri(ORIGIN + CALLBACK_PATH)
                    .session(OidcConfig.Session.builder().mode(OidcConfig.Session.MODE_COOKIE).build())
                    .build();
            front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor).routes(sessionRoute, grpcSessionRoute)
                    .gatewayConfig(ConfigFixtures.gateway().oidc(cookieModeOidc).build())
                    .runtime(activeRuntime(binding)).serve();
            client = vertx.createHttpClient();
        }

        @AfterEach
        void tearDown() throws Exception {
            releaseUpstreamBody.complete(null);
            Awaits.teardown(client.close(), "the HTTP client to close");
            Awaits.teardown(front.close(), "the edge front server to close");
            Awaits.teardown(upstream.close(), "the stub upstream server to close");
            virtualThreadExecutor.close();
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        /** Binds a session whose login lies {@code secondsAgo} in the past and returns its request cookie. */
        private String sessionBoundSecondsAgo(long secondsAgo) {
            Instant login = Instant.now().minusSeconds(secondsAgo);
            String setCookie = binding.bind(SessionRecord.builder().sessionId(SessionRecord.newSessionId())
                    .accessToken("a").idToken("i").sub("sub").expiresAt(login.plus(SESSION_TTL)).build(), login)
                    .setCookieHeaders().getFirst();
            return setCookie.substring(0, setCookie.indexOf(';'));
        }

        /**
         * A proxied response as the client saw it: the head as it arrived, whether the upstream was still
         * holding the body open at that moment, and the body read afterwards.
         */
        private record Proxied(int status, List<String> setCookies, boolean headArrivedWhileBodyHeld, String body) {

            List<String> activityCookies() {
                return setCookies.stream().filter(header -> header.startsWith(ACTIVITY_COOKIE_PREFIX)).toList();
            }
        }

        /**
         * Sends one request and observes the response head in the client's own response callback — the
         * moment the head arrives. The body handler is attached in that same callback, before the upstream
         * is released, so no chunk that follows the head is lost and the head is provably read while the
         * upstream still holds the body open.
         */
        private Proxied proxied(HttpClient via, RequestOptions options, Map<String, String> headers,
                @Nullable Buffer requestBody) throws Exception {
            return Awaits.connect(via.request(options)
                    .compose(request -> {
                        headers.forEach(request::putHeader);
                        return requestBody == null ? request.send() : request.send(requestBody);
                    })
                    .compose(response -> {
                        int status = response.statusCode();
                        List<String> setCookies = List.copyOf(response.headers().getAll("Set-Cookie"));
                        boolean bodyHeld = !releaseUpstreamBody.isDone();
                        Future<Buffer> body = response.body();
                        releaseUpstreamBody.complete(null);
                        return body.map(buffer -> new Proxied(status, setCookies, bodyHeld, buffer.toString()));
                    }), "the proxied response to " + options.getMethod() + " " + options.getURI());
        }

        private RequestOptions to(io.vertx.core.http.HttpMethod method, String uri) {
            return new RequestOptions()
                    .setServer(SocketAddress.inetSocketAddress(front.actualPort(), LoopbackHost.ADDRESS))
                    .setHost(OIDC_HOST).setPort(front.actualPort())
                    .setMethod(method).setURI(uri);
        }

        private Proxied proxiedGet(String sessionCookie) throws Exception {
            return proxied(client, to(io.vertx.core.http.HttpMethod.GET, "/app/orders"),
                    Map.of("Cookie", sessionCookie, "Accept", "application/json"), null);
        }

        @Test
        @DisplayName("the activity cookie is on the response head while the upstream still holds the body open")
        void activityCookieIsOnTheResponseHeadBeforeTheBodyEnds() throws Exception {
            Proxied answer = proxiedGet(sessionBoundSecondsAgo(120));

            assertAll("the stage's cookie for the access rides on the proxied response head",
                    () -> assertEquals(200, answer.status(), "the session request is proxied"),
                    () -> assertTrue(answer.headArrivedWhileBodyHeld(),
                            "the head arrived while the upstream body was held open"),
                    () -> assertEquals(1, answer.activityCookies().size(),
                            "exactly one activity cookie: " + answer.setCookies()),
                    () -> assertTrue(answer.activityCookies().getFirst()
                                    .endsWith("; Path=/; Secure; HttpOnly; SameSite=Lax"),
                            answer.activityCookies().toString()),
                    () -> assertTrue(answer.setCookies().stream()
                                    .noneMatch(header -> header.startsWith(SessionCookieCodec.DEFAULT_COOKIE_NAME + "=")),
                            "the session cookie is not rewritten on access"),
                    () -> assertEquals("first-second", answer.body(), "the body is relayed whole after the head"));
        }

        @Test
        @DisplayName("the request the upstream receives carries no Cookie header")
        void upstreamReceivesNoCookieHeader() throws Exception {
            Proxied answer = proxiedGet(sessionBoundSecondsAgo(120));

            assertEquals(200, answer.status(), "precondition: the session request reached the upstream");
            assertEquals(List.of(""), upstreamCookieHeaders,
                    "the session cookie and every other cookie stop at the gateway");
        }

        @Test
        @DisplayName("a gRPC session route carries the activity cookie on its response head too, and no Cookie reaches the upstream")
        void grpcRouteCarriesTheActivityCookieOnTheResponseHead() throws Exception {
            String sessionCookie = sessionBoundSecondsAgo(120);
            HttpClient http2Client = vertx.createHttpClient(new HttpClientOptions()
                    .setProtocolVersion(HttpVersion.HTTP_2).setHttp2ClearTextUpgrade(false));
            try {
                Proxied answer = proxied(http2Client,
                        to(io.vertx.core.http.HttpMethod.POST, GRPC_PREFIX + "/List"),
                        Map.of("Cookie", sessionCookie, "Origin", ORIGIN, "Content-Type", "application/grpc",
                                "TE", "trailers"),
                        Buffer.buffer(new byte[5]));

                assertAll("the gRPC dispatch writes the stage's cookie on the response head as the HTTP one does",
                        () -> assertEquals(200, answer.status(), "the session call is proxied"),
                        () -> assertTrue(answer.headArrivedWhileBodyHeld(),
                                "the head arrived while the upstream body was held open"),
                        () -> assertEquals(1, answer.activityCookies().size(),
                                "exactly one activity cookie: " + answer.setCookies()),
                        () -> assertEquals(List.of(""), upstreamCookieHeaders,
                                "the upstream received no Cookie header"));
            } finally {
                Awaits.teardown(http2Client.close(), "the HTTP/2 client to close");
            }
        }

        @Test
        @DisplayName("control: a session accessed less than 60 seconds ago is proxied with no activity cookie")
        void recentSessionGetsNoActivityCookie() throws Exception {
            Proxied answer = proxiedGet(sessionBoundSecondsAgo(5));

            assertAll("the cookie above is the access notification's, issued at most once per interval",
                    () -> assertEquals(200, answer.status()),
                    () -> assertTrue(answer.activityCookies().isEmpty(),
                            "no activity cookie inside the interval: " + answer.setCookies()));
        }
    }

    /**
     * A login start refused by a saturated pending-authorization store, observed through a live edge: the
     * store's {@link EventType#PENDING_AUTHORIZATION_SATURATED} propagates out of the reserved login path
     * and out of the session stage's navigation login to the edge's rejection path, which answers
     * {@code 503} with {@code Retry-After: 30} and the {@code rate-limiting} problem type — never the
     * {@code 302} into the identity provider, and never a binding cookie.
     */
    @Nested
    @DisplayName("a saturated pending store answers a login start 503 with Retry-After through the edge")
    class SaturatedPendingStoreOverEdge {

        private static final String RATE_LIMITING_TYPE = "urn:api-sheriff:problem:rate-limiting";

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;
        private HttpServer front;
        private HttpClient client;

        /** The edge's answer as the client saw it. */
        private record Answer(int status, @Nullable String retryAfter, @Nullable String location,
        List<String> setCookies, JsonObject body) {
        }

        @BeforeEach
        void setUp() throws Exception {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
            front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                    .routes(new RouteTable(List.of(sessionRoute())))
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc()).build())
                    .runtime(saturatedStoreRuntime(serverBinding(newStore()))).serve();
            client = vertx.createHttpClient();
        }

        @AfterEach
        void tearDown() throws Exception {
            Awaits.teardown(client.close(), "the HTTP client to close");
            Awaits.teardown(front.close(), "the edge front server to close");
            virtualThreadExecutor.close();
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        @Test
        @DisplayName("the reserved login path answers 503, Retry-After: 30 and the rate-limiting problem type")
        void reservedLoginPathIsRefused() throws Exception {
            Answer answer = get(LOGIN_PATH + "?returnUrl=%2Fs%2Fpage", "application/json");

            assertRefused(answer);
        }

        @Test
        @DisplayName("a session-route navigation answers 503, Retry-After: 30 and the rate-limiting problem type")
        void sessionRouteNavigationIsRefused() throws Exception {
            Answer answer = get("/s/page", "text/html");

            assertRefused(answer);
        }

        private void assertRefused(Answer answer) {
            assertAll("a refused login start, never a redirect into the identity provider",
                    () -> assertEquals(503, answer.status()),
                    () -> assertEquals("30", answer.retryAfter(), "the client is told when to retry"),
                    () -> assertEquals(RATE_LIMITING_TYPE, answer.body().getString("type")),
                    () -> assertEquals(503, answer.body().getInteger("status")),
                    () -> assertNull(answer.location(), "no 302 into the identity provider"),
                    () -> assertTrue(answer.setCookies().stream()
                                    .noneMatch(cookie -> cookie.startsWith(BindingCookieCodec.COOKIE_NAME + "=")),
                            "no binding cookie is minted: " + answer.setCookies()));
        }

        private Answer get(String uri, String accept) throws Exception {
            RequestOptions options = new RequestOptions()
                    .setServer(SocketAddress.inetSocketAddress(front.actualPort(), LoopbackHost.ADDRESS))
                    .setHost(OIDC_HOST).setPort(front.actualPort())
                    .setMethod(io.vertx.core.http.HttpMethod.GET).setURI(uri);
            return Awaits.connect(client.request(options)
                            .compose(request -> request.putHeader("Accept", accept).send())
                            .compose(response -> response.body().map(body -> new Answer(response.statusCode(),
                                    response.getHeader("Retry-After"), response.getHeader("Location"),
                                    List.copyOf(response.headers().getAll("Set-Cookie")), body.toJsonObject()))),
                    "the edge response to GET " + uri);
        }
    }

    /**
     * The reserved login path, driven over a live edge, counts each pending record under the quota key
     * the edge derives from that request — not under a key shared by every requester. The runtime trusts
     * the loopback peer as a forwarder, so two requests over the same loopback connection that forward
     * two different clients must reach the store under two different keys; a dispatch that handed the
     * store one fixed key would count both under it. The untrusting runtime is the matched control: the
     * same two requests are counted under the loopback peer itself, so the distinct keys above come from
     * the forwarded clients and not from anything else that differs between the two requests.
     */
    @Nested
    @DisplayName("reserved login counts its pending record under the requester's own quota key")
    class ReservedLoginQuotaKey {

        private static final String CLIENT_A = "198.51.100.1";
        private static final String CLIENT_B = "198.51.100.2";

        private final List<String> trustingKeys = new CopyOnWriteArrayList<>();
        private final List<String> untrustingKeys = new CopyOnWriteArrayList<>();

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;
        private HttpServer trustingFront;
        private HttpServer untrustingFront;
        private HttpClient client;

        @BeforeEach
        void setUp() throws Exception {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
            trustingFront = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc()).build())
                    .runtime(loginStoringRuntime(serverBinding(newStore()), recordingStore(trustingKeys),
                            quotaKeysTrusting(List.of(LoopbackHost.ADDRESS + "/32"))))
                    .serve();
            untrustingFront = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc()).build())
                    .runtime(loginStoringRuntime(serverBinding(newStore()), recordingStore(untrustingKeys),
                            untrustingQuotaKeys()))
                    .serve();
            client = vertx.createHttpClient();
        }

        @AfterEach
        void tearDown() throws Exception {
            Awaits.teardown(client.close(), "the HTTP client to close");
            Awaits.teardown(trustingFront.close(), "the trusting edge front server to close");
            Awaits.teardown(untrustingFront.close(), "the untrusting edge front server to close");
            virtualThreadExecutor.close();
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        @Test
        @DisplayName("two forwarded clients reach the store under two different quota keys")
        void distinctClientsAreCountedApart() throws Exception {
            int first = login(trustingFront, CLIENT_A);
            int second = login(trustingFront, CLIENT_B);
            int controlFirst = login(untrustingFront, CLIENT_A);
            int controlSecond = login(untrustingFront, CLIENT_B);

            assertAll("each login is counted under the source the edge derived for it",
                    () -> assertEquals(List.of(302, 302, 302, 302),
                            List.of(first, second, controlFirst, controlSecond),
                            "precondition: every login stored its record and redirected"),
                    () -> assertEquals(List.of(CLIENT_A, CLIENT_B), trustingKeys,
                            "a trusted forwarder's two clients are counted apart, so one client's records "
                                    + "never share a quota with the other's"),
                    () -> assertEquals(List.of(LoopbackHost.ADDRESS, LoopbackHost.ADDRESS), untrustingKeys,
                            "control: without the trust both requests are counted under their own TCP peer"));
        }

        private int login(HttpServer front, String forwardedClient) throws Exception {
            RequestOptions options = new RequestOptions()
                    .setServer(SocketAddress.inetSocketAddress(front.actualPort(), LoopbackHost.ADDRESS))
                    .setHost(OIDC_HOST).setPort(front.actualPort())
                    .setMethod(io.vertx.core.http.HttpMethod.GET).setURI(LOGIN_PATH);
            return Awaits.connect(client.request(options)
                            .compose(request -> request.putHeader("X-Forwarded-For", forwardedClient).send()),
                    "the login response forwarding " + forwardedClient).statusCode();
        }
    }

    /**
     * The SNI front listener's in-process hand-off, observed where it takes effect: the reserved login
     * path's pending record. The test stands in for the front's terminated relay by registering the
     * local address of its own connection to the edge — exactly the address the relay registers for its
     * loopback leg — and the gateway trusts no forwarder, so without the hand-off every request is keyed
     * on the loopback peer.
     */
    @Nested
    @DisplayName("the SNI front's client hand-off keys a pending login, and only over a registered relay leg")
    class RelayedClientHandOff {

        private static final String CLIENT_A = "198.51.100.1";
        private static final String CLIENT_B = "198.51.100.2";

        private final RelayedPeerRegistry relayedPeers = new RelayedPeerRegistry();
        private final List<String> storedKeys = new CopyOnWriteArrayList<>();

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;
        private HttpServer front;
        private NetClient client;

        @BeforeEach
        void setUp() throws Exception {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
            front = EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc()).build())
                    .runtime(loginStoringRuntime(serverBinding(newStore()), recordingStore(storedKeys),
                            untrustingQuotaKeys()))
                    .relayedPeers(relayedPeers)
                    .serve();
            client = vertx.createNetClient();
        }

        @AfterEach
        void tearDown() throws Exception {
            Awaits.teardown(client.close(), "the TCP client to close");
            Awaits.teardown(front.close(), "the edge front server to close");
            virtualThreadExecutor.close();
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        @Test
        @DisplayName("two relayed clients are counted apart, where unrelayed they share the loopback key")
        void relayedClientsGetDistinctQuotaKeys() throws Exception {
            List<Integer> statuses = List.of(
                    login(CLIENT_A, Map.of()), login(CLIENT_B, Map.of()),
                    login(null, Map.of()), login(null, Map.of()));

            assertAll("each relay leg's login is counted under the client the relay handed over",
                    () -> assertEquals(List.of(302, 302, 302, 302), statuses,
                            "precondition: every login stored its record and redirected"),
                    () -> assertEquals(List.of(CLIENT_A, CLIENT_B, LoopbackHost.ADDRESS, LoopbackHost.ADDRESS),
                            storedKeys, "the two relayed clients are keyed apart; without the hand-off "
                            + "the same requests share the loopback key"));
        }

        /**
         * The hand-off is an exact hit on a connection the relay registered, and nothing a client sends
         * can produce one. Another connection is registered while the request runs, so the registry is
         * not empty — the request's own connection is simply not in it.
         */
        @Test
        @DisplayName("a connection the relay did not register gets no hand-off, whatever headers it sends")
        void unregisteredConnectionCannotInjectAHandOff() throws Exception {
            NetSocket registeredElsewhere = Awaits.connect(client.connect(front.actualPort(), LoopbackHost.ADDRESS),
                    "a relay leg to connect to the edge");
            relayedPeers.register(registeredElsewhere.localAddress(), CLIENT_B);
            Map<String, String> forged = Map.of(
                    "X-Forwarded-For", CLIENT_A,
                    "Forwarded", "for=" + CLIENT_A,
                    "X-Real-IP", CLIENT_A,
                    "X-Relayed-Peer", CLIENT_A,
                    "X-Sheriff-Relayed-Peer", CLIENT_A);

            int status = login(null, forged);

            assertAll("the request is keyed on its own TCP peer",
                    () -> assertEquals(302, status, "precondition: the login stored its record"),
                    () -> assertEquals(List.of(LoopbackHost.ADDRESS), storedKeys,
                            "no header names a client, and another connection's entry is not this one's"));
        }

        private int login(@Nullable String relayedClient, Map<String, String> headers) throws Exception {
            return rawLogin(client, front, relayedPeers, relayedClient, headers);
        }
    }

    /**
     * The fail-closed rule behind the SNI front, observed where it takes effect: the reserved login
     * path's pending record. Here the loopback peer IS a trusted forwarder, so a request whose
     * forwarding header the quota key reads is counted under the client that header names. Behind the
     * front, a connection on the internal terminated listener that the relay holds no hand-off for must
     * not be: it is counted under its own TCP peer, whatever it forwards. The test stands in for the
     * front by recording its edge's own port as the terminated listener, and for the relay by
     * registering a connection's local address.
     * <p>
     * The unfronted edge is the matched control: the identical request is counted under the client its
     * header names. Before the rule existed no code distinguished the two edges, so the fronted case
     * received exactly that key too.
     */
    @Nested
    @DisplayName("behind the SNI front, a terminated-listener connection without a hand-off is keyed on its TCP peer")
    class FrontedTerminatedListenerQuotaKey {

        private static final String FORGED_CLIENT = "198.51.100.1";
        private static final String RELAYED_CLIENT = "198.51.100.2";

        private final RelayedPeerRegistry frontedPeers = new RelayedPeerRegistry();
        private final RelayedPeerRegistry unfrontedPeers = new RelayedPeerRegistry();
        private final List<String> frontedKeys = new CopyOnWriteArrayList<>();
        private final List<String> unfrontedKeys = new CopyOnWriteArrayList<>();

        private Vertx vertx;
        private ExecutorService virtualThreadExecutor;
        private HttpServer frontedFront;
        private HttpServer unfrontedFront;
        private NetClient client;

        @BeforeEach
        void setUp() throws Exception {
            vertx = Vertx.vertx();
            virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
            frontedFront = trustingLoopbackEdge(frontedPeers, frontedKeys);
            frontedPeers.frontTerminatedListener(frontedFront.actualPort());
            unfrontedFront = trustingLoopbackEdge(unfrontedPeers, unfrontedKeys);
            client = vertx.createNetClient();
        }

        @AfterEach
        void tearDown() throws Exception {
            Awaits.teardown(client.close(), "the TCP client to close");
            Awaits.teardown(frontedFront.close(), "the fronted edge front server to close");
            Awaits.teardown(unfrontedFront.close(), "the unfronted edge front server to close");
            virtualThreadExecutor.close();
            Awaits.teardown(vertx.close(), "Vert.x to close");
        }

        @Test
        @DisplayName("(a) an unregistered connection with a forged X-Forwarded-For is keyed on its TCP peer")
        void unregisteredConnectionIsKeyedOnItsTcpPeer() throws Exception {
            int status = rawLogin(client, frontedFront, frontedPeers, null, Map.of("X-Forwarded-For", FORGED_CLIENT));

            assertAll("the forwarding header does not stand in for the missing hand-off",
                    () -> assertEquals(302, status, "precondition: the login stored its record"),
                    () -> assertEquals(List.of(LoopbackHost.ADDRESS), frontedKeys,
                            "the request is counted under its own TCP peer, not the client its header names"));
        }

        @Test
        @DisplayName("(b) a registered relay leg is still keyed on the relayed client")
        void registeredConnectionKeepsTheRelayedClient() throws Exception {
            int status = rawLogin(client, frontedFront, frontedPeers, RELAYED_CLIENT,
                    Map.of("X-Forwarded-For", FORGED_CLIENT));

            assertAll("the hand-off still names the client",
                    () -> assertEquals(302, status, "precondition: the login stored its record"),
                    () -> assertEquals(List.of(RELAYED_CLIENT), frontedKeys,
                            "an exact registry hit keys the login on the client the relay handed over"));
        }

        @Test
        @DisplayName("(c) without a front listener the trusted peer's forwarding header is honoured as before")
        void withoutAFrontTheForwardingHeaderIsHonoured() throws Exception {
            int status = rawLogin(client, unfrontedFront, unfrontedPeers, null,
                    Map.of("X-Forwarded-For", FORGED_CLIENT));

            assertAll("the unfronted edge reads the trusted forwarder's header",
                    () -> assertEquals(302, status, "precondition: the login stored its record"),
                    () -> assertEquals(List.of(FORGED_CLIENT), unfrontedKeys,
                            "control: with no front the identical request is counted under its forwarded client"));
        }

        private HttpServer trustingLoopbackEdge(RelayedPeerRegistry registry, List<String> storedKeys)
                throws Exception {
            return EdgeFixtures.edge(VALIDATORS, vertx, virtualThreadExecutor)
                    .gatewayConfig(ConfigFixtures.gateway().oidc(fullOidc()).build())
                    .runtime(loginStoringRuntime(serverBinding(newStore()), recordingStore(storedKeys),
                            quotaKeysTrusting(List.of(LoopbackHost.ADDRESS + "/32"))))
                    .relayedPeers(registry)
                    .serve();
        }
    }

    /**
     * Drives one login over a raw connection, so the connection's local address is known before the
     * request is sent and can be registered as a relay leg would be.
     *
     * @param client        the TCP client to connect with
     * @param front         the edge to send the login to
     * @param relayedPeers  the registry the edge looks the connection up in
     * @param relayedClient the client the stand-in relay hands over for the connection, or
     *                      {@code null} to send the request over an unregistered connection
     * @param headers       extra request headers
     * @return the response status
     */
    private static int rawLogin(NetClient client, HttpServer front, RelayedPeerRegistry relayedPeers,
            @Nullable String relayedClient, Map<String, String> headers) throws Exception {
        NetSocket socket = Awaits.connect(client.connect(front.actualPort(), LoopbackHost.ADDRESS),
                "the connection to the edge");
        RelayedPeerRegistry.Registration registration = relayedClient == null ? null
                : relayedPeers.register(socket.localAddress(), relayedClient);
        Buffer response = Buffer.buffer();
        CompletableFuture<Buffer> closed = new CompletableFuture<>();
        socket.handler(response::appendBuffer);
        socket.closeHandler(v -> closed.complete(response));
        StringBuilder request = new StringBuilder("GET " + LOGIN_PATH + " HTTP/1.1\r\nHost: " + OIDC_HOST
                + "\r\nConnection: close\r\n");
        headers.forEach((name, value) -> request.append(name).append(": ").append(value).append("\r\n"));
        Awaits.connect(socket.write(request.append("\r\n").toString()), "the login request to be written");
        String answer = Awaits.connect(closed, "the edge to answer and close").toString(StandardCharsets.US_ASCII);
        if (registration != null) {
            registration.release();
        }
        return Integer.parseInt(answer.substring("HTTP/1.1 ".length(), "HTTP/1.1 ".length() + 3));
    }

    /** An in-memory pending store that records the quota key of every record offered to it. */
    private static PendingAuthorizationStore recordingStore(List<String> quotaKeys) {
        InMemoryPendingAuthorizationStore delegate = new InMemoryPendingAuthorizationStore(16, _ -> {
        });
        return new PendingAuthorizationStore() {
            @Override
            public void store(PendingAuthorizationRecord pending, Instant now) {
                quotaKeys.add(pending.quotaKey());
                delegate.store(pending, now);
            }

            @Override
            public Optional<PendingAuthorizationRecord> consume(String recordId, String state, Instant now) {
                return delegate.consume(recordId, state, now);
            }
        };
    }

    private static OidcConfig fullOidc() {
        OidcConfig.Logout logout = OidcConfig.Logout.builder()
                .path(LOGOUT_PATH)
                .postLogoutRedirectUri(ORIGIN + LOGOUT_RETURN_PATH)
                .backchannelPath(BACKCHANNEL_PATH)
                .build();
        return OidcConfig.builder()
                .redirectUri(ORIGIN + CALLBACK_PATH)
                .logout(logout)
                .userInfo(OidcConfig.UserInfo.builder().path(USER_INFO_PATH).build())
                .login(OidcConfig.Login.builder().path(LOGIN_PATH).build())
                .stepUp(OidcConfig.StepUp.builder().path(STEP_UP_PATH).build())
                .build();
    }

    /**
     * The server-mode seam over an in-memory store, standing in for whichever binding is in force.
     * Package-private so {@code GatewayEdgeRouteTest} can obtain an active runtime for the
     * cookie-mode carve-out assertions without duplicating this assembly.
     */
    static SessionBinding serverBinding(SessionStore store) {
        return new ServerSessionBinding(store,
                new SessionCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME, Duration.ofHours(1)));
    }

    /**
     * Assembles a fully-wired active runtime with engine-free test seams — every reserved-endpoint
     * handler is real, but the seams that would reach the confidential-client engine throw or no-op,
     * so the paths these tests drive (no-session, no-input, live-session short-circuit) never touch a
     * live IdP. The client JWKS handler is the withheld form: these fixtures hold no client key.
     * <p>
     * Shared so {@code GatewayEdgeRouteTest} can assert the cookie-mode header carve-out — which is
     * gated on {@link BffRuntime#isActive()} — against a real active runtime rather than duplicating
     * this assembly; public because {@code edge.relay.WebSocketRelayStageTest} uses it from outside
     * this package.
     */
    public static BffRuntime activeRuntime(SessionBinding binding) {
        return activeRuntime(binding, ClientJwksEndpoint.withheld());
    }

    /**
     * The same engine-free active runtime as {@link #activeRuntime(SessionBinding)}, with the client
     * JWKS handler the caller chooses — the publishing form over a real public key, or the withheld
     * form — for the tests that drive the client JWKS path through the edge.
     */
    private static BffRuntime activeRuntime(SessionBinding binding, ClientJwksEndpoint clientJwksEndpoint) {
        return activeRuntime(binding, clientJwksEndpoint, new SessionRelayRegistry(16, Clock.systemUTC()),
                sessionId -> true);
    }

    /**
     * The same engine-free active runtime over the relay registry and the session-presence lookup the
     * caller supplies — the two seams a session-bound WebSocket relay is tracked through.
     */
    static BffRuntime activeRuntime(SessionBinding binding, ClientJwksEndpoint clientJwksEndpoint,
            SessionRelayRegistry sessionRelays, Predicate<String> sessionHeld) {
        return assembleRuntime(binding, clientJwksEndpoint, sessionRelays, sessionHeld,
                new InMemoryPendingAuthorizationStore(16, _ -> {
                }), scopes -> {
                    throw new AssertionError("engine authorize must not be reached");
                }, false, untrustingQuotaKeys(), UNCHANGED_SCOPE_REFRESH);
    }

    /**
     * The same engine-free active runtime as {@link #activeRuntime(SessionBinding)}, whose upstream-signalled
     * step-up leg refreshes through {@code upstreamScopeRefresh} — the seam a case scripts to obtain, or
     * withhold, the scope an upstream challenged. The session stage keeps the fixtures' unchanged refresh.
     */
    static BffRuntime activeRuntime(SessionBinding binding,
            SessionAuthenticationStage.ScopeRefresh upstreamScopeRefresh) {
        return assembleRuntime(binding, ClientJwksEndpoint.withheld(), new SessionRelayRegistry(16, Clock.systemUTC()),
                sessionId -> true, new InMemoryPendingAuthorizationStore(16, _ -> {
                }), scopes -> {
                    throw new AssertionError("engine authorize must not be reached");
                }, false, untrustingQuotaKeys(), upstreamScopeRefresh);
    }

    /**
     * An engine-free active runtime whose pending store already holds its full capacity of live records
     * of another source. Its login seam yields a redirect instead of throwing, and its session stage
     * starts a navigation login through the runtime's real {@link LoginFlow}, so both the reserved login
     * path and a session-route navigation reach the store — which refuses them.
     */
    private static BffRuntime saturatedStoreRuntime(SessionBinding binding) {
        InMemoryPendingAuthorizationStore saturated = new InMemoryPendingAuthorizationStore(1, _ -> {
        });
        Instant now = Instant.now();
        saturated.store(PendingAuthorizationRecord.create(FlowContext.create(ORIGIN + CALLBACK_PATH),
                ROOT_RETURN_TARGET, List.of("openid"), "203.0.113.99", now), now);
        return assembleRuntime(binding, ClientJwksEndpoint.withheld(), new SessionRelayRegistry(16, Clock.systemUTC()),
                sessionId -> true, saturated, scopes -> new AuthorizationCodeFlow.AuthorizationRedirect(
                        "https://idp.example.com/authorize", FlowContext.create(ORIGIN + CALLBACK_PATH)),
                true, untrustingQuotaKeys(), UNCHANGED_SCOPE_REFRESH);
    }

    /**
     * An engine-free active runtime whose login seam yields a redirect, so the reserved login path stores
     * a pending record in {@code pendingStore}, and whose quota-key derivation is {@code quotaKeys}.
     */
    private static BffRuntime loginStoringRuntime(SessionBinding binding, PendingAuthorizationStore pendingStore,
            PendingQuotaKeys quotaKeys) {
        return assembleRuntime(binding, ClientJwksEndpoint.withheld(), new SessionRelayRegistry(16, Clock.systemUTC()),
                sessionId -> true, pendingStore, scopes -> new AuthorizationCodeFlow.AuthorizationRedirect(
                        "https://idp.example.com/authorize", FlowContext.create(ORIGIN + CALLBACK_PATH)),
                false, quotaKeys, UNCHANGED_SCOPE_REFRESH);
    }

    /**
     * Assembles the engine-free active runtime over {@code pendingStore}, with {@code authorization} as
     * the login flow's push seam and {@code quotaKeys} as the runtime's quota-key derivation. When
     * {@code stageLoginThroughFlow} is set, the session stage's navigation login goes through that login
     * flow as production wires it; otherwise it answers the fixed {@link #LOGIN_CHALLENGE_LOCATION}
     * without storing anything. The upstream-signalled step-up leg refreshes through
     * {@code upstreamScopeRefresh}.
     */
    @SuppressWarnings("java:S107") // fixture assembly, one call site per runtime shape
    private static BffRuntime assembleRuntime(SessionBinding binding, ClientJwksEndpoint clientJwksEndpoint,
            SessionRelayRegistry sessionRelays, Predicate<String> sessionHeld, PendingAuthorizationStore pendingStore,
            LoginFlow.AuthorizationInitiation authorization, boolean stageLoginThroughFlow,
            PendingQuotaKeys quotaKeys, SessionAuthenticationStage.ScopeRefresh upstreamScopeRefresh) {
        BindingCookieCodec bindingCodec = new BindingCookieCodec(PendingAuthorizationRecord.FIXED_TTL);
        Duration ttl = Duration.ofHours(1);

        LoginFlow loginFlow = new LoginFlow(authorization, pendingStore, bindingCodec, ORIGIN, PathParameterPolicy.REFUSE, ROOT_RETURN_TARGET,
                Clock.systemUTC());

        SessionAuthenticationStage sessionStage = stageLoginThroughFlow
                ? engineFreeSessionStage(binding, (returnUrl, scopes, cookieHeader, quotaKey, instant) -> {
            LoginFlow.LoginRedirect redirect = loginFlow.initiate(returnUrl, scopes, cookieHeader, quotaKey, instant);
            return new SessionAuthenticationStage.LoginChallenge(redirect.authorizationUrl(),
                    redirect.setCookieHeaders());
        })
                : engineFreeSessionStage(binding);

        CsrfDefence csrf = new CsrfDefence(Set.of(ORIGIN));

        StepUpCoordinator stepUp = new StepUpCoordinator(
                (session, challenge, instant) -> Optional.empty(),
                challenge -> {
                    throw new AssertionError("engine step-up must not be reached");
                },
                pendingStore, bindingCodec, ROOT_RETURN_TARGET, List.of(), Clock.systemUTC());

        SessionWidening widening = engineFreeSessionWidening(pendingStore, bindingCodec);
        CallbackEndpoint callback = new CallbackEndpoint((context, params) -> {
                    throw new AssertionError("engine exchange must not be reached");
                }, PASSING_ISSUER_CHECK, pendingStore, bindingCodec, binding, ttl, widening, new StepUpCompletionPage(ORIGIN),
                new StepUpResultVerifier(Clock.systemUTC(), Duration.ZERO));

        BackchannelLogoutEndpoint backchannel = new BackchannelLogoutEndpoint(new BackchannelLogoutReceiver(
                rawToken -> {
                    throw new AssertionError("engine verify must not be reached");
                },
                new LogoutTokenValidator(ORIGIN, "client", Duration.ofMinutes(2)), binding,
                new LogoutTokenReplayGuard(16)), binding);

        UserInfoEndpoint userInfo = new UserInfoEndpoint(binding,
                new ClaimAllowlistFilter(List.of("sub"), List.of("sub")),
                session -> Map.of("sub", session.sub()));

        LoginInitiationEndpoint login = new LoginInitiationEndpoint(loginFlow, binding, ORIGIN, PathParameterPolicy.REFUSE,
                engineFreeReturnTargetScopes());

        return new BffRuntime(sessionStage, csrf, stepUp, callback, () -> logoutEndpoint(binding), backchannel,
                userInfo, login, engineFreeStepUpEndpoint(widening, binding, stepUp), clientJwksEndpoint,
                gatewayJson(), sessionRelays, sessionHeld, quotaKeys, new UpstreamStepUp(binding,
                        upstreamScopeRefresh, NEVER_SATISFIED, STEP_UP_PATH, Clock.systemUTC()));
    }

    /**
     * A quota-key derivation that trusts no proxy: {@link #quotaKeysTrusting} over an empty
     * trusted-proxy list, so every request is keyed on its TCP peer.
     */
    private static PendingQuotaKeys untrustingQuotaKeys() {
        return quotaKeysTrusting(List.of());
    }

    /**
     * A quota-key derivation over {@code trustedProxies}: a {@link TcpPeerGate} and a
     * {@link ForwardedHeaderResolver} built from that list and {@link SecurityConfiguration#defaults()}.
     * It is not the producer's derivation: only the trusted-proxy list is the fixture's input, and the
     * security configuration is always the defaults.
     */
    private static PendingQuotaKeys quotaKeysTrusting(List<String> trustedProxies) {
        return new PendingQuotaKeys(new TcpPeerGate(trustedProxies), new ForwardedHeaderResolver(
                ForwardedResolverConfig.builder().trustedProxies(Set.copyOf(trustedProxies))
                        .securityConfig(SecurityConfiguration.defaults()).build(),
                new SecurityEventCounter()));
    }

    /**
     * The serializer every edge fixture hands the edge and the runtime: the production class over a
     * mapper of its own, so a fixture renders its JSON bodies exactly as the gateway does. Public because
     * {@code edge.relay.WebSocketRelayStageTest} uses it from outside this package.
     */
    public static GatewayJson gatewayJson() {
        return new GatewayJson(new ObjectMapper());
    }

    /**
     * The session stage for the engine-free fixtures. Both refresh seams hand the session back
     * unchanged, so a session short of a needed scope is never refreshed into one that carries it; the
     * login and widening seams answer fixed, distinguishable redirect targets instead of reaching the
     * engine; and the stage names {@link #STEP_UP_PATH} on a {@code 403}, the path {@link #fullOidc()}
     * reserves.
     */
    private static SessionAuthenticationStage engineFreeSessionStage(SessionBinding binding) {
        return engineFreeSessionStage(binding, (returnUrl, scopes, cookieHeader, quotaKey, instant) ->
                new SessionAuthenticationStage.LoginChallenge(LOGIN_CHALLENGE_LOCATION, List.of()));
    }

    /** As {@link #engineFreeSessionStage(SessionBinding)}, with the navigation-login seam the caller supplies. */
    private static SessionAuthenticationStage engineFreeSessionStage(SessionBinding binding,
            SessionAuthenticationStage.LoginInitiation login) {
        return new SessionAuthenticationStage(binding,
                (session, cookieHeader, instant) -> SessionAuthenticationStage.RefreshResult.mediate(
                        new SessionBinding.BoundSession(session, List.of())),
                UNCHANGED_SCOPE_REFRESH,
                login,
                (live, returnUrl, neededScopes, cookieHeader, quotaKey, instant) ->
                        new SessionAuthenticationStage.LoginChallenge(WIDENING_CHALLENGE_LOCATION, List.of()),
                untrustingQuotaKeys(),
                SessionAuthenticationStage.OnFailure.REAUTHENTICATE,
                STEP_UP_PATH,
                Clock.systemUTC());
    }

    /**
     * The step-up endpoint for the engine-free fixtures, over the runtime's one {@link SessionWidening}.
     * Its return-target resolver maps every target to the empty scope set, which every granted set
     * covers, so a live-session request always takes the direct redirect and the widening seam — which
     * throws — is never reached. Its upstream-signalled trigger judges provenance by the
     * gateway-origin-trusting defence production hands it, re-drives an authentication context through
     * {@code stepUp}, and lands on a completion page for the fixture's origin.
     */
    private static StepUpEndpoint engineFreeStepUpEndpoint(SessionWidening widening, SessionBinding binding,
            StepUpCoordinator stepUp) {
        return new StepUpEndpoint(widening, binding, engineFreeReturnTargetScopes(), ORIGIN, PathParameterPolicy.REFUSE, ROOT_RETURN_TARGET,
                new CsrfDefence(Set.of(ORIGIN)).withGatewayOrigin(ORIGIN), stepUp, new StepUpCompletionPage(ORIGIN));
    }

    /**
     * The login-initiation scope resolver for the engine-free fixtures: an empty route table and empty
     * {@code oidc.scopes}, because no path these fixtures drive ever reaches the engine that would
     * consume a resolved scope set.
     */
    private static ReturnTargetScopes engineFreeReturnTargetScopes() {
        return new ReturnTargetScopes(new RouteTable(List.of()), ORIGIN, PathParameterPolicy.REFUSE, List.of());
    }

    /**
     * The session widening the callback's interactive re-drive goes through, over the fixture's own
     * pending store and binding-cookie codec. No path these fixtures drive lands on a widening pending
     * record, so its authorization seam must never be reached.
     */
    private static SessionWidening engineFreeSessionWidening(PendingAuthorizationStore pendingStore,
            BindingCookieCodec bindingCodec) {
        return new SessionWidening((scopes, silent) -> {
            throw new AssertionError("engine widening authorize must not be reached");
        }, pendingStore, bindingCodec, ORIGIN, PathParameterPolicy.REFUSE, ROOT_RETURN_TARGET, Clock.systemUTC());
    }

    private static LogoutEndpoint logoutEndpoint(SessionBinding binding) {
        EndSessionFlow endSessionFlow = new EndSessionFlow(
                new PostLogoutRedirectValidator(Set.of(ORIGIN + LOGOUT_RETURN_PATH)));
        RpInitiatedLogout rpInitiatedLogout = new RpInitiatedLogout(endSessionFlow, session -> {
                }, () -> Optional.of("https://idp.example.com/logout"), ORIGIN + LOGOUT_RETURN_PATH, "/",
                Duration.ofMinutes(1));
        return new LogoutEndpoint(rpInitiatedLogout, binding, new CsrfDefence(Set.of(ORIGIN)), LOGOUT_PATH);
    }

    private static Route sessionRoute() {
        return ConfigFixtures.route(SESSION_ROUTE_ID, "/s")
                .effectiveAuth(AuthConfig.builder().require(Require.SESSION).build())
                .upstream(new ResolvedUpstream("https", "s.example", 443, ""))
                .build();
    }
}
