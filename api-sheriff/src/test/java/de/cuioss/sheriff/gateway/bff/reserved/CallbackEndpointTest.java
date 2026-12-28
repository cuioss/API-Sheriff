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

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import javax.crypto.spec.SecretKeySpec;


import de.cuioss.sheriff.gateway.bff.BffLogMessages;
import de.cuioss.sheriff.gateway.bff.cookie.CookieSessionBinding;
import de.cuioss.sheriff.gateway.bff.cookie.SealedSessionCookieCodec;
import de.cuioss.sheriff.gateway.bff.cookie.SessionActivityCookieCodec;
import de.cuioss.sheriff.gateway.bff.login.LoginFlow;
import de.cuioss.sheriff.gateway.bff.login.LoginFlow.LoginRedirect;
import de.cuioss.sheriff.gateway.bff.login.SessionWidening;
import de.cuioss.sheriff.gateway.bff.logout.BackchannelLogoutReceiver;
import de.cuioss.sheriff.gateway.bff.logout.LogoutTokenReplayGuard;
import de.cuioss.sheriff.gateway.bff.logout.LogoutTokenValidator;
import de.cuioss.sheriff.gateway.bff.logout.VerifiedLogoutToken;
import de.cuioss.sheriff.gateway.bff.pending.BindingCookieCodec;
import de.cuioss.sheriff.gateway.bff.pending.InMemoryPendingAuthorizationStore;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord;
import de.cuioss.sheriff.gateway.bff.reserved.CallbackEndpoint.CallbackOutcome;
import de.cuioss.sheriff.gateway.bff.reserved.CallbackEndpoint.CodeExchange;
import de.cuioss.sheriff.gateway.bff.session.InMemorySessionStore;
import de.cuioss.sheriff.gateway.bff.session.ServerSessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionCookieCodec;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.http.PathParameterPolicy;
import de.cuioss.sheriff.token.client.flow.AuthorizationCodeFlow;
import de.cuioss.sheriff.token.client.flow.CallbackParameters;
import de.cuioss.sheriff.token.client.flow.FlowContext;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser.StepUpChallenge;
import de.cuioss.sheriff.token.client.flow.StepUpResultVerifier;
import de.cuioss.sheriff.token.commons.error.ClientProtocolException;
import de.cuioss.sheriff.token.validation.domain.claim.ClaimName;
import de.cuioss.sheriff.token.validation.domain.claim.ClaimValue;
import de.cuioss.sheriff.token.validation.domain.token.AccessTokenContent;
import de.cuioss.sheriff.token.validation.domain.token.IdTokenContent;
import de.cuioss.test.juli.LogAsserts;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link CallbackEndpoint}: the OIDC auth-code callback orchestration — the BFF-13
 * duplicate-parameter rejection (via {@code parse(rawQuery)}), the browser-binding checks (D2b),
 * and the success path that drives the exchange seam, creates the session, and redirects.
 * <p>
 * <strong>Every case below is a {@code response_mode=query} callback.</strong> The gateway drives
 * the authorization request with {@code response_mode=query}, so the live callback is a top-level
 * GET whose {@code code}/{@code state} arrive in the query string, and the string each test hands
 * {@code handle(..)} IS that raw query. The endpoint itself stays source-neutral by design — it
 * parses whatever raw parameter string it is given — which is exactly why the assertion that the
 * <em>runtime</em> hands it the uncollapsed query lives one layer out, in
 * {@code GatewayEdgeRouteBffWiringTest}'s query-mode dispatch coverage rather than here.
 * <p>
 * The engine exchange is driven through the {@link CodeExchange} seam, so the success and
 * exchange-failure paths are exercised with a hand-built {@link AuthorizationCodeFlow.AuthenticationResult}
 * — no live token endpoint, no signed tokens, no test double framework.
 * <p>
 * The widening cases drive a real {@link SessionWidening} whose authorization seam records each
 * attempt it is asked for, so the single interactive re-drive and the absence of a second one are
 * observable, and they run the merge against both session bindings.
 */
@EnableTestLogger
class CallbackEndpointTest {

    /** An issuer check that passes every identity-provider error response. */
    private static final CallbackEndpoint.IssuerCheck PASSING_ISSUER_CHECK = _ -> {
        // every error response passes
    };

    private static final Instant T0 = Instant.parse("2026-07-23T10:00:00Z");
    /** The instant the step-up result check judges a demanded {@code max_age} at: the widening callbacks' instant. */
    private static final Instant STEP_UP_VERIFIED_AT = T0.plusSeconds(30);
    private static final Duration SESSION_TTL = Duration.ofHours(8);
    private static final String RETURN_URL = "/dashboard";
    private static final String SUBJECT = "user-sub-1";
    private static final String RAW_ACCESS_TOKEN = "raw-access-token";
    private static final String RAW_ID_TOKEN = "raw-id-token";
    private static final String RAW_REFRESH_TOKEN = "raw-refresh-token";
    private static final String IDP_SID = "idp-sid-9";
    private static final List<String> REQUESTED_SCOPES = List.of("openid", "profile", "email", "orders:read");
    /** The quota key the pending records are counted under and the callback requests carry. */
    private static final String QUOTA_KEY = "192.0.2.10";
    /** A callback request's quota key distinct from the one its pending record was stored under. */
    private static final String CALLBACK_QUOTA_KEY = "198.51.100.20";

    private static final String GATEWAY_ORIGIN = "https://gw.example.com";
    private static final String CALLBACK_URI = GATEWAY_ORIGIN + "/auth/callback";
    private static final String WIDENING_AUTHORIZATION_URL = "https://idp.example.com/authorize?client_id=widen";

    /** One call of the widening authorization seam: the set it asked for, whether silent, its context. */
    private record WideningCall(Set<String> scopes, boolean silent, FlowContext context) {
    }

    private InMemoryPendingAuthorizationStore pendingStore;
    private BindingCookieCodec bindingCodec;
    private InMemorySessionStore sessionStore;
    private SessionCookieCodec sessionCodec;
    private SessionBinding sessionBinding;
    private List<WideningCall> wideningCalls;
    private SessionWidening sessionWidening;
    private CallbackEndpoint endpoint;

    private String state;
    private String recordId;
    private String bindingCookieHeader;

    @BeforeEach
    void setUp() {
        pendingStore = new InMemoryPendingAuthorizationStore(8, _ -> {
        });
        bindingCodec = new BindingCookieCodec(PendingAuthorizationRecord.FIXED_TTL);
        // The idle timeout equals the absolute lifetime, so it is not in play in these cases.
        sessionStore = new InMemorySessionStore(16, SESSION_TTL, Integer.MAX_VALUE, sessionId -> {
        });
        sessionCodec = new SessionCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME, SESSION_TTL);
        sessionBinding = new ServerSessionBinding(sessionStore, sessionCodec);
        wideningCalls = new ArrayList<>();
        sessionWidening = new SessionWidening((scopes, silent) -> {
            FlowContext context = FlowContext.create(CALLBACK_URI);
            wideningCalls.add(new WideningCall(Set.copyOf(scopes), silent, context));
            return new AuthorizationCodeFlow.AuthorizationRedirect(WIDENING_AUTHORIZATION_URL, context);
        }, pendingStore, bindingCodec, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, RETURN_URL, Clock.fixed(T0, ZoneOffset.UTC));
        endpoint = endpoint(successfulExchange(), sessionBinding);

        FlowContext flow = FlowContext.create(CALLBACK_URI);
        state = flow.state();
        PendingAuthorizationRecord pending = PendingAuthorizationRecord.create(flow, RETURN_URL, REQUESTED_SCOPES,
                QUOTA_KEY, T0);
        pendingStore.store(pending, T0);
        recordId = pending.id();
        bindingCookieHeader = cookiePair(bindingCodec.toSetCookieHeader(recordId, null));
    }

    /** The callback endpoint over {@code exchange} and {@code binding}, sharing the fixture's widening. */
    private CallbackEndpoint endpoint(CodeExchange exchange, SessionBinding binding) {
        return endpoint(exchange, PASSING_ISSUER_CHECK, binding);
    }

    /** The callback endpoint whose error responses are held to {@code issuerCheck}. */
    private CallbackEndpoint endpoint(CodeExchange exchange, CallbackEndpoint.IssuerCheck issuerCheck,
            SessionBinding binding) {
        return new CallbackEndpoint(exchange, issuerCheck, pendingStore, bindingCodec, binding, SESSION_TTL,
                sessionWidening, new StepUpCompletionPage(GATEWAY_ORIGIN), stepUpResultVerifier());
    }

    /** An issuer check that refuses every error response, as the engine refuses a foreign {@code iss}. */
    private static CallbackEndpoint.IssuerCheck refusingIssuerCheck(List<CallbackParameters> checked) {
        return params -> {
            checked.add(params);
            throw new ClientProtocolException("iss parameter mismatch");
        };
    }

    /**
     * The engine's RFC 9470 result check exactly as the runtime builds it — no added clock skew — reading
     * the instant the widening callbacks are handled at, so a demanded {@code max_age} is judged there.
     */
    private static StepUpResultVerifier stepUpResultVerifier() {
        return new StepUpResultVerifier(Clock.fixed(STEP_UP_VERIFIED_AT, ZoneOffset.UTC), Duration.ZERO);
    }

    /** The {@code name=value} request-cookie pair of a {@code Set-Cookie} header value. */
    private static String cookiePair(String setCookieHeader) {
        return setCookieHeader.split(";", 2)[0];
    }

    /**
     * The gateway-origin cookie jar of one browser: it applies every {@code Set-Cookie} answer the way a
     * user agent does — a value replaces the cookie of that name, {@code Max-Age=0} removes it — and sends
     * what it holds as the request {@code Cookie} header.
     */
    private static final class Browser {

        private final Map<String, String> jar = new LinkedHashMap<>();

        /** Adds one {@code name=value} request-cookie pair. */
        void put(String pair) {
            int equals = pair.indexOf('=');
            jar.put(pair.substring(0, equals), pair.substring(equals + 1));
        }

        void apply(List<String> setCookieHeaders) {
            for (String header : setCookieHeaders) {
                String pair = cookiePair(header);
                int equals = pair.indexOf('=');
                String name = pair.substring(0, equals);
                String value = pair.substring(equals + 1);
                if (value.isEmpty() || header.contains("; Max-Age=0")) {
                    jar.remove(name);
                } else {
                    jar.put(name, value);
                }
            }
        }

        String cookieHeader() {
            List<String> pairs = new ArrayList<>();
            jar.forEach((name, value) -> pairs.add(name + "=" + value));
            return String.join("; ", pairs);
        }

        /** How many binding proofs the browser holds. */
        long bindingCount() {
            return jar.keySet().stream().filter(BindingCookieCodec.COOKIE_NAMES::contains).count();
        }
    }

    private static CodeExchange successfulExchange() {
        return exchangeReturning(RAW_REFRESH_TOKEN);
    }

    /**
     * A successful exchange whose result carries {@code refreshToken} — the third component the
     * engine's {@code AuthenticationResult} returns. Parameterising it is what lets the session
     * assertions cover both the granted case and the {@code null} case an authorization server that
     * issues no refresh token produces, without duplicating the claim fixtures.
     */
    private static CodeExchange exchangeReturning(@Nullable String refreshToken) {
        return exchangeReturning(refreshToken, null);
    }

    /**
     * A successful exchange whose access token carries {@code scopeClaim} as its {@code scope} claim,
     * or no {@code scope} claim at all when {@code null}.
     */
    private static CodeExchange exchangeReturning(@Nullable String refreshToken, @Nullable ClaimValue scopeClaim) {
        Map<String, ClaimValue> accessClaims = new HashMap<>();
        accessClaims.put(ClaimName.SUBJECT.getName(), ClaimValue.forPlainString(SUBJECT));
        if (scopeClaim != null) {
            accessClaims.put(ClaimName.SCOPE.getName(), scopeClaim);
        }
        AccessTokenContent access = new AccessTokenContent(accessClaims, RAW_ACCESS_TOKEN);

        Map<String, ClaimValue> idClaims = new HashMap<>(Map.of(
                ClaimName.SUBJECT.getName(), ClaimValue.forPlainString(SUBJECT),
                "sid", ClaimValue.forPlainString(IDP_SID),
                "acr", ClaimValue.forPlainString("urn:mace:incommon:iap:silver"),
                "auth_time", ClaimValue.forPlainString("1721730000")));
        IdTokenContent id = new IdTokenContent(idClaims, RAW_ID_TOKEN);

        AuthorizationCodeFlow.AuthenticationResult result =
                new AuthorizationCodeFlow.AuthenticationResult(access, id, refreshToken);
        return (context, params) -> result;
    }

    /**
     * An exchange whose validated ID token is far larger than the browser-safe cookie budget — the
     * realistic driver of the documented {@code bind()} failure in stateless cookie mode.
     * <p>
     * The oversized token is <em>random</em> material rendered base64url, not a repeated character.
     * The codec deflates the payload before sealing, so a run of one
     * character now seals comfortably <em>inside</em> the budget: a repeated-character fixture would
     * bind successfully and this test would silently stop exercising the failure it was written for.
     * Base64 carries six bits per byte, so deflate recovers only that quarter and the value stays
     * over the budget for the reason the test needs.
     */
    private static CodeExchange oversizedExchange() {
        Map<String, ClaimValue> accessClaims = new HashMap<>();
        accessClaims.put(ClaimName.SUBJECT.getName(), ClaimValue.forPlainString(SUBJECT));
        AccessTokenContent access = new AccessTokenContent(accessClaims, RAW_ACCESS_TOKEN);

        byte[] incompressible = new byte[12_288];
        new SecureRandom().nextBytes(incompressible);

        Map<String, ClaimValue> idClaims = new HashMap<>();
        idClaims.put(ClaimName.SUBJECT.getName(), ClaimValue.forPlainString(SUBJECT));
        IdTokenContent id = new IdTokenContent(idClaims,
                Base64.getUrlEncoder().withoutPadding().encodeToString(incompressible));

        AuthorizationCodeFlow.AuthenticationResult result =
                new AuthorizationCodeFlow.AuthenticationResult(access, id, RAW_REFRESH_TOKEN);
        return (context, params) -> result;
    }

    /** The stateless cookie binding — {@code bind()} refuses a session past the cookie-size budget. */
    private static SessionBinding cookieBinding() {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 0x11);
        byte[] salt = new byte[32];
        Arrays.fill(salt, (byte) 0x22);
        byte[] activityKey = new byte[32];
        Arrays.fill(activityKey, (byte) 0x44);
        return new CookieSessionBinding(
                new SealedSessionCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME, "https://idp.example.test", "test-client", SESSION_TTL,
                        SealedSessionCookieCodec.DEFAULT_COOKIE_VALUE_BUDGET, new SecretKeySpec(key, "AES"), (byte) 1),
                salt,
                new SessionActivityCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME,
                        new SecretKeySpec(activityKey, "AES"), (byte) 2),
                SESSION_TTL);
    }

    /**
     * A {@link SessionBinding} that behaves exactly like the one it wraps, except that it runs
     * {@code termination} once, immediately after a {@code resolve} returned a live session. The
     * callback resolves the live session and persists the merge later in the same call, so this is the
     * deterministic stand-in for a logout or a back-channel logout arriving between the two: the
     * session is terminated through the wrapped binding's own destroy methods, on the calling thread,
     * with no sleep and no second thread.
     */
    private static final class TerminatingAfterResolve implements SessionBinding {

        private final SessionBinding delegate;
        private final BiConsumer<SessionBinding, SessionRecord> termination;
        private int terminationsRun;

        TerminatingAfterResolve(SessionBinding delegate, BiConsumer<SessionBinding, SessionRecord> termination) {
            this.delegate = delegate;
            this.termination = termination;
        }

        /** How often the termination ran — once per resolve that returned a live session. */
        int terminationsRun() {
            return terminationsRun;
        }

        @Override
        public BoundSession bind(SessionRecord session, Instant now) {
            return delegate.bind(session, now);
        }

        @Override
        public Optional<SessionRecord> resolve(@Nullable String cookieHeader, Instant now) {
            Optional<SessionRecord> resolved = delegate.resolve(cookieHeader, now);
            resolved.ifPresent(session -> {
                terminationsRun++;
                termination.accept(delegate, session);
            });
            return resolved;
        }

        @Override
        public PersistResult persist(SessionRecord basis, SessionRecord updated, Instant now) {
            return delegate.persist(basis, updated, now);
        }

        @Override
        public Optional<BoundSession> persistReissuingCookie(SessionRecord updated, Instant now) {
            return delegate.persistReissuingCookie(updated, now);
        }

        @Override
        public List<String> recordAccess(SessionRecord session, @Nullable String cookieHeader, Instant now) {
            return delegate.recordAccess(session, cookieHeader, now);
        }

        @Override
        public Optional<SessionRecord> destroy(SessionRecord session) {
            return delegate.destroy(session);
        }

        @Override
        public DestroyResult destroyIfCurrent(SessionRecord basis) {
            return delegate.destroyIfCurrent(basis);
        }

        @Override
        public int destroyBySid(String sid) {
            return delegate.destroyBySid(sid);
        }

        @Override
        public int destroyBySub(String sub) {
            return delegate.destroyBySub(sub);
        }

        @Override
        public IdpDestruction idpDestruction() {
            return delegate.idpDestruction();
        }

        @Override
        public List<String> clearingSetCookieHeaders() {
            return delegate.clearingSetCookieHeaders();
        }
    }

    /**
     * The BFF-13 duplicate-parameter defence — the Keycloak CVE-2026-9689 class — asserted on the
     * raw query, which under {@code response_mode=query} is the live callback shape.
     * <p>
     * The defence is structural: the endpoint parses the raw string with
     * {@code CallbackParameters.parse(String)} and never {@code CallbackParameters.of(Map)}, because
     * only the raw parse can still SEE a duplicated {@code code} or {@code state}. A collapsed map
     * has already silently chosen one occurrence by the time the endpoint runs.
     */
    @Nested
    @DisplayName("BFF-13 duplicate-parameter rejection on the raw query")
    class DuplicateParameterRejection {

        @Test
        @DisplayName("Should reject a duplicate-code callback 400 without consuming the pending record")
        void shouldRejectDuplicateCode() {
            CallbackOutcome outcome = endpoint.handle("code=first&code=second&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);

            assertEquals(400, outcome.status(), "a duplicated code is rejected by parse(rawQuery)");
            assertFalse(outcome.isRedirect());
            assertTrue(pendingStore.consume(recordId, state, T0).isPresent(),
                    "the record is untouched — parse fails before binding resolution");
        }

        @Test
        @DisplayName("Should reject a duplicate-state callback 400 without consuming the pending record")
        void shouldRejectDuplicateState() {
            CallbackOutcome outcome = endpoint.handle("code=abc&state=" + state + "&state=other", bindingCookieHeader,
                    QUOTA_KEY, T0);

            assertEquals(400, outcome.status(),
                    "state is the parameter the binding check compares, so a duplicate must be refused "
                            + "outright rather than resolved to whichever occurrence a parser happened to pick");
            assertTrue(pendingStore.consume(recordId, state, T0).isPresent(),
                    "the record is untouched — parse fails before binding resolution");
        }

        @ParameterizedTest(name = "unparsable query \"{0}\"")
        @ValueSource(strings = {"code=%zz&state=", "code=abc&state=%zz"})
        @DisplayName("Should reject an unparsable callback query 400 without consuming the pending record")
        void shouldRejectAnUnparsableQuery(String prefix) {
            CallbackOutcome outcome = endpoint.handle(prefix + state, bindingCookieHeader, QUOTA_KEY, T0);

            assertEquals(400, outcome.status(), "a query that does not decode is refused, never guessed at");
            assertFalse(outcome.isRedirect());
            assertTrue(pendingStore.consume(recordId, state, T0).isPresent(),
                    "the record is untouched — parse fails before binding resolution");
        }

        @Test
        @DisplayName("Should complete the same callback once each parameter is named once and decodes (matched control)")
        void shouldAcceptTheWellFormedQuery() {
            CallbackOutcome outcome = endpoint.handle("code=abc&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);

            assertEquals(302, outcome.status(), "the refusals above are of the malformed parameter, not the fixture");
        }
    }

    /**
     * The callback a query-mode authorization response produces. The pushed request asks for
     * {@code response_mode=query}, so the identity provider answers with a {@code 302} whose
     * {@code Location} carries {@code code}, {@code state} and {@code iss} in the query, and the browser
     * follows it with a top-level GET — the navigation on which it sends the {@code SameSite=Lax}
     * binding cookie, next to whatever other cookies the gateway origin holds. A {@code form_post}
     * response would instead arrive as a cross-site POST, on which the browser withholds a Lax cookie,
     * and that callback is refused {@code 403}.
     */
    @Nested
    @DisplayName("Query-mode callback with the Lax binding cookie")
    class QueryModeCallback {

        @Test
        @DisplayName("Should complete the top-level GET callback that carries the Lax binding cookie among other cookies")
        void shouldCompleteTheTopLevelGetCallback() {
            assertTrue(bindingCodec.toSetCookieHeader(recordId, null).endsWith("; SameSite=Lax"),
                    "precondition: the binding cookie is Lax, so it is sent on exactly this navigation");
            String query = "code=auth-code&state=" + state + "&iss=" + "https%3A%2F%2Fidp.example.com";
            String cookies = "theme=dark; " + bindingCookieHeader + "; other=1";

            CallbackOutcome outcome = endpoint.handle(query, cookies, QUOTA_KEY, T0);

            assertEquals(302, outcome.status(), "the query-mode callback completes the login");
            assertEquals(RETURN_URL, outcome.location());
        }

        @Test
        @DisplayName("Should refuse the same callback 403 when the browser withheld the binding cookie (matched control)")
        void shouldRefuseTheCallbackWithoutTheBindingCookie() {
            String query = "code=auth-code&state=" + state + "&iss=" + "https%3A%2F%2Fidp.example.com";

            CallbackOutcome outcome = endpoint.handle(query, "theme=dark; other=1", QUOTA_KEY, T0);

            assertEquals(403, outcome.status(), "a cross-site POST callback, which carries no Lax cookie, dead-ends here");
            assertTrue(pendingStore.consume(recordId, state, T0).isPresent(), "the record was never resolved");
        }
    }

    @Nested
    @DisplayName("Browser-binding checks (D2b)")
    class BrowserBinding {

        @Test
        @DisplayName("Should reject a callback that carries no binding cookie 403 (cross-browser replay)")
        void shouldRejectWithoutBindingCookie() {
            CallbackOutcome outcome = endpoint.handle("code=abc&state=" + state, null, QUOTA_KEY, T0);

            assertEquals(403, outcome.status());
            assertTrue(pendingStore.consume(recordId, state, T0).isPresent(), "the record was never resolved");
        }

        @Test
        @DisplayName("Should reject a binding cookie that resolves no live record 403")
        void shouldRejectUnknownRecord() {
            String foreignCookie = bindingCodec.toSetCookieHeader("nonexistent-id", null).split(";", 2)[0];

            CallbackOutcome outcome = endpoint.handle("code=abc&state=" + state, foreignCookie, QUOTA_KEY, T0);

            assertEquals(403, outcome.status());
        }

        @Test
        @DisplayName("Should reject a returned state that does not match the bound record 403")
        void shouldRejectStateMismatch() {
            CallbackOutcome outcome = endpoint.handle("code=abc&state=not-the-bound-state", bindingCookieHeader, QUOTA_KEY, T0);

            assertEquals(403, outcome.status());
        }

        @Test
        @DisplayName("Should refuse a callback carrying another flow's state without consuming the flow its cookie proves")
        void shouldNotConsumeTheProvenFlowOnAnotherFlowsState() {
            FlowContext otherFlow = FlowContext.create(CALLBACK_URI);
            PendingAuthorizationRecord other = PendingAuthorizationRecord.create(otherFlow, RETURN_URL,
                    REQUESTED_SCOPES, QUOTA_KEY, T0);
            pendingStore.store(other, T0);

            CallbackOutcome foreign = endpoint.handle("code=abc&state=" + otherFlow.state(), bindingCookieHeader,
                    QUOTA_KEY, T0);
            CallbackOutcome own = endpoint.handle("code=abc&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);

            assertEquals(403, foreign.status(), "the cookie proves no record that holds the returned state");
            assertEquals(302, own.status(),
                    "the refused callback consumed nothing, so the flow the cookie proves still completes");
        }

        @Test
        @DisplayName("Should reject an expired pending record 403")
        void shouldRejectExpiredRecord() {
            Instant afterTtl = T0.plus(PendingAuthorizationRecord.FIXED_TTL).plusSeconds(1);

            CallbackOutcome outcome = endpoint.handle("code=abc&state=" + state, bindingCookieHeader, QUOTA_KEY, afterTtl);

            assertEquals(403, outcome.status());
        }
    }

    @Nested
    @DisplayName("IdP error and exchange failure")
    class FailurePaths {

        @Test
        @DisplayName("Should answer a bound IdP error response for a plain login 400")
        void shouldRejectIdpError() {
            CallbackOutcome outcome = endpoint.handle("error=access_denied&error_description=nope&state=" + state,
                    bindingCookieHeader, QUOTA_KEY, T0);

            assertEquals(400, outcome.status());
            assertTrue(outcome.setCookieHeaders().isEmpty());
            assertTrue(wideningCalls.isEmpty(), "a login error never drives a widening re-drive");
        }

        @Test
        @DisplayName("Should reject an IdP error response without a binding cookie 403 — the binding check runs first")
        void shouldRejectIdpErrorWithoutBindingCookie() {
            CallbackOutcome outcome = endpoint.handle("error=access_denied&state=" + state, null, QUOTA_KEY, T0);

            assertEquals(403, outcome.status(), "an unbound error is a forgery candidate, not an IdP answer");
            assertTrue(pendingStore.consume(recordId, state, T0).isPresent(), "the record was never resolved");
        }

        @Test
        @DisplayName("Should reject an IdP error response whose state does not match the bound record 403")
        void shouldRejectIdpErrorWithStateMismatch() {
            CallbackOutcome outcome = endpoint.handle("error=access_denied&state=not-the-bound-state",
                    bindingCookieHeader, QUOTA_KEY, T0);

            assertEquals(403, outcome.status());
        }

        @Test
        @DisplayName("Should reject a missing state parameter 400")
        void shouldRejectMissingState() {
            CallbackOutcome outcome = endpoint.handle("code=abc", bindingCookieHeader, QUOTA_KEY, T0);

            assertEquals(400, outcome.status());
        }

        @Test
        @DisplayName("Should map an engine exchange failure to 400")
        void shouldMapExchangeFailure() {
            CodeExchange failing = (context, params) -> {
                throw new ClientProtocolException("token endpoint rejected the code");
            };
            CallbackEndpoint failingEndpoint = endpoint(failing, sessionBinding);

            CallbackOutcome outcome = failingEndpoint.handle("code=abc&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);

            assertEquals(400, outcome.status());
        }

        /**
         * QR-093: the engine reports a token response without an ID token, and provider metadata
         * without a token endpoint, as a plain {@link IllegalStateException}, which the runtime's
         * binding of the seam hands over as an {@link CallbackEndpoint.ExchangeFailedException}. It is
         * a failed exchange like the one above and takes the same {@code 400}; before, it left
         * {@code handle} and the edge answered {@code 500}.
         */
        @Test
        @DisplayName("Should map an exchange the engine failed with IllegalStateException to 400 (QR-093)")
        void shouldMapAnEngineIllegalStateTo400() {
            CodeExchange failing = (context, params) -> {
                throw new CallbackEndpoint.ExchangeFailedException(
                        new IllegalStateException("Token response did not contain an ID token"));
            };
            CallbackEndpoint failingEndpoint = endpoint(failing, sessionBinding);
            String query = "code=abc&state=" + state;

            CallbackOutcome outcome = assertDoesNotThrow(
                    () -> failingEndpoint.handle(query, bindingCookieHeader, QUOTA_KEY, T0));

            assertAll("an exchange the engine fails with IllegalStateException",
                    () -> assertEquals(400, outcome.status()),
                    () -> assertFalse(outcome.isRedirect()),
                    () -> assertTrue(pendingStore.consume(recordId, state, T0).isEmpty(),
                            "the pending record stays consumed: the code is spent"));
        }

        @Test
        @DisplayName("Should let an IllegalStateException of gateway code in the exchange escape: it is no failed exchange")
        void shouldNotMaskAGatewayIllegalState() {
            IllegalStateException defect = new IllegalStateException("a gateway-side defect");
            CodeExchange defective = (context, params) -> {
                throw defect;
            };
            CallbackEndpoint defectiveEndpoint = endpoint(defective, sessionBinding);
            String query = "code=abc&state=" + state;

            IllegalStateException thrown = assertThrows(IllegalStateException.class,
                    () -> defectiveEndpoint.handle(query, bindingCookieHeader, QUOTA_KEY, T0));

            assertSame(defect, thrown, "only the engine's translated failure is answered 400");
        }

        /**
         * QR-235: an error response carries {@code iss} like a success response, but reaches no code
         * exchange, where the engine checks it. The endpoint holds it to the same check before it is
         * honoured.
         */
        @Test
        @DisplayName("Should hand an error response to the issuer check and refuse it 400 when the check fails (QR-235)")
        void shouldRefuseAnErrorResponseThatFailsTheIssuerCheck() {
            List<CallbackParameters> checked = new ArrayList<>();
            CallbackEndpoint checking = endpoint(successfulExchange(), refusingIssuerCheck(checked), sessionBinding);

            CallbackOutcome outcome = checking.handle(
                    "error=access_denied&iss=https%3A%2F%2Fother-idp.example.test&state=" + state,
                    bindingCookieHeader, QUOTA_KEY, T0);

            assertAll("an error response naming another issuer",
                    () -> assertEquals(400, outcome.status()),
                    () -> assertEquals(1, checked.size(), "the check saw the response once"),
                    () -> assertEquals("https://other-idp.example.test", checked.getFirst().issuer(),
                            "the check is handed the iss the response carries"),
                    () -> assertTrue(pendingStore.consume(recordId, state, T0).isEmpty(),
                            "the pending record stays consumed"));
        }

        @Test
        @DisplayName("Should not consult the error-response issuer check for a code callback or an unbound error")
        void shouldConsultTheIssuerCheckForBoundErrorResponsesOnly() {
            List<CallbackParameters> checked = new ArrayList<>();
            CallbackEndpoint checking = endpoint(successfulExchange(), refusingIssuerCheck(checked), sessionBinding);

            CallbackOutcome unbound = checking.handle("error=access_denied&state=" + state, null, QUOTA_KEY, T0);
            CallbackOutcome success = checking.handle("code=auth-code&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);

            assertAll("the check guards honoured error responses only",
                    () -> assertEquals(403, unbound.status(), "the binding check runs first"),
                    () -> assertEquals(302, success.status(),
                            "a success response is checked by the engine inside the exchange"),
                    () -> assertEquals(List.of(), checked, "the check was never consulted"));
        }

        @Test
        @DisplayName("Should map a binding failure to 500 rather than letting IllegalStateException escape handle()")
        void shouldMapBindFailureTo500() {
            CallbackEndpoint bindFailingEndpoint = endpoint(oversizedExchange(), cookieBinding());

            CallbackOutcome outcome = assertDoesNotThrow(
                    () -> bindFailingEndpoint.handle("code=auth-code&state=" + state, bindingCookieHeader, QUOTA_KEY, T0),
                    "a session the binding cannot hold is a clean outcome, never an escaping IllegalStateException");

            assertEquals(500, outcome.status(),
                    "the exchange succeeded and the caller did nothing wrong — an unbindable session is a "
                            + "gateway-side 500, not a 4xx");
            assertFalse(outcome.isRedirect());
            assertTrue(outcome.setCookieHeaders().isEmpty(), "a failed binding emits no session cookie");
        }
    }

    /**
     * A completed login ends the session the request's cookie resolves, whoever it belonged to, before
     * the new session is bound. A callback that is refused ends nothing.
     */
    @Nested
    @DisplayName("A login ends the session the browser presented")
    class LoginEndsPresentedSession {

        private static final String LOGIN_QUERY = "code=auth-code&state=";

        /** Binds an earlier session of {@code sub} on {@code binding} and returns its request-cookie pair. */
        private String earlierSession(SessionBinding binding, String sub, Instant expiresAt) {
            SessionRecord earlier = SessionRecord.builder().sessionId(SessionRecord.newSessionId())
                    .accessToken("earlier-access-token").idToken("earlier-id-token").sub(sub)
                    .expiresAt(expiresAt).build();
            return cookiePair(binding.bind(earlier, T0).setCookieHeaders().getFirst());
        }

        private String earlierSession(String sub) {
            return earlierSession(sessionBinding, sub, T0.plus(SESSION_TTL));
        }

        private static String cookies(String... pairs) {
            return String.join("; ", pairs);
        }

        private static String newSessionCookie(CallbackOutcome outcome) {
            return cookiePair(outcome.setCookieHeaders().getFirst());
        }

        @ParameterizedTest
        @ValueSource(strings = {SUBJECT, "another-subject"})
        @DisplayName("Should end the presented session, of the same or another subject, and bind the new one")
        void shouldEndThePresentedSession(String earlierSubject) {
            String earlier = earlierSession(earlierSubject);

            CallbackOutcome outcome = endpoint.handle(LOGIN_QUERY + state, cookies(bindingCookieHeader, earlier), QUOTA_KEY, T0);

            assertAll("the browser is left with exactly the new session",
                    () -> assertEquals(302, outcome.status()),
                    () -> assertEquals(Optional.empty(), sessionBinding.resolve(earlier, T0),
                            "the earlier session's cookie resolves nothing"),
                    () -> assertEquals(Optional.of(SUBJECT),
                            sessionBinding.resolve(newSessionCookie(outcome), T0).map(SessionRecord::sub),
                            "the new session resolves"),
                    () -> assertEquals(1, sessionStore.size(), "and it is the only session held"));
        }

        @Test
        @DisplayName("Should end the presented session before binding: a store of one takes the new session")
        void shouldEndBeforeBinding() {
            InMemorySessionStore storeOfOne = new InMemorySessionStore(1, SESSION_TTL, Integer.MAX_VALUE,
                    sessionId -> {
                    });
            SessionBinding binding = new ServerSessionBinding(storeOfOne, sessionCodec);
            String earlier = earlierSession(binding, SUBJECT, T0.plus(SESSION_TTL));

            CallbackOutcome outcome = endpoint(successfulExchange(), binding)
                    .handle(LOGIN_QUERY + state, cookies(bindingCookieHeader, earlier), QUOTA_KEY, T0);

            assertEquals(302, outcome.status(), "the earlier session's place is free for the new one");
            assertTrue(binding.resolve(newSessionCookie(outcome), T0).isPresent());
        }

        @Test
        @DisplayName("Control: the same full store refuses a login that presents no session")
        void fullStoreRefusesLoginPresentingNoSession() {
            InMemorySessionStore storeOfOne = new InMemorySessionStore(1, SESSION_TTL, Integer.MAX_VALUE,
                    sessionId -> {
                    });
            SessionBinding binding = new ServerSessionBinding(storeOfOne, sessionCodec);
            String earlier = earlierSession(binding, "another-subject", T0.plus(SESSION_TTL));

            CallbackOutcome outcome = endpoint(successfulExchange(), binding)
                    .handle(LOGIN_QUERY + state, bindingCookieHeader, QUOTA_KEY, T0);

            assertEquals(500, outcome.status(), "nothing made room, so the bind is refused at the store bound");
            assertTrue(binding.resolve(earlier, T0).isPresent(), "and the session that was not presented lives on");
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "; " + SessionCookieCodec.DEFAULT_COOKIE_NAME + "=not-a-handle",
                "; unrelated=value"})
        @DisplayName("Should end no session when the request presents none it can resolve")
        void shouldEndNothingWithoutAResolvableSession(String furtherCookies) {
            String notPresented = earlierSession(SUBJECT);

            CallbackOutcome outcome = endpoint.handle(LOGIN_QUERY + state, bindingCookieHeader + furtherCookies, QUOTA_KEY, T0);

            assertAll("the login binds as before and touches no other session",
                    () -> assertEquals(302, outcome.status()),
                    () -> assertTrue(sessionBinding.resolve(notPresented, T0).isPresent(),
                            "a session of the same subject in another browser is left alone"),
                    () -> assertEquals(2, sessionStore.size()));
        }

        @Test
        @DisplayName("Should bind as before when the presented session has already expired")
        void shouldBindWhenThePresentedSessionExpired() {
            String expired = earlierSession(sessionBinding, SUBJECT, T0.minusSeconds(1));

            CallbackOutcome outcome = endpoint.handle(LOGIN_QUERY + state, cookies(bindingCookieHeader, expired), QUOTA_KEY, T0);

            assertEquals(302, outcome.status());
            assertTrue(sessionBinding.resolve(newSessionCookie(outcome), T0).isPresent());
        }

        static Stream<Arguments> refusedCallbacks() {
            return Stream.of(
                    Arguments.of("a state that does not match the bound record", "code=abc&state=not-the-bound-state",
                            true, 403),
                    Arguments.of("no binding cookie", "code=abc&state=%s", false, 403),
                    Arguments.of("an identity-provider error", "error=access_denied&state=%s", true, 400),
                    Arguments.of("a duplicated code", "code=first&code=second&state=%s", true, 400),
                    Arguments.of("a missing state", "code=abc", true, 400));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("refusedCallbacks")
        @DisplayName("Should leave the presented session alone when the callback is refused")
        void shouldLeaveThePresentedSessionOnRefusal(String what, String query, boolean withBindingCookie,
                int expectedStatus) {
            String earlier = earlierSession(SUBJECT);
            String cookieHeader = withBindingCookie ? cookies(bindingCookieHeader, earlier) : earlier;

            CallbackOutcome outcome = endpoint.handle(query.formatted(state), cookieHeader, QUOTA_KEY, T0);

            assertEquals(expectedStatus, outcome.status(), "precondition: the callback is refused for " + what);
            assertTrue(sessionBinding.resolve(earlier, T0).isPresent(), "the presented session still resolves");
        }

        @Test
        @DisplayName("Should leave the presented session alone when the code exchange fails")
        void shouldLeaveThePresentedSessionOnExchangeFailure() {
            String earlier = earlierSession(SUBJECT);
            CodeExchange failing = (context, params) -> {
                throw new ClientProtocolException("token endpoint rejected the code");
            };

            CallbackOutcome outcome = endpoint(failing, sessionBinding)
                    .handle(LOGIN_QUERY + state, cookies(bindingCookieHeader, earlier), QUOTA_KEY, T0);

            assertEquals(400, outcome.status(), "precondition: the exchange failure is answered 400");
            assertTrue(sessionBinding.resolve(earlier, T0).isPresent(), "the presented session still resolves");
        }

        @Test
        @DisplayName("Should leave the presented session alone when the validated tokens name no subject")
        void shouldLeaveThePresentedSessionWithoutASubject() {
            String earlier = earlierSession(SUBJECT);
            AuthorizationCodeFlow.AuthenticationResult subjectless = new AuthorizationCodeFlow.AuthenticationResult(
                    new AccessTokenContent(new HashMap<>(), RAW_ACCESS_TOKEN),
                    new IdTokenContent(new HashMap<>(), RAW_ID_TOKEN), null);

            CallbackOutcome outcome = endpoint((context, params) -> subjectless, sessionBinding)
                    .handle(LOGIN_QUERY + state, cookies(bindingCookieHeader, earlier), QUOTA_KEY, T0);

            assertAll("a login that cannot name its user is refused and ends nothing",
                    () -> assertEquals(400, outcome.status(), "precondition: the callback is refused"),
                    () -> assertTrue(outcome.setCookieHeaders().isEmpty(), "the refusal sets no cookie"),
                    () -> assertTrue(sessionBinding.resolve(earlier, T0).isPresent(),
                            "the presented session still resolves"),
                    () -> assertEquals(1, sessionStore.size(), "and no session was bound"));
        }

        @Test
        @DisplayName("Should end the subject's oldest session when a login from another browser exceeds a bound of one")
        void shouldEndOldestSessionOfTheSubjectAtItsBound() {
            InMemorySessionStore boundOfOne = new InMemorySessionStore(16, SESSION_TTL, 1, sessionId -> {
            });
            SessionBinding binding = new ServerSessionBinding(boundOfOne, sessionCodec);
            String otherBrowser = earlierSession(binding, SUBJECT, T0.plus(SESSION_TTL));

            CallbackOutcome outcome = endpoint(successfulExchange(), binding)
                    .handle(LOGIN_QUERY + state, bindingCookieHeader, QUOTA_KEY, T0);

            assertAll("the second login is answered as any login; the first browser is logged out",
                    () -> assertEquals(302, outcome.status()),
                    () -> assertEquals(Optional.empty(), binding.resolve(otherBrowser, T0),
                            "the first browser's cookie resolves nothing"),
                    () -> assertTrue(binding.resolve(newSessionCookie(outcome), T0).isPresent()));
        }

        @Test
        @DisplayName("Should not count the session the same browser presented towards the subject's bound")
        void shouldNotCountThePresentedSessionTowardsTheBound() {
            InMemorySessionStore boundOfTwo = new InMemorySessionStore(16, SESSION_TTL, 2, sessionId -> {
            });
            SessionBinding binding = new ServerSessionBinding(boundOfTwo, sessionCodec);
            String otherBrowser = earlierSession(binding, SUBJECT, T0.plus(SESSION_TTL));
            String thisBrowser = earlierSession(binding, SUBJECT, T0.plus(SESSION_TTL));

            CallbackOutcome outcome = endpoint(successfulExchange(), binding)
                    .handle(LOGIN_QUERY + state, cookies(bindingCookieHeader, thisBrowser), QUOTA_KEY, T0);

            assertAll("the re-login replaced this browser's session and ended no other",
                    () -> assertEquals(302, outcome.status()),
                    () -> assertEquals(Optional.empty(), binding.resolve(thisBrowser, T0)),
                    () -> assertTrue(binding.resolve(otherBrowser, T0).isPresent(),
                            "the subject's older session in another browser — the one the bound would end — lives on"),
                    () -> assertTrue(binding.resolve(newSessionCookie(outcome), T0).isPresent()),
                    () -> assertEquals(2, boundOfTwo.size()));
        }

        @Test
        @DisplayName("Cookie mode: a login presenting an earlier sealed cookie binds the new session")
        void cookieModeBindsTheNewSession() {
            SessionBinding binding = cookieBinding();
            String earlier = earlierSession(binding, "another-subject", T0.plus(SESSION_TTL));

            CallbackOutcome outcome = endpoint(successfulExchange(), binding)
                    .handle(LOGIN_QUERY + state, cookies(bindingCookieHeader, earlier), QUOTA_KEY, T0);

            assertAll("the browser's cookie is replaced; nothing server-side holds the earlier one",
                    () -> assertEquals(302, outcome.status()),
                    () -> assertNotEquals(earlier, newSessionCookie(outcome)),
                    () -> assertEquals(Optional.of(SUBJECT),
                            binding.resolve(newSessionCookie(outcome), T0).map(SessionRecord::sub)),
                    () -> assertEquals(Optional.of("another-subject"),
                            binding.resolve(earlier, T0).map(SessionRecord::sub),
                            "a copy of the earlier sealed cookie stays valid until its own expiry"));
        }
    }

    @Nested
    @DisplayName("Successful login")
    class SuccessfulLogin {

        @Test
        @DisplayName("Should create a session, set the cookies, and redirect to the return URL")
        void shouldCompleteLogin() {
            CallbackOutcome outcome = endpoint.handle("code=auth-code&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);

            assertTrue(outcome.isRedirect(), "a successful login is a 302 redirect");
            assertEquals(302, outcome.status());
            assertEquals(RETURN_URL, outcome.location());
            assertEquals(2, outcome.setCookieHeaders().size(), "one session cookie + one binding-clearing cookie");

            String sessionSetCookie = outcome.setCookieHeaders().getFirst();
            assertTrue(sessionSetCookie.startsWith(SessionCookieCodec.DEFAULT_COOKIE_NAME + "="), sessionSetCookie);
            String bindingClear = outcome.setCookieHeaders().get(1);
            assertTrue(bindingClear.contains(BindingCookieCodec.COOKIE_NAME + "="), bindingClear);
            assertTrue(bindingClear.contains("Max-Age=0"), "the single-use binding cookie is cleared");
        }

        @Test
        @DisplayName("Should store the mediated token material and identity claims under the session id")
        void shouldStoreSession() {
            CallbackOutcome outcome = endpoint.handle("code=auth-code&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);

            String cookieHandle = sessionCodec.readCookieHandle(outcome.setCookieHeaders().getFirst()).orElseThrow();
            Optional<SessionRecord> session = sessionStore.resolve(cookieHandle, T0);

            assertTrue(session.isPresent(), "the session was created under the opaque id from the cookie");
            SessionRecord sessionRecord = session.get();
            assertEquals(RAW_ACCESS_TOKEN, sessionRecord.accessToken());
            assertEquals(RAW_ID_TOKEN, sessionRecord.idToken());
            assertEquals(SUBJECT, sessionRecord.sub());
            assertEquals(IDP_SID, sessionRecord.sid());
            assertEquals(T0.plus(SESSION_TTL), sessionRecord.expiresAt(), "the session TTL is absolute from login");
        }

        @Test
        @DisplayName("Should mint a fresh session id per login, keep it out of the cookie, and give the cookie the full ttl")
        void shouldMintFreshSessionIdPerLogin() {
            CallbackOutcome first = endpoint.handle("code=auth-code&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);
            FlowContext secondFlow = FlowContext.create(CALLBACK_URI);
            PendingAuthorizationRecord secondPending =
                    PendingAuthorizationRecord.create(secondFlow, RETURN_URL, REQUESTED_SCOPES, QUOTA_KEY, T0);
            pendingStore.store(secondPending, T0);
            CallbackOutcome second = endpoint.handle("code=auth-code&state=" + secondFlow.state(),
                    cookiePair(bindingCodec.toSetCookieHeader(secondPending.id(), null)), QUOTA_KEY, T0);

            SessionRecord firstSession = storedSessionOf(first);
            SessionRecord secondSession = storedSessionOf(second);
            String firstSetCookie = first.setCookieHeaders().getFirst();

            assertAll("a login creates a session of its own",
                    () -> assertNotEquals(firstSession.sessionId(), secondSession.sessionId(),
                            "each login mints a fresh session id"),
                    () -> assertEquals(2, sessionStore.size(), "two logins are two sessions"),
                    () -> assertFalse(firstSetCookie.contains(firstSession.sessionId()),
                            "the session id never reaches the browser"),
                    () -> assertTrue(firstSetCookie.contains("; Max-Age=" + SESSION_TTL.toSeconds() + ";"),
                            "the login cookie carries the full ttl: " + firstSetCookie));
        }

        /**
         * The refresh token is the component whose omission made the near-expiry refresh silently
         * never fire: {@code TokenRefreshCoordinator.refresh} returns on its first guard when
         * {@code session.refreshToken()} is null, before any logging.
         * Asserting it here is what keeps the exchange's third component wired into the session.
         */
        @Test
        @DisplayName("Should seed the session with the refresh token the exchange returned")
        void shouldSeedRefreshTokenFromExchange() {
            CallbackOutcome outcome = endpoint.handle("code=auth-code&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);

            SessionRecord sessionRecord = storedSessionOf(outcome);

            assertEquals(RAW_REFRESH_TOKEN, sessionRecord.refreshToken(),
                    "without the exchange's refresh token on the session the coordinator short-circuits "
                            + "on its null guard and no refresh can ever run");
        }

        /**
         * The matched negative control: an authorization server that grants no refresh token is a
         * normal outcome, not an error, so the login must still complete and simply leave the
         * component absent — never substitute a placeholder that would drive the coordinator past its
         * null guard into a refresh it cannot perform.
         */
        @Test
        @DisplayName("Should complete the login with a null refresh token when the IdP granted none")
        void shouldCompleteLoginWithoutRefreshToken() {
            CallbackEndpoint noRefreshToken = endpoint(exchangeReturning(null), sessionBinding);

            CallbackOutcome outcome = noRefreshToken.handle("code=auth-code&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);

            assertTrue(outcome.isRedirect(), "a refresh token the IdP never issued is not a login failure");
            assertNull(storedSessionOf(outcome).refreshToken(),
                    "an absent grant stays absent on the session rather than becoming a placeholder");
        }

        private SessionRecord storedSessionOf(CallbackOutcome outcome) {
            String cookieHandle = sessionCodec.readCookieHandle(outcome.setCookieHeaders().getFirst()).orElseThrow();
            return sessionStore.resolve(cookieHandle, T0).orElseThrow();
        }

        @Test
        @DisplayName("Should consume the pending record exactly once (single-use)")
        void shouldConsumePendingRecordOnce() {
            endpoint.handle("code=auth-code&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);

            assertTrue(pendingStore.consume(recordId, state, T0).isEmpty(), "the pending record was consumed by the callback");
        }
    }

    @Nested
    @DisplayName("Active scope set A")
    class ActiveScopeSet {

        private SessionRecord loginWith(@Nullable ClaimValue scopeClaim) {
            CallbackEndpoint scoped = endpoint(exchangeReturning(RAW_REFRESH_TOKEN, scopeClaim), sessionBinding);
            CallbackOutcome outcome = scoped.handle("code=auth-code&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);
            assertTrue(outcome.isRedirect(), "the login completes");
            String cookieHandle = sessionCodec.readCookieHandle(outcome.setCookieHeaders().getFirst()).orElseThrow();
            return sessionStore.resolve(cookieHandle, T0).orElseThrow();
        }

        @Test
        @DisplayName("Should set A to the access token's granted scope, not the requested set")
        void shouldTakeGrantedScope() {
            SessionRecord session = loginWith(ClaimValue.forPlainString("openid profile orders:read"));

            assertEquals(Set.of("openid", "profile", "orders:read"), session.activeScopes(),
                    "the identity provider may narrow the request, so the granted scope is authoritative");
        }

        @Test
        @DisplayName("Should set A from a list-typed scope claim")
        void shouldTakeListTypedGrantedScope() {
            SessionRecord session = loginWith(ClaimValue.forList("openid orders:read",
                    List.of("openid", "orders:read")));

            assertEquals(Set.of("openid", "orders:read"), session.activeScopes());
        }

        @Test
        @DisplayName("Should fall back to the pending record's requested set when the token has no scope claim")
        void shouldFallBackToRequestedScopes() {
            SessionRecord session = loginWith(null);

            assertEquals(Set.copyOf(REQUESTED_SCOPES), session.activeScopes(),
                    "without a scope claim the requested set is the only honest source for A");
        }

        @Test
        @DisplayName("Should fall back to the requested set when the token's scope claim is blank")
        void shouldFallBackOnBlankScopeClaim() {
            SessionRecord session = loginWith(ClaimValue.forPlainString("   "));

            assertEquals(Set.copyOf(REQUESTED_SCOPES), session.activeScopes());
        }
    }

    @Nested
    @DisplayName("Granted scope set S at login")
    class GrantedScopeSetAtLogin {

        private SessionRecord loginWith(@Nullable ClaimValue scopeClaim) {
            CallbackEndpoint scoped = endpoint(exchangeReturning(RAW_REFRESH_TOKEN, scopeClaim), sessionBinding);
            CallbackOutcome outcome = scoped.handle("code=auth-code&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);
            assertTrue(outcome.isRedirect(), "the login completes");
            String cookieHandle = sessionCodec.readCookieHandle(outcome.setCookieHeaders().getFirst()).orElseThrow();
            return sessionStore.resolve(cookieHandle, T0).orElseThrow();
        }

        @Test
        @DisplayName("Should set S equal to A when A comes from the token's scope claim")
        void shouldSetGrantedToActiveFromScopeClaim() {
            SessionRecord session = loginWith(ClaimValue.forPlainString("openid profile orders:read"));

            assertEquals(Set.of("openid", "profile", "orders:read"), session.grantedScopes(),
                    "a fresh login has been granted exactly what the token carries");
            assertEquals(session.activeScopes(), session.grantedScopes(), "S = A at login");
        }

        @Test
        @DisplayName("Should set S equal to A when A falls back to the requested set")
        void shouldSetGrantedToActiveFromRequestedFallback() {
            SessionRecord session = loginWith(null);

            assertEquals(Set.copyOf(REQUESTED_SCOPES), session.grantedScopes());
            assertEquals(session.activeScopes(), session.grantedScopes(), "S = A at login");
        }

        @Test
        @DisplayName("Should set S equal to A in cookie mode too, surviving the sealed round trip")
        void shouldSetGrantedToActiveInCookieMode() {
            SessionBinding cookieBinding = cookieBinding();
            CallbackEndpoint cookieEndpoint = endpoint(
                    exchangeReturning(RAW_REFRESH_TOKEN, ClaimValue.forPlainString("openid orders:read")), cookieBinding);

            CallbackOutcome outcome = cookieEndpoint.handle("code=auth-code&state=" + state, bindingCookieHeader, QUOTA_KEY, T0);
            String sessionSetCookie = outcome.setCookieHeaders().getFirst();
            SessionRecord resolved = cookieBinding
                    .resolve(sessionSetCookie.substring(0, sessionSetCookie.indexOf(';')), T0).orElseThrow();

            assertEquals(Set.of("openid", "orders:read"), resolved.activeScopes());
            assertEquals(Set.of("openid", "orders:read"), resolved.grantedScopes(),
                    "the sealed cookie carries S alongside A, so a stateless gateway sees S = A after login");
        }
    }

    /**
     * A callback landing on a widening pending record: it answers the IdP's error or grant for a live
     * session widening its scopes, never minting a session of its own.
     */
    @Nested
    @DisplayName("Widening callback")
    class WideningCallback {

        private static final String WIDEN_RETURN_URL = "/orders/42";
        private static final Set<String> LIVE_SCOPES = Set.of("openid", "profile");
        private static final Set<String> WIDENING_REQUEST = Set.of("openid", "profile", "orders:read");
        private static final String LIVE_ACR = "urn:acr:live";
        private static final Instant LIVE_AUTH_TIME = T0.minusSeconds(60);
        private static final String WIDENED_ACCESS_TOKEN = "widened-access-token";
        private static final String WIDENED_ID_TOKEN = "widened-id-token";
        private static final String WIDENED_REFRESH_TOKEN = "widened-refresh-token";
        private static final String WIDENED_ACR = "urn:acr:widened";
        /** The {@code sid} of the identity-provider session that answers the widening — not the live one. */
        private static final String WIDENED_SID = "idp-sid-other";
        private static final String OTHER_SUBJECT = "user-sub-2";
        private static final Instant CALLBACK_AT = STEP_UP_VERIFIED_AT;
        /** The {@code auth_time} every grant of this fixture's ID token carries, unless a case names its own. */
        private static final String GRANT_AUTH_TIME = "1790000000";
        /**
         * The step-up demand every grant of this fixture satisfies: its {@code acr} is demanded, and its
         * {@code auth_time} lies after {@link #CALLBACK_AT}, inside any {@code max_age}.
         */
        private static final StepUpChallenge SATISFIED_DEMAND = new StepUpChallenge(WIDENED_ACR, 300);

        /** The live session as the binding holds it. */
        private SessionRecord live;
        /** The live session's {@code name=value} request-cookie pair. */
        private String sessionCookie;
        private String wideningState;
        private String wideningBindingCookie;

        /** Binds a live session for {@link #SUBJECT} through {@code binding} and remembers its cookie. */
        private void bindLive(SessionBinding binding) {
            bindLive(binding, LIVE_SCOPES);
        }

        /**
         * Binds a live session whose active scope set is {@link #LIVE_SCOPES} and whose granted scope set
         * is {@code grantedScopes} — a superset models a scope granted earlier that a refresh narrowed away.
         */
        private void bindLive(SessionBinding binding, Set<String> grantedScopes) {
            SessionRecord login = SessionRecord.builder()
                    .sessionId(SessionRecord.newSessionId())
                    .accessToken(RAW_ACCESS_TOKEN)
                    .refreshToken(RAW_REFRESH_TOKEN)
                    .idToken(RAW_ID_TOKEN)
                    .sub(SUBJECT)
                    .sid(IDP_SID)
                    .expiresAt(T0.plus(SESSION_TTL))
                    .acr(LIVE_ACR)
                    .authTime(LIVE_AUTH_TIME)
                    .activeScopes(LIVE_SCOPES)
                    .grantedScopes(grantedScopes)
                    .build();
            SessionBinding.BoundSession bound = binding.bind(login, T0);
            live = bound.session();
            sessionCookie = cookiePair(bound.setCookieHeaders().getFirst());
        }

        /**
         * Stores a scope-widening pending record for {@code sub} with the navigation landing and remembers
         * its binding cookie and state.
         */
        private void pendWidening(String sub, PendingAuthorizationRecord.Widening.Attempt attempt) {
            pendWidening(sub, attempt, PendingAuthorizationRecord.Widening.Landing.NAVIGATION,
                    PendingAuthorizationRecord.Widening.Purpose.SCOPE);
        }

        /**
         * As {@link #pendWidening(String, PendingAuthorizationRecord.Widening.Attempt)}, with its landing and
         * purpose. An RFC 9470 step-up records {@link #SATISFIED_DEMAND}, which every grant of this fixture
         * meets, so these cases exercise the merge exactly as they did before the result check existed.
         */
        private void pendWidening(String sub, PendingAuthorizationRecord.Widening.Attempt attempt,
                PendingAuthorizationRecord.Widening.Landing landing, PendingAuthorizationRecord.Widening.Purpose purpose) {
            pendWidening(sub, attempt, landing, purpose,
                    purpose == PendingAuthorizationRecord.Widening.Purpose.AUTHENTICATION ? SATISFIED_DEMAND : null);
        }

        /** As {@link #pendWidening(String, PendingAuthorizationRecord.Widening.Attempt)}, with every widening component. */
        private void pendWidening(String sub, PendingAuthorizationRecord.Widening.Attempt attempt,
                PendingAuthorizationRecord.Widening.Landing landing, PendingAuthorizationRecord.Widening.Purpose purpose,
                @Nullable StepUpChallenge demand) {
            FlowContext flow = FlowContext.create(CALLBACK_URI);
            PendingAuthorizationRecord pending = PendingAuthorizationRecord.createWidening(flow, WIDEN_RETURN_URL,
                    WIDENING_REQUEST, new PendingAuthorizationRecord.Widening(sub, attempt, landing, purpose, demand),
                    QUOTA_KEY, T0);
            pendingStore.store(pending, T0);
            wideningState = flow.state();
            wideningBindingCookie = cookiePair(bindingCodec.toSetCookieHeader(pending.id(), null));
        }

        private String requestCookies() {
            return wideningBindingCookie + "; " + sessionCookie;
        }

        /** Consumes the record the interactive re-drive's binding cookie names, for the state its request sent. */
        private PendingAuthorizationRecord consumeRedrive(CallbackOutcome outcome) {
            String redriveRecordId = bindingCodec.readBindings(cookiePair(outcome.setCookieHeaders().getFirst()))
                    .getFirst().recordId();
            return pendingStore.consume(redriveRecordId, wideningCalls.getLast().context().state(), CALLBACK_AT)
                    .orElseThrow();
        }

        /**
         * A successful widening grant for {@code subject} whose access token carries {@code scopeClaim}, or
         * no {@code scope} claim when {@code null}. The ID token names a different {@code sid} and
         * {@code auth_time} than the live session, so the merge's keep-vs-take split is observable.
         */
        private static CodeExchange grant(String subject, @Nullable ClaimValue scopeClaim) {
            return grant(subject, scopeClaim, WIDENED_SID);
        }

        /**
         * As {@link #grant(String, ClaimValue)}, with the ID token carrying {@code sid} — or no
         * {@code sid} claim at all when {@code null}.
         */
        private static CodeExchange grant(String subject, @Nullable ClaimValue scopeClaim, @Nullable String sid) {
            return grant(subject, scopeClaim, sid, WIDENED_ACR, GRANT_AUTH_TIME);
        }

        /**
         * As {@link #grant(String, ClaimValue, String)}, with the ID token carrying {@code acr} and
         * {@code authTime} (epoch seconds) — the two claims the step-up result check reads.
         */
        private static CodeExchange grant(String subject, @Nullable ClaimValue scopeClaim, @Nullable String sid,
                String acr, String authTime) {
            Map<String, ClaimValue> accessClaims = new HashMap<>();
            accessClaims.put(ClaimName.SUBJECT.getName(), ClaimValue.forPlainString(subject));
            if (scopeClaim != null) {
                accessClaims.put(ClaimName.SCOPE.getName(), scopeClaim);
            }
            AccessTokenContent access = new AccessTokenContent(accessClaims, WIDENED_ACCESS_TOKEN);
            Map<String, ClaimValue> idClaims = new HashMap<>(Map.of(
                    ClaimName.SUBJECT.getName(), ClaimValue.forPlainString(subject),
                    "acr", ClaimValue.forPlainString(acr),
                    "auth_time", ClaimValue.forPlainString(authTime)));
            if (sid != null) {
                idClaims.put("sid", ClaimValue.forPlainString(sid));
            }
            IdTokenContent id = new IdTokenContent(idClaims, WIDENED_ID_TOKEN);
            AuthorizationCodeFlow.AuthenticationResult result =
                    new AuthorizationCodeFlow.AuthenticationResult(access, id, WIDENED_REFRESH_TOKEN);
            return (context, params) -> result;
        }

        private static CodeExchange fullGrant() {
            return grant(SUBJECT, ClaimValue.forPlainString("openid profile orders:read"));
        }

        private CallbackOutcome error(String error) {
            return endpoint.handle("error=" + error + "&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);
        }

        private SessionRecord resolveServerSession() {
            return sessionBinding.resolve(sessionCookie, CALLBACK_AT).orElseThrow();
        }

        /**
         * Does what a browser does with a widening's answer: it replaces the session cookie it holds by
         * the one the answer set, when it set one. A server-mode widening re-issues the cookie value, so
         * every later request of the test has to carry the returned one.
         */
        private void followReissuedCookie(CallbackOutcome outcome) {
            outcome.setCookieHeaders().stream()
                    .filter(header -> header.startsWith(SessionCookieCodec.DEFAULT_COOKIE_NAME + "="))
                    .findFirst()
                    .ifPresent(header -> sessionCookie = cookiePair(header));
        }

        private static void assertRefused(CallbackOutcome outcome) {
            assertEquals(403, outcome.status());
            assertNull(outcome.location(), "a refusal never redirects the browser round the widening again");
            assertTrue(outcome.setCookieHeaders().isEmpty(), "a refusal touches no cookie, the session's least");
        }

        /**
         * The refusal of an opener widening: the completion page with the {@code refused} outcome,
         * carrying the clear of the consumed binding cookie and nothing else — never a session cookie.
         */
        private void assertOpenerRefused(CallbackOutcome outcome) {
            assertAll("the refused completion page",
                    () -> assertEquals(200, outcome.status(), "the opener learns of the refusal from a page"),
                    () -> assertFalse(outcome.isRedirect(), "a refusal never redirects"),
                    () -> assertNull(outcome.location()),
                    () -> assertNotNull(outcome.body()),
                    () -> assertTrue(outcome.body().contains("\"outcome\": \"refused\""), outcome.body()),
                    () -> assertFalse(outcome.body().contains("\"outcome\": \"completed\""), outcome.body()),
                    () -> assertEquals("text/html; charset=utf-8", outcome.headers().get("Content-Type")),
                    () -> assertEquals(List.of(bindingCodec.toClearingSetCookieHeader(0)), outcome.setCookieHeaders(),
                            "only the binding-cookie clear — the session cookie is not touched"));
        }

        /**
         * Several flows in flight in one browser: two step-ups started from popups or iframes, or a login
         * started in one tab while a step-up runs in another. Each start binds its own proof in a slot the
         * browser does not hold yet, and a callback consumes only the record of its own flow — the one whose
         * {@code state} it returns, among the records its cookies prove.
         */
        @Nested
        @DisplayName("Concurrent flows in one browser")
        class ConcurrentFlows {

            private static final Set<String> NEEDED = Set.of("orders:read");

            private Browser browser;
            private CallbackEndpoint granting;
            /** The records the outer fixture stored for another browser, which no case here touches. */
            private int otherRecords;

            @BeforeEach
            void setUpLiveSessionInABrowser() {
                otherRecords = pendingStore.size();
                bindLive(sessionBinding);
                browser = new Browser();
                browser.put(sessionCookie);
                granting = endpoint(fullGrant(), sessionBinding);
            }

            /** Starts an opener step-up from the browser's current cookies and returns the state it sent. */
            private String startStepUp() {
                return startStepUp(browser.cookieHeader());
            }

            /** Starts an opener step-up from a request that carried {@code requestCookies}; the browser applies it. */
            private String startStepUp(String requestCookies) {
                LoginRedirect started = sessionWidening.initiate(live, null, NEEDED,
                        PendingAuthorizationRecord.Widening.Landing.OPENER, requestCookies, QUOTA_KEY, T0);
                browser.apply(started.setCookieHeaders());
                return wideningCalls.getLast().context().state();
            }

            /** Starts a login from the browser's current cookies and returns the state it sent. */
            private String startLogin() {
                List<FlowContext> contexts = new ArrayList<>();
                LoginFlow loginFlow = new LoginFlow(scopes -> {
                    FlowContext context = FlowContext.create(CALLBACK_URI);
                    contexts.add(context);
                    return new AuthorizationCodeFlow.AuthorizationRedirect(WIDENING_AUTHORIZATION_URL, context);
                }, pendingStore, bindingCodec, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, RETURN_URL, Clock.fixed(T0, ZoneOffset.UTC));
                LoginRedirect started = loginFlow.initiate(RETURN_URL, REQUESTED_SCOPES, browser.cookieHeader(),
                        QUOTA_KEY, T0);
                browser.apply(started.setCookieHeaders());
                return contexts.getFirst().state();
            }

            /** Delivers the callback of the flow that sent {@code flowState}, as the browser sends it. */
            private CallbackOutcome callback(String flowState) {
                CallbackOutcome outcome = granting.handle("code=auth-code&state=" + flowState, browser.cookieHeader(),
                        QUOTA_KEY, CALLBACK_AT);
                browser.apply(outcome.setCookieHeaders());
                return outcome;
            }

            private static void assertStepUpCompleted(CallbackOutcome outcome) {
                assertEquals(200, outcome.status(), "the step-up lands on the completion page");
                assertNotNull(outcome.body());
                assertTrue(outcome.body().contains("\"outcome\": \"completed\""), outcome.body());
            }

            @ParameterizedTest(name = "first-started callback arrives first: {0}")
            @ValueSource(booleans = {true, false})
            @DisplayName("Should complete two step-ups started in one browser whichever callback arrives first")
            void shouldCompleteTwoStepUpsInEitherOrder(boolean firstArrivesFirst) {
                String first = startStepUp();
                String second = startStepUp();

                assertEquals(2, browser.bindingCount(), "each step-up holds its own proof");
                CallbackOutcome earlier = callback(firstArrivesFirst ? first : second);
                CallbackOutcome later = callback(firstArrivesFirst ? second : first);

                assertStepUpCompleted(earlier);
                assertStepUpCompleted(later);
                assertEquals(0, browser.bindingCount(), "each callback cleared its own proof");
                assertEquals(otherRecords, pendingStore.size(), "both records were consumed, each by its own callback");
            }

            @ParameterizedTest(name = "login callback arrives first: {0}")
            @ValueSource(booleans = {true, false})
            @DisplayName("Should complete a login and a step-up started in one browser whichever callback arrives first")
            void shouldCompleteALoginAndAStepUpInEitherOrder(boolean loginArrivesFirst) {
                String stepUp = startStepUp();
                String login = startLogin();

                assertEquals(2, browser.bindingCount(), "the login did not overwrite the step-up's proof");
                if (loginArrivesFirst) {
                    CallbackOutcome loggedIn = callback(login);
                    assertEquals(302, loggedIn.status());
                    assertEquals(RETURN_URL, loggedIn.location());
                    assertStepUpCompleted(callback(stepUp));
                } else {
                    assertStepUpCompleted(callback(stepUp));
                    CallbackOutcome loggedIn = callback(login);
                    assertEquals(302, loggedIn.status());
                    assertEquals(RETURN_URL, loggedIn.location());
                }
                assertEquals(otherRecords, pendingStore.size(), "both records were consumed, each by its own callback");
            }

            @Test
            @DisplayName("Should refuse a callback whose cookies prove only another flow, consuming nothing")
            void shouldRefuseACallbackHoldingOnlyAnotherFlowsProof() {
                String first = startStepUp();
                String firstProofOnly = browser.cookieHeader();
                String second = startStepUp();

                CallbackOutcome refused = granting.handle("code=auth-code&state=" + second, firstProofOnly, QUOTA_KEY,
                        CALLBACK_AT);

                assertRefused(refused);
                assertEquals(otherRecords + 2, pendingStore.size(), "neither record was consumed");
                assertStepUpCompleted(callback(first));
                assertStepUpCompleted(callback(second));
            }

            @Test
            @DisplayName("Should refuse a forged state 403 without consuming any record the cookies prove")
            void shouldRefuseAForgedState() {
                String first = startStepUp();
                String second = startStepUp();

                CallbackOutcome refused = granting.handle("code=auth-code&state=forged-state", browser.cookieHeader(),
                        QUOTA_KEY, CALLBACK_AT);

                assertRefused(refused);
                assertEquals(otherRecords + 2, pendingStore.size(), "neither record was consumed");
                assertStepUpCompleted(callback(first));
                assertStepUpCompleted(callback(second));
            }

            @Test
            @DisplayName("Should clear only its own proof on success, and refuse the replayed callback 403")
            void shouldClearOnlyItsOwnProofAndRefuseAReplay() {
                String first = startStepUp();
                String second = startStepUp();
                String beforeCallback = browser.cookieHeader();

                CallbackOutcome completed = callback(first);

                assertStepUpCompleted(completed);
                assertTrue(completed.setCookieHeaders().contains(bindingCodec.toClearingSetCookieHeader(0)),
                        completed.setCookieHeaders().toString());
                assertFalse(completed.setCookieHeaders().stream()
                                .anyMatch(header -> header.startsWith(BindingCookieCodec.COOKIE_NAMES.get(1) + "=")),
                        "the other flow's proof is never touched: " + completed.setCookieHeaders());
                assertEquals(1, browser.bindingCount());
                assertRefused(granting.handle("code=auth-code&state=" + first, beforeCallback, QUOTA_KEY, CALLBACK_AT));
                assertStepUpCompleted(callback(second));
            }

            @Test
            @DisplayName("Should clear only its own proof on an opener refusal")
            void shouldClearOnlyItsOwnProofOnARefusal() {
                String first = startStepUp();
                String second = startStepUp();
                CallbackEndpoint refusing = endpoint(grant(OTHER_SUBJECT, ClaimValue.forPlainString("openid orders:read")),
                        sessionBinding);

                CallbackOutcome refused = refusing.handle("code=auth-code&state=" + second, browser.cookieHeader(),
                        QUOTA_KEY, CALLBACK_AT);

                assertEquals(200, refused.status());
                assertEquals(List.of(bindingCodec.toClearingSetCookieHeader(1)), refused.setCookieHeaders(),
                        "the refusal clears the proof of its own flow and no other");
                browser.apply(refused.setCookieHeaders());
                assertStepUpCompleted(callback(first));
            }

            /**
             * The pinned limit: two starts whose requests carried the same {@code Cookie} header — sent before
             * either answer reached the browser — are bound in the same slot, so the answer the browser applies
             * last replaces the other's proof. That flow's callback is refused and consumes nothing; the other
             * completes.
             */
            @Test
            @DisplayName("Should refuse, without consuming anything, the flow whose proof a simultaneous start replaced (pinned limit)")
            void shouldPinTheSimultaneousStartLimit() {
                String priorHeader = browser.cookieHeader();
                String overwritten = startStepUp(priorHeader);
                String kept = startStepUp(priorHeader);

                assertEquals(1, browser.bindingCount(), "both starts were bound in the slot the prior header left free");
                assertRefused(granting.handle("code=auth-code&state=" + overwritten, browser.cookieHeader(), QUOTA_KEY,
                        CALLBACK_AT));
                assertEquals(otherRecords + 2, pendingStore.size(), "the refused callback consumed nothing");
                assertStepUpCompleted(callback(kept));
            }
        }

        @Nested
        @DisplayName("IdP error on the silent attempt")
        class SilentError {

            @BeforeEach
            void setUpLiveSilentWidening() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);
            }

            @ParameterizedTest(name = "{0} re-drives exactly one interactive attempt")
            @ValueSource(strings = {"login_required", "interaction_required", "consent_required",
                    "account_selection_required"})
            @DisplayName("Should re-drive exactly one interactive attempt when the silent attempt needs interaction")
            void shouldRedriveOneInteractiveAttempt(String interactionNeeded) {
                CallbackOutcome outcome = error(interactionNeeded);

                assertEquals(302, outcome.status());
                assertEquals(WIDENING_AUTHORIZATION_URL, outcome.location(), "the browser goes back to the IdP");
                assertEquals(1, outcome.setCookieHeaders().size(), "only a new binding cookie, no session cookie");
                assertEquals(1, wideningCalls.size(), "exactly one re-drive");
                assertFalse(wideningCalls.getFirst().silent(), "the re-drive is the interactive attempt");
                assertEquals(WIDENING_REQUEST, wideningCalls.getFirst().scopes(), "the same scopes as the silent one");
                PendingAuthorizationRecord interactive = consumeRedrive(outcome);
                assertTrue(outcome.setCookieHeaders().getFirst().startsWith(BindingCookieCodec.COOKIE_NAME + "="),
                        "the re-drive takes over the slot of the record it consumed");
                assertEquals(PendingAuthorizationRecord.Widening.Attempt.INTERACTIVE, interactive.widening().attempt());
                assertEquals(SUBJECT, interactive.widening().sub());
                assertEquals(WIDEN_RETURN_URL, interactive.returnUrl(), "the same return URL as the silent one");
                assertEquals(live, resolveServerSession(), "the re-drive leaves the live session unchanged");
            }

            /**
             * QR-235: this is where the unread {@code iss} mattered. {@code login_required} on the
             * silent attempt drives an interactive re-drive; an error response that fails the issuer
             * check must not. The matched control is {@link #shouldRedriveOneInteractiveAttempt}, which
             * runs the same request through a check that passes.
             */
            @Test
            @DisplayName("Should not re-drive on an error response that fails the issuer check (QR-235)")
            void shouldNotRedriveOnAnErrorResponseThatFailsTheIssuerCheck() {
                List<CallbackParameters> checked = new ArrayList<>();
                CallbackEndpoint checking = endpoint(successfulExchange(), refusingIssuerCheck(checked), sessionBinding);
                int pendingBefore = pendingStore.size();

                CallbackOutcome outcome = checking.handle("error=login_required&state=" + wideningState,
                        requestCookies(), CALLBACK_QUOTA_KEY, CALLBACK_AT);

                assertAll("a login_required that fails the issuer check",
                        () -> assertNotEquals(302, outcome.status(), "the browser is not sent back to the IdP"),
                        () -> assertEquals(List.of(), wideningCalls, "no interactive request is pushed"),
                        () -> assertEquals(1, checked.size(), "the check saw the response"),
                        () -> assertEquals(pendingBefore - 1, pendingStore.size(),
                                "the silent record is consumed and no re-drive record replaces it"),
                        () -> assertEquals(live, resolveServerSession(), "the live session is unchanged"));
            }

            @Test
            @DisplayName("Should count the re-drive record under the callback request's quota key, not the silent record's")
            void shouldCountRedriveUnderCallbackQuotaKey() {
                CallbackOutcome outcome = endpoint.handle("error=login_required&state=" + wideningState,
                        requestCookies(), CALLBACK_QUOTA_KEY, CALLBACK_AT);

                PendingAuthorizationRecord interactive = consumeRedrive(outcome);
                assertEquals(CALLBACK_QUOTA_KEY, interactive.quotaKey(),
                        "the request that re-drives the widening is the one whose source the record is counted under");
            }

            @Test
            @DisplayName("Should propagate a saturated store's refusal of the re-drive, set no cookie, keep the session")
            void shouldPropagateRedriveRefusal() {
                InMemoryPendingAuthorizationStore saturated = new InMemoryPendingAuthorizationStore(1, _ -> {
                });
                saturated.store(PendingAuthorizationRecord.create(FlowContext.create(CALLBACK_URI), RETURN_URL,
                        REQUESTED_SCOPES, "203.0.113.99", T0), T0);
                SessionWidening refusingWidening = new SessionWidening((scopes, silent) -> {
                    FlowContext context = FlowContext.create(CALLBACK_URI);
                    wideningCalls.add(new WideningCall(Set.copyOf(scopes), silent, context));
                    return new AuthorizationCodeFlow.AuthorizationRedirect(WIDENING_AUTHORIZATION_URL, context);
                }, saturated, bindingCodec, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, RETURN_URL, Clock.fixed(T0, ZoneOffset.UTC));
                CallbackEndpoint refusing = new CallbackEndpoint(successfulExchange(), PASSING_ISSUER_CHECK, pendingStore, bindingCodec,
                        sessionBinding, SESSION_TTL, refusingWidening, new StepUpCompletionPage(GATEWAY_ORIGIN),
                        stepUpResultVerifier());
                String query = "error=login_required&state=" + wideningState;
                String cookies = requestCookies();

                GatewayException thrown = assertThrows(GatewayException.class,
                        () -> refusing.handle(query, cookies, CALLBACK_QUOTA_KEY, CALLBACK_AT),
                        "the refusal replaces the 302, so no new binding cookie is set");

                assertEquals(EventType.PENDING_AUTHORIZATION_SATURATED, thrown.getEventType());
                assertEquals(1, wideningCalls.size(), "the refusal follows the pushed interactive request");
                assertEquals(1, saturated.size(), "the saturated store holds no re-drive record");
                assertEquals(live, resolveServerSession(), "the live session is unchanged");
            }

            /**
             * The re-drive's request is pushed (ADR-0058), and the seam raises a refused push as the
             * {@code 502} event before the widening stores anything. The callback lets it propagate
             * exactly as before the push moved into the engine: no {@code 302}, no new binding cookie, the
             * live session untouched. The matched control is {@link #shouldRedriveOneInteractiveAttempt}.
             */
            @Test
            @DisplayName("Should propagate a refused re-drive push as the 502 refusal, set no cookie, keep the session")
            void shouldPropagateARefusedRedrivePush() {
                GatewayException pushRefused = new GatewayException(EventType.UPSTREAM_ERROR,
                        "Pushed authorization request refused (push-failed)");
                SessionWidening refusingWidening = new SessionWidening((scopes, silent) -> {
                    wideningCalls.add(new WideningCall(Set.copyOf(scopes), silent, FlowContext.create(CALLBACK_URI)));
                    throw pushRefused;
                }, pendingStore, bindingCodec, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, RETURN_URL, Clock.fixed(T0, ZoneOffset.UTC));
                CallbackEndpoint refusing = new CallbackEndpoint(successfulExchange(), PASSING_ISSUER_CHECK, pendingStore, bindingCodec,
                        sessionBinding, SESSION_TTL, refusingWidening, new StepUpCompletionPage(GATEWAY_ORIGIN),
                        stepUpResultVerifier());
                String query = "error=login_required&state=" + wideningState;
                String cookies = requestCookies();
                int pendingBefore = pendingStore.size();

                GatewayException thrown = assertThrows(GatewayException.class,
                        () -> refusing.handle(query, cookies, CALLBACK_QUOTA_KEY, CALLBACK_AT),
                        "the refusal replaces the 302, so no new binding cookie is set");

                assertAll("a refused re-drive push",
                        () -> assertSame(pushRefused, thrown, "the seam's refusal reaches the edge unchanged"),
                        () -> assertEquals(502, thrown.getEventType().httpStatus()),
                        () -> assertEquals(1, wideningCalls.size(), "the interactive request was asked for once"),
                        () -> assertFalse(wideningCalls.getFirst().silent(), "and it was the interactive one"),
                        () -> assertEquals(pendingBefore - 1, pendingStore.size(),
                                "the silent record was consumed and no re-drive record was stored"),
                        () -> assertEquals(live, resolveServerSession(), "the live session is unchanged"));
            }

            /**
             * The opener counterpart of {@link #shouldPropagateARefusedRedrivePush}: a silent widening the
             * step-up endpoint started for an upstream's challenge, whose interactive re-drive push the
             * identity provider refuses, is answered the refused completion page — the same answer a push
             * refused at the step-up start gets — so the popup learns of it instead of showing a bare
             * {@code 502}. Nothing is stored and the live session is unchanged.
             */
            @Test
            @DisplayName("Should answer an opener widening's refused re-drive push with the refused completion page")
            void shouldAnswerRefusedRedrivePushOfOpenerWithRefusedPage() {
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT,
                        PendingAuthorizationRecord.Widening.Landing.OPENER, PendingAuthorizationRecord.Widening.Purpose.SCOPE);
                SessionWidening refusingWidening = new SessionWidening((scopes, silent) -> {
                    wideningCalls.add(new WideningCall(Set.copyOf(scopes), silent, FlowContext.create(CALLBACK_URI)));
                    throw new GatewayException(EventType.UPSTREAM_ERROR, "Pushed authorization request refused (push-failed)");
                }, pendingStore, bindingCodec, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, RETURN_URL, Clock.fixed(T0, ZoneOffset.UTC));
                CallbackEndpoint refusing = new CallbackEndpoint(successfulExchange(), PASSING_ISSUER_CHECK, pendingStore, bindingCodec,
                        sessionBinding, SESSION_TTL, refusingWidening, new StepUpCompletionPage(GATEWAY_ORIGIN),
                        stepUpResultVerifier());
                int pendingBefore = pendingStore.size();

                CallbackOutcome outcome = refusing.handle("error=login_required&state=" + wideningState,
                        requestCookies(), CALLBACK_QUOTA_KEY, CALLBACK_AT);

                assertOpenerRefused(outcome);
                assertAll("a refused re-drive push of an opener widening",
                        () -> assertEquals(1, wideningCalls.size(), "the interactive request was asked for once"),
                        () -> assertFalse(wideningCalls.getFirst().silent(), "and it was the interactive one"),
                        () -> assertEquals(pendingBefore - 1, pendingStore.size(),
                                "the silent record was consumed and no re-drive record was stored"),
                        () -> assertEquals(live, resolveServerSession(), "the live session is unchanged"));
            }

            /**
             * A saturated pending store on the same re-drive is not a judgement of the step-up: it stays the
             * bare {@code 503} for an opener widening too, exactly as {@link #shouldPropagateRedriveRefusal}
             * pins it for the navigation landing.
             */
            @Test
            @DisplayName("Should still propagate a saturated store's refusal of an opener widening's re-drive")
            void shouldPropagateSaturatedRedriveOfOpener() {
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT,
                        PendingAuthorizationRecord.Widening.Landing.OPENER, PendingAuthorizationRecord.Widening.Purpose.SCOPE);
                InMemoryPendingAuthorizationStore saturated = new InMemoryPendingAuthorizationStore(1, _ -> {
                });
                saturated.store(PendingAuthorizationRecord.create(FlowContext.create(CALLBACK_URI), RETURN_URL,
                        REQUESTED_SCOPES, "203.0.113.99", T0), T0);
                SessionWidening refusingWidening = new SessionWidening((scopes, silent) -> {
                    FlowContext context = FlowContext.create(CALLBACK_URI);
                    wideningCalls.add(new WideningCall(Set.copyOf(scopes), silent, context));
                    return new AuthorizationCodeFlow.AuthorizationRedirect(WIDENING_AUTHORIZATION_URL, context);
                }, saturated, bindingCodec, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE, RETURN_URL, Clock.fixed(T0, ZoneOffset.UTC));
                CallbackEndpoint refusing = new CallbackEndpoint(successfulExchange(), PASSING_ISSUER_CHECK, pendingStore, bindingCodec,
                        sessionBinding, SESSION_TTL, refusingWidening, new StepUpCompletionPage(GATEWAY_ORIGIN),
                        stepUpResultVerifier());
                String query = "error=login_required&state=" + wideningState;
                String cookies = requestCookies();

                GatewayException thrown = assertThrows(GatewayException.class,
                        () -> refusing.handle(query, cookies, CALLBACK_QUOTA_KEY, CALLBACK_AT),
                        "a saturated store is answered the bare 503, not the completion page");

                assertEquals(EventType.PENDING_AUTHORIZATION_SATURATED, thrown.getEventType());
                assertEquals(1, wideningCalls.size(), "the refusal follows the pushed interactive request");
                assertEquals(1, saturated.size(), "the saturated store holds no re-drive record");
                assertEquals(live, resolveServerSession(), "the live session is unchanged");
            }

            @ParameterizedTest(name = "a second {0} is terminal")
            @ValueSource(strings = {"login_required", "interaction_required", "consent_required",
                    "account_selection_required"})
            @DisplayName("Should refuse the same error on the interactive attempt: 403, no further redirect, session unchanged")
            void shouldRefuseSameErrorOnInteractiveAttempt(String interactionNeeded) {
                CallbackOutcome redrive = error(interactionNeeded);
                String interactiveBinding = cookiePair(redrive.setCookieHeaders().getFirst());
                String interactiveState = wideningCalls.getFirst().context().state();

                CallbackOutcome second = endpoint.handle("error=" + interactionNeeded + "&state=" + interactiveState,
                        interactiveBinding + "; " + sessionCookie, QUOTA_KEY, CALLBACK_AT);

                assertRefused(second);
                assertEquals(1, wideningCalls.size(), "the interactive attempt is never re-driven — no loop");
                assertEquals(live, resolveServerSession());
                LogAsserts.assertSingleLogMessagePresent(TestLogLevel.WARN,
                        BffLogMessages.WARN.SESSION_WIDENING_REFUSED.format(interactionNeeded));
            }

            @ParameterizedTest(name = "{0} is terminal")
            @ValueSource(strings = {"invalid_scope", "access_denied"})
            @DisplayName("Should refuse invalid_scope and access_denied 403 with the session unchanged")
            void shouldRefuseTerminalErrors(String refusal) {
                CallbackOutcome outcome = error(refusal);

                assertRefused(outcome);
                assertTrue(wideningCalls.isEmpty(), "a refusal is never re-driven");
                assertEquals(live, resolveServerSession(), "the live session keeps its tokens and scopes");
                LogAsserts.assertSingleLogMessagePresent(TestLogLevel.WARN,
                        BffLogMessages.WARN.SESSION_WIDENING_REFUSED.format(refusal));
            }

            @Test
            @DisplayName("Should log an unknown error code as 'other', never the IdP-supplied value")
            void shouldBoundUnknownErrorReason() {
                CallbackOutcome outcome = error("attacker_chosen_text");

                assertRefused(outcome);
                LogAsserts.assertSingleLogMessagePresent(TestLogLevel.WARN,
                        BffLogMessages.WARN.SESSION_WIDENING_REFUSED.format("other"));
                LogAsserts.assertNoLogMessagePresent(TestLogLevel.WARN, "attacker_chosen_text");
            }
        }

        @Nested
        @DisplayName("Forged or unbound error")
        class ForgedError {

            @BeforeEach
            void setUpLiveSilentWidening() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);
            }

            @Test
            @DisplayName("Should reject a login_required without the binding cookie 403 and never re-drive")
            void shouldRejectErrorWithoutBindingCookie() {
                CallbackOutcome outcome = endpoint.handle("error=login_required&state=" + wideningState, sessionCookie,
                        QUOTA_KEY, CALLBACK_AT);

                assertRefused(outcome);
                assertTrue(wideningCalls.isEmpty(), "a forged error can never trigger a re-drive");
            }

            @Test
            @DisplayName("Should reject a login_required with a foreign state 403 and never re-drive")
            void shouldRejectErrorWithForeignState() {
                CallbackOutcome outcome = endpoint.handle("error=login_required&state=forged-state", requestCookies(),
                        QUOTA_KEY, CALLBACK_AT);

                assertRefused(outcome);
                assertTrue(wideningCalls.isEmpty(), "a forged error can never trigger a re-drive");
            }
        }

        /**
         * The RFC 9470 result check: the new ID token of a step-up must satisfy the {@code acr_values} /
         * {@code max_age} recorded on its pending record before anything is merged. The refusals below go
         * red when the callback's call of the engine's {@code StepUpResultVerifier} is removed, because the
         * grant would then be merged; the satisfying grant and the scope widening are their matched
         * controls.
         */
        @Nested
        @DisplayName("Step-up result verification")
        class StepUpResultVerification {

            private static final String DEMANDED_ACR = "urn:acr:gold";
            private static final String REFUSAL_RECORD = "ApiSheriff-131";
            private static final String REFUSAL_REASON = "(step-up-not-satisfied)";

            private static String epochSeconds(Instant instant) {
                return Long.toString(instant.getEpochSecond());
            }

            private CallbackOutcome callbackFor(CodeExchange grant) {
                return endpoint(grant, sessionBinding)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);
            }

            private void pendStepUp(StepUpChallenge demand) {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.INTERACTIVE,
                        PendingAuthorizationRecord.Widening.Landing.OPENER,
                        PendingAuthorizationRecord.Widening.Purpose.AUTHENTICATION, demand);
            }

            private void assertStepUpRefusalRecordedOnce() {
                LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, REFUSAL_RECORD);
                LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, REFUSAL_REASON);
            }

            @Test
            @DisplayName("Should refuse a step-up whose new ID token carries an acr outside the demanded acr_values")
            void shouldRefuseANonSatisfyingAcr() {
                pendStepUp(new StepUpChallenge(DEMANDED_ACR, null));
                CodeExchange weakerGrant = grant(SUBJECT, ClaimValue.forPlainString("openid profile orders:read"),
                        WIDENED_SID, WIDENED_ACR, epochSeconds(CALLBACK_AT));

                CallbackOutcome outcome = callbackFor(weakerGrant);

                assertOpenerRefused(outcome);
                assertAll("the weaker authentication is not merged",
                        () -> assertEquals(live, resolveServerSession(), "the live session is unchanged"),
                        () -> assertEquals(LIVE_ACR, resolveServerSession().acr(), "the session keeps its own acr"),
                        () -> assertEquals(1, sessionStore.size(), "no session was created"));
                assertStepUpRefusalRecordedOnce();
            }

            @Test
            @DisplayName("Should refuse a step-up whose new ID token carries an auth_time older than the demanded max_age")
            void shouldRefuseAStaleAuthTime() {
                pendStepUp(new StepUpChallenge(null, 60));
                CodeExchange staleGrant = grant(SUBJECT, ClaimValue.forPlainString("openid profile orders:read"),
                        WIDENED_SID, WIDENED_ACR, epochSeconds(CALLBACK_AT.minusSeconds(3600)));

                CallbackOutcome outcome = callbackFor(staleGrant);

                assertOpenerRefused(outcome);
                assertAll("the staler authentication is not merged",
                        () -> assertEquals(live, resolveServerSession(), "the live session is unchanged"),
                        () -> assertEquals(LIVE_AUTH_TIME, resolveServerSession().authTime(),
                                "the session keeps its own auth_time"));
                assertStepUpRefusalRecordedOnce();
            }

            @Test
            @DisplayName("Should answer a navigation step-up's unsatisfied result with a bare 403")
            void shouldRefuseANavigationStepUpWithForbidden() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.INTERACTIVE,
                        PendingAuthorizationRecord.Widening.Landing.NAVIGATION,
                        PendingAuthorizationRecord.Widening.Purpose.AUTHENTICATION,
                        new StepUpChallenge(DEMANDED_ACR, null));

                CallbackOutcome outcome = callbackFor(fullGrant());

                assertRefused(outcome);
                assertEquals(live, resolveServerSession(), "the live session is unchanged");
                assertStepUpRefusalRecordedOnce();
            }

            @Test
            @DisplayName("Should merge a step-up whose new ID token satisfies the demanded acr_values and max_age")
            void shouldMergeASatisfyingResult() {
                pendStepUp(new StepUpChallenge("urn:acr:gold " + WIDENED_ACR, 60));
                Instant freshAuthTime = CALLBACK_AT.minusSeconds(10);
                CodeExchange satisfyingGrant = grant(SUBJECT, ClaimValue.forPlainString("openid profile orders:read"),
                        WIDENED_SID, WIDENED_ACR, epochSeconds(freshAuthTime));

                CallbackOutcome outcome = callbackFor(satisfyingGrant);

                assertEquals(200, outcome.status(), "the step-up lands on the completion page");
                assertTrue(outcome.body().contains("\"outcome\": \"completed\""), outcome.body());
                followReissuedCookie(outcome);
                SessionRecord merged = resolveServerSession();
                assertAll("merged exactly as before the result check existed",
                        () -> assertEquals(live.sessionId(), merged.sessionId(), "the same session id"),
                        () -> assertEquals(WIDENED_ACR, merged.acr(), "the new acr is taken"),
                        () -> assertEquals(freshAuthTime, merged.authTime(), "the new auth_time is taken"),
                        () -> assertEquals(WIDENED_ACCESS_TOKEN, merged.accessToken()));
                LogAsserts.assertNoLogMessagePresent(TestLogLevel.WARN, REFUSAL_RECORD);
            }

            @Test
            @DisplayName("Should not hold a scope widening to any authentication demand")
            void shouldNotVerifyAScopeWidening() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT,
                        PendingAuthorizationRecord.Widening.Landing.OPENER,
                        PendingAuthorizationRecord.Widening.Purpose.SCOPE);
                CodeExchange staleGrant = grant(SUBJECT, ClaimValue.forPlainString("openid profile orders:read"),
                        WIDENED_SID, "urn:acr:none", epochSeconds(CALLBACK_AT.minusSeconds(86_400)));

                CallbackOutcome outcome = callbackFor(staleGrant);

                assertEquals(200, outcome.status());
                assertTrue(outcome.body().contains("\"outcome\": \"completed\""), outcome.body());
                followReissuedCookie(outcome);
                assertEquals(WIDENING_REQUEST, resolveServerSession().activeScopes(), "the scope widening merged");
                LogAsserts.assertNoLogMessagePresent(TestLogLevel.WARN, REFUSAL_RECORD);
            }
        }

        @Nested
        @DisplayName("Successful grant")
        class SuccessfulGrant {

            @Test
            @DisplayName("Should merge into the same server-mode session with A and S widened")
            void shouldMergeIntoServerSession() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = endpoint(fullGrant(), sessionBinding).handle(
                        "code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);

                assertEquals(302, outcome.status());
                assertEquals(WIDEN_RETURN_URL, outcome.location());
                assertEquals(2, outcome.setCookieHeaders().size(), "the re-issued session cookie + the binding clear");
                assertEquals(bindingCodec.toClearingSetCookieHeader(0), outcome.setCookieHeaders().get(1));
                String previousCookie = sessionCookie;
                followReissuedCookie(outcome);
                String reissuedSetCookie = outcome.setCookieHeaders().getFirst();
                assertAll("the widening re-issued the cookie value",
                        () -> assertNotEquals(previousCookie, sessionCookie,
                                "the browser is handed a cookie value that differs from the one it sent"),
                        () -> assertTrue(sessionBinding.resolve(previousCookie, CALLBACK_AT).isEmpty(),
                                "the value the request carried no longer resolves"),
                        () -> assertTrue(
                                reissuedSetCookie.contains("; Max-Age=" + SESSION_TTL.minusSeconds(30).toSeconds() + ";"),
                                "the re-issued cookie lives as long as the session still does: " + reissuedSetCookie),
                        () -> assertFalse(reissuedSetCookie.contains(live.sessionId()),
                                "the session id is not the cookie value"),
                        () -> assertEquals(1, sessionStore.size(), "the widening created no second session"));
                SessionRecord merged = resolveServerSession();
                assertAll("merged into the live session",
                        () -> assertEquals(live.sessionId(), merged.sessionId(), "the same session, never a new one"),
                        () -> assertEquals(WIDENED_ACCESS_TOKEN, merged.accessToken()),
                        () -> assertEquals(WIDENED_REFRESH_TOKEN, merged.refreshToken()),
                        () -> assertEquals(WIDENED_ID_TOKEN, merged.idToken()),
                        () -> assertEquals(WIDENED_ACR, merged.acr()),
                        () -> assertEquals(SUBJECT, merged.sub()),
                        () -> assertEquals(WIDENED_SID, merged.sid(), "the session takes the sid of the grant's ID token"),
                        () -> assertEquals(LIVE_AUTH_TIME, merged.authTime(), "the session keeps its auth_time"),
                        () -> assertEquals(live.expiresAt(), merged.expiresAt(), "the absolute expiry is unchanged"),
                        () -> assertEquals(WIDENING_REQUEST, merged.activeScopes(), "A is the granted scope"),
                        () -> assertEquals(WIDENING_REQUEST, merged.grantedScopes(), "S is the granted scope"));
                LogAsserts.assertSingleLogMessagePresent(TestLogLevel.INFO,
                        BffLogMessages.INFO.SESSION_WIDENED.format("orders:read"));
            }

            @Test
            @DisplayName("Should answer an opener widening's grant with the completed page, never a redirect")
            void shouldAnswerTheCompletionPageForAnOpenerWidening() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT,
                        PendingAuthorizationRecord.Widening.Landing.OPENER,
                        PendingAuthorizationRecord.Widening.Purpose.SCOPE);

                CallbackOutcome outcome = endpoint(fullGrant(), sessionBinding)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);

                assertAll("the completion page with the merge's cookies",
                        () -> assertEquals(200, outcome.status()),
                        () -> assertFalse(outcome.isRedirect(), "the refused API URL is never redirected to"),
                        () -> assertNull(outcome.location()),
                        () -> assertNotNull(outcome.body()),
                        () -> assertTrue(outcome.body().contains("\"outcome\": \"completed\""), outcome.body()),
                        () -> assertEquals("text/html; charset=utf-8", outcome.headers().get("Content-Type")),
                        () -> assertTrue(outcome.headers().get("Content-Security-Policy")
                                .contains("frame-ancestors 'self'")),
                        () -> assertEquals(2, outcome.setCookieHeaders().size(),
                                "the re-issued session cookie + the binding clear, exactly as the redirect carries"),
                        () -> assertEquals(bindingCodec.toClearingSetCookieHeader(0), outcome.setCookieHeaders().get(1)));
                followReissuedCookie(outcome);
                SessionRecord merged = resolveServerSession();
                assertAll("merged into the live session",
                        () -> assertEquals(live.sessionId(), merged.sessionId(), "the same session, never a new one"),
                        () -> assertEquals(WIDENING_REQUEST, merged.activeScopes()),
                        () -> assertEquals(LIVE_AUTH_TIME, merged.authTime(), "a scope widening keeps auth_time"));
            }

            @Test
            @DisplayName("Should merge an RFC 9470 step-up into the live session, taking the new acr and auth_time")
            void shouldMergeAnAuthenticationStepUp() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.INTERACTIVE,
                        PendingAuthorizationRecord.Widening.Landing.OPENER,
                        PendingAuthorizationRecord.Widening.Purpose.AUTHENTICATION);

                CallbackOutcome outcome = endpoint(fullGrant(), sessionBinding)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);

                assertEquals(200, outcome.status(), "the step-up lands on the completion page");
                assertTrue(outcome.body().contains("\"outcome\": \"completed\""), outcome.body());
                followReissuedCookie(outcome);
                SessionRecord merged = resolveServerSession();
                assertAll("a stronger authentication strengthens the session it belongs to",
                        () -> assertEquals(live.sessionId(), merged.sessionId(), "the same session id"),
                        () -> assertEquals(1, sessionStore.size(), "no second session"),
                        () -> assertEquals(SUBJECT, merged.sub()),
                        () -> assertEquals(WIDENED_ACR, merged.acr(), "the new acr is taken"),
                        () -> assertEquals(Instant.ofEpochSecond(1790000000L), merged.authTime(),
                                "the new ID token's auth_time is taken"),
                        () -> assertEquals(WIDENED_ACCESS_TOKEN, merged.accessToken()),
                        () -> assertEquals(live.expiresAt(), merged.expiresAt(), "the absolute expiry is unchanged"));
            }

            @Test
            @DisplayName("Should refuse an RFC 9470 step-up grant for another subject, keeping the session")
            void shouldRefuseAnAuthenticationStepUpForAnotherSubject() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.INTERACTIVE,
                        PendingAuthorizationRecord.Widening.Landing.OPENER,
                        PendingAuthorizationRecord.Widening.Purpose.AUTHENTICATION);

                CodeExchange foreignGrant = grant(OTHER_SUBJECT, ClaimValue.forPlainString("openid profile orders:read"));

                CallbackOutcome outcome = endpoint(foreignGrant, sessionBinding)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);

                assertOpenerRefused(outcome);
                assertEquals(live, resolveServerSession(), "the subject is re-checked; the live session is unchanged");
            }

            @Test
            @DisplayName("Should set both A and S to the grant when the grant no longer returns a scope of S")
            void shouldSetGrantedScopesToTheGrantWhenItNarrows() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);

                followReissuedCookie(
                        endpoint(grant(SUBJECT, ClaimValue.forPlainString("openid orders:read")), sessionBinding)
                                .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT));

                SessionRecord merged = resolveServerSession();
                assertEquals(Set.of("openid", "orders:read"), merged.activeScopes(), "A is what the token carries");
                assertEquals(Set.of("openid", "orders:read"), merged.grantedScopes(),
                        "S is what the identity provider granted now — 'profile', which it no longer returned, leaves S");
            }

            @Test
            @DisplayName("Should fall back to the requested set when the widened token carries no scope claim")
            void shouldFallBackToRequestedSet() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = endpoint(grant(SUBJECT, null), sessionBinding)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);

                assertTrue(outcome.isRedirect());
                followReissuedCookie(outcome);
                SessionRecord merged = resolveServerSession();
                assertEquals(WIDENING_REQUEST, merged.activeScopes());
                assertEquals(WIDENING_REQUEST, merged.grantedScopes());
            }

            @Test
            @DisplayName("Should merge an interactive attempt's grant exactly like a silent one")
            void shouldMergeInteractiveGrant() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.INTERACTIVE);

                CallbackOutcome outcome = endpoint(fullGrant(), sessionBinding)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);

                assertTrue(outcome.isRedirect());
                followReissuedCookie(outcome);
                assertEquals(live.sessionId(), resolveServerSession().sessionId());
                assertEquals(WIDENING_REQUEST, resolveServerSession().activeScopes());
            }

            @Test
            @DisplayName("Should merge into the same cookie-mode session identity with A and S widened")
            void shouldMergeIntoCookieSession() {
                SessionBinding cookieBinding = cookieBinding();
                bindLive(cookieBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = endpoint(fullGrant(), cookieBinding)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);

                assertEquals(302, outcome.status());
                assertEquals(2, outcome.setCookieHeaders().size(), "the re-sealed session + the binding clear");
                assertEquals(bindingCodec.toClearingSetCookieHeader(0), outcome.setCookieHeaders().get(1));
                SessionRecord merged = cookieBinding
                        .resolve(cookiePair(outcome.setCookieHeaders().getFirst()), CALLBACK_AT).orElseThrow();
                assertAll("merged into the live cookie-mode session",
                        () -> assertEquals(live.sessionId(), merged.sessionId(),
                                "the derived identity is unchanged — the same session, re-sealed"),
                        () -> assertEquals(live.sessionNonce(), merged.sessionNonce()),
                        () -> assertEquals(live.expiresAt(), merged.expiresAt()),
                        () -> assertEquals(WIDENED_ACCESS_TOKEN, merged.accessToken()),
                        () -> assertEquals(WIDENED_SID, merged.sid(),
                                "the re-sealed cookie carries the sid of the grant's ID token"),
                        () -> assertEquals(WIDENING_REQUEST, merged.activeScopes()),
                        () -> assertEquals(WIDENING_REQUEST, merged.grantedScopes()));
            }

            @Test
            @DisplayName("Should answer 500 when the binding cannot hold the widened session, leaving it unchanged")
            void shouldMapPersistFailureTo500() {
                SessionBinding cookieBinding = cookieBinding();
                bindLive(cookieBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = assertDoesNotThrow(() -> endpoint(oversizedExchange(), cookieBinding)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT));

                assertEquals(500, outcome.status());
                assertTrue(outcome.setCookieHeaders().isEmpty(), "the browser keeps its existing session cookie");
                assertEquals(live, cookieBinding.resolve(sessionCookie, CALLBACK_AT).orElseThrow());
                LogAsserts.assertNoLogMessagePresent(TestLogLevel.INFO,
                        BffLogMessages.INFO.SESSION_WIDENED.resolveIdentifierString());
            }
        }

        @Nested
        @DisplayName("Refused grant")
        class RefusedGrant {

            @Test
            @DisplayName("Should refuse a grant for another subject 403 and leave the session unchanged")
            void shouldRefuseSubjectMismatch() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = endpoint(grant(OTHER_SUBJECT, ClaimValue.forPlainString(
                        "openid profile orders:read")), sessionBinding)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);

                assertRefused(outcome);
                assertEquals(live, resolveServerSession(), "a session is never swapped to another identity");
                LogAsserts.assertSingleLogMessagePresent(TestLogLevel.WARN,
                        BffLogMessages.WARN.SESSION_WIDENING_IDENTITY_MISMATCH.format());
            }

            @Test
            @DisplayName("Should refuse when the widening was issued for another subject than the live session 403")
            void shouldRefusePendingSubjectMismatch() {
                bindLive(sessionBinding);
                pendWidening(OTHER_SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = endpoint(fullGrant(), sessionBinding)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);

                assertRefused(outcome);
                assertEquals(live, resolveServerSession());
            }

            @Test
            @DisplayName("Should refuse a widening callback that carries no live session 403")
            void shouldRefuseWithoutLiveSession() {
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = endpoint(fullGrant(), sessionBinding)
                        .handle("code=widen-code&state=" + wideningState, wideningBindingCookie, QUOTA_KEY,
                                CALLBACK_AT);

                assertRefused(outcome);
                LogAsserts.assertNoLogMessagePresent(TestLogLevel.INFO,
                        BffLogMessages.INFO.SESSION_WIDENED.resolveIdentifierString());
            }

            @Test
            @DisplayName("Should refuse a grant lacking a scope sought beyond S 403, session unchanged, no loop")
            void shouldRefuseGrantMissingSoughtScope() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = endpoint(grant(SUBJECT, ClaimValue.forPlainString("openid profile")),
                        sessionBinding).handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY,
                        CALLBACK_AT);

                assertRefused(outcome);
                assertTrue(wideningCalls.isEmpty(), "the browser is not sent round the widening again");
                assertEquals(live, resolveServerSession(), "a narrower grant is never merged");
                LogAsserts.assertSingleLogMessagePresent(TestLogLevel.WARN,
                        BffLogMessages.WARN.SESSION_WIDENING_REFUSED.format("scope-not-granted"));
            }
        }

        /**
         * Every terminal refusal of an opener widening — the step-up started for an upstream's challenge
         * from a popup or a hidden iframe — is answered the completion page with the {@code refused}
         * outcome, so the opener learns of it, and it leaves the live session record exactly as it was.
         * The interaction-needed re-drive of a silent attempt is not a refusal and stays a redirect.
         */
        @Nested
        @DisplayName("Opener widening refusal")
        class OpenerRefusal {

            private static final String WIDEN_QUERY = "code=widen-code&state=";

            private void pendOpener(PendingAuthorizationRecord.Widening.Attempt attempt) {
                pendWidening(SUBJECT, attempt, PendingAuthorizationRecord.Widening.Landing.OPENER,
                        PendingAuthorizationRecord.Widening.Purpose.SCOPE);
            }

            private CallbackOutcome callbackWith(CodeExchange exchange) {
                return endpoint(exchange, sessionBinding).handle(WIDEN_QUERY + wideningState, requestCookies(),
                        QUOTA_KEY, CALLBACK_AT);
            }

            @ParameterizedTest(name = "{0} answers the refused page")
            @ValueSource(strings = {"invalid_scope", "access_denied"})
            @DisplayName("Should answer a terminal IdP error with the refused page, leaving the session unchanged")
            void shouldSignalATerminalIdpError(String refusal) {
                bindLive(sessionBinding);
                pendOpener(PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = error(refusal);

                assertOpenerRefused(outcome);
                assertTrue(wideningCalls.isEmpty(), "a refusal is never re-driven");
                assertEquals(live, resolveServerSession(), "the live session record is unchanged");
                LogAsserts.assertSingleLogMessagePresent(TestLogLevel.WARN,
                        BffLogMessages.WARN.SESSION_WIDENING_REFUSED.format(refusal));
            }

            @Test
            @DisplayName("Should keep the interaction-needed re-drive a redirect, then refuse the interactive attempt's error")
            void shouldRedriveThenSignalTheInteractiveRefusal() {
                bindLive(sessionBinding);
                pendOpener(PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome redrive = error("login_required");
                String interactiveBinding = cookiePair(redrive.setCookieHeaders().getFirst());
                String interactiveState = wideningCalls.getFirst().context().state();
                CallbackOutcome second = endpoint.handle("error=login_required&state=" + interactiveState,
                        interactiveBinding + "; " + sessionCookie, QUOTA_KEY, CALLBACK_AT);

                assertEquals(302, redrive.status(), "a popup carries the user on to the interactive attempt");
                assertEquals(WIDENING_AUTHORIZATION_URL, redrive.location());
                assertOpenerRefused(second);
                assertEquals(1, wideningCalls.size(), "the interactive attempt is never re-driven");
                assertEquals(live, resolveServerSession(), "the live session record is unchanged");
            }

            @Test
            @DisplayName("Should answer a failed code exchange with the refused page, leaving the session unchanged")
            void shouldSignalAFailedExchange() {
                bindLive(sessionBinding);
                pendOpener(PendingAuthorizationRecord.Widening.Attempt.SILENT);
                CodeExchange failing = (context, params) -> {
                    throw new ClientProtocolException("token endpoint rejected the code");
                };

                CallbackOutcome outcome = callbackWith(failing);

                assertOpenerRefused(outcome);
                assertEquals(live, resolveServerSession(), "the live session record is unchanged");
            }

            /**
             * A returned state that no record the cookies prove holds belongs to no flow of this browser, so
             * nothing is consumed and no page can be answered: the bare {@code 403}, the opener's proof kept.
             */
            @Test
            @DisplayName("Should refuse a returned state that matches no proven record 403, consuming nothing")
            void shouldRefuseAStateMismatchWithoutConsuming() {
                bindLive(sessionBinding);
                pendOpener(PendingAuthorizationRecord.Widening.Attempt.SILENT);
                CodeExchange neverReached = (context, params) -> {
                    throw new AssertionError("a state mismatch never reaches the code exchange");
                };

                CallbackOutcome outcome = endpoint(neverReached, sessionBinding)
                        .handle("code=widen-code&state=not-the-bound-state", requestCookies(), QUOTA_KEY,
                                CALLBACK_AT);

                assertRefused(outcome);
                assertTrue(wideningCalls.isEmpty(), "a refusal is never re-driven");
                assertEquals(live, resolveServerSession(), "the live session record is unchanged");
                assertOpenerRefused(callbackWith(grant(OTHER_SUBJECT, ClaimValue.forPlainString("openid"))));
            }

            @Test
            @DisplayName("Should answer validated tokens without a subject with the refused page")
            void shouldSignalASubjectlessGrant() {
                bindLive(sessionBinding);
                pendOpener(PendingAuthorizationRecord.Widening.Attempt.SILENT);
                AuthorizationCodeFlow.AuthenticationResult subjectless = new AuthorizationCodeFlow.AuthenticationResult(
                        new AccessTokenContent(new HashMap<>(), WIDENED_ACCESS_TOKEN),
                        new IdTokenContent(new HashMap<>(), WIDENED_ID_TOKEN), WIDENED_REFRESH_TOKEN);

                CallbackOutcome outcome = callbackWith((context, params) -> subjectless);

                assertOpenerRefused(outcome);
                assertEquals(live, resolveServerSession(), "the live session record is unchanged");
            }

            @Test
            @DisplayName("Should answer a grant for another subject with the refused page, leaving the session unchanged")
            void shouldSignalASubjectMismatch() {
                bindLive(sessionBinding);
                pendOpener(PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = callbackWith(
                        grant(OTHER_SUBJECT, ClaimValue.forPlainString("openid profile orders:read")));

                assertOpenerRefused(outcome);
                assertEquals(live, resolveServerSession(), "a session is never swapped to another identity");
                LogAsserts.assertSingleLogMessagePresent(TestLogLevel.WARN,
                        BffLogMessages.WARN.SESSION_WIDENING_IDENTITY_MISMATCH.format());
            }

            @Test
            @DisplayName("Should answer a callback without a live session with the refused page")
            void shouldSignalAMissingLiveSession() {
                pendOpener(PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = endpoint(fullGrant(), sessionBinding)
                        .handle(WIDEN_QUERY + wideningState, wideningBindingCookie, QUOTA_KEY, CALLBACK_AT);

                assertOpenerRefused(outcome);
                assertEquals(0, sessionStore.size(), "no session is created by a refused widening");
            }

            @Test
            @DisplayName("Should answer a grant still lacking a sought scope with the refused page, leaving the session unchanged")
            void shouldSignalAGrantLackingTheScope() {
                bindLive(sessionBinding);
                pendOpener(PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = callbackWith(grant(SUBJECT, ClaimValue.forPlainString("openid profile")));

                assertOpenerRefused(outcome);
                assertTrue(wideningCalls.isEmpty(), "the browser is not sent round the widening again");
                assertEquals(live, resolveServerSession(), "a narrower grant is never merged");
                LogAsserts.assertSingleLogMessagePresent(TestLogLevel.WARN,
                        BffLogMessages.WARN.SESSION_WIDENING_REFUSED.format("scope-not-granted"));
            }

            @Test
            @DisplayName("Should answer a session terminated before the write with the refused page, leaving it gone")
            void shouldSignalATerminatedSession() {
                bindLive(sessionBinding);
                pendOpener(PendingAuthorizationRecord.Widening.Attempt.SILENT);
                TerminatingAfterResolve interleaved = new TerminatingAfterResolve(sessionBinding,
                        SessionBinding::destroy);

                CallbackOutcome outcome = endpoint(fullGrant(), interleaved)
                        .handle(WIDEN_QUERY + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);

                assertOpenerRefused(outcome);
                assertAll("the merge does not bring the session back",
                        () -> assertEquals(1, interleaved.terminationsRun()),
                        () -> assertTrue(sessionBinding.resolve(sessionCookie, CALLBACK_AT).isEmpty()),
                        () -> assertEquals(0, sessionStore.size(), "the merge stored nothing"));
                LogAsserts.assertSingleLogMessagePresent(TestLogLevel.WARN,
                        BffLogMessages.WARN.SESSION_WIDENING_REFUSED.format("session-terminated"));
            }

            @Test
            @DisplayName("Should leave a cookie-mode session byte-identical when an opener widening is refused")
            void shouldLeaveACookieModeSessionUnchanged() {
                SessionBinding cookieBinding = cookieBinding();
                bindLive(cookieBinding);
                pendOpener(PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = endpoint(
                        grant(OTHER_SUBJECT, ClaimValue.forPlainString("openid profile orders:read")), cookieBinding)
                        .handle(WIDEN_QUERY + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);

                assertOpenerRefused(outcome);
                assertEquals(live, cookieBinding.resolve(sessionCookie, CALLBACK_AT).orElseThrow(),
                        "no re-sealed cookie is issued, so the browser's session is the one it had");
            }

            @Test
            @DisplayName("Should answer a navigation widening's same refusal with the bare 403 (matched control)")
            void shouldKeepTheBare403ForANavigationWidening() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);

                CallbackOutcome outcome = callbackWith(
                        grant(OTHER_SUBJECT, ClaimValue.forPlainString("openid profile orders:read")));

                assertRefused(outcome);
                assertNull(outcome.body(), "only the opener landing is answered with the page");
            }
        }

        /**
         * A logout or a back-channel logout that lands between the callback's resolve and its persist.
         * The interleaving is driven by {@link TerminatingAfterResolve}, which terminates the session
         * the moment the callback has resolved it — no thread and no timing is involved. The merge must
         * not bring the session back: the callback answers like one that carried no live session.
         * <p>
         * The last case is the matched control. It runs the same callback through the same hook with a
         * termination that does nothing, and merges — so the refusals above are caused by the
         * termination and not by the hook.
         */
        @Nested
        @DisplayName("Session terminated between the resolve and the persist (server mode)")
        class TerminatedBeforePersist {

            static Stream<Arguments> terminations() {
                BiConsumer<SessionBinding, SessionRecord> bySessionIdentity = SessionBinding::destroy;
                BiConsumer<SessionBinding, SessionRecord> bySid = (binding, session) -> binding.destroyBySid(IDP_SID);
                BiConsumer<SessionBinding, SessionRecord> bySub = (binding, session) -> binding.destroyBySub(SUBJECT);
                return Stream.of(
                        Arguments.of("a logout destroying the session by its identity", bySessionIdentity),
                        Arguments.of("a back-channel logout destroying it by sid", bySid),
                        Arguments.of("a back-channel logout destroying it by sub", bySub));
            }

            @ParameterizedTest(name = "{0}")
            @MethodSource("terminations")
            @DisplayName("Should answer 403 with no Location and no Set-Cookie, and leave the session gone")
            void shouldNotBringTerminatedSessionBack(String label,
                    BiConsumer<SessionBinding, SessionRecord> termination) {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);
                TerminatingAfterResolve interleaved = new TerminatingAfterResolve(sessionBinding, termination);

                CallbackOutcome outcome = endpoint(fullGrant(), interleaved)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);

                assertRefused(outcome);
                assertAll(label,
                        () -> assertEquals(1, interleaved.terminationsRun(),
                                "the termination ran after the resolve, so the refusal is the persist's"),
                        () -> assertTrue(sessionBinding.resolve(sessionCookie, CALLBACK_AT).isEmpty(),
                                "the terminated session does not resolve again"),
                        () -> assertEquals(0, sessionStore.size(), "the merge stored nothing"),
                        () -> assertEquals(0, sessionBinding.destroyBySid(WIDENED_SID),
                                "no session exists under the sid of the refused grant"),
                        () -> assertEquals(0, sessionBinding.destroyBySid(IDP_SID),
                                "and none under the sid the session was created with"));
                LogAsserts.assertSingleLogMessagePresent(TestLogLevel.WARN,
                        BffLogMessages.WARN.SESSION_WIDENING_REFUSED.format("session-terminated"));
                LogAsserts.assertNoLogMessagePresent(TestLogLevel.INFO,
                        BffLogMessages.INFO.SESSION_WIDENED.resolveIdentifierString());
            }

            @Test
            @DisplayName("Should merge through the same hook when nothing terminates the session (matched control)")
            void shouldMergeWhenNothingTerminatesTheSession() {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);
                BiConsumer<SessionBinding, SessionRecord> nothing = (binding, session) -> assertTrue(
                        binding.resolve(sessionCookie, CALLBACK_AT).isPresent(),
                        "the control leaves the session in place at the point the terminations strike");
                TerminatingAfterResolve interleaved = new TerminatingAfterResolve(sessionBinding, nothing);

                CallbackOutcome outcome = endpoint(fullGrant(), interleaved)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);

                followReissuedCookie(outcome);
                SessionRecord merged = resolveServerSession();
                assertAll("the same widening merges when the session is still there at the persist",
                        () -> assertEquals(302, outcome.status()),
                        () -> assertEquals(WIDEN_RETURN_URL, outcome.location()),
                        () -> assertEquals(1, interleaved.terminationsRun(), "the hook ran at the same point"),
                        () -> assertEquals(live.sessionId(), merged.sessionId(), "the same session, never a new one"),
                        () -> assertEquals(WIDENED_ACCESS_TOKEN, merged.accessToken()),
                        () -> assertEquals(WIDENING_REQUEST, merged.activeScopes()));
                LogAsserts.assertNoLogMessagePresent(TestLogLevel.WARN,
                        BffLogMessages.WARN.SESSION_WIDENING_REFUSED.resolveIdentifierString());
            }
        }

        /**
         * The granted set {@code S} after a merge is what the grant returned, never the union with an
         * earlier grant. The live session here was granted {@code orders:read} before and a refresh
         * narrowed it out of {@code A}, so a widening for it seeks nothing beyond {@code S}. When the
         * identity provider no longer returns the scope, the merge takes it out of {@code S}; the round
         * that follows then seeks it beyond {@code S} and is refused instead of merged.
         */
        @Nested
        @DisplayName("Granted set S follows the grant")
        class TruthfulGrantedSet {

            /** Runs one widening round for {@link #WIDENING_REQUEST} answered by {@code exchange}. */
            private CallbackOutcome widenWith(CodeExchange exchange) {
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);
                CallbackOutcome outcome = endpoint(exchange, sessionBinding)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);
                followReissuedCookie(outcome);
                return outcome;
            }

            @Test
            @DisplayName("Should take a scope the grant no longer returns out of S, then refuse the next round 403")
            void shouldDropRevokedScopeThenRefuseTheNextRound() {
                bindLive(sessionBinding, WIDENING_REQUEST);
                CodeExchange withoutOrdersRead = grant(SUBJECT, ClaimValue.forPlainString("openid profile"));

                CallbackOutcome firstRound = widenWith(withoutOrdersRead);
                SessionRecord afterFirstRound = resolveServerSession();
                CallbackOutcome secondRound = widenWith(withoutOrdersRead);

                assertAll("a scope the identity provider stopped granting cannot keep the browser going round",
                        () -> assertEquals(302, firstRound.status(),
                                "nothing was sought beyond S, so the first grant is merged"),
                        () -> assertEquals(LIVE_SCOPES, afterFirstRound.grantedScopes(),
                                "S lost the scope the grant did not return"),
                        () -> assertEquals(403, secondRound.status(),
                                "the scope now lies beyond S, so a grant lacking it again is refused"),
                        () -> assertNull(secondRound.location(), "the refusal is terminal — no further redirect"),
                        () -> assertTrue(secondRound.setCookieHeaders().isEmpty()),
                        () -> assertEquals(afterFirstRound, resolveServerSession(),
                                "the refused round leaves the session as the first round left it"));
                LogAsserts.assertSingleLogMessagePresent(TestLogLevel.WARN,
                        BffLogMessages.WARN.SESSION_WIDENING_REFUSED.format("scope-not-granted"));
            }

            @Test
            @DisplayName("Should keep a scope of S the grant still returns, round after round (matched control)")
            void shouldKeepStillGrantedScope() {
                bindLive(sessionBinding, WIDENING_REQUEST);

                CallbackOutcome firstRound = widenWith(fullGrant());
                CallbackOutcome secondRound = widenWith(fullGrant());

                SessionRecord merged = resolveServerSession();
                assertAll("the same session and request are merged when the scope is still granted",
                        () -> assertEquals(302, firstRound.status()),
                        () -> assertEquals(302, secondRound.status(), "nothing left S, so nothing is refused"),
                        () -> assertEquals(WIDENING_REQUEST, merged.grantedScopes(), "S keeps the scope"),
                        () -> assertEquals(WIDENING_REQUEST, merged.activeScopes(), "and A carries it again"));
                LogAsserts.assertNoLogMessagePresent(TestLogLevel.WARN,
                        BffLogMessages.WARN.SESSION_WIDENING_REFUSED.resolveIdentifierString());
            }
        }

        /**
         * The merged session is indexed under the {@code sid} of the identity-provider session that
         * answered the widening, so a back-channel logout for that session finds it. The receiver is the
         * production {@link BackchannelLogoutReceiver} over the same binding the callback merged through;
         * only its signature seam is bound to a hand-built logout token.
         */
        @Nested
        @DisplayName("IdP session id follows the grant")
        class GrantSid {

            private static final String ISSUER = "https://idp.example.com";
            private static final String CLIENT_ID = "bff-client";

            private void widenWith(CodeExchange exchange) {
                bindLive(sessionBinding);
                pendWidening(SUBJECT, PendingAuthorizationRecord.Widening.Attempt.SILENT);
                CallbackOutcome outcome = endpoint(exchange, sessionBinding)
                        .handle("code=widen-code&state=" + wideningState, requestCookies(), QUOTA_KEY, CALLBACK_AT);
                assertEquals(302, outcome.status(), "precondition: the widening is merged");
                followReissuedCookie(outcome);
            }

            /** Delivers a spec-shaped, sid-only back-channel logout token naming {@code sid}. */
            private BackchannelLogoutReceiver.BackchannelResult backchannelLogout(String sid) {
                Map<String, ClaimValue> claims = Map.of(
                        "iss", ClaimValue.forPlainString(ISSUER),
                        "aud", ClaimValue.forList("aud", List.of(CLIENT_ID)),
                        "iat", ClaimValue.forDateTime("iat", OffsetDateTime.ofInstant(CALLBACK_AT, ZoneOffset.UTC)),
                        "exp", ClaimValue.forDateTime("exp",
                                OffsetDateTime.ofInstant(CALLBACK_AT.plusSeconds(120), ZoneOffset.UTC)),
                        "jti", ClaimValue.forPlainString("logout-token-for-" + sid),
                        "events", ClaimValue.forPlainString(
                                "{" + LogoutTokenValidator.BACKCHANNEL_LOGOUT_EVENT + "={}}"),
                        "sid", ClaimValue.forPlainString(sid));
                return new BackchannelLogoutReceiver(
                        raw -> new VerifiedLogoutToken(new IdTokenContent(claims, raw),
                                LogoutTokenValidator.LOGOUT_TOKEN_TYPE),
                        new LogoutTokenValidator(ISSUER, CLIENT_ID, Duration.ofMinutes(2)), sessionBinding,
                        new LogoutTokenReplayGuard(16))
                        .receive("raw.logout.token", CALLBACK_AT);
            }

            private boolean sessionIsLive() {
                return sessionBinding.resolve(sessionCookie, CALLBACK_AT).isPresent();
            }

            @Test
            @DisplayName("Should be destroyed by a back-channel logout naming the sid of the grant's ID token")
            void shouldBeDestroyedByLogoutForTheGrantSid() {
                widenWith(fullGrant());

                BackchannelLogoutReceiver.BackchannelResult result = backchannelLogout(WIDENED_SID);

                assertAll("the session is found under the sid of the IdP session its tokens belong to",
                        () -> assertTrue(result.accepted()),
                        () -> assertEquals(1, result.destroyed(), "exactly the widened session is destroyed"),
                        () -> assertFalse(sessionIsLive(), "the session no longer resolves"));
            }

            @Test
            @DisplayName("Should no longer be matched by a logout naming the sid it was created under")
            void shouldNotBeMatchedByLogoutForThePreviousSid() {
                widenWith(fullGrant());

                BackchannelLogoutReceiver.BackchannelResult result = backchannelLogout(IDP_SID);

                assertAll("the store re-indexed the session on the merge, so the previous sid names nothing",
                        () -> assertTrue(result.accepted()),
                        () -> assertEquals(0, result.destroyed()),
                        () -> assertTrue(sessionIsLive(), "the session is untouched"));
            }

            @Test
            @DisplayName("Should keep its sid, and stay reachable under it, when the grant's ID token carries none (matched control)")
            void shouldKeepSidWhenGrantCarriesNone() {
                widenWith(grant(SUBJECT, ClaimValue.forPlainString("openid profile orders:read"), null));
                SessionRecord merged = resolveServerSession();

                BackchannelLogoutReceiver.BackchannelResult result = backchannelLogout(IDP_SID);

                assertAll("without a sid on the new ID token the session stays under the one it had",
                        () -> assertEquals(IDP_SID, merged.sid(), "the live sid is kept"),
                        () -> assertEquals(WIDENED_ID_TOKEN, merged.idToken(), "although the new ID token was taken"),
                        () -> assertEquals(1, result.destroyed(), "a logout naming that sid still destroys it"),
                        () -> assertFalse(sessionIsLive()));
            }
        }
    }

    @Nested
    @DisplayName("Argument contract")
    class ArgumentContract {

        @Test
        @DisplayName("Should reject a null raw query")
        void shouldRejectNullRawQuery() {
            assertThrows(NullPointerException.class, () -> endpoint.handle(null, bindingCookieHeader, QUOTA_KEY, T0));
        }

        @Test
        @DisplayName("Should reject a null reference instant")
        void shouldRejectNullNow() {
            assertThrows(NullPointerException.class, () -> endpoint.handle("code=abc&state=" + state, bindingCookieHeader,
                    QUOTA_KEY, null));
        }

        @Test
        @DisplayName("Should reject a null quota key without consuming the pending record")
        void shouldRejectNullQuotaKey() {
            assertThrows(NullPointerException.class, () -> endpoint.handle("code=abc&state=" + state, bindingCookieHeader,
                    null, T0));
            assertTrue(pendingStore.consume(recordId, state, T0).isPresent(), "the record was never resolved");
        }
    }
}
