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
package de.cuioss.sheriff.gateway.pipeline;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;


import de.cuioss.http.forwarded.ForwardedHeaderResolver;
import de.cuioss.http.forwarded.ForwardedResolverConfig;
import de.cuioss.http.security.config.SecurityConfiguration;
import de.cuioss.http.security.core.UrlSecurityFailureType;
import de.cuioss.http.security.database.AttackTestCase;
import de.cuioss.http.security.database.OWASPTop10AttackDatabase;
import de.cuioss.http.security.monitoring.SecurityEventCounter;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.SecurityConfigurations;
import de.cuioss.sheriff.gateway.config.model.SecurityDefaultsConfig;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Contract of the non-skippable pre-route floor: collection caps, the URL path pipeline that
 * produces the canonical path, and header name/value validation including both header-name
 * carve-outs.
 * <p>
 * Every stage is exercised against BOTH the {@code strict} baseline — what an undeclared deployment
 * actually resolves to, and the baseline under which the {@code Authorization} regression appeared —
 * and the looser {@code defaults()} preset. Asserting only against {@code defaults()} is precisely
 * what let a strict-baseline regression stay invisible to this suite.
 * <p>
 * Query-parameter NAME and VALUE validation is deliberately absent here — it moved to the post-route
 * {@code ThoroughChecksStage}, where it runs under the route's own configuration and behind the
 * {@code profile} gate. Its coverage lives in {@code ThoroughChecksStageTest}; the reserved-path
 * exemption it used to need is now structural (a reserved path returns before route selection) and
 * is asserted in {@code GatewayEdgeRouteBffWiringTest}.
 */
@DisplayName("BasicChecksStage — the non-skippable pre-route floor")
class BasicChecksStageTest {

    /**
     * The cookie-mode budget the pre-route cap is derived from — the sealed session cookie's own
     * size budget plus the header overhead {@code GatewayEdgeRoute} adds for the cookie name and
     * any co-resident cookies: {@code 4019 + 512 = 4531}.
     * <p>
     * The 4019 is the shipped default value budget, which is the browser-safe figure (the ~4096-byte
     * per-header guarantee less the 77 bytes the default cookie name and attributes cost) rather than
     * the round 4096 it used to be. Spelled as literals here on purpose: this constant exists to
     * catch the pre-route cap drifting away from that derivation, and a symbolic copy of the
     * production arithmetic could not.
     */
    private static final int COOKIE_HEADER_CAP = 4019 + 512;

    /** The {@code Authorization} carve-out budget, as an omitted configuration key resolves it. */
    private static final int AUTHORIZATION_CAP =
            SecurityDefaultsConfig.DEFAULT_MAX_AUTHORIZATION_HEADER_VALUE_LENGTH;

    private static final SecurityConfiguration STRICT = SecurityConfiguration.strict();
    private static final SecurityConfiguration DEFAULTS = SecurityConfiguration.defaults();

    /** An extended-ASCII character: refused by {@code strict}, admitted once extended ASCII is allowed. */
    private static final String EXTENDED_ASCII = "é";

    private final SecurityEventCounter counter = new SecurityEventCounter();

    private final BasicChecksStage strictStage = stageWithoutCookieCarveOut(STRICT);
    private final BasicChecksStage defaultStage = stageWithoutCookieCarveOut(DEFAULTS);
    /** The strict baseline differing in {@code allowExtendedAscii} alone — the matched control. */
    private final BasicChecksStage extendedAsciiStage = stageWithoutCookieCarveOut(
            SecurityConfigurations.builderSeededFrom(STRICT).allowExtendedAscii(true).build());
    /** A cookie-mode gateway's stage: the raised cap applies to Cookie header values only. */
    private final BasicChecksStage cookieModeStage = stageWithCookieCarveOut(DEFAULTS);
    /** The same cookie-mode gateway on the strict baseline every undeclared deployment resolves to. */
    private final BasicChecksStage strictCookieModeStage = stageWithCookieCarveOut(STRICT);

    static Stream<AttackTestCase> owaspTop10() {
        return StreamSupport.stream(new OWASPTop10AttackDatabase().getAttackTestCases().spliterator(), false);
    }

    @ParameterizedTest(name = "rejects {0}")
    @MethodSource("owaspTop10")
    @DisplayName("rejects every OWASP Top 10 attack-database path as a security-filter violation")
    void rejectsOwaspTop10(AttackTestCase attack) {
        // Arrange
        PipelineRequest request = requestWithPath(attack.attackString());

        // Act
        GatewayException thrown = assertThrows(GatewayException.class, () -> strictStage.process(request));

        // Assert
        assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
    }

    @ParameterizedTest(name = "refuses a header value carrying {0}")
    @ValueSource(strings = {"%0D%0A", "%0d", "%0a"})
    @DisplayName("strict refuses a percent-encoded line break in a header value, lenient admits it")
    void refusesEncodedLineBreakInHeaderUnderStrict(String lineBreak) {
        // Arrange — the shape a browser sends in a Referer after a form with a text area
        String value = "https://client.example/form?text=a" + lineBreak + "b";
        BasicChecksStage lenientStage = stageWithoutCookieCarveOut(SecurityConfiguration.lenient());

        // Act
        GatewayException thrown = assertThrows(GatewayException.class,
                () -> strictStage.process(requestWithHeader("Referer", value)));

        // Assert
        assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
        assertDoesNotThrow(() -> lenientStage.process(requestWithHeader("Referer", value)));
    }

    @Test
    @DisplayName("accepts a legitimate path and records the single canonical path")
    void acceptsLegitimatePath() {
        // Arrange
        PipelineRequest request = requestWithPath("/api/v1/users");

        // Act
        defaultStage.process(request);

        // Assert — the recorded value is what route selection matches on, so its presence is not the
        // claim: a canonicalizer that emitted "/" or echoed a half-decoded path would satisfy a
        // non-null check while breaking every route match downstream.
        assertEquals("/api/v1/users", request.canonicalPath(),
                "the floor records the canonical form of the request path for route selection");
    }

    @Test
    @DisplayName("no longer validates query-parameter names or values — that moved post-route")
    void doesNotValidateParameterNamesOrValues() {
        // Arrange — a parameter value carrying '/' is rejected by the url-parameter pipeline, which
        // now runs post-route under the route's own configuration. The pre-route floor must let it
        // through untouched; the count cap below is the only parameter concern that stays here.
        PipelineRequest request = PipelineRequest.builder()
                .method(HttpMethod.GET)
                .requestPath("/api")
                .queryParameters(List.of(new QueryParameter("return_to", "/home")))
                .headers(Map.of())
                .build();

        // Act + Assert
        assertDoesNotThrow(() -> strictStage.process(request),
                "url-parameter name/value validation is no longer a pre-route concern");
    }

    @Test
    @DisplayName("rejects a query-parameter count beyond the configured cap")
    void rejectsExcessiveParameterCount() {
        // Arrange — the parameter COUNT cap stays in the floor even though the values it bounds are
        // validated post-route: a collection limit is a resource guard, not an injection defence.
        int cap = DEFAULTS.maxParameterCount();
        List<QueryParameter> parameters = new ArrayList<>();
        for (int i = 0; i <= cap; i++) {
            parameters.add(new QueryParameter("p" + i, "1"));
        }
        PipelineRequest request = PipelineRequest.builder()
                .method(HttpMethod.GET)
                .requestPath("/api")
                .queryParameters(parameters)
                .build();

        // Act
        GatewayException thrown = assertThrows(GatewayException.class, () -> defaultStage.process(request));

        // Assert
        assertEquals(EventType.PARAMETER_LIMIT_EXCEEDED, thrown.getEventType());
    }

    @Test
    @DisplayName("counts every occurrence of a repeated name against the query-parameter cap")
    void countsRepeatedNameOccurrencesAgainstCap() {
        // Arrange — one name repeated cap + 1 times: the cap bounds pairs, not distinct names
        int cap = DEFAULTS.maxParameterCount();
        List<QueryParameter> parameters = new ArrayList<>();
        for (int i = 0; i <= cap; i++) {
            parameters.add(new QueryParameter("p", String.valueOf(i)));
        }
        PipelineRequest request = PipelineRequest.builder()
                .method(HttpMethod.GET)
                .requestPath("/api")
                .queryParameters(parameters)
                .build();

        // Act
        GatewayException thrown = assertThrows(GatewayException.class, () -> defaultStage.process(request));

        // Assert
        assertEquals(EventType.PARAMETER_LIMIT_EXCEEDED, thrown.getEventType());
    }

    @Test
    @DisplayName("rejects a header count beyond the configured cap")
    void rejectsExcessiveHeaderCount() {
        // Arrange
        int cap = DEFAULTS.maxHeaderCount();
        Map<String, List<String>> headers = new LinkedHashMap<>();
        for (int i = 0; i <= cap; i++) {
            headers.put("x-h" + i, List.of("v"));
        }
        PipelineRequest request = PipelineRequest.builder()
                .method(HttpMethod.GET)
                .requestPath("/api")
                .headers(headers)
                .build();

        // Act
        GatewayException thrown = assertThrows(GatewayException.class, () -> defaultStage.process(request));

        // Assert
        assertEquals(EventType.PARAMETER_LIMIT_EXCEEDED, thrown.getEventType());
    }

    @Nested
    @DisplayName("Cookie / Set-Cookie carve-out")
    class CookieCarveOut {

        @Test
        @DisplayName("accepts a Cookie header value at the configured sealed-cookie budget")
        void acceptsCookieHeaderAtBudget() {
            // Arrange — the pre-route cap must admit the largest Cookie header a compliant sealed
            // session can produce; before the fix this was rejected 400 at the baseline cap.
            PipelineRequest request = requestWithHeader("Cookie", "__Host-sheriff-session=" + "a".repeat(4096));

            // Act + Assert
            assertDoesNotThrow(() -> cookieModeStage.process(request));
        }

        @Test
        @DisplayName("strict baseline: accepts a Cookie header value at the configured budget")
        void strictBaselineAcceptsCookieHeaderAtBudget() {
            // Arrange — the strict-baseline peer: the carve-out must clear the 1024 strict cap too,
            // not merely the looser preset the suite used to measure against.
            PipelineRequest request = requestWithHeader("Cookie", "__Host-sheriff-session=" + "a".repeat(4096));

            // Act + Assert
            assertDoesNotThrow(() -> strictCookieModeStage.process(request));
        }

        @Test
        @DisplayName("still rejects a Cookie header value beyond the raised cap")
        void rejectsCookieHeaderBeyondCap() {
            // Arrange — the relaxation raises the cap, it does not remove it.
            PipelineRequest request = requestWithHeader("Cookie", "a".repeat(COOKIE_HEADER_CAP + 1));

            // Act
            GatewayException thrown = assertThrows(GatewayException.class, () -> cookieModeStage.process(request));

            // Assert
            assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
        }

        @Test
        @DisplayName("strict baseline: still rejects a Cookie header value beyond the raised cap")
        void strictBaselineRejectsCookieHeaderBeyondCap() {
            // Arrange
            PipelineRequest request = requestWithHeader("Cookie", "a".repeat(COOKIE_HEADER_CAP + 1));

            // Act
            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> strictCookieModeStage.process(request));

            // Assert
            assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
        }

        @Test
        @DisplayName("an oversized NON-cookie header is still rejected at the baseline cap")
        void rejectsOversizedNonCookieHeader() {
            // Arrange — the carve-out is scoped to the Cookie header; every other header keeps the
            // resolved baseline cap.
            PipelineRequest request = requestWithHeader("X-Custom", "a".repeat(DEFAULTS.maxHeaderValueLength() + 1));

            // Act
            GatewayException thrown = assertThrows(GatewayException.class, () -> cookieModeStage.process(request));

            // Assert
            assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
        }

        @Test
        @DisplayName("strict baseline: an oversized NON-cookie header is still rejected at the baseline cap")
        void strictBaselineRejectsOversizedNonCookieHeader() {
            // Arrange
            PipelineRequest request = requestWithHeader("X-Custom", "a".repeat(STRICT.maxHeaderValueLength() + 1));

            // Act
            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> strictCookieModeStage.process(request));

            // Assert
            assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
        }

        @Test
        @DisplayName("server / bearer-only mode: an oversized Cookie header is still rejected at the baseline cap")
        void nonCookieModeRejectsOversizedCookieHeader() {
            // Arrange — proves the lift did not leak across modes: a gateway that is not a
            // cookie-mode BFF keeps the baseline cap on the Cookie header exactly as before.
            PipelineRequest request = requestWithHeader("Cookie", "a".repeat(DEFAULTS.maxHeaderValueLength() + 1));

            // Act
            GatewayException thrown = assertThrows(GatewayException.class, () -> defaultStage.process(request));

            // Assert
            assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
        }

        @Test
        @DisplayName("strict baseline, bearer-only mode: an oversized Cookie header is still rejected")
        void strictBaselineNonCookieModeRejectsOversizedCookieHeader() {
            // Arrange
            PipelineRequest request = requestWithHeader("Cookie", "a".repeat(STRICT.maxHeaderValueLength() + 1));

            // Act
            GatewayException thrown = assertThrows(GatewayException.class, () -> strictStage.process(request));

            // Assert
            assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
        }
    }

    @Nested
    @DisplayName("Authorization carve-out")
    class AuthorizationCarveOut {

        @Test
        @DisplayName("admits a bearer token above the strict baseline cap and within the configured cap")
        void admitsBearerTokenAboveBaselineCap() {
            // Arrange — the regression itself: a real access token plus the 'Bearer ' prefix lands
            // above the strict 1024 cap, which rejected every bearer request 400 at this floor.
            // strictStage carries NO cookie configuration, so this doubles as the proof that the
            // Authorization carve-out has no mode axis: it is present on a bearer-only gateway.
            String value = "Bearer " + "a".repeat(2000);
            PipelineRequest request = requestWithHeader("Authorization", value);

            // Act + Assert
            assertDoesNotThrow(() -> strictStage.process(request),
                    "an Authorization value within the carve-out budget must clear the pre-route floor");
        }

        @Test
        @DisplayName("still rejects an Authorization value beyond the configured cap")
        void rejectsAuthorizationBeyondConfiguredCap() {
            // Arrange — the carve-out raises the cap, it does not remove it.
            PipelineRequest request = requestWithHeader("Authorization", "a".repeat(AUTHORIZATION_CAP + 1));

            // Act
            GatewayException thrown = assertThrows(GatewayException.class, () -> strictStage.process(request));

            // Assert
            assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
        }

        @Test
        @DisplayName("matches the header name case-insensitively, as HTTP requires")
        void matchesHeaderNameCaseInsensitively() {
            // Arrange — inbound header names arrive in whatever case the client sent.
            PipelineRequest request = requestWithHeader("authorization", "Bearer " + "a".repeat(2000));

            // Act + Assert
            assertDoesNotThrow(() -> strictStage.process(request));
        }

        @Test
        @DisplayName("an oversized header that is neither Authorization nor a cookie keeps the baseline cap")
        void doesNotLeakToOtherHeaders() {
            // Arrange — the carve-out is scoped by header name and must not widen the floor.
            PipelineRequest request = requestWithHeader("X-Custom", "a".repeat(STRICT.maxHeaderValueLength() + 1));

            // Act
            GatewayException thrown = assertThrows(GatewayException.class, () -> strictStage.process(request));

            // Assert
            assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
        }
    }

    @Nested
    @DisplayName("Carve-out validator inheritance — only the length cap changes")
    class CarveOutValidatorInheritance {

        @Test
        @DisplayName("an Authorization value within the cap is still refused for an extended-ASCII character")
        void authorizationValueStillRefusesExtendedAscii() {
            // Arrange — the ADR-0019 'only the length cap changes' bound: the carve-out pipeline
            // applies every NON-length validator of the baseline it was seeded from. A carve-out
            // seeded from a baseline that permits extended ASCII would admit this value, as the
            // matched control below shows.
            PipelineRequest request = requestWithHeader("Authorization", "Bearer " + EXTENDED_ASCII + "token");

            // Act
            GatewayException thrown = assertThrows(GatewayException.class, () -> strictStage.process(request));

            // Assert
            assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
        }

        @Test
        @DisplayName("a Cookie value within the cap is still refused for an extended-ASCII character")
        void cookieValueStillRefusesExtendedAscii() {
            // Arrange — the same bound for the cookie carve-out, which is where it was actually
            // broken: builder-default seeding silently relaxed extended-ASCII, suspicious-pattern
            // and case-sensitivity handling for cookie header values on a strict gateway.
            PipelineRequest request = requestWithHeader("Cookie",
                    "__Host-sheriff-session=" + EXTENDED_ASCII + "value");

            // Act
            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> strictCookieModeStage.process(request));

            // Assert
            assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
        }

        @Test
        @DisplayName("the same extended-ASCII value is admitted under a baseline that permits it")
        void extendedAsciiIsAdmittedUnderAPermissiveBaseline() {
            // Arrange — the matched control: without it the two refusals above could not distinguish
            // 'the carve-out inherited the strict baseline' from 'the value is refused regardless'.
            PipelineRequest request = requestWithHeader("Authorization", "Bearer " + EXTENDED_ASCII + "token");

            // Act + Assert
            assertDoesNotThrow(() -> extendedAsciiStage.process(request),
                    "the strict baseline with extended ASCII allowed admits the value, so the refusal above is "
                            + "attributable to the strict seeding and not to the value itself");
        }
    }

    @Nested
    @DisplayName("Client-address headers — judged as the joined value the forwarded-header resolver reads")
    class ClientAddressHeaders {

        private static final String PROXY = "192.0.2.10";
        private static final String CLIENT = "203.0.113.7";
        private static final String XFF = "X-Forwarded-For";

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {XFF, "x-forwarded-for", "Forwarded"})
        @DisplayName("refuses a client-address header whose instances pass alone but whose joined value exceeds the cap")
        void refusesAJoinedChainOverTheCap(String name) {
            int cap = STRICT.maxHeaderValueLength();
            List<String> instances = List.of(clientLine(name, cap + 1 - proxyTail(name)), proxyLine(name));
            PipelineRequest request = requestWithInstances(name, instances);

            GatewayException thrown = assertThrows(GatewayException.class, () -> strictStage.process(request),
                    "the joined value is " + String.join(", ", instances).length() + " characters");

            assertAll("each instance alone is within the cap, the joined value is not",
                    () -> assertTrue(instances.stream().allMatch(value -> value.length() <= cap)),
                    () -> assertEquals(cap + 1, String.join(", ", instances).length()),
                    () -> assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType()));
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {XFF, "Forwarded"})
        @DisplayName("admits a client-address header whose joined value is exactly at the cap")
        void admitsAJoinedChainAtTheCap(String name) {
            int cap = STRICT.maxHeaderValueLength();
            List<String> instances = List.of(clientLine(name, cap - proxyTail(name)), proxyLine(name));
            PipelineRequest request = requestWithInstances(name, instances);

            assertAll("matched control",
                    () -> assertEquals(cap, String.join(", ", instances).length(), "precondition: joined length"),
                    () -> assertDoesNotThrow(() -> strictStage.process(request)));
        }

        @Test
        @DisplayName("judges the same value the resolver judges: what the edge admits resolves, what it refuses would not")
        void edgeAndResolverJudgeTheSameValue() {
            int cap = STRICT.maxHeaderValueLength();
            List<String> atCap = List.of(clientLine(XFF, cap - proxyTail(XFF)), CLIENT);
            List<String> overCap = List.of(clientLine(XFF, cap + 1 - proxyTail(XFF)), CLIENT);
            ForwardedHeaderResolver resolver = new ForwardedHeaderResolver(ForwardedResolverConfig.builder()
                    .trustedProxies(Set.of(PROXY + "/32")).securityConfig(STRICT).build(), new SecurityEventCounter());

            boolean edgeAdmitsAtCap = admits(strictStage, requestWithInstances(XFF, atCap));
            boolean edgeAdmitsOverCap = admits(strictStage, requestWithInstances(XFF, overCap));
            Optional<String> resolvedAtCap = resolver.resolve(xForwardedFor(atCap)).clientIp();
            Optional<String> resolvedOverCap = resolver.resolve(xForwardedFor(overCap)).clientIp();

            assertAll("one judgement at the edge and in the resolver",
                    () -> assertTrue(edgeAdmitsAtCap, "the edge admits the chain at the cap"),
                    () -> assertEquals(Optional.of(CLIENT), resolvedAtCap, "and the resolver reads its client"),
                    () -> assertFalse(edgeAdmitsOverCap, "the edge refuses the chain one over the cap"),
                    () -> assertEquals(Optional.empty(), resolvedOverCap, "which the resolver would have dropped"));
        }

        @Test
        @DisplayName("a repeated header that is no client-address header is still judged per instance only")
        void otherRepeatedHeaderIsJudgedPerInstance() {
            int cap = STRICT.maxHeaderValueLength();
            PipelineRequest request = requestWithInstances("X-Custom", List.of("a".repeat(cap), "b".repeat(cap)));

            assertDoesNotThrow(() -> strictStage.process(request),
                    "only the headers the resolver joins are judged joined");
        }

        @Test
        @DisplayName("a single client-address instance over the cap is refused as before")
        void singleInstanceOverTheCapIsRefused() {
            PipelineRequest request = requestWithInstances(XFF,
                    List.of(clientLine(XFF, STRICT.maxHeaderValueLength() + 1)));

            GatewayException thrown = assertThrows(GatewayException.class, () -> strictStage.process(request));

            assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
        }

        /** The proxy's own line: the real client, as the header's syntax writes it. */
        private static String proxyLine(String name) {
            return "Forwarded".equalsIgnoreCase(name) ? "for=" + CLIENT : CLIENT;
        }

        /** What the proxy's line adds to the joined value: the {@code ", "} and the line itself. */
        private static int proxyTail(String name) {
            return ", ".length() + proxyLine(name).length();
        }

        /**
         * A client line exactly {@code length} characters long: address elements joined with {@code ", "}
         * ({@code for=} elements for {@code Forwarded}) and a letter filler, which the resolver never
         * reaches, because it walks the chain from the proxy's end.
         */
        private static String clientLine(String name, int length) {
            String unit = "Forwarded".equalsIgnoreCase(name) ? "for=1.1.1.1, " : "1.1.1.1, ";
            StringBuilder line = new StringBuilder();
            while (length - line.length() > unit.length() + 7) {
                line.append(unit);
            }
            return line.append("a".repeat(length - line.length())).toString();
        }

        private static Function<String, List<String>> xForwardedFor(List<String> instances) {
            return name -> XFF.equalsIgnoreCase(name) ? instances : List.of();
        }

        private static boolean admits(BasicChecksStage stage, PipelineRequest request) {
            try {
                stage.process(request);
                return true;
            } catch (GatewayException _) {
                return false;
            }
        }
    }

    /**
     * The path parameter follows the baseline the stage is built from, which is the gateway-wide
     * profile: the stage has no rule of its own for a {@code ;}, in either spelling.
     */
    @Nested
    @DisplayName("path parameter")
    class PathParameter {

        private final BasicChecksStage lenientStage = stageWithoutCookieCarveOut(SecurityConfiguration.lenient());

        @ParameterizedTest(name = "strict baseline refuses {0}")
        @ValueSource(strings = {"/api/a;x", "/api/a%3Bx", "/api/a%3bx", "/api;v=1/a"})
        @DisplayName("refuses a path parameter under a strict baseline and counts it as MATRIX_PARAMETER_DETECTED")
        void refusesUnderAStrictBaseline(String path) {
            PipelineRequest request = requestWithPath(path);

            GatewayException thrown = assertThrows(GatewayException.class, () -> strictStage.process(request));

            assertAll("a counted security-filter refusal",
                    () -> assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType()),
                    () -> assertEquals(1L, counter.getCount(UrlSecurityFailureType.MATRIX_PARAMETER_DETECTED),
                            "the refusal is counted under the failure type the exported series is tagged with"));
        }

        @ParameterizedTest(name = "lenient baseline admits {0}")
        @ValueSource(strings = {"/api/a;x", "/api/a%3Bx", "/api/a%3bx"})
        @DisplayName("admits a path parameter under a lenient baseline and records it decoded")
        void admitsUnderALenientBaseline(String path) {
            PipelineRequest request = requestWithPath(path);

            lenientStage.process(request);

            assertAll("admitted, decoded and uncounted",
                    () -> assertEquals("/api/a;x", request.canonicalPath(),
                            "both spellings are one canonical path with a live ';'"),
                    () -> assertEquals(0L, counter.getCount(UrlSecurityFailureType.MATRIX_PARAMETER_DETECTED)));
        }

        @ParameterizedTest(name = "lenient baseline still refuses {0}")
        @ValueSource(strings = {"/api/..;/admin", "/api/%2e%2e%3b/admin", "/api/a%253Bx"})
        @DisplayName("keeps refusing a '..' segment with a parameter and a double-encoded ';' under lenient")
        void stillRefusesTraversalAndDoubleEncodingUnderLenient(String path) {
            PipelineRequest request = requestWithPath(path);

            GatewayException thrown = assertThrows(GatewayException.class, () -> lenientStage.process(request));

            assertEquals(EventType.SECURITY_FILTER_VIOLATION, thrown.getEventType());
        }
    }

    private BasicChecksStage stageWithoutCookieCarveOut(SecurityConfiguration baseline) {
        return new BasicChecksStage(baseline, counter, null, withHeaderValueCap(baseline, AUTHORIZATION_CAP));
    }

    private BasicChecksStage stageWithCookieCarveOut(SecurityConfiguration baseline) {
        return new BasicChecksStage(baseline, counter, withHeaderValueCap(baseline, COOKIE_HEADER_CAP),
                withHeaderValueCap(baseline, AUTHORIZATION_CAP));
    }

    /**
     * Mirrors the production seeding: a configuration identical to {@code baseline} in every
     * dimension except {@code maxHeaderValueLength}. Routed through the shared production seam so the
     * fixture cannot drift from the component set the production carve-outs copy.
     */
    private static SecurityConfiguration withHeaderValueCap(SecurityConfiguration baseline, int cap) {
        return SecurityConfigurations.builderSeededFrom(baseline).maxHeaderValueLength(cap).build();
    }

    private static PipelineRequest requestWithHeader(String name, String value) {
        return PipelineRequest.builder()
                .method(HttpMethod.GET)
                .requestPath("/api")
                .queryParameters(List.of())
                .headers(Map.of(name, List.of(value)))
                .build();
    }

    private static PipelineRequest requestWithInstances(String name, List<String> instances) {
        return PipelineRequest.builder()
                .method(HttpMethod.GET)
                .requestPath("/api")
                .queryParameters(List.of())
                .headers(Map.of(name, instances))
                .build();
    }

    private static PipelineRequest requestWithPath(String path) {
        return PipelineRequest.builder()
                .method(HttpMethod.GET)
                .requestPath(path)
                .queryParameters(List.of())
                .headers(Map.of())
                .build();
    }
}
