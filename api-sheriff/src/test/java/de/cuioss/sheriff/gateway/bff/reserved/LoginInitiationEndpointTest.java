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
package de.cuioss.sheriff.gateway.bff.reserved;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;


import de.cuioss.sheriff.gateway.bff.login.LoginFlow;
import de.cuioss.sheriff.gateway.bff.login.LoginFlow.AuthorizationInitiation;
import de.cuioss.sheriff.gateway.bff.login.ReturnTargetScopes;
import de.cuioss.sheriff.gateway.bff.pending.BindingCookieCodec;
import de.cuioss.sheriff.gateway.bff.pending.InMemoryPendingAuthorizationStore;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord;
import de.cuioss.sheriff.gateway.bff.reserved.LoginInitiationEndpoint.LoginInitiationOutcome;
import de.cuioss.sheriff.gateway.bff.session.InMemorySessionStore;
import de.cuioss.sheriff.gateway.bff.session.ServerSessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionCookieCodec;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.MatchConfig;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.http.PathParameterPolicy;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.gateway.routing.RouteTable;
import de.cuioss.sheriff.token.client.flow.AuthorizationCodeFlow;
import de.cuioss.sheriff.token.client.flow.FlowContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link LoginInitiationEndpoint}: the login-initiation reserved endpoint. The
 * security-relevant contracts under test are that an unauthenticated caller is driven into the D5
 * auth-code flow (binding cookie set, engine authorization reached) and returns to the same-origin-
 * validated return URL; that an off-origin, schema-relative, or unparseable {@code returnUrl} can
 * never become the redirect location (never an open redirect) on either path; and — the explicitly
 * defined behaviour — that an already-authenticated caller short-circuits straight to the validated
 * return URL <em>without</em> a fresh auth-code flow (no engine authorization, no pending record, no
 * binding cookie).
 * <p>
 * The endpoint is framework-agnostic, so it is exercised with the real {@link LoginFlow} over a
 * hand-built {@link AuthorizationInitiation} seam (a counter proves whether the fresh flow ran), a
 * real {@link InMemorySessionStore}, and the real {@link SessionCookieCodec} — no container, no live
 * IdP, no test double framework.
 */
class LoginInitiationEndpointTest {

    private static final Instant T0 = Instant.parse("2026-07-23T10:00:00Z");
    private static final Duration SESSION_TTL = Duration.ofHours(8);
    private static final String GATEWAY_ORIGIN = "https://gw.example.com";
    private static final String AUTHORIZATION_URL = "https://idp.example.com/authorize?client_id=api-sheriff";
    private static final String SESSION_ID = "internal-session-1";
    /** The opaque value the session cookie carries — never the session id. */
    private static final String COOKIE_HANDLE = "opaque-cookie-handle-1";
    private static final String SUBJECT = "user-sub-1";
    /** A configured {@code oidc.login.default_return_url} distinct from {@code /}. */
    private static final String CONFIGURED_DEFAULT = "/home";
    /** The configured {@code oidc.scopes} — what a login with no route-specific target requests. */
    private static final Set<String> OIDC_SCOPES = Set.of("openid", "profile");
    /** The {@code neededScopes} of the session route under {@code /dashboard}. */
    private static final Set<String> DASHBOARD_SCOPES = Set.of("openid", "profile", "dashboard:read");
    /** The request's quota key, the source a fresh login's pending record is counted under. */
    private static final String QUOTA_KEY = "192.0.2.10";
    private static final int PENDING_CAPACITY = 8;

    private InMemoryPendingAuthorizationStore pendingStore;
    private BindingCookieCodec bindingCodec;
    private InMemorySessionStore sessionStore;
    private SessionCookieCodec sessionCodec;
    private AtomicInteger authorizeCalls;
    private AtomicReference<Collection<String>> requestedScopes;
    private LoginFlow loginFlow;
    private LoginInitiationEndpoint endpoint;
    /** The transaction context every login of the fixture's seam carries. */
    private FlowContext flowContext;

    @BeforeEach
    void setUp() {
        pendingStore = new InMemoryPendingAuthorizationStore(PENDING_CAPACITY, _ -> {
        });
        bindingCodec = new BindingCookieCodec(PendingAuthorizationRecord.FIXED_TTL);
        flowContext = FlowContext.create(GATEWAY_ORIGIN + "/auth/callback");
        AuthorizationCodeFlow.AuthorizationRedirect redirect =
                new AuthorizationCodeFlow.AuthorizationRedirect(AUTHORIZATION_URL, flowContext);
        authorizeCalls = new AtomicInteger();
        requestedScopes = new AtomicReference<>();
        AuthorizationInitiation authorization = scopes -> {
            authorizeCalls.incrementAndGet();
            requestedScopes.set(scopes);
            return redirect;
        };
        loginFlow = new LoginFlow(authorization, pendingStore, bindingCodec, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, CONFIGURED_DEFAULT,
                Clock.fixed(T0, ZoneOffset.UTC));

        // The idle timeout equals the absolute lifetime, so it is not in play in these cases.
        sessionStore = new InMemorySessionStore(16, SESSION_TTL, Integer.MAX_VALUE, sessionId -> {
        });
        sessionCodec = new SessionCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME, SESSION_TTL);
        endpoint = new LoginInitiationEndpoint(loginFlow, new ServerSessionBinding(sessionStore, sessionCodec),
                GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, returnTargetScopes());
    }

    /** A route table with one {@code require: session} route under {@code /dashboard}. */
    private static ReturnTargetScopes returnTargetScopes() {
        Route dashboard = Route.builder()
                .id("dashboard")
                .match(MatchConfig.builder().pathPrefix("/dashboard").build())
                .effectiveAuth(AuthConfig.builder().require(Require.SESSION).build())
                .effectiveAllowedMethods(Set.of(HttpMethod.GET))
                .upstream(new ResolvedUpstream("https", "dashboard.example", 443, ""))
                .neededScopes(DASHBOARD_SCOPES)
                .build();
        return new ReturnTargetScopes(new RouteTable(List.of(dashboard)), GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, OIDC_SCOPES);
    }

    /** Creates a live session and returns the request {@code Cookie} header that resolves it. */
    private String liveSessionCookie() {
        SessionRecord session = SessionRecord.builder()
                .sessionId(SESSION_ID)
                .accessToken("raw-access-token")
                .idToken("raw-id-token")
                .sub(SUBJECT)
                .expiresAt(T0.plus(SESSION_TTL))
                .acr(null)
                .authTime(null)
                .build();
        sessionStore.create(session, COOKIE_HANDLE, T0);
        return sessionCodec.toSetCookieHeader(COOKIE_HANDLE).split(";", 2)[0];
    }

    /** Fills the pending store to its capacity with live records of other sources. */
    private void fillPendingStore() {
        for (int i = 0; i < PENDING_CAPACITY; i++) {
            pendingStore.store(PendingAuthorizationRecord.create(FlowContext.create(GATEWAY_ORIGIN + "/auth/callback"),
                    "/held", OIDC_SCOPES, "203.0.113." + i, T0), T0);
        }
    }

    /** Consumes the pending record bound by the binding cookie the fresh flow set. */
    private PendingAuthorizationRecord consumeBoundRecord(LoginInitiationOutcome outcome) {
        String cookie = outcome.setCookieHeaders().getFirst().split(";", 2)[0];
        List<BindingCookieCodec.Binding> bindings = bindingCodec.readBindings(cookie);
        assertEquals(1, bindings.size(), "a fresh login sets one binding cookie carrying the record id");
        return pendingStore.consume(bindings.getFirst().recordId(), flowContext.state(), T0).orElseThrow();
    }

    @Nested
    @DisplayName("Unauthenticated caller (drives the auth-code flow)")
    class Unauthenticated {

        @Test
        @DisplayName("Should redirect to the engine authorization URL and set the binding cookie")
        void shouldDriveAuthCodeFlow() {
            LoginInitiationOutcome outcome = endpoint.initiate("/dashboard", null, QUOTA_KEY, T0);

            assertEquals(302, outcome.status());
            assertTrue(outcome.isRedirect());
            assertEquals(AUTHORIZATION_URL, outcome.location(), "the URL comes from the engine, unchanged");
            assertEquals(1, authorizeCalls.get(), "the fresh auth-code flow was driven exactly once");
            assertEquals(1, outcome.setCookieHeaders().size());
            assertTrue(outcome.setCookieHeaders().getFirst().startsWith(BindingCookieCodec.COOKIE_NAME + "="));
        }

        @Test
        @DisplayName("Should return to the same-origin-validated return URL after the callback")
        void shouldRecordSameOriginReturnUrl() {
            LoginInitiationOutcome outcome = endpoint.initiate("/dashboard", null, QUOTA_KEY, T0);

            assertEquals("/dashboard", consumeBoundRecord(outcome).returnUrl());
        }

        @ParameterizedTest(name = "off-origin returnUrl \"{0}\" falls back to the configured default")
        @ValueSource(strings = {"https://evil.example.com/app", "//evil.example.com", "javascript:alert(1)"})
        @DisplayName("Should fall back to the configured default for an off-origin return URL (never an open redirect)")
        void shouldRejectOffOriginReturnUrl(String returnUrl) {
            LoginInitiationOutcome outcome = endpoint.initiate(returnUrl, null, QUOTA_KEY, T0);

            assertEquals(CONFIGURED_DEFAULT, consumeBoundRecord(outcome).returnUrl());
        }

        @Test
        @DisplayName("Should fall back to the configured default when no return URL is supplied")
        void shouldFallBackForNullReturnUrl() {
            LoginInitiationOutcome outcome = endpoint.initiate(null, null, QUOTA_KEY, T0);

            assertEquals(CONFIGURED_DEFAULT, consumeBoundRecord(outcome).returnUrl());
        }

        @Test
        @DisplayName("Should request the needed scopes of the authenticated route the return target lands on")
        void shouldRequestTargetRouteScopes() {
            endpoint.initiate("/dashboard/reports?range=week", null, QUOTA_KEY, T0);

            assertEquals(DASHBOARD_SCOPES, Set.copyOf(requestedScopes.get()),
                    "the fresh login requests what the landing route needs");
        }

        @ParameterizedTest(name = "return target \"{0}\" requests oidc.scopes only")
        @ValueSource(strings = {"/unrouted", "https://evil.example.com/dashboard"})
        @DisplayName("Should request oidc.scopes only for a target that lands on no authenticated route")
        void shouldRequestOidcScopesForUnauthenticatedTarget(String returnUrl) {
            endpoint.initiate(returnUrl, null, QUOTA_KEY, T0);

            assertEquals(OIDC_SCOPES, Set.copyOf(requestedScopes.get()));
        }

        @Test
        @DisplayName("Should request oidc.scopes only when no return URL is supplied")
        void shouldRequestOidcScopesForAbsentTarget() {
            endpoint.initiate(null, null, QUOTA_KEY, T0);

            assertEquals(OIDC_SCOPES, Set.copyOf(requestedScopes.get()));
        }

        @Test
        @DisplayName("Should treat an expired session as unauthenticated and drive a fresh flow")
        void shouldTreatExpiredSessionAsUnauthenticated() {
            String cookie = liveSessionCookie();

            LoginInitiationOutcome outcome = endpoint.initiate("/dashboard", cookie, QUOTA_KEY,
                    T0.plus(SESSION_TTL).plusSeconds(1));

            assertEquals(AUTHORIZATION_URL, outcome.location(), "an expired session cannot short-circuit");
            assertEquals(1, authorizeCalls.get());
        }

        @Test
        @DisplayName("Should count the fresh login's pending record under the request's quota key")
        void shouldRecordQuotaKey() {
            LoginInitiationOutcome outcome = endpoint.initiate("/dashboard", null, QUOTA_KEY, T0);

            assertEquals(QUOTA_KEY, consumeBoundRecord(outcome).quotaKey());
        }
    }

    /**
     * The runtime binds the seam to {@code ScopedEngineFlows.authorize}, which pushes the request and
     * raises every refusal — no pushed-authorization-request endpoint, a request the engine cannot
     * form, a push that failed — as the {@code 502} event before anything is stored. The endpoint lets it
     * propagate, so the edge answers {@code 502} and the browser gets no redirect and no binding cookie.
     */
    @Nested
    @DisplayName("Refused push (502)")
    class RefusedPush {

        private LoginInitiationEndpoint refusing(String reason, AtomicInteger seamCalls) {
            LoginFlow refusingFlow = new LoginFlow(scopes -> {
                seamCalls.incrementAndGet();
                throw new GatewayException(EventType.UPSTREAM_ERROR,
                        "Pushed authorization request refused (" + reason + ")");
            }, pendingStore, bindingCodec, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, CONFIGURED_DEFAULT, Clock.fixed(T0, ZoneOffset.UTC));
            return new LoginInitiationEndpoint(refusingFlow, new ServerSessionBinding(sessionStore, sessionCodec),
                    GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, returnTargetScopes());
        }

        @ParameterizedTest(name = "refusal reason {0}")
        @ValueSource(strings = {"no-par-endpoint", "invalid-request", "push-failed"})
        @DisplayName("Should propagate the 502 refusal, store no pending record and mint no binding cookie")
        void shouldPropagateTheRefusal(String reason) {
            AtomicInteger seamCalls = new AtomicInteger();
            LoginInitiationEndpoint refusingEndpoint = refusing(reason, seamCalls);

            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> refusingEndpoint.initiate("/dashboard", null, QUOTA_KEY, T0),
                    "the refusal replaces the redirect, so no Set-Cookie is returned");

            assertAll("a refused push at login initiation",
                    () -> assertEquals(EventType.UPSTREAM_ERROR, thrown.getEventType()),
                    () -> assertEquals(502, thrown.getEventType().httpStatus()),
                    () -> assertEquals("Pushed authorization request refused (" + reason + ")", thrown.getMessage(),
                            "the refusal the callers handled before reaches the edge unchanged"),
                    () -> assertEquals(1, seamCalls.get(), "the push was attempted once"),
                    () -> assertEquals(0, pendingStore.size(), "no login is left half-started"));
        }

        @Test
        @DisplayName("Should still short-circuit a live session without reaching the refusing seam (matched control)")
        void shouldShortCircuitALiveSession() {
            AtomicInteger seamCalls = new AtomicInteger();
            LoginInitiationEndpoint refusingEndpoint = refusing("push-failed", seamCalls);
            String cookie = liveSessionCookie();

            LoginInitiationOutcome outcome = refusingEndpoint.initiate("/dashboard", cookie, QUOTA_KEY, T0);

            assertEquals(302, outcome.status(), "the refusal above is the push's, not the endpoint's");
            assertEquals(0, seamCalls.get(), "an authenticated caller never reaches the push");
        }
    }

    @Nested
    @DisplayName("Saturated pending store (refused with 503)")
    class SaturatedStore {

        @Test
        @DisplayName("Should raise PENDING_AUTHORIZATION_SATURATED, store no pending record and mint no binding cookie")
        void shouldRefuseFreshLoginWhenSaturated() {
            fillPendingStore();

            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> endpoint.initiate("/dashboard", null, QUOTA_KEY, T0),
                    "the refusal replaces the redirect, so no binding cookie is minted");

            assertEquals(EventType.PENDING_AUTHORIZATION_SATURATED, thrown.getEventType());
            assertEquals(503, thrown.getEventType().httpStatus(), "the edge answers the refusal 503");
            assertEquals(PENDING_CAPACITY, pendingStore.size(), "no pending record was stored for the refused login");
            assertEquals(1, authorizeCalls.get(), "the refusal follows the pushed authorization request");
        }

        @Test
        @DisplayName("Should still short-circuit a live session while the store is saturated (matched control)")
        void shouldShortCircuitLiveSessionWhenSaturated() {
            fillPendingStore();
            String cookie = liveSessionCookie();

            LoginInitiationOutcome outcome = endpoint.initiate("/dashboard", cookie, QUOTA_KEY, T0);

            assertEquals("/dashboard", outcome.location(), "a live session stores no record, so it is never refused");
            assertTrue(outcome.setCookieHeaders().isEmpty());
        }
    }

    @Nested
    @DisplayName("Already-authenticated caller (short-circuit, no fresh flow)")
    class AlreadyAuthenticated {

        @Test
        @DisplayName("Should redirect straight to the validated return URL without a fresh auth-code flow")
        void shouldShortCircuitToReturnUrl() {
            String cookie = liveSessionCookie();

            LoginInitiationOutcome outcome = endpoint.initiate("/dashboard", cookie, QUOTA_KEY, T0);

            assertEquals(302, outcome.status());
            assertEquals("/dashboard", outcome.location(), "a live session lands straight on the return URL");
            assertEquals(0, authorizeCalls.get(), "no fresh auth-code flow is driven for an authenticated caller");
            assertTrue(outcome.setCookieHeaders().isEmpty(), "no binding cookie — there is no new login transaction");
        }

        /**
         * A return URL is a path the browser will request, so a matrix parameter in it follows the
         * gateway-wide profile: every gateway but a {@code lenient} one would answer the request
         * {@code 400}. The spellings are literals on purpose.
         */
        @ParameterizedTest(name = "returnUrl \"{0}\" falls back unless the gateway admits path parameters")
        @ValueSource(strings = {"/app;jsessionid=0A1B/page", "/app%3Bv=1/page", "/app%3bv=1/page?x=1",
                "https://gw.example.com/app;v=1"})
        @DisplayName("Should follow the gateway policy for a matrix parameter on the short-circuit")
        void shouldFollowTheGatewayPolicyForAMatrixParameterOnShortCircuit(String returnUrl) {
            String cookie = liveSessionCookie();
            LoginInitiationEndpoint admitting = new LoginInitiationEndpoint(loginFlow,
                    new ServerSessionBinding(sessionStore, sessionCodec), GATEWAY_ORIGIN, PathParameterPolicy.ADMIT,
                    returnTargetScopes());

            LoginInitiationOutcome refused = endpoint.initiate(returnUrl, cookie, QUOTA_KEY, T0);
            LoginInitiationOutcome admitted = admitting.initiate(returnUrl, cookie, QUOTA_KEY, T0);

            assertAll(returnUrl,
                    () -> assertEquals(CONFIGURED_DEFAULT, refused.location(),
                            "a gateway that answers the ';' 400 never sends the browser there"),
                    () -> assertEquals(returnUrl, admitted.location(),
                            "a lenient gateway serves the path, so the live session lands on it"),
                    () -> assertEquals(0, authorizeCalls.get(), "neither answer drives a fresh flow"));
        }

        @ParameterizedTest(name = "off-origin returnUrl \"{0}\" is refused on the short-circuit too")
        @ValueSource(strings = {"https://evil.example.com", "//evil.example.com", "not a uri"})
        @DisplayName("Should refuse an off-origin return URL on the short-circuit (never an open redirect)")
        void shouldRejectOffOriginReturnUrlOnShortCircuit(String returnUrl) {
            String cookie = liveSessionCookie();

            LoginInitiationOutcome outcome = endpoint.initiate(returnUrl, cookie, QUOTA_KEY, T0);

            assertEquals(CONFIGURED_DEFAULT, outcome.location(), "an off-origin target can never be the location");
            assertEquals(0, authorizeCalls.get());
        }

        @Test
        @DisplayName("Should fall back to the configured default when no return URL is supplied")
        void shouldFallBackForNullReturnUrl() {
            String cookie = liveSessionCookie();

            LoginInitiationOutcome outcome = endpoint.initiate(null, cookie, QUOTA_KEY, T0);

            assertEquals(CONFIGURED_DEFAULT, outcome.location());
        }
    }

    @Nested
    @DisplayName("Argument contract")
    class ArgumentContract {

        @Test
        @DisplayName("Should reject a null reference instant")
        void shouldRejectNullNow() {
            assertThrows(NullPointerException.class, () -> endpoint.initiate("/dashboard", null, QUOTA_KEY, null));
        }

        @Test
        @DisplayName("Should reject a null quota key before any flow is driven")
        void shouldRejectNullQuotaKey() {
            assertThrows(NullPointerException.class, () -> endpoint.initiate("/dashboard", null, null, T0));
            assertEquals(0, authorizeCalls.get(), "no authorization request is pushed without a quota key");
        }

        @Test
        @DisplayName("Should reject an absent return-target scope resolver")
        void shouldRejectNullReturnTargetScopes() {
            ServerSessionBinding binding = new ServerSessionBinding(sessionStore, sessionCodec);

            assertThrows(NullPointerException.class,
                    () -> new LoginInitiationEndpoint(loginFlow, binding, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, null));
        }
    }
}
