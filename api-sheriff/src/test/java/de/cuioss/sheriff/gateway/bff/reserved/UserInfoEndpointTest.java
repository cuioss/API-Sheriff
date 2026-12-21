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

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;


import de.cuioss.sheriff.gateway.bff.reserved.UserInfoEndpoint.ClaimSource;
import de.cuioss.sheriff.gateway.bff.reserved.UserInfoEndpoint.UserInfoOutcome;
import de.cuioss.sheriff.gateway.bff.runtime.SessionIdentity;
import de.cuioss.sheriff.gateway.bff.session.InMemorySessionStore;
import de.cuioss.sheriff.gateway.bff.session.ServerSessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionCookieCodec;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.token.commons.events.SecurityEventCounter;
import de.cuioss.sheriff.token.validation.TokenType;
import de.cuioss.sheriff.token.validation.TokenValidator;
import de.cuioss.sheriff.token.validation.domain.token.IdTokenContent;
import de.cuioss.sheriff.token.validation.exception.TokenValidationException;
import de.cuioss.sheriff.token.validation.test.TestTokenHolder;
import de.cuioss.sheriff.token.validation.test.generator.ClaimControlParameter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Tests for {@link UserInfoEndpoint}: the session/user-info reserved endpoint. The security-relevant
 * contracts under test are the 401-not-redirect XHR probe, the curated default-view disclosure, the
 * operator-allowlist cap (a claim outside the allowlist is absent from a default view and rejected
 * {@code 403} when explicitly requested), the absence of any raw token material in the response, and
 * the {@code Cache-Control: no-store} header on every outcome.
 * <p>
 * The endpoint is framework-agnostic, so it is exercised with a real
 * {@link de.cuioss.sheriff.gateway.bff.session.ServerSessionBinding} over an
 * {@link InMemorySessionStore} and the real {@link SessionCookieCodec}, plus a hand-built
 * {@link ClaimSource} lambda — no container, no live IdP, no test double framework.
 */
class UserInfoEndpointTest {

    /**
     * Closes {@link #RAW_CLAIMS_VALIDATOR} once the class is over. Declared first, because that field's
     * static initializer registers with it.
     */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final Instant T0 = Instant.parse("2026-07-23T10:00:00Z");
    private static final Duration TTL = Duration.ofHours(8);
    private static final String SESSION_ID = "internal-session-1";
    /** The opaque value the session cookie carries — never the session id. */
    private static final String COOKIE_HANDLE = "opaque-cookie-handle-1";
    private static final String SUBJECT = "user-sub-1";
    private static final String NAME = "Alice Example";
    private static final String EMAIL = "alice@example.com";
    private static final String ACR = "urn:mace:incommon:iap:silver";
    private static final Instant AUTH_TIME = Instant.ofEpochSecond(1_721_730_000L);
    private static final String RAW_ACCESS_TOKEN = "raw-access-token-SECRET-material";
    private static final String RAW_ID_TOKEN = "raw-id-token-SECRET-material";
    /**
     * The validator whose raw-claims view, {@link TokenValidator#getRawClaims}, the production seam binds
     * the {@link ClaimSource} to. The view reads only the token's payload, so any configured issuer
     * serves.
     */
    private static final TokenValidator RAW_CLAIMS_VALIDATOR = VALIDATORS.register(TokenValidator.builder()
            .issuerConfig(new TestTokenHolder(TokenType.ID_TOKEN,
                    ClaimControlParameter.defaultForTokenType(TokenType.ID_TOKEN)).getIssuerConfig())
            .build());

    private InMemorySessionStore sessionStore;
    private SessionCookieCodec sessionCodec;
    private ClaimAllowlistFilter claimFilter;
    private UserInfoEndpoint endpoint;
    private String cookieHeader;

    @BeforeEach
    void setUp() {
        // The idle timeout equals the absolute lifetime, so it is not in play outside the idle cases.
        sessionStore = new InMemorySessionStore(16, TTL, Integer.MAX_VALUE, sessionId -> {
        });
        sessionCodec = new SessionCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME, TTL);
        claimFilter = new ClaimAllowlistFilter(List.of("sub", "name", "roles"), List.of("sub", "name", "roles"));
        endpoint = new UserInfoEndpoint(new ServerSessionBinding(sessionStore, sessionCodec), claimFilter,
                validatedClaims());

        sessionStore.create(session(), COOKIE_HANDLE, T0);
        cookieHeader = sessionCodec.toSetCookieHeader(COOKIE_HANDLE).split(";", 2)[0];
    }

    private static SessionRecord session() {
        return SessionRecord.builder()
                .sessionId(SESSION_ID)
                .accessToken(RAW_ACCESS_TOKEN)
                .idToken(RAW_ID_TOKEN)
                .sub(SUBJECT)
                .expiresAt(T0.plus(TTL))
                .acr(ACR)
                .authTime(AUTH_TIME)
                .build();
    }

    /**
     * The user-info endpoint and the portal identity read the session; they are not an access. A
     * session that is only ever probed therefore still ends at its idle deadline.
     */
    @Nested
    @DisplayName("Idle timeout (enforced, never extended)")
    class IdleTimeout {

        private static final Duration IDLE_TIMEOUT = Duration.ofSeconds(600);

        private UserInfoEndpoint idleEndpoint;

        @BeforeEach
        void bindIdleStore() {
            InMemorySessionStore idleStore = new InMemorySessionStore(16, IDLE_TIMEOUT, Integer.MAX_VALUE,
                    sessionId -> {
                    });
            idleStore.create(session(), COOKIE_HANDLE, T0);
            idleEndpoint = new UserInfoEndpoint(new ServerSessionBinding(idleStore, sessionCodec), claimFilter,
                    validatedClaims());
        }

        @Test
        @DisplayName("A user-info request does not extend the idle deadline")
        void shouldNotExtendIdleDeadline() {
            UserInfoOutcome beforeDeadline = idleEndpoint.handle(cookieHeader, null, T0.plusSeconds(500));

            UserInfoOutcome atDeadline = idleEndpoint.handle(cookieHeader, null, T0.plus(IDLE_TIMEOUT));

            assertEquals(200, beforeDeadline.status(), "the session is live before its idle deadline");
            assertEquals(401, atDeadline.status(),
                    "the probe at 500 s was no access: the session ended one idle timeout after its creation");
            assertFalse(atDeadline.isDisclosed());
        }

        @Test
        @DisplayName("A session-identity lookup does not extend the idle deadline")
        void shouldNotExtendIdleDeadlineThroughSessionIdentity() {
            SessionIdentity beforeDeadline = idleEndpoint.sessionIdentity(cookieHeader, T0.plusSeconds(500));

            SessionIdentity atDeadline = idleEndpoint.sessionIdentity(cookieHeader, T0.plus(IDLE_TIMEOUT));

            assertEquals(new SessionIdentity(true, null), beforeDeadline);
            assertEquals(SessionIdentity.anonymous(), atDeadline, "an idle session yields the anonymous identity");
        }
    }

    /** A validated-ID-token claim map carrying an allowlisted subset plus a non-allowlisted email. */
    private static ClaimSource validatedClaims() {
        Map<String, Object> claims = Map.of(
                "sub", SUBJECT,
                "name", NAME,
                "roles", List.of("admin", "user"),
                "email", EMAIL);
        return session -> claims;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> claimsOf(UserInfoOutcome outcome) {
        return (Map<String, Object>) outcome.body().get("claims");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> sessionOf(UserInfoOutcome outcome) {
        return (Map<String, Object>) outcome.body().get("session");
    }

    @Nested
    @DisplayName("Unauthenticated probe (401, never a redirect)")
    class Unauthenticated {

        @Test
        @DisplayName("No session cookie yields 401 application/problem+json — never a 302 redirect")
        void shouldChallenge401NotRedirect() {
            UserInfoOutcome outcome = endpoint.handle(null, null, T0);

            assertEquals(401, outcome.status(), "an XHR probe with no session is challenged 401");
            assertNotEquals(302, outcome.status(), "the user-info probe is never a redirect");
            assertFalse(outcome.isDisclosed());
            assertEquals("application/problem+json", outcome.headers().get("Content-Type"));
            assertFalse(outcome.headers().containsKey("Location"), "no redirect location is ever emitted");
        }

        @Test
        @DisplayName("An expired session is treated as unauthenticated (401)")
        void shouldChallengeExpiredSession() {
            UserInfoOutcome outcome = endpoint.handle(cookieHeader, null, T0.plus(TTL).plusSeconds(1));

            assertEquals(401, outcome.status());
            assertFalse(outcome.isDisclosed());
        }
    }

    @Nested
    @DisplayName("Default-view disclosure")
    class DefaultView {

        @Test
        @DisplayName("The default view discloses the curated allowlisted claim subset")
        void shouldDiscloseCuratedDefaultView() {
            UserInfoOutcome outcome = endpoint.handle(cookieHeader, null, T0);

            assertEquals(200, outcome.status());
            assertTrue(outcome.isDisclosed());
            Map<String, Object> claims = claimsOf(outcome);
            assertIterableEquals(List.of("sub", "name", "roles"), claims.keySet());
            assertEquals(NAME, claims.get("name"));
        }

        @Test
        @DisplayName("Session metadata (expiry, auth_time, acr) accompanies the claims")
        void shouldDiscloseSessionMetadata() {
            UserInfoOutcome outcome = endpoint.handle(cookieHeader, null, T0);

            Map<String, Object> session = sessionOf(outcome);
            assertEquals(T0.plus(TTL).toString(), session.get("expires_at"));
            assertEquals(AUTH_TIME.toString(), session.get("auth_time"));
            assertEquals(ACR, session.get("acr"));
        }
    }

    @Nested
    @DisplayName("Allowlist enforcement")
    class AllowlistEnforcement {

        @Test
        @DisplayName("A claim present in the token but outside the allowlist is absent from the default view")
        void shouldOmitNonAllowlistedClaim() {
            UserInfoOutcome outcome = endpoint.handle(cookieHeader, null, T0);

            assertFalse(claimsOf(outcome).containsKey("email"), "email is not on the operator allowlist");
        }

        @Test
        @DisplayName("An explicitly-requested disallowed claim is rejected 403 before any disclosure")
        void shouldReject403DisallowedRequestedClaim() {
            UserInfoOutcome outcome = endpoint.handle(cookieHeader, "email", T0);

            assertEquals(403, outcome.status(), "a disallowed-claim request is 403");
            assertFalse(outcome.isDisclosed());
            assertEquals("application/problem+json", outcome.headers().get("Content-Type"));
        }

        @Test
        @DisplayName("A specific allowlisted claim selection discloses only that claim")
        void shouldDiscloseRequestedAllowlistedSubset() {
            UserInfoOutcome outcome = endpoint.handle(cookieHeader, "name", T0);

            assertIterableEquals(List.of("name"), claimsOf(outcome).keySet());
        }

        @Test
        @DisplayName("The full view discloses every allowlisted claim present, never a disallowed one")
        void shouldDiscloseFullAllowlistedView() {
            UserInfoOutcome outcome = endpoint.handle(cookieHeader, UserInfoEndpoint.FULL_VIEW, T0);

            Map<String, Object> claims = claimsOf(outcome);
            assertTrue(claims.keySet().containsAll(List.of("sub", "name", "roles")));
            assertFalse(claims.containsKey("email"), "the full view is still capped to the allowlist");
        }
    }

    @Nested
    @DisplayName("No token material and uncacheability")
    class SecurityInvariants {

        @Test
        @DisplayName("No raw token material ever appears in the response body")
        void shouldNeverDiscloseTokenMaterial() {
            UserInfoOutcome outcome = endpoint.handle(cookieHeader, UserInfoEndpoint.FULL_VIEW, T0);

            String rendered = outcome.body().toString();
            assertFalse(rendered.contains(RAW_ACCESS_TOKEN), "the mediated access token never leaves the server");
            assertFalse(rendered.contains(RAW_ID_TOKEN), "the raw ID token never leaves the server");
        }

        @Test
        @DisplayName("Cache-Control: no-store is set on a disclosed view")
        void shouldSetNoStoreOnDisclosure() {
            UserInfoOutcome outcome = endpoint.handle(cookieHeader, null, T0);

            assertEquals("no-store", outcome.headers().get("Cache-Control"));
        }

        @Test
        @DisplayName("Cache-Control: no-store is set on a 401 challenge")
        void shouldSetNoStoreOnChallenge() {
            UserInfoOutcome outcome = endpoint.handle(null, null, T0);

            assertEquals("no-store", outcome.headers().get("Cache-Control"));
        }

        @Test
        @DisplayName("Cache-Control: no-store is set on a 403 rejection")
        void shouldSetNoStoreOnForbidden() {
            UserInfoOutcome outcome = endpoint.handle(cookieHeader, "email", T0);

            assertEquals("no-store", outcome.headers().get("Cache-Control"));
        }
    }

    @Nested
    @DisplayName("Native JSON claim types through the production raw-claims view")
    class NativeClaimTypes {

        private static final String PAYLOAD = """
                {"sub":"user-sub-1","groups":["test-group","admins"],"address":{"country":"DE"},\
                "exp":1790000000,"email_verified":true,"secret_structure":{"internal":["x"]}}
                """;

        private UserInfoEndpoint projectingEndpoint;

        @BeforeEach
        void bindProjection() {
            ClaimAllowlistFilter structuredFilter = new ClaimAllowlistFilter(
                    List.of("sub", "groups", "address", "exp", "email_verified"), List.of("sub"));
            IdTokenContent idToken = new IdTokenContent(Map.of(), compactToken(PAYLOAD));
            projectingEndpoint = new UserInfoEndpoint(new ServerSessionBinding(sessionStore, sessionCodec),
                    structuredFilter, session -> RAW_CLAIMS_VALIDATOR.getRawClaims(idToken));
        }

        private static String compactToken(String payloadJson) {
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            return encoder.encodeToString("{\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8)) + "."
                    + encoder.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8)) + ".c2ln";
        }

        @Test
        @DisplayName("Allowlisted array, object, number and boolean claims are disclosed in their native types")
        void shouldDiscloseStructuredClaimsNatively() {
            UserInfoOutcome outcome = projectingEndpoint.handle(cookieHeader, "groups,address,exp,email_verified", T0);

            assertEquals(200, outcome.status());
            Map<String, Object> claims = claimsOf(outcome);
            assertIterableEquals(List.of("test-group", "admins"), assertInstanceOf(List.class, claims.get("groups")));
            assertEquals("DE", assertInstanceOf(Map.class, claims.get("address")).get("country"));
            assertEquals(1_790_000_000L, assertInstanceOf(Number.class, claims.get("exp")).longValue());
            assertEquals(Boolean.TRUE, assertInstanceOf(Boolean.class, claims.get("email_verified")));
        }

        @Test
        @DisplayName("A structured claim outside the allowlist is still refused 403 when requested")
        void shouldRefuseNonAllowlistedStructuredClaim() {
            UserInfoOutcome outcome = projectingEndpoint.handle(cookieHeader, "secret_structure", T0);

            assertEquals(403, outcome.status(), "the allowlist cap survives the type change");
            assertFalse(outcome.isDisclosed());
        }

        @Test
        @DisplayName("A structured claim outside the allowlist is absent from the full view")
        void shouldOmitNonAllowlistedStructuredClaimFromFullView() {
            UserInfoOutcome outcome = projectingEndpoint.handle(cookieHeader, UserInfoEndpoint.FULL_VIEW, T0);

            Map<String, Object> claims = claimsOf(outcome);
            assertFalse(claims.containsKey("secret_structure"), "a structured claim never widens disclosure");
            assertTrue(claims.keySet().containsAll(List.of("groups", "address", "exp", "email_verified")));
        }
    }

    /**
     * The production claim source: {@link TokenValidator#getRawClaims}, the library view that replaced
     * the gateway's own projection. These pins carry that projection's contract over to the library —
     * every claim keeps its native JSON type, a top-level {@code null} claim is omitted, the view is
     * unmodifiable, and a payload that is not a well-formed, bounded JSON object is refused rather than
     * partially disclosed. The {@link IdTokenContent} is built over a hand-composed compact token,
     * because the view reads only the token's payload.
     */
    @Nested
    @DisplayName("The library raw-claims view the claim source is bound to")
    class RawClaimsView {

        private static final String HEADER = "{\"alg\":\"RS256\",\"typ\":\"JWT\"}";
        private static final String SIGNATURE = "c2lnbmF0dXJl";

        private static final String PAYLOAD = """
                {"sub":"user-sub-1",
                 "groups":["test-group","admins"],
                 "address":{"country":"DE","locality":"Berlin"},
                 "exp":1790000000,
                 "score":1.5,
                 "email_verified":true,
                 "entitlements":[{"id":7,"name":"reports"}],
                 "nickname":null}
                """;

        private static String encode(String json) {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
        }

        private static IdTokenContent tokenWithPayload(String payloadSegment) {
            return new IdTokenContent(Map.of(), encode(HEADER) + "." + payloadSegment + "." + SIGNATURE);
        }

        private static Map<String, Object> rawClaimsOf(String payloadJson) {
            return RAW_CLAIMS_VALIDATOR.getRawClaims(tokenWithPayload(encode(payloadJson)));
        }

        @Test
        @DisplayName("Every claim kind keeps its native JSON type")
        void shouldKeepNativeTypes() {
            Map<String, Object> claims = rawClaimsOf(PAYLOAD);

            assertAll("native JSON types",
                    () -> assertIterableEquals(List.of("test-group", "admins"),
                            assertInstanceOf(List.class, claims.get("groups")), "an array is a List"),
                    () -> assertEquals("Berlin", assertInstanceOf(Map.class, claims.get("address")).get("locality"),
                            "an object is a Map"),
                    () -> assertEquals(1_790_000_000L, assertInstanceOf(Number.class, claims.get("exp")).longValue(),
                            "an integer is a Number, never its string spelling"),
                    () -> assertEquals(1.5d, assertInstanceOf(Number.class, claims.get("score")).doubleValue(),
                            "a fraction is a Number carrying its fraction"),
                    () -> assertEquals(Boolean.TRUE, claims.get("email_verified"), "a boolean is a Boolean"),
                    () -> assertEquals("user-sub-1", claims.get("sub"), "a string stays a String"));
        }

        @Test
        @DisplayName("An object nested inside an array keeps its native member types")
        void shouldKeepNestedObjectInsideArray() {
            Map<String, Object> claims = rawClaimsOf(PAYLOAD);

            List<?> entitlements = assertInstanceOf(List.class, claims.get("entitlements"));
            Map<?, ?> entitlement = assertInstanceOf(Map.class, entitlements.getFirst());
            assertEquals(7L, assertInstanceOf(Number.class, entitlement.get("id")).longValue());
            assertEquals("reports", entitlement.get("name"));
        }

        @Test
        @DisplayName("A top-level null claim is omitted, exactly as an absent claim")
        void shouldOmitTopLevelNullClaim() {
            Map<String, Object> claims = rawClaimsOf(PAYLOAD);

            assertFalse(claims.containsKey("nickname"), "a null-valued claim is not disclosed");
        }

        @Test
        @DisplayName("The view and every nested structure are unmodifiable")
        void shouldReturnUnmodifiableStructures() {
            Map<String, Object> claims = rawClaimsOf(PAYLOAD);
            List<?> groups = (List<?>) claims.get("groups");
            Map<?, ?> address = (Map<?, ?>) claims.get("address");

            assertThrows(UnsupportedOperationException.class, () -> claims.put("injected", "x"));
            assertThrows(UnsupportedOperationException.class, groups::clear);
            assertThrows(UnsupportedOperationException.class, address::clear);
        }

        /** Asserts the view refuses {@code token} as a whole, on the named bound, disclosing nothing. */
        private static void assertRefused(IdTokenContent token, SecurityEventCounter.EventType expected) {
            TokenValidationException refusal = assertThrows(TokenValidationException.class,
                    () -> RAW_CLAIMS_VALIDATOR.getRawClaims(token), "refused, never partially read");
            assertEquals(expected, refusal.getEventType(), refusal.getMessage());
        }

        @Test
        @DisplayName("A token that is not a three-segment compact JWS is refused")
        void shouldRejectMalformedTokenShape() {
            assertRefused(new IdTokenContent(Map.of(), encode(HEADER) + "." + encode(PAYLOAD)),
                    SecurityEventCounter.EventType.INVALID_JWT_FORMAT);
        }

        @Test
        @DisplayName("An empty payload segment discloses no claim")
        void shouldDiscloseNothingForEmptyPayload() {
            Map<String, Object> claims = RAW_CLAIMS_VALIDATOR.getRawClaims(tokenWithPayload(""));

            assertTrue(claims.isEmpty(), "an empty payload carries no claim to disclose: " + claims);
        }

        @Test
        @DisplayName("A payload that is not JSON is refused")
        void shouldRejectNonJsonPayload() {
            assertRefused(tokenWithPayload(encode("this is not json")),
                    SecurityEventCounter.EventType.FAILED_TO_DECODE_JWT);
        }

        @Test
        @DisplayName("A payload segment that is not base64url is refused")
        void shouldRejectNonBase64UrlPayload() {
            assertRefused(tokenWithPayload("not*base64url"), SecurityEventCounter.EventType.FAILED_TO_DECODE_JWT);
        }

        @Test
        @DisplayName("A payload nesting beyond the parser nesting limit is refused")
        void shouldRejectExcessiveNesting() {
            assertRefused(tokenWithPayload(encode("{\"deep\":" + "[".repeat(12) + "1" + "]".repeat(12) + "}")),
                    SecurityEventCounter.EventType.JSON_STRUCTURE_BOUNDS_EXCEEDED);
        }

        @Test
        @DisplayName("An array beyond the parser array-size limit is refused")
        void shouldRejectOversizedArray() {
            String elements = IntStream.range(0, 1_001).mapToObj(i -> "1").collect(Collectors.joining(","));

            assertRefused(tokenWithPayload(encode("{\"many\":[" + elements + "]}")),
                    SecurityEventCounter.EventType.JSON_STRUCTURE_BOUNDS_EXCEEDED);
        }

        @Test
        @DisplayName("A token beyond the library token-size limit is refused before its payload is read")
        void shouldRejectOversizedToken() {
            assertRefused(tokenWithPayload(encode("{\"blob\":\"" + "a".repeat(9_000) + "\"}")),
                    SecurityEventCounter.EventType.TOKEN_SIZE_EXCEEDED);
        }
    }

    @Nested
    @DisplayName("Session identity for a gateway-rendered page")
    class SessionIdentityResolution {

        private static final String PREFERRED_USERNAME = "alice";

        private UserInfoEndpoint endpointWith(Map<String, Object> claims) {
            return new UserInfoEndpoint(new ServerSessionBinding(sessionStore, sessionCodec), claimFilter,
                    session -> claims);
        }

        @Test
        @DisplayName("A live session with preferred_username yields an authenticated identity naming the user")
        void shouldResolveUsernameOfLiveSession() {
            UserInfoEndpoint withUsername = endpointWith(Map.of("sub", SUBJECT,
                    UserInfoEndpoint.PREFERRED_USERNAME, PREFERRED_USERNAME));

            SessionIdentity identity = withUsername.sessionIdentity(cookieHeader, T0);

            assertEquals(new SessionIdentity(true, PREFERRED_USERNAME), identity);
        }

        @Test
        @DisplayName("preferred_username is read even though it is outside the operator claim allowlist")
        void shouldIgnoreAllowlistForOwnDisplayName() {
            UserInfoEndpoint withUsername = endpointWith(Map.of(UserInfoEndpoint.PREFERRED_USERNAME,
                    PREFERRED_USERNAME));

            assertEquals(PREFERRED_USERNAME, withUsername.sessionIdentity(cookieHeader, T0).username());
        }

        @Test
        @DisplayName("A live session whose ID token carries no preferred_username is authenticated without a name")
        void shouldResolveAuthenticatedWithoutClaim() {
            SessionIdentity identity = endpoint.sessionIdentity(cookieHeader, T0);

            assertEquals(new SessionIdentity(true, null), identity);
        }

        @Test
        @DisplayName("A blank or non-string preferred_username yields no name")
        void shouldIgnoreBlankOrNonStringClaim() {
            SessionIdentity blank = endpointWith(Map.of(UserInfoEndpoint.PREFERRED_USERNAME, "  "))
                    .sessionIdentity(cookieHeader, T0);
            SessionIdentity structured = endpointWith(Map.of(UserInfoEndpoint.PREFERRED_USERNAME, List.of("alice")))
                    .sessionIdentity(cookieHeader, T0);

            assertEquals(new SessionIdentity(true, null), blank);
            assertEquals(new SessionIdentity(true, null), structured);
        }

        @Test
        @DisplayName("No session cookie yields the anonymous identity")
        void shouldResolveAnonymousWithoutSession() {
            assertEquals(SessionIdentity.anonymous(), endpoint.sessionIdentity(null, T0));
        }

        @Test
        @DisplayName("An expired session yields the anonymous identity")
        void shouldResolveAnonymousForExpiredSession() {
            Instant expired = T0.plus(TTL).plusSeconds(1);

            assertEquals(SessionIdentity.anonymous(), endpoint.sessionIdentity(cookieHeader, expired));
        }

        @Test
        @DisplayName("A null reference instant is rejected")
        void shouldRejectNullNow() {
            assertThrows(NullPointerException.class, () -> endpoint.sessionIdentity(cookieHeader, null));
        }
    }

    @Nested
    @DisplayName("Argument contract")
    class ArgumentContract {

        @Test
        @DisplayName("A null reference instant is rejected")
        void shouldRejectNullNow() {
            assertThrows(NullPointerException.class, () -> endpoint.handle(cookieHeader, null, null));
        }
    }
}
