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

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;


import de.cuioss.sheriff.gateway.bff.challenge.UpstreamChallenge;
import de.cuioss.sheriff.gateway.bff.challenge.UpstreamDecision;
import de.cuioss.sheriff.gateway.bff.challenge.UpstreamStepUp;
import de.cuioss.sheriff.gateway.bff.csrf.CsrfDefence;
import de.cuioss.sheriff.gateway.bff.login.ReturnTargetScopes;
import de.cuioss.sheriff.gateway.bff.login.SessionWidening;
import de.cuioss.sheriff.gateway.bff.pending.BindingCookieCodec;
import de.cuioss.sheriff.gateway.bff.pending.InMemoryPendingAuthorizationStore;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord.Widening;
import de.cuioss.sheriff.gateway.bff.refresh.StepUpCoordinator;
import de.cuioss.sheriff.gateway.bff.reserved.StepUpEndpoint.StepUpOutcome;
import de.cuioss.sheriff.gateway.bff.reserved.StepUpEndpoint.UpstreamTrigger;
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
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser.StepUpChallenge;
import de.cuioss.sheriff.token.client.flow.StepUpHandler;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link StepUpEndpoint}: the reserved step-up path. The security-relevant contracts under
 * test are that the endpoint serves a live session only (a request without one is answered {@code 401}
 * with no IdP redirect and no pending record), that an off-origin, schema-relative, backslash or
 * control-character return URL falls back to the configured default and so can never become a redirect
 * location, and that the decision between a direct redirect and a widening is taken against the
 * session's granted-scope set {@code S} — a direct {@code 302} when the target route's needed scopes lie
 * inside it, a silent widening for {@code S ∪ needed} otherwise. The upstream-signalled trigger is held to
 * more: it demands a same-origin navigation proof and a live session, reads its parameters again under
 * the challenge grammar, and lands on the completion page — {@code refused} for every refusal, a widening
 * or an RFC 9470 re-drive with the opener landing otherwise.
 * <p>
 * The endpoint is exercised with the real {@link SessionWidening} over a hand-built authorization seam
 * (a call list proves whether and how the widening ran), a real {@link InMemorySessionStore} and the
 * real {@link SessionCookieCodec} — no container, no live IdP, no test double framework.
 */
@EnableGeneratorController
@DisplayName("StepUpEndpoint — widens a live session for the route behind a return URL")
class StepUpEndpointTest {

    private static final Instant T0 = Instant.parse("2026-09-25T10:00:00Z");
    private static final Duration SESSION_TTL = Duration.ofHours(8);
    private static final String GATEWAY_ORIGIN = "https://gw.example.com";
    private static final String AUTHORIZATION_URL = "https://idp.example.com/authorize?client_id=api-sheriff";
    /** A configured {@code oidc.login.default_return_url} distinct from {@code /}. */
    private static final String CONFIGURED_DEFAULT = "/home";
    /** The configured {@code oidc.scopes} — what an unrouted target needs. */
    private static final Set<String> OIDC_SCOPES = Set.of("openid", "profile");
    /** The {@code neededScopes} of the session route under {@code /dashboard}. */
    private static final Set<String> DASHBOARD_SCOPES = Set.of("openid", "profile", "dashboard:read");
    /** The request's quota key, the source a widening's pending record is counted under. */
    private static final String QUOTA_KEY = "192.0.2.10";
    private static final int PENDING_CAPACITY = 8;
    private static final String STEP_UP_AUTHORIZATION_URL =
            "https://idp.example.com/authorize?client_id=api-sheriff&request_uri=step-up";
    /** The provenance of a same-origin hidden iframe navigation — the upstream trigger's proof. */
    private static final CsrfDefence.FetchMetadata IFRAME_NAVIGATION =
            new CsrfDefence.FetchMetadata("same-origin", "navigate", "iframe", null);

    /** One widening-seam call: the scope set it was asked for and whether it was silent. */
    private record SeamCall(Collection<String> scopes, boolean silent) {
    }

    private InMemoryPendingAuthorizationStore pendingStore;
    private BindingCookieCodec bindingCodec;
    private InMemorySessionStore sessionStore;
    private SessionCookieCodec sessionCodec;
    private ServerSessionBinding sessionBinding;
    private List<SeamCall> seamCalls;
    private SessionWidening sessionWidening;
    private CsrfDefence stepUpDefence;
    /** Whether the step-up coordinator's silent-satisfaction seam reports the challenge as already met. */
    private boolean alreadySatisfied;
    /**
     * Whether the widening and step-up authorization seams refuse the push, as the identity provider's
     * {@code 400 invalid_request} for an unknown or unassigned scope surfaces through the runtime.
     */
    private boolean pushRefused;
    private List<StepUpChallenge> stepUpInitiations;
    private StepUpCoordinator stepUpCoordinator;
    private StepUpCompletionPage completionPage;
    private StepUpEndpoint endpoint;
    /** The transaction context every widening of the fixture's seam carries. */
    private FlowContext wideningContext;
    /** The transaction context of the last RFC 9470 re-drive the fixture's coordinator built, if any. */
    private FlowContext stepUpContext;

    @BeforeEach
    void setUp() {
        pendingStore = new InMemoryPendingAuthorizationStore(PENDING_CAPACITY, _ -> {
        });
        bindingCodec = new BindingCookieCodec(PendingAuthorizationRecord.FIXED_TTL);
        wideningContext = FlowContext.create(GATEWAY_ORIGIN + "/auth/callback");
        AuthorizationCodeFlow.AuthorizationRedirect redirect =
                new AuthorizationCodeFlow.AuthorizationRedirect(AUTHORIZATION_URL, wideningContext);
        seamCalls = new ArrayList<>();
        pushRefused = false;
        sessionWidening = new SessionWidening((scopes, silent) -> {
            seamCalls.add(new SeamCall(scopes, silent));
            if (pushRefused) {
                throw pushRefusal();
            }
            return redirect;
        }, pendingStore, bindingCodec, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, CONFIGURED_DEFAULT, Clock.fixed(T0, ZoneOffset.UTC));
        // The idle timeout equals the absolute lifetime, so it is not in play in these cases.
        sessionStore = new InMemorySessionStore(16, SESSION_TTL, Integer.MAX_VALUE, sessionId -> {
        });
        sessionCodec = new SessionCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME, SESSION_TTL);
        sessionBinding = new ServerSessionBinding(sessionStore, sessionCodec);
        stepUpDefence = new CsrfDefence(Set.of()).withGatewayOrigin(GATEWAY_ORIGIN);
        alreadySatisfied = false;
        stepUpInitiations = new ArrayList<>();
        stepUpCoordinator = new StepUpCoordinator(
                (session, challenge, now) -> alreadySatisfied ? Optional.of(session) : Optional.empty(),
                challenge -> {
                    stepUpInitiations.add(challenge);
                    if (pushRefused) {
                        throw pushRefusal();
                    }
                    stepUpContext = FlowContext.create(GATEWAY_ORIGIN + "/auth/callback");
                    return new StepUpHandler.StepUpRequest(STEP_UP_AUTHORIZATION_URL, stepUpContext);
                }, pendingStore, bindingCodec, CONFIGURED_DEFAULT, OIDC_SCOPES, Clock.fixed(T0, ZoneOffset.UTC));
        completionPage = new StepUpCompletionPage(GATEWAY_ORIGIN);
        endpoint = new StepUpEndpoint(sessionWidening, sessionBinding, returnTargetScopes(), GATEWAY_ORIGIN, PathParameterPolicy.REFUSE,
                CONFIGURED_DEFAULT, stepUpDefence, stepUpCoordinator, completionPage);
    }

    /**
     * The {@code 502} refusal the runtime's push seam raises for a pushed request the identity provider
     * refused — the shape of {@code ScopedEngineFlows}' refusal, whose message names the reason only.
     */
    private static GatewayException pushRefusal() {
        return new GatewayException(EventType.UPSTREAM_ERROR, "Pushed authorization request refused (push-failed)");
    }

    /** The session record the cookie resolves now — the snapshot a refusal must leave unchanged. */
    private SessionRecord liveSession(String cookie) {
        return sessionBinding.resolve(cookie, T0).orElseThrow();
    }

    /** A route table with the one {@linkplain #dashboardRoute() dashboard route}. */
    private static ReturnTargetScopes returnTargetScopes() {
        return new ReturnTargetScopes(new RouteTable(List.of(dashboardRoute())), GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, OIDC_SCOPES);
    }

    /** The {@code require: session} route under {@code /dashboard}. */
    private static Route dashboardRoute() {
        return Route.builder()
                .id("dashboard")
                .match(MatchConfig.builder().pathPrefix("/dashboard").build())
                .effectiveAuth(AuthConfig.builder().require(Require.SESSION).build())
                .effectiveAllowedMethods(Set.of(HttpMethod.GET))
                .upstream(new ResolvedUpstream("https", "dashboard.example", 443, ""))
                .neededScopes(DASHBOARD_SCOPES)
                .build();
    }

    /**
     * Creates a live session with the given active and granted sets and returns the request
     * {@code Cookie} header that resolves it.
     */
    private String liveSessionCookie(Set<String> active, Set<String> granted) {
        String sessionId = SessionRecord.newSessionId();
        SessionRecord session = SessionRecord.builder()
                .sessionId(sessionId)
                .accessToken(Generators.letterStrings(16, 32).next())
                .idToken(Generators.letterStrings(16, 32).next())
                .sub(Generators.letterStrings(8, 16).next())
                .expiresAt(T0.plus(SESSION_TTL))
                .activeScopes(active)
                .grantedScopes(granted)
                .build();
        // The cookie carries an opaque handle of its own, never the session id.
        String cookieHandle = Generators.letterStrings(32, 43).next();
        sessionStore.create(session, cookieHandle, T0);
        return sessionCodec.toSetCookieHeader(cookieHandle).split(";", 2)[0];
    }

    private String liveSessionCookie(Set<String> granted) {
        return liveSessionCookie(granted, granted);
    }

    /** Consumes the pending record bound by the binding cookie the widening set. */
    private PendingAuthorizationRecord consumeBoundRecord(StepUpOutcome outcome) {
        String cookie = outcome.setCookieHeaders().getFirst().split(";", 2)[0];
        List<BindingCookieCodec.Binding> bindings = bindingCodec.readBindings(cookie);
        assertEquals(1, bindings.size(), "a widening sets one binding cookie carrying the record id");
        String recordId = bindings.getFirst().recordId();
        return pendingStore.consume(recordId, wideningContext.state(), T0)
                .or(() -> stepUpContext == null ? Optional.empty()
                        : pendingStore.consume(recordId, stepUpContext.state(), T0))
                .orElseThrow();
    }

    @Nested
    @DisplayName("Live-session guard")
    class LiveSessionGuard {

        @Test
        @DisplayName("Should answer 401 problem+json without an IdP redirect when no session cookie is sent")
        void shouldAnswer401WithoutSession() {
            StepUpOutcome outcome = endpoint.handle("/dashboard", null, QUOTA_KEY, T0);

            assertAll("the no-session answer",
                    () -> assertEquals(401, outcome.status()),
                    () -> assertFalse(outcome.isRedirect(), "never a redirect — there is nothing to widen"),
                    () -> assertNull(outcome.location()),
                    () -> assertEquals("application/problem+json", outcome.headers().get("Content-Type")),
                    () -> assertEquals("no-store", outcome.headers().get("Cache-Control")),
                    () -> assertEquals(401, outcome.body().get("status")),
                    () -> assertTrue(outcome.setCookieHeaders().isEmpty(), "no binding cookie is minted"),
                    () -> assertTrue(seamCalls.isEmpty(),
                            "no authorization request is built, so no pending record is persisted"));
        }

        @Test
        @DisplayName("Should answer 401 for a cookie that resolves to no live session")
        void shouldAnswer401ForUnknownSession() {
            String unknown = sessionCodec.toSetCookieHeader(SessionRecord.newSessionId()).split(";", 2)[0];

            StepUpOutcome outcome = endpoint.handle("/dashboard", unknown, QUOTA_KEY, T0);

            assertEquals(401, outcome.status());
            assertTrue(seamCalls.isEmpty());
        }

        @Test
        @DisplayName("Should answer 401 for an expired session")
        void shouldAnswer401ForExpiredSession() {
            String cookie = liveSessionCookie(OIDC_SCOPES);

            StepUpOutcome outcome = endpoint.handle("/dashboard", cookie, QUOTA_KEY,
                    T0.plus(SESSION_TTL).plusSeconds(1));

            assertEquals(401, outcome.status(), "an expired session cannot be widened");
            assertTrue(seamCalls.isEmpty());
        }
    }

    @Nested
    @DisplayName("Return-URL guard (never an open redirect)")
    class ReturnUrlGuard {

        @ParameterizedTest(name = "off-origin return URL \"{0}\" falls back to the configured default")
        @ValueSource(strings = {"https://evil.example.com/dashboard", "//evil.example.com/dashboard",
                "/\\evil.example.com/dashboard", "/\t/evil.example.com/dashboard", "javascript:alert(1)", " "})
        @DisplayName("Should fall back to the configured default for a cross-origin, smuggled or blank target")
        void shouldFallBackForOffOrigin(String returnUrl) {
            String cookie = liveSessionCookie(OIDC_SCOPES);

            StepUpOutcome outcome = endpoint.handle(returnUrl, cookie, QUOTA_KEY, T0);

            assertEquals(302, outcome.status());
            assertEquals(CONFIGURED_DEFAULT, outcome.location(),
                    "an off-origin target can never become the location, and the default needs no widening");
            assertTrue(seamCalls.isEmpty(), "the off-origin target's route is never widened for");
        }

        /**
         * A return URL is a path the browser will request, so a matrix parameter in it follows the
         * gateway-wide profile: every gateway but a {@code lenient} one would answer the request
         * {@code 400}. The spellings are literals on purpose.
         */
        @ParameterizedTest(name = "return URL \"{0}\" falls back unless the gateway admits path parameters")
        @ValueSource(strings = {"/app;jsessionid=0A1B/page", "/app%3Bv=1/page", "/app%3bv=1/page?x=1",
                "https://gw.example.com/app;v=1"})
        @DisplayName("Should follow the gateway policy for a matrix parameter")
        void shouldFollowTheGatewayPolicyForAMatrixParameter(String returnUrl) {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            StepUpEndpoint admitting = new StepUpEndpoint(sessionWidening, sessionBinding,
                    new ReturnTargetScopes(new RouteTable(List.of(dashboardRoute())), GATEWAY_ORIGIN,
                            PathParameterPolicy.ADMIT, OIDC_SCOPES),
                    GATEWAY_ORIGIN, PathParameterPolicy.ADMIT, CONFIGURED_DEFAULT, stepUpDefence, stepUpCoordinator,
                    completionPage);

            StepUpOutcome refused = endpoint.handle(returnUrl, cookie, QUOTA_KEY, T0);
            StepUpOutcome admitted = admitting.handle(returnUrl, cookie, QUOTA_KEY, T0);

            assertAll(returnUrl,
                    () -> assertEquals(CONFIGURED_DEFAULT, refused.location(),
                            "a gateway that answers the ';' 400 never sends the browser there"),
                    () -> assertEquals(returnUrl, admitted.location(),
                            "a lenient gateway serves the path; no route covers it, so nothing is widened"),
                    () -> assertTrue(seamCalls.isEmpty(), "neither answer widens the session"));
        }

        @Test
        @DisplayName("Should fall back to the configured default when no return URL is supplied")
        void shouldFallBackForNull() {
            String cookie = liveSessionCookie(OIDC_SCOPES);

            StepUpOutcome outcome = endpoint.handle(null, cookie, QUOTA_KEY, T0);

            assertEquals(CONFIGURED_DEFAULT, outcome.location());
        }

        @Test
        @DisplayName("Should record the same-origin return URL verbatim on the widening pending record")
        void shouldRecordSameOriginTargetOnWidening() {
            String cookie = liveSessionCookie(OIDC_SCOPES);

            StepUpOutcome outcome = endpoint.handle("https://gw.example.com/dashboard?tab=a", cookie, QUOTA_KEY, T0);

            assertEquals("https://gw.example.com/dashboard?tab=a", consumeBoundRecord(outcome).returnUrl());
        }
    }

    @Nested
    @DisplayName("Needed scopes inside the granted set — straight back")
    class NeededInsideGranted {

        @Test
        @DisplayName("Should redirect straight to the target when its needed scopes are already granted")
        void shouldRedirectStraightBack() {
            String cookie = liveSessionCookie(DASHBOARD_SCOPES);

            StepUpOutcome outcome = endpoint.handle("/dashboard/reports", cookie, QUOTA_KEY, T0);

            assertAll("a direct 302, no widening",
                    () -> assertEquals(302, outcome.status()),
                    () -> assertEquals("/dashboard/reports", outcome.location()),
                    () -> assertTrue(outcome.setCookieHeaders().isEmpty(), "no binding cookie — no IdP round trip"),
                    () -> assertTrue(outcome.body().isEmpty()),
                    () -> assertTrue(seamCalls.isEmpty()));
        }

        @Test
        @DisplayName("Should decide on the granted set S, not the active set A — the route refreshes inside S")
        void shouldDecideOnGrantedNotActive() {
            String cookie = liveSessionCookie(OIDC_SCOPES, DASHBOARD_SCOPES);

            StepUpOutcome outcome = endpoint.handle("/dashboard", cookie, QUOTA_KEY, T0);

            assertEquals("/dashboard", outcome.location(),
                    "a scope inside S but outside A is obtained by the route's own refresh, never by a widening");
            assertTrue(seamCalls.isEmpty());
        }
    }

    @Nested
    @DisplayName("Needed scopes outside the granted set — silent widening")
    class NeededOutsideGranted {

        @Test
        @DisplayName("Should start a silent widening for the granted set united with the needed scopes")
        void shouldStartSilentWidening() {
            String cookie = liveSessionCookie(OIDC_SCOPES);

            StepUpOutcome outcome = endpoint.handle("/dashboard", cookie, QUOTA_KEY, T0);

            PendingAuthorizationRecord pending = consumeBoundRecord(outcome);
            Widening widening = pending.widening();
            assertAll("the widening redirect",
                    () -> assertEquals(302, outcome.status()),
                    () -> assertEquals(AUTHORIZATION_URL, outcome.location(), "the URL comes from the seam"),
                    () -> assertEquals(1, outcome.setCookieHeaders().size()),
                    () -> assertTrue(outcome.setCookieHeaders().getFirst()
                            .startsWith(BindingCookieCodec.COOKIE_NAME + "=")),
                    () -> assertEquals(1, seamCalls.size(), "exactly one authorization request"),
                    () -> assertTrue(seamCalls.getFirst().silent(), "the first attempt carries prompt=none"),
                    () -> assertEquals(DASHBOARD_SCOPES, Set.copyOf(seamCalls.getFirst().scopes()),
                            "S ∪ needed"),
                    () -> assertNotNull(widening, "a widening record, never a login record"),
                    () -> assertEquals(Widening.Attempt.SILENT, widening.attempt()),
                    () -> assertEquals("/dashboard", pending.returnUrl()),
                    () -> assertEquals(QUOTA_KEY, pending.quotaKey(), "counted under the request's quota key"));
        }

        @Test
        @DisplayName("Should keep every granted scope in the widening request, even one the route does not need")
        void shouldKeepGrantedScopesOutsideNeeded() {
            Set<String> granted = Set.of("openid", "profile", "email");
            String cookie = liveSessionCookie(granted);

            endpoint.handle("/dashboard", cookie, QUOTA_KEY, T0);

            assertEquals(Set.of("openid", "profile", "email", "dashboard:read"),
                    Set.copyOf(seamCalls.getFirst().scopes()),
                    "a request for less than S would narrow the live session on the callback");
        }
    }

    @Nested
    @DisplayName("Saturated pending store (refused with 503)")
    class SaturatedStore {

        @Test
        @DisplayName("Should raise PENDING_AUTHORIZATION_SATURATED after the push, store no record and set no cookie")
        void shouldRefuseWideningWhenSaturated() {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            for (int i = 0; i < PENDING_CAPACITY; i++) {
                pendingStore.store(PendingAuthorizationRecord.create(FlowContext.create(GATEWAY_ORIGIN + "/auth/callback"),
                        "/held", OIDC_SCOPES, "203.0.113." + i, T0), T0);
            }

            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> endpoint.handle("/dashboard", cookie, QUOTA_KEY, T0),
                    "the refusal replaces the redirect, so no binding cookie is set");

            assertEquals(EventType.PENDING_AUTHORIZATION_SATURATED, thrown.getEventType());
            assertEquals(503, thrown.getEventType().httpStatus());
            assertEquals(PENDING_CAPACITY, pendingStore.size(), "no widening record was stored");
            assertEquals(1, seamCalls.size(), "the refusal follows the pushed authorization request");
            assertTrue(sessionBinding.resolve(cookie, T0).isPresent(), "the live session is left as it was");
        }
    }

    @Nested
    @DisplayName("Argument contract")
    class ArgumentContract {

        @Test
        @DisplayName("Should reject a null reference instant")
        void shouldRejectNullNow() {
            assertThrows(NullPointerException.class, () -> endpoint.handle("/dashboard", null, QUOTA_KEY, null));
        }

        @Test
        @DisplayName("Should reject a null quota key")
        void shouldRejectNullQuotaKey() {
            assertThrows(NullPointerException.class, () -> endpoint.handle("/dashboard", null, null, T0));
        }

        @Test
        @DisplayName("Should reject an absent collaborator")
        void shouldRejectNullCollaborators() {
            ReturnTargetScopes scopes = returnTargetScopes();

            assertAll(
                    () -> assertThrows(NullPointerException.class, () -> new StepUpEndpoint(null, sessionBinding,
                            scopes, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, CONFIGURED_DEFAULT, stepUpDefence, stepUpCoordinator,
                            completionPage)),
                    () -> assertThrows(NullPointerException.class, () -> new StepUpEndpoint(sessionWidening, null,
                            scopes, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, CONFIGURED_DEFAULT, stepUpDefence, stepUpCoordinator,
                            completionPage)),
                    () -> assertThrows(NullPointerException.class, () -> new StepUpEndpoint(sessionWidening,
                            sessionBinding, null, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, CONFIGURED_DEFAULT, stepUpDefence,
                            stepUpCoordinator, completionPage)),
                    () -> assertThrows(NullPointerException.class, () -> new StepUpEndpoint(sessionWidening,
                            sessionBinding, scopes, null, PathParameterPolicy.REFUSE, CONFIGURED_DEFAULT, stepUpDefence, stepUpCoordinator,
                            completionPage)),
                    () -> assertThrows(NullPointerException.class, () -> new StepUpEndpoint(sessionWidening,
                            sessionBinding, scopes, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, null, stepUpDefence, stepUpCoordinator,
                            completionPage)),
                    () -> assertThrows(NullPointerException.class, () -> new StepUpEndpoint(sessionWidening,
                            sessionBinding, scopes, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, CONFIGURED_DEFAULT, null, stepUpCoordinator,
                            completionPage)),
                    () -> assertThrows(NullPointerException.class, () -> new StepUpEndpoint(sessionWidening,
                            sessionBinding, scopes, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, CONFIGURED_DEFAULT, stepUpDefence, null,
                            completionPage)),
                    () -> assertThrows(NullPointerException.class, () -> new StepUpEndpoint(sessionWidening,
                            sessionBinding, scopes, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, CONFIGURED_DEFAULT, stepUpDefence,
                            stepUpCoordinator, null)));
        }

        @Test
        @DisplayName("Should reject an absent trigger, provenance, quota key or instant on the upstream trigger")
        void shouldRejectNullUpstreamArguments() {
            UpstreamTrigger trigger = new UpstreamTrigger("orders:write", null, null);

            assertAll(
                    () -> assertThrows(NullPointerException.class,
                            () -> endpoint.handleUpstream(null, null, IFRAME_NAVIGATION, null, QUOTA_KEY, T0)),
                    () -> assertThrows(NullPointerException.class,
                            () -> endpoint.handleUpstream(trigger, null, null, null, QUOTA_KEY, T0)),
                    () -> assertThrows(NullPointerException.class,
                            () -> endpoint.handleUpstream(trigger, null, IFRAME_NAVIGATION, null, null, T0)),
                    () -> assertThrows(NullPointerException.class,
                            () -> endpoint.handleUpstream(trigger, null, IFRAME_NAVIGATION, null, QUOTA_KEY, null)));
        }
    }

    /**
     * The upstream-signalled trigger: a {@code scope}, {@code acr_values} or {@code max_age} parameter in
     * place of {@code returnUrl}. Every refusal is the completion page with the {@code refused} outcome —
     * no identity-provider redirect, no pending record, no cookie.
     */
    @Nested
    @DisplayName("Upstream-signalled trigger")
    class UpstreamSignalled {

        private static final String DEMANDED = "orders:write";

        private StepUpOutcome upstream(UpstreamTrigger trigger, CsrfDefence.FetchMetadata provenance,
                String cookie) {
            return endpoint.handleUpstream(trigger, null, provenance, cookie, QUOTA_KEY, T0);
        }

        private void assertRefused(StepUpOutcome outcome) {
            assertCompletionPage(outcome, "refused");
            assertAll("a refusal starts nothing",
                    () -> assertTrue(outcome.setCookieHeaders().isEmpty(), "no binding cookie"),
                    () -> assertTrue(seamCalls.isEmpty(), "no widening authorization request"),
                    () -> assertTrue(stepUpInitiations.isEmpty(), "no step-up authorization request"),
                    () -> assertEquals(0, pendingStore.size(), "no pending record"));
        }

        private void assertRefusedLeavingSession(StepUpOutcome outcome, String cookie, SessionRecord before) {
            assertRefused(outcome);
            assertEquals(before, liveSession(cookie), "the live session record is left exactly as it was");
        }

        private void assertCompletionPage(StepUpOutcome outcome, String literal) {
            assertAll("the completion page",
                    () -> assertEquals(200, outcome.status()),
                    () -> assertFalse(outcome.isRedirect(), "the page never redirects"),
                    () -> assertNull(outcome.location()),
                    () -> assertTrue(outcome.body().isEmpty(), "no problem body"),
                    () -> assertNotNull(outcome.html()),
                    () -> assertTrue(outcome.html().contains("\"outcome\": \"" + literal + "\""), outcome.html()),
                    () -> assertEquals("text/html; charset=utf-8", outcome.headers().get("Content-Type")),
                    () -> assertEquals("SAMEORIGIN", outcome.headers().get("X-Frame-Options")));
        }

        @Test
        @DisplayName("Should refuse without a same-origin navigation proof, even with a live session")
        void shouldRefuseWithoutProof() {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            SessionRecord before = liveSession(cookie);

            StepUpOutcome outcome = upstream(new UpstreamTrigger(DEMANDED, null, null),
                    new CsrfDefence.FetchMetadata("cross-site", "navigate", "iframe", null), cookie);

            assertRefusedLeavingSession(outcome, cookie, before);
        }

        @Test
        @DisplayName("Should refuse a speculative load, even with a live session")
        void shouldRefuseASpeculativeLoad() {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            SessionRecord before = liveSession(cookie);

            StepUpOutcome outcome = upstream(new UpstreamTrigger(DEMANDED, null, null),
                    new CsrfDefence.FetchMetadata("same-origin", "navigate", "document", "prefetch"), cookie);

            assertRefusedLeavingSession(outcome, cookie, before);
        }

        @Test
        @DisplayName("Should refuse without a live session — no identity-provider redirect")
        void shouldRefuseWithoutSession() {
            StepUpOutcome outcome = upstream(new UpstreamTrigger(DEMANDED, null, null), IFRAME_NAVIGATION, null);

            assertRefused(outcome);
        }

        @ParameterizedTest(name = "scope \"{0}\" is refused")
        @ValueSource(strings = {"", " ", "orders:write ", "a  b", "orders\"write", "orders\\write",
                "a b c d e f g h i"})
        @DisplayName("Should refuse a scope outside the scope-token grammar or the token bound")
        void shouldRefuseAnUnreadableScope(String scope) {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            SessionRecord before = liveSession(cookie);

            StepUpOutcome outcome = upstream(new UpstreamTrigger(scope, null, null), IFRAME_NAVIGATION, cookie);

            assertRefusedLeavingSession(outcome, cookie, before);
        }

        @Test
        @DisplayName("Should refuse a scope token longer than the length bound")
        void shouldRefuseAnOverlongScopeToken() {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            SessionRecord before = liveSession(cookie);
            String overlong = "s".repeat(129);

            StepUpOutcome outcome = upstream(new UpstreamTrigger(overlong, null, null), IFRAME_NAVIGATION, cookie);

            assertRefusedLeavingSession(outcome, cookie, before);
        }

        @Test
        @DisplayName("Should refuse a request naming both a scope and an authentication context")
        void shouldRefuseBothKinds() {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            SessionRecord before = liveSession(cookie);

            StepUpOutcome outcome = upstream(new UpstreamTrigger(DEMANDED, "urn:example:gold", null),
                    IFRAME_NAVIGATION, cookie);

            assertRefusedLeavingSession(outcome, cookie, before);
        }

        @ParameterizedTest(name = "max_age \"{0}\" is refused")
        @ValueSource(strings = {"", "-1", "1e3", "abc", "1234567890"})
        @DisplayName("Should refuse a max_age that is not a plain decimal of at most nine digits")
        void shouldRefuseAnUnreadableMaxAge(String maxAge) {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            SessionRecord before = liveSession(cookie);

            StepUpOutcome outcome = upstream(new UpstreamTrigger(null, null, maxAge), IFRAME_NAVIGATION, cookie);

            assertRefusedLeavingSession(outcome, cookie, before);
        }

        @Test
        @DisplayName("Should answer the refused page when the identity provider refuses the scope widening push")
        void shouldSignalARefusedWideningPush() {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            SessionRecord before = liveSession(cookie);
            pushRefused = true;

            StepUpOutcome outcome = upstream(new UpstreamTrigger(DEMANDED, null, null), IFRAME_NAVIGATION, cookie);

            assertCompletionPage(outcome, "refused");
            assertAll("a refused push starts nothing and changes nothing",
                    () -> assertEquals(1, seamCalls.size(), "the push was attempted once"),
                    () -> assertTrue(outcome.setCookieHeaders().isEmpty(), "no Set-Cookie"),
                    () -> assertEquals(0, pendingStore.size(), "the push precedes the store: no pending record"),
                    () -> assertEquals(before, liveSession(cookie), "the live session record is unchanged"));
        }

        @Test
        @DisplayName("Should answer the refused page when the identity provider refuses the step-up push")
        void shouldSignalARefusedStepUpPush() {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            SessionRecord before = liveSession(cookie);
            pushRefused = true;

            StepUpOutcome outcome = upstream(new UpstreamTrigger(null, "urn:example:gold", "300"), IFRAME_NAVIGATION,
                    cookie);

            assertCompletionPage(outcome, "refused");
            assertAll("a refused push starts nothing and changes nothing",
                    () -> assertEquals(1, stepUpInitiations.size(), "the push was attempted once"),
                    () -> assertTrue(outcome.setCookieHeaders().isEmpty(), "no Set-Cookie"),
                    () -> assertEquals(0, pendingStore.size(), "the push precedes the store: no pending record"),
                    () -> assertEquals(before, liveSession(cookie), "the live session record is unchanged"));
        }

        @Test
        @DisplayName("Should still propagate a refused route-trigger push — only the upstream trigger signals the opener")
        void shouldPropagateARefusedRouteTriggerPush() {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            pushRefused = true;

            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> endpoint.handle("/dashboard", cookie, QUOTA_KEY, T0));

            assertEquals(EventType.UPSTREAM_ERROR, thrown.getEventType());
            assertEquals(0, pendingStore.size(), "no pending record");
        }

        @Test
        @DisplayName("Should start a silent widening for S united with the scope, landing on the opener page")
        void shouldStartAnOpenerWidening() {
            String cookie = liveSessionCookie(OIDC_SCOPES);

            StepUpOutcome outcome = upstream(new UpstreamTrigger(DEMANDED, null, null), IFRAME_NAVIGATION, cookie);

            PendingAuthorizationRecord pending = consumeBoundRecord(outcome);
            Widening widening = pending.widening();
            assertAll("the opener widening",
                    () -> assertEquals(302, outcome.status()),
                    () -> assertEquals(AUTHORIZATION_URL, outcome.location()),
                    () -> assertEquals(1, seamCalls.size(), "exactly one authorization request"),
                    () -> assertTrue(seamCalls.getFirst().silent(), "prompt=none first"),
                    () -> assertEquals(Set.of("openid", "profile", DEMANDED), Set.copyOf(seamCalls.getFirst().scopes()),
                            "S united with the upstream's scope"),
                    () -> assertNotNull(widening),
                    () -> assertEquals(Widening.Attempt.SILENT, widening.attempt()),
                    () -> assertEquals(Widening.Landing.OPENER, widening.landing(),
                            "the callback answers the completion page"),
                    () -> assertEquals(Widening.Purpose.SCOPE, widening.purpose()),
                    () -> assertEquals(CONFIGURED_DEFAULT, pending.returnUrl(), "no return URL is named"),
                    () -> assertEquals(QUOTA_KEY, pending.quotaKey()));
        }

        @Test
        @DisplayName("Should accept a top-level document navigation with a trusted Origin")
        void shouldAcceptADocumentNavigationWithTrustedOrigin() {
            String cookie = liveSessionCookie(OIDC_SCOPES);

            StepUpOutcome outcome = endpoint.handleUpstream(new UpstreamTrigger(DEMANDED, null, null), GATEWAY_ORIGIN,
                    new CsrfDefence.FetchMetadata("same-origin", "navigate", "document", null), cookie, QUOTA_KEY, T0);

            assertEquals(302, outcome.status(), "a popup carries the proof as a document navigation");
            assertEquals(1, seamCalls.size());
        }

        @Test
        @DisplayName("Should re-drive an authentication context through the step-up coordinator with the opener landing")
        void shouldReDriveAnAuthenticationContext() {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            String sub = sessionBinding.resolve(cookie, T0).orElseThrow().sub();

            StepUpOutcome outcome = upstream(new UpstreamTrigger(null, "urn:example:gold", "300"), IFRAME_NAVIGATION,
                    cookie);

            PendingAuthorizationRecord pending = consumeBoundRecord(outcome);
            assertAll("the RFC 9470 re-drive",
                    () -> assertEquals(302, outcome.status()),
                    () -> assertEquals(STEP_UP_AUTHORIZATION_URL, outcome.location()),
                    () -> assertEquals(1, stepUpInitiations.size(), "exactly one step-up authorization request"),
                    () -> assertEquals(Optional.of("urn:example:gold"), stepUpInitiations.getFirst().getAcrValues()),
                    () -> assertEquals(Optional.of("300"),
                            stepUpInitiations.getFirst().getMaxAge().map(String::valueOf)),
                    () -> assertTrue(seamCalls.isEmpty(), "an authentication context is never a scope widening"),
                    () -> assertEquals(new Widening(sub, Widening.Attempt.INTERACTIVE, Widening.Landing.OPENER,
                                    Widening.Purpose.AUTHENTICATION, stepUpInitiations.getFirst()), pending.widening(),
                            "the callback merges into the live session and answers the completion page"),
                    () -> assertEquals(Optional.of("urn:example:gold"),
                            pending.widening().stepUpDemand().getAcrValues(),
                            "the demanded acr_values are recorded for the callback's result check"),
                    () -> assertEquals(Optional.of(300), pending.widening().stepUpDemand().getMaxAge(),
                            "the demanded max_age is recorded for the callback's result check"));
        }

        @Test
        @DisplayName("Should answer the completed page without a re-drive when the session already meets the context")
        void shouldCompleteAnAlreadySatisfiedContext() {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            alreadySatisfied = true;

            StepUpOutcome outcome = upstream(new UpstreamTrigger(null, "urn:example:gold", null), IFRAME_NAVIGATION,
                    cookie);

            assertCompletionPage(outcome, "completed");
            assertTrue(outcome.setCookieHeaders().isEmpty(), "no binding cookie without a re-drive");
            assertEquals(0, pendingStore.size(), "no pending record without a re-drive");
        }

        @Test
        @DisplayName("Should raise PENDING_AUTHORIZATION_SATURATED for a scope when the pending store is full")
        void shouldRefuseWhenSaturated() {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            for (int i = 0; i < PENDING_CAPACITY; i++) {
                pendingStore.store(PendingAuthorizationRecord.create(FlowContext.create(GATEWAY_ORIGIN + "/auth/callback"),
                        "/held", OIDC_SCOPES, "203.0.113." + i, T0), T0);
            }
            UpstreamTrigger trigger = new UpstreamTrigger(DEMANDED, null, null);

            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> upstream(trigger, IFRAME_NAVIGATION, cookie));

            assertEquals(EventType.PENDING_AUTHORIZATION_SATURATED, thrown.getEventType());
            assertEquals(503, thrown.getEventType().httpStatus());
            assertEquals(PENDING_CAPACITY, pendingStore.size(), "no widening record was stored");
            assertTrue(sessionBinding.resolve(cookie, T0).isPresent(), "the live session is left as it was");
        }

        @Test
        @DisplayName("Should keep the parameter values out of the trigger's string form")
        void shouldRedactTheTrigger() {
            UpstreamTrigger trigger = new UpstreamTrigger(DEMANDED, "urn:example:gold", "300");

            String text = trigger.toString();

            assertAll("presence only",
                    () -> assertFalse(text.contains(DEMANDED), text),
                    () -> assertFalse(text.contains("urn:example:gold"), text),
                    () -> assertFalse(text.contains("300"), text),
                    () -> assertTrue(trigger.isPresent()),
                    () -> assertFalse(UpstreamTrigger.ABSENT.isPresent(), "no parameter, the route trigger"));
        }
    }

    /**
     * The round trip from the upstream-signalled step-up leg to this endpoint: the {@code step_up_url} the leg
     * answers an upstream's RFC 9470 challenge with is opened by the application in a popup or a hidden
     * iframe, which waits for the completion page to report the outcome by {@code postMessage}. The URL is
     * read here as the edge reads it — each parameter's first value — so the case shows which trigger it
     * reaches. The session already satisfies every challenge, so the trigger answers the completion page
     * directly rather than after an identity-provider round trip.
     */
    @Nested
    @DisplayName("A step_up_url the upstream-signalled leg emits")
    class EmittedStepUpUrl {

        /** The configured {@code oidc.step_up.path} the leg builds its {@code step_up_url} on. */
        private static final String STEP_UP_PATH = "/auth/step-up";

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {
                "Bearer error=\"insufficient_user_authentication\", acr_values=\"urn:example:gold\"",
                "Bearer error=\"insufficient_user_authentication\", max_age=300",
                "Bearer error=\"insufficient_user_authentication\", acr_values=\"urn:example:gold urn:example:silver\", max_age=300"})
        @DisplayName("Should reach the upstream-signalled trigger and land on the completion page")
        void shouldLandOnTheCompletionPage(String challengeHeader) {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            alreadySatisfied = true;
            UpstreamDecision.Answer answer = assertInstanceOf(UpstreamDecision.Answer.class, decide(challengeHeader),
                    "an RFC 9470 challenge naming a parameter is answered with the browser leg");
            String stepUpUrl = String.valueOf(answer.problem().getProblemExtensions()
                    .get(UpstreamStepUp.STEP_UP_URL_MEMBER));
            UpstreamTrigger trigger = triggerOf(stepUpUrl);

            StepUpOutcome outcome = endpoint.handleUpstream(trigger, null, IFRAME_NAVIGATION, cookie, QUOTA_KEY, T0);

            assertAll("the popup lands on the completion page and receives its postMessage",
                    () -> assertTrue(trigger.isPresent(),
                            "the URL carries a parameter of the upstream-signalled trigger: " + stepUpUrl),
                    () -> assertEquals(200, outcome.status(), "the completion page, never a redirect"),
                    () -> assertNotNull(outcome.html()),
                    () -> assertTrue(outcome.html().contains("\"outcome\": \"completed\""), outcome.html()),
                    () -> assertTrue(outcome.html().contains("postMessage"),
                            "the page reports the outcome to the application that opened it"));
        }

        /**
         * A challenge naming neither {@code acr_values} nor {@code max_age} would yield the step-up path with
         * an empty query. That carries no parameter of the upstream-signalled trigger, so the endpoint would
         * serve it as the route trigger: a redirect to the default return URL, which never reaches the
         * completion page and leaves the application's popup without its {@code postMessage}. The leg never
         * builds that URL, since such a challenge is no challenge to it and is relayed.
         */
        @Test
        @DisplayName("Should never be the bare path: an RFC 9470 challenge naming no parameter is relayed")
        void shouldNeverBeTheBarePath() {
            String cookie = liveSessionCookie(OIDC_SCOPES);
            alreadySatisfied = true;

            UpstreamDecision bare = decide("Bearer error=\"insufficient_user_authentication\"");

            StepUpOutcome routeTrigger = endpoint.handle(null, cookie, QUOTA_KEY, T0);
            assertAll("no URL that would land on the route trigger",
                    () -> assertInstanceOf(UpstreamDecision.Relay.class, bare,
                            "the bare challenge is relayed, so no step_up_url is built for it"),
                    () -> assertFalse(triggerOf(STEP_UP_PATH + "?").isPresent(),
                            "the bare path with an empty query is the route trigger's"),
                    () -> assertTrue(routeTrigger.isRedirect(),
                            "the route trigger redirects instead of answering the completion page"),
                    () -> assertNull(routeTrigger.html(), "no completion page, so no postMessage"));
        }

        /**
         * What the upstream-signalled leg decides for an upstream {@code 401} carrying {@code challengeHeader},
         * read as the edge reads it, for a request relayed without a bearer, which goes to the browser leg
         * directly.
         */
        private UpstreamDecision decide(String challengeHeader) {
            UpstreamChallenge challenge = UpstreamChallenge.parse(
                    UpstreamChallenge.InsufficientUserAuthentication.STATUS, List.of(challengeHeader));
            UpstreamStepUp leg = new UpstreamStepUp(sessionBinding,
                    (live, cookie, requested, now) -> fail("an RFC 9470 challenge is never answered by a refresh"),
                    (live, demanded, now) -> Optional.empty(), STEP_UP_PATH, Clock.fixed(T0, ZoneOffset.UTC));
            return leg.decide(dashboardRoute(), challenge, null, null, true);
        }

        /**
         * The trigger the edge hands the endpoint for {@code stepUpUrl}: the first value of each of the
         * trigger's parameters, decoded, and each absent when the query does not name it.
         */
        private static UpstreamTrigger triggerOf(String stepUpUrl) {
            Map<String, String> firstValues = new LinkedHashMap<>();
            String query = URI.create(stepUpUrl).getRawQuery();
            if (query != null) {
                for (String parameter : query.split("&")) {
                    String[] nameAndValue = parameter.split("=", 2);
                    if (!nameAndValue[0].isEmpty()) {
                        firstValues.putIfAbsent(decoded(nameAndValue[0]),
                                nameAndValue.length == 2 ? decoded(nameAndValue[1]) : "");
                    }
                }
            }
            return new UpstreamTrigger(firstValues.get("scope"), firstValues.get("acr_values"),
                    firstValues.get("max_age"));
        }

        private static String decoded(String encoded) {
            return URLDecoder.decode(encoded, StandardCharsets.UTF_8);
        }
    }
}
