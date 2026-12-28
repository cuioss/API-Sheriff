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
package de.cuioss.sheriff.gateway.http;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Optional;


import de.cuioss.http.security.config.SecurityConfiguration;
import de.cuioss.http.security.core.HttpSecurityValidator;
import de.cuioss.http.security.core.UrlSecurityFailureType;
import de.cuioss.http.security.exceptions.UrlSecurityException;
import de.cuioss.http.security.monitoring.SecurityEventCounter;
import de.cuioss.http.security.pipeline.PipelineFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The path literals below ARE the contract under test — a percent-encoding, a segment boundary and a
 * leading slash run decide whether a {@code Location} path is emitted — so they are spelled out
 * rather than generated.
 */
@DisplayName("LocationPathReview — the emitted-Location path review (GW-13)")
class LocationPathReviewTest {

    @Nested
    @DisplayName("admitted paths")
    class Admitted {

        @ParameterizedTest(name = "admits {0}")
        @ValueSource(strings = {
                "/",
                "/login",
                "/api/v2/orders/4711",
                "/static/js/main.4f3a2b1c.js",
                "/.well-known/openid-configuration",
                "/a...b/..c/.d",
                "/a/%2ex",
                "/a/%2Dx",
                "/a/%5Bx%5D",
                "/files/report%202024.pdf",
                "/search/caf%C3%A9",
                "/etc/config",
                "/users/profile"})
        @DisplayName("admits an ordinary gateway path, including encodings that are not separators")
        void admitsOrdinaryPaths(String path) {
            assertTrue(LocationPathReview.refusalReason(path, PathParameterPolicy.REFUSE).isEmpty(),
                    () -> "'" + path + "' should be admitted, got: " + LocationPathReview.refusalReason(path, PathParameterPolicy.REFUSE));
        }
    }

    /**
     * The four tests {@code refusalReason} keeps as its own, each named by the message it reports.
     * They are the tests the {@code cui-http} pipeline provably does not carry — see
     * {@link CuiHttpCoverageBoundary}, which is the control proving these are not redundant.
     */
    @Nested
    @DisplayName("locally decided refusals")
    class LocalRefusals {

        @ParameterizedTest(name = "refuses {0}")
        @ValueSource(strings = {"//evil.example", "//evil.example/path", "//"})
        @DisplayName("refuses a scheme-relative leading '//'")
        void refusesSchemeRelative(String path) {
            assertTrue(LocationPathReview.refusalReason(path, PathParameterPolicy.REFUSE).orElse("").contains("scheme-relative"),
                    () -> "expected a scheme-relative refusal for '" + path + "'");
        }

        @ParameterizedTest(name = "refuses {0}")
        @ValueSource(strings = {
                "/%5Cattacker.com", "/%5cattacker.com", "/%2f%2fattacker.com", "/%2F%2Fattacker.com",
                "/a/x%2fy", "/a/%5c%2Fx", "/svc/v1/a%2f..%2f..%2fadmin"})
        @DisplayName("refuses a percent-encoded '/' or '\\' in either case spelling")
        void refusesEncodedSeparator(String path) {
            assertTrue(LocationPathReview.refusalReason(path, PathParameterPolicy.REFUSE).orElse("").contains("percent-encoded"),
                    () -> "expected an encoded-separator refusal for '" + path + "'");
        }

        @ParameterizedTest(name = "refuses {0}")
        @ValueSource(strings = {
                "/a/../b", "/a/./b", "/a/..", "/a/.", "/%2e%2e/b", "/%2E/b", "/a/.%2e/b", "/svc/v1/items/.."})
        @DisplayName("refuses a dot segment in either its literal or its %2e spelling")
        void refusesDotSegment(String path) {
            assertTrue(LocationPathReview.refusalReason(path, PathParameterPolicy.REFUSE).orElse("").contains("dot-segment"),
                    () -> "expected a dot-segment refusal for '" + path + "'");
        }

        @Test
        @DisplayName("treats only '.' and '..' as dot segments, not every segment containing a dot")
        void doesNotRefuseSegmentsThatMerelyContainDots() {
            assertAll(
                    () -> assertTrue(LocationPathReview.refusalReason("/a/...", PathParameterPolicy.REFUSE).isEmpty(), "'...' is not a dot segment"),
                    () -> assertTrue(LocationPathReview.refusalReason("/a/..b", PathParameterPolicy.REFUSE).isEmpty(), "'..b' is not a dot segment"),
                    () -> assertTrue(LocationPathReview.refusalReason("/a/b..", PathParameterPolicy.REFUSE).isEmpty(), "'b..' is not a dot segment"),
                    () -> assertTrue(LocationPathReview.refusalReason("/a/%2eb", PathParameterPolicy.REFUSE).isEmpty(),
                            "'%2eb' decodes to '.b', which is not a dot segment"));
        }

        @ParameterizedTest(name = "detects an encoded separator in {0}")
        @ValueSource(strings = {"?next=%2Fhome", "#frag%5Cx", "/a%2Fb", "%5c"})
        @DisplayName("exposes the encoded-separator test on its own, for a caller scoping it wider than a path")
        void exposesEncodedSeparatorTest(String value) {
            assertTrue(LocationPathReview.carriesEncodedSeparator(value));
        }

        @ParameterizedTest(name = "finds no encoded separator in {0}")
        @ValueSource(strings = {"?next=/home", "/a/%2ex", "/a/%5Bx%5D", "/a/%2Dx", "/a/%252fb"})
        @DisplayName("does not read a neighbouring encoding as a separator")
        void doesNotMistakeNeighbouringEncodings(String value) {
            assertFalse(LocationPathReview.carriesEncodedSeparator(value),
                    () -> "'" + value + "' carries no %2f or %5c — the test must be on the separator, not on a"
                            + " '%2' or '%5' prefix, and not on a double-encoded octet");
        }
    }

    /**
     * The classes delegated to {@code cui-http}. Every literal here passes all four locally decided
     * tests above — {@code %252f} is not the {@code %2f} substring the separator test looks for, and
     * {@code %252e%252e} is not the {@code %2e} spelling the dot-segment test recognizes — so each row
     * is refused by the library and by nothing else. Before the delegation they were all admitted.
     */
    @Nested
    @DisplayName("refusals delegated to the cui-http URL_PATH pipeline")
    class DelegatedRefusals {

        @ParameterizedTest(name = "refuses {0}")
        @ValueSource(strings = {
                "/%252F%252Fevil.example",
                "/%252f%252fevil.example",
                "/a/%252f..%252fadmin",
                "/svc/v1/%252e%252e/login",
                "/a%00b",
                "/a%01b",
                "/a%c0%afb",
                "/a%ef%bc%8fb"})
        @DisplayName("refuses a class the local tests cannot see — double encoding above all")
        void refusesDelegatedClasses(String path) {
            assertAll(
                    () -> assertFalse(LocationPathReview.carriesEncodedSeparator(path),
                            () -> "'" + path + "' must not be caught by the local separator test, or the row"
                                    + " would not prove the delegation"),
                    () -> assertTrue(LocationPathReview.refusalReason(path, PathParameterPolicy.REFUSE).orElse("").contains("cui-http"),
                            () -> "expected a delegated refusal for '" + path + "', got: "
                                    + LocationPathReview.refusalReason(path, PathParameterPolicy.REFUSE)));
        }

        @Test
        @DisplayName("refuses a path above the policy's 1024-character cap and admits one at it")
        void refusesOverlongPath() {
            String atCap = "/" + "a".repeat(1023);
            String overCap = "/" + "a".repeat(1024);

            assertAll(
                    () -> assertTrue(LocationPathReview.refusalReason(atCap, PathParameterPolicy.REFUSE).isEmpty(),
                            "a 1024-character path is within the strict policy's cap"),
                    () -> assertTrue(LocationPathReview.refusalReason(overCap, PathParameterPolicy.REFUSE).orElse("").contains("cui-http"),
                            "a 1025-character path is refused by the length stage"));
        }
    }

    /**
     * The one dimension of the review that is an input: a path (matrix) parameter is refused under
     * {@link PathParameterPolicy#REFUSE} and admitted under {@link PathParameterPolicy#ADMIT}, in the
     * literal and in both percent-encoded spellings alike. Every other refusal is the same under both.
     */
    @Nested
    @DisplayName("path-parameter policy")
    class PathParameters {

        @ParameterizedTest(name = "refuses {0}")
        @ValueSource(strings = {
                "/a;x=1/b",
                "/a%3Bx=1/b",
                "/a%3bx=1/b",
                "/app;jsessionid=0A1B2C",
                "/app/items;"})
        @DisplayName("REFUSE refuses every spelling of the ';' in fixed text that names the matrix parameter")
        void refusesEverySpellingUnderRefuse(String path) {
            String reason = LocationPathReview.refusalReason(path, PathParameterPolicy.REFUSE).orElse("");

            assertAll(path,
                    () -> assertTrue(reason.contains("matrix parameter (';'"),
                            () -> "the reason must tell an operator what is wrong, got: '" + reason + "'"),
                    () -> assertFalse(reason.contains("MATRIX_PARAMETER_DETECTED"),
                            () -> "the reason names the construct, not the library's failure type: " + reason),
                    () -> assertFalse(reason.contains(path),
                            () -> "the reason must not echo the reviewed value (CWE-117): " + reason));
        }

        @ParameterizedTest(name = "admits {0}")
        @ValueSource(strings = {
                "/a;x=1/b",
                "/a%3Bx=1/b",
                "/a%3bx=1/b",
                "/app;jsessionid=0A1B2C",
                "/app/items;"})
        @DisplayName("ADMIT admits every spelling of the ';'")
        void admitsEverySpellingUnderAdmit(String path) {
            // Admitted on purpose: the caller's gateway answers a request for this path, because its
            // gateway-wide profile is 'lenient' (ADR-0024). A ';' cannot name another origin.
            assertEquals(Optional.empty(), LocationPathReview.refusalReason(path, PathParameterPolicy.ADMIT));
        }

        @ParameterizedTest(name = "still refuses {0}")
        @ValueSource(strings = {
                "//evil.example;x",
                "/a;x/y%2fz",
                "/a;x/%5Cevil.example",
                "/a;x/../b",
                "/a/..;/b",
                "/a/%2e%2e;x/b",
                "/a;x/./b",
                "/a/.;x/b",
                "/a/%2e%3Bx/b",
                "/a/..%3bx/b",
                "/a;x/%252Fb",
                "/a%253Bx/b",
                "/a;x/b%00"})
        @DisplayName("ADMIT relaxes nothing but the ';': every other refusal stands beside one")
        void keepsEveryOtherRefusalUnderAdmit(String path) {
            assertTrue(LocationPathReview.refusalReason(path, PathParameterPolicy.ADMIT).isPresent(),
                    () -> "'" + path + "' must be refused although its ';' is admitted");
        }

        @Test
        @DisplayName("ADMIT keeps the 1024-character cap")
        void keepsTheLengthCapUnderAdmit() {
            String atCap = "/a;x/" + "a".repeat(1019);
            String overCap = "/a;x/" + "a".repeat(1020);

            assertAll(
                    () -> assertEquals(Optional.empty(),
                            LocationPathReview.refusalReason(atCap, PathParameterPolicy.ADMIT),
                            "a 1024-character path is within the cap"),
                    () -> assertTrue(LocationPathReview.refusalReason(overCap, PathParameterPolicy.ADMIT).isPresent(),
                            "a 1025-character path is refused by the length stage"));
        }

        @Test
        @DisplayName("the policy is ADMIT exactly for a configuration that admits path parameters")
        void derivesThePolicyFromTheGatewayConfiguration() {
            assertAll(
                    () -> assertEquals(PathParameterPolicy.REFUSE, PathParameterPolicy.of(SecurityConfiguration.strict())),
                    () -> assertEquals(PathParameterPolicy.REFUSE,
                            PathParameterPolicy.of(SecurityConfiguration.paranoid())),
                    () -> assertEquals(PathParameterPolicy.ADMIT, PathParameterPolicy.of(SecurityConfiguration.lenient())));
        }
    }

    /**
     * The one path-portion split every reader applies before it hands a reference to
     * {@code refusalReason}: the path ends at the first {@code ?} or {@code #}, whichever comes first.
     */
    @Nested
    @DisplayName("path portion of a reference")
    class PathPortion {

        @ParameterizedTest(name = "path portion of \"{0}\" is \"{1}\"")
        @CsvSource(delimiter = '|', value = {
                "/app/items|/app/items",
                "/app/items?next=%2Fx|/app/items",
                "/app/items#%2F%2Fx|/app/items",
                "/app?a=1#b|/app",
                "/app#b?a=1|/app",
                "/?x|/",
                "/#|/",
                "/a%2Fb?c|/a%2Fb"})
        @DisplayName("ends the path at the first query or fragment delimiter, decoding nothing")
        void endsAtFirstQueryOrFragmentDelimiter(String reference, String expected) {
            assertEquals(expected, LocationPathReview.pathPortion(reference));
        }

        @Test
        @DisplayName("returns the empty string for an empty reference or one that opens with a delimiter")
        void returnsEmptyWhenNoPathPrecedesTheDelimiter() {
            assertAll(
                    () -> assertEquals("", LocationPathReview.pathPortion("")),
                    () -> assertEquals("", LocationPathReview.pathPortion("?next=/x")),
                    () -> assertEquals("", LocationPathReview.pathPortion("#frag")));
        }

        @Test
        @DisplayName("keeps an encoded separator after the query out of the review, and one before it in")
        void scopesTheReviewToThePath() {
            assertAll(
                    () -> assertTrue(LocationPathReview.refusalReason(
                                    LocationPathReview.pathPortion("/app/items?next=%2Fx"), PathParameterPolicy.REFUSE).isEmpty(),
                            "an encoded separator in the query is not the path's"),
                    () -> assertTrue(LocationPathReview.refusalReason(
                                    LocationPathReview.pathPortion("/%2F%2Fevil.example?next=/app"), PathParameterPolicy.REFUSE).isPresent(),
                            "an encoded separator in the path is refused whatever follows it"));
        }
    }

    /**
     * The control that makes {@link LocalRefusals} non-vacuous, and the executable record of why this
     * class does not simply call the library and stop.
     * <p>
     * The {@code cui-http} {@code URL_PATH} pipeline is a <em>canonicalizer</em>: for each spelling of
     * the first test below it returns a fixed value rather than throwing. A caller that judges an
     * <strong>emitted</strong> value cannot use that fixed value — the browser receives the original —
     * so delegating these would admit them. The second test holds the spellings the library refuses as
     * well. Should a {@code cui-http} upgrade move a spelling from one group to the other, one of the
     * two goes red, so the boundary changes deliberately and never unnoticed.
     */
    @Nested
    @DisplayName("cui-http coverage boundary")
    class CuiHttpCoverageBoundary {

        private final HttpSecurityValidator pipeline = PipelineFactory.createUrlPathPipeline(
                SecurityConfiguration.strict(), new SecurityEventCounter());

        @ParameterizedTest(name = "library normalizes {0}, review refuses it")
        @ValueSource(strings = {
                "/a/./b",
                "/%2E/b",
                "//evil.example"})
        @DisplayName("the library admits spellings the local tests refuse")
        void libraryAdmitsWhatTheLocalTestsRefuse(String path) {
            assertAll(
                    () -> assertDoesNotThrow(() -> pipeline.validate(path),
                            () -> "the cui-http URL_PATH pipeline normalizes '" + path + "' instead of refusing"
                                    + " it — that is why this review keeps its own test for the spelling"),
                    () -> assertTrue(LocationPathReview.refusalReason(path, PathParameterPolicy.REFUSE).isPresent(),
                            () -> "'" + path + "' must still be refused by the review"));
        }

        @ParameterizedTest(name = "library and review both refuse {0}")
        @ValueSource(strings = {
                "/%5Cattacker.com",
                "/%2f%2fattacker.com",
                "/a/x%2fy",
                "/a/../b",
                "/a/%2e%2e/b",
                "/svc/v1/.."})
        @DisplayName("the library refuses an encoded separator and a '..' segment as well")
        void libraryRefusesToo(String path) {
            assertAll(
                    () -> assertThrows(UrlSecurityException.class, () -> pipeline.validate(path),
                            () -> "the cui-http URL_PATH pipeline refuses '" + path + "' under its strict preset"),
                    () -> assertTrue(LocationPathReview.refusalReason(path, PathParameterPolicy.REFUSE).isPresent(),
                            () -> "'" + path + "' is refused by the review on its own terms"));
        }

        @ParameterizedTest(name = "library refuses {0} under strict and admits it once path parameters are admitted")
        @ValueSource(strings = {
                "/a;x=1/b",
                "/a%3Bx=1/b",
                "/a%3bx=1/b"})
        @DisplayName("the library owns the path parameter: refused as MATRIX_PARAMETER_DETECTED, in either spelling")
        void libraryOwnsThePathParameter(String path) {
            HttpSecurityValidator admitting = PipelineFactory.createUrlPathPipeline(
                    SecurityConfiguration.strict().withPathParameters(true), new SecurityEventCounter());

            UrlSecurityException refusal = assertThrows(UrlSecurityException.class, () -> pipeline.validate(path),
                    () -> "the cui-http URL_PATH pipeline refuses '" + path + "' under its strict preset");

            assertAll(path,
                    () -> assertEquals(UrlSecurityFailureType.MATRIX_PARAMETER_DETECTED, refusal.getFailureType(),
                            "the review reads this type to report the matrix parameter in fixed text"),
                    () -> assertEquals(Optional.of("/a;x=1/b"), assertDoesNotThrow(() -> admitting.validate(path)),
                            "with path parameters admitted the library returns the ';' live and strips nothing"),
                    () -> assertTrue(LocationPathReview.refusalReason(path, PathParameterPolicy.REFUSE).isPresent(),
                            "the review needs no test of its own for the ';'"),
                    () -> assertTrue(LocationPathReview.refusalReason(path, PathParameterPolicy.ADMIT).isEmpty(),
                            "and admits it where the caller's policy does"));
        }

        @Test
        @DisplayName("the library's canonical output is never what the review would emit")
        void libraryOutputDiffersFromTheReviewedValue() {
            Optional<String> canonical = assertDoesNotThrow(() -> pipeline.validate("//evil.example"));

            assertEquals(Optional.of("/evil.example"), canonical,
                    "the canonical form names a path on this origin, while a browser that receives the"
                            + " reviewed value itself goes to another one");
        }
    }
}
