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
package de.cuioss.sheriff.gateway.integration;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Proves the inbound-filter mode set (ADR-0024) end-to-end over the public HTTPS edge — the runtime
 * half of the deliverable whose boot half lives in {@code verify-invalid-config-fails.sh}.
 * <p>
 * Two routes on the mounted configuration carry the contrast. {@code /proxy} declares no
 * {@code security_filter.profile}, so it is governed by the gateway-wide
 * {@code security_defaults.profile: strict}; {@code /proxy/minimal-mode} declares
 * {@code profile: minimal} together with a {@code max_body_bytes} cap and an
 * {@code allowed_paths} allowlist. Both ride the same public, effectively-unauthenticated
 * {@code api} anchor, so the boot refusal does not apply to either.
 * <p>
 * <strong>What the suite is really asserting.</strong> That {@code minimal} is a
 * <em>partial</em> disable and nothing more. It turns off exactly two things — the relocated
 * url-parameter name/value validation and the per-route pipeline re-run — while the pre-route floor,
 * the body cap and the path allowlist all keep rejecting. A test that only proved "the minimal route
 * accepts what strict rejects" would pass equally well against a total bypass, which is why the
 * still-rejects cases below are the load-bearing ones.
 * <p>
 * <strong>Two kinds of refusal, two answers.</strong> The pre-route floor runs before route selection
 * and refuses with its {@code 400} whatever the address. The route-scoped checks — the relocated
 * url-parameter validation, the body cap and the allowlist — run after route selection and before the
 * trust boundary, so the shipped default answers their refusals to the untrusted caller as the
 * unrouted {@code 404} (ADR-0073). Each such case therefore asserts the TRUE event it is metered under
 * in {@code sheriff_errors_total} — that event, not the status, is what proves the named check refused
 * the request.
 */
class SecurityProfileModeIT extends BaseIntegrationTest {

    /**
     * A url-parameter value the strict url-parameter pipeline rejects: a double-encoded slash. The
     * filter judges the raw, still-percent-encoded wire form (ADR-0047), so it sees {@code %252F} and
     * detects the double encoding. A decoded {@code <} no longer separates the two routes — once the
     * raw value is handed over it is judged by meaning, not by spelling. Sent with URL encoding
     * disabled so the gateway sees exactly these bytes. The same literal re-grounds the api-sheriff
     * unit leg ({@code GatewayEdgePipelineTest}).
     */
    private static final String REJECTED_PARAMETER_VALUE_WIRE = "%252F";

    /**
     * What go-httpbin reports as the parameter's value when the gateway forwards
     * {@link #REJECTED_PARAMETER_VALUE_WIRE} verbatim: the upstream decodes the raw pair exactly once.
     * A gateway that decoded or re-encoded on the way would make the upstream report {@code /} or
     * {@code %252F} instead.
     */
    private static final String REJECTED_PARAMETER_VALUE_DECODED_ONCE = "%2F";

    /** The strict preset's query-parameter count cap; the pre-route floor enforces it for every route. */
    private static final int STRICT_PARAMETER_COUNT_CAP = 20;

    /** The {@code minimal} route's declared {@code max_body_bytes}. */
    private static final int MINIMAL_ROUTE_BODY_CAP = 1024;

    private static final String MINIMAL_ROUTE_PATH = "/proxy/minimal-mode/echo";

    /** The config-fixed ids of the two routes, the {@code route} labels of their error series. */
    private static final String PROXY_ROUTE_ID = "httpbin-proxy";
    private static final String MINIMAL_ROUTE_ID = "httpbin-minimal-mode";

    @Nested
    @DisplayName("the gateway-wide security_defaults profile governs a route that omits one")
    class GlobalProfileFallback {

        @Test
        @DisplayName("a benign request on the inheriting route is forwarded and echoed")
        void benignRequestPassesOnInheritingRoute() {
            var response = given()
                    .when()
                    .get("/proxy/get?probe=profile-fallback")
                    .then()
                    .statusCode(200)
                    .extract();

            assertEquals("GET", response.path("method"));
            assertEquals("profile-fallback", response.path("args.probe[0]"));
        }

        @Test
        @DisplayName("a parameter value the resolved strict preset refuses is refused, metered SECURITY_FILTER_VIOLATION")
        void rejectedParameterValueIsRejectedOnInheritingRoute() {
            // The /proxy route declares no profile, so it resolves security_defaults.profile: strict
            // and the relocated url-parameter validation runs under the strict preset — after route
            // selection, so its refusal is answered as the unrouted 404.
            var response = UniformNotFoundAssertions.assertTrueEventMetered(PROXY_ROUTE_ID, "SECURITY_FILTER_VIOLATION",
                    () -> given()
                            .urlEncodingEnabled(false)
                            .when()
                            .get("/proxy/get?return_to=" + REJECTED_PARAMETER_VALUE_WIRE)
                            .then()
                            .extract());

            UniformNotFoundAssertions.assertUnroutedProblem(response, "a refused parameter value on the strict route");
        }
    }

    /**
     * A path (matrix) parameter is decided before route selection, under the gateway-wide profile
     * alone (ADR-0024). The mounted configuration declares {@code security_defaults.profile: strict},
     * so every spelling of the {@code ;} is refused with the pre-route {@code 400}, whatever route the
     * path would have selected — the {@code minimal} route included, whose profile is not yet known
     * when the path is judged. The spellings are literals on purpose, sent with URL encoding disabled
     * so the native image sees exactly these bytes.
     */
    @Nested
    @DisplayName("a path parameter is refused under the gateway-wide strict profile, whatever the route")
    class PathParameterUnderStrict {

        @ParameterizedTest(name = "GET {0} is refused 400")
        @ValueSource(strings = {
                "/proxy%3Bx/get",
                "/proxy%3bx/get",
                "/proxy;x/get",
                "/proxy/get%3Bv=1",
                "/proxy/minimal-mode%3Bx/echo",
                "/proxy/minimal-mode/echo;v=1"})
        @DisplayName("the percent-encoded and the literal ';' in a path are refused before route selection")
        void pathParameterIsRefusedBeforeRouteSelection(String path) {
            given()
                    .urlEncodingEnabled(false)
                    .when()
                    .get(path)
                    .then()
                    .statusCode(400);
        }

        @Test
        @DisplayName("the same route answers the path without the ';' (matched control)")
        void plainPathIsForwarded() {
            given()
                    .when()
                    .get("/proxy/get")
                    .then()
                    .statusCode(200);
        }
    }

    @Nested
    @DisplayName("profile: minimal disables the relocated url-parameter validation")
    class MinimalModeDisables {

        @Test
        @DisplayName("the minimal route accepts and forwards a parameter value the strict route rejects")
        void minimalRouteAcceptsRejectedParameterValue() {
            // The control for this assertion is rejectedParameterValueIsRejectedOnInheritingRoute
            // above: the SAME parameter value on the strict route is refused. The echo proves the
            // request was forwarded, not merely un-rejected.
            String rawQuery = "return_to=" + REJECTED_PARAMETER_VALUE_WIRE;
            var response = given()
                    .urlEncodingEnabled(false)
                    .when()
                    .get(MINIMAL_ROUTE_PATH + "?" + rawQuery)
                    .then()
                    .statusCode(200)
                    .extract();

            assertEquals("GET", response.path("method"));
            assertTrue(response.path("url").toString().contains("/anything/minimal-mode"),
                    "the minimal route must reach its own upstream path");
            assertTrue(response.path("url").toString().endsWith("?" + rawQuery),
                    "the value strict rejects must be forwarded as its raw pair, never re-encoded, under"
                            + " 'minimal'; echoed url: " + response.path("url"));
            assertEquals(REJECTED_PARAMETER_VALUE_DECODED_ONCE, response.path("args.return_to[0]"),
                    "the upstream decodes the raw pair exactly once, so the gateway forwarded it verbatim");
        }
    }

    @Nested
    @DisplayName("profile: minimal is a PARTIAL disable — the floor, the body cap and the allowlist still reject")
    class MinimalModeStillRejects {

        @Test
        @DisplayName("the pre-route path filter still rejects an encoded path separator")
        void preRoutePathFilterStillRejectsEncodedSeparator() {
            // %2F inside the PATH is rejected by the non-skippable pre-route floor, which runs before
            // route selection and therefore before the route's profile is even known.
            given()
                    .urlEncodingEnabled(false)
                    .when()
                    .get("/proxy/minimal-mode%2Fecho")
                    .then()
                    .statusCode(400);
        }

        @Test
        @DisplayName("the pre-route collection cap still rejects an over-cap query-parameter count")
        void preRouteCollectionCapStillRejectsParameterCount() {
            // One parameter above the strict cap. The parameter COUNT cap is part of the floor even
            // though the values it bounds are validated post-route under the profile gate.
            String overCapQuery = IntStream.rangeClosed(0, STRICT_PARAMETER_COUNT_CAP)
                    .mapToObj(index -> "p" + index + "=v")
                    .reduce((left, right) -> left + "&" + right)
                    .orElseThrow();

            given()
                    .urlEncodingEnabled(false)
                    .when()
                    .get(MINIMAL_ROUTE_PATH + "?" + overCapQuery)
                    .then()
                    .statusCode(400);
        }

        @Test
        @DisplayName("the route body cap still refuses a declared body above max_body_bytes, metered CONTENT_TOO_LARGE")
        void bodyCapStillRejectsOverCapBody() {
            // A resource guard is not an injection defence, so it does not ride the mode switch. The
            // declared Content-Length is fast-rejected before the body is read. The route cap sits far
            // below the framework floor the IT stack raises, so the GATEWAY renders the refusal — the
            // unrouted 404 to the untrusted caller, metered CONTENT_TOO_LARGE, not the 400 the floor
            // rejections carry.
            String overCapBody = "x".repeat(MINIMAL_ROUTE_BODY_CAP + 1);

            var response = UniformNotFoundAssertions.assertTrueEventMetered(MINIMAL_ROUTE_ID, "CONTENT_TOO_LARGE",
                    () -> given()
                            .contentType("text/plain")
                            .body(overCapBody)
                            .when()
                            .post(MINIMAL_ROUTE_PATH)
                            .then()
                            .extract());

            UniformNotFoundAssertions.assertUnroutedProblem(response, "an over-cap body on the minimal route");
        }

        @Test
        @DisplayName("a body within the cap is still forwarded on the minimal route")
        void bodyWithinCapIsForwarded() {
            // The control for the cap assertion: the cap rejects because of the SIZE, not because
            // POST or a body is refused outright on a minimal route.
            var response = given()
                    .contentType("text/plain")
                    .body("minimal-mode-small-body")
                    .when()
                    .post(MINIMAL_ROUTE_PATH)
                    .then()
                    .statusCode(200)
                    .extract();

            assertEquals("POST", response.path("method"));
            assertEquals("minimal-mode-small-body", response.path("data"));
        }

        @Test
        @DisplayName("the route allowed_paths allowlist still refuses a path outside it, metered PATH_NOT_ALLOWED")
        void allowedPathsStillRejectsPathOutsideAllowlist() {
            // The allowlist pattern admits exactly one wildcard segment, so a deeper path is a
            // segment-count mismatch and is refused — under 'minimal' exactly as under 'strict'.
            var response = UniformNotFoundAssertions.assertTrueEventMetered(MINIMAL_ROUTE_ID, "PATH_NOT_ALLOWED",
                    () -> given()
                            .when()
                            .get("/proxy/minimal-mode/deep/path")
                            .then()
                            .extract());

            UniformNotFoundAssertions.assertUnroutedProblem(response, "a path outside the minimal route's allowlist");
        }
    }
}
