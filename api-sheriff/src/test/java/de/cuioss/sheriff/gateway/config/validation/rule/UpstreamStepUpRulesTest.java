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
package de.cuioss.sheriff.gateway.config.validation.rule;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;


import de.cuioss.sheriff.gateway.config.load.ConfigError;
import de.cuioss.sheriff.gateway.config.model.AccessLevel;
import de.cuioss.sheriff.gateway.config.model.AnchorConfig;
import de.cuioss.sheriff.gateway.config.model.AnchorType;
import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.EndpointConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.IssuerConfig;
import de.cuioss.sheriff.gateway.config.model.MatchConfig;
import de.cuioss.sheriff.gateway.config.model.OidcConfig;
import de.cuioss.sheriff.gateway.config.model.RedirectConfig;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.ResolvedTopology;
import de.cuioss.sheriff.gateway.config.model.RouteConfig;
import de.cuioss.sheriff.gateway.config.model.TokenValidationConfig;
import de.cuioss.sheriff.gateway.config.validation.ConfigValidator;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Tests for the {@code auth.upstream_step_up} boot refusal the {@link ConfigValidator} runs through
 * {@link UpstreamStepUpRules}: a route whose effective {@code auth} block declares
 * {@code upstream_step_up: true} is refused on a posture that bears no session and when
 * {@code oidc.step_up.path} is not configured, on the pointer of the scope that declares the block.
 * <p>
 * Every case drives the full default validator, so a rule dropped from its registration fails here as
 * surely as a rule whose body is removed. The two refusal fragments are literals on purpose: each is the
 * fixed detail text an operator greps for, so the exact wording is the contract under test.
 */
@EnableGeneratorController
@DisplayName("ConfigValidator — auth.upstream_step_up")
class UpstreamStepUpRulesTest {

    private static final String NO_SESSION =
            "declares auth.upstream_step_up: true on a posture that bears no session";
    private static final String NO_STEP_UP_PATH =
            "declares auth.upstream_step_up: true but oidc.step_up.path is not configured";
    private static final String UPSTREAM_STEP_UP_KEY = "auth.upstream_step_up";
    private static final String GATEWAY_FILE = "gateway.yaml";
    private static final String ROUTES_POINTER = "/endpoint/routes";
    private static final String ENDPOINT_AUTH_POINTER = "/endpoint/auth";

    private final ConfigValidator validator = new ConfigValidator();

    private static String id() {
        return Generators.letterStrings(4, 10).next().toLowerCase(Locale.ROOT);
    }

    private static AuthConfig auth(Require require, @Nullable Boolean sessionFallback,
            @Nullable Boolean upstreamStepUp) {
        return AuthConfig.builder().require(require).sessionFallback(sessionFallback).upstreamStepUp(upstreamStepUp)
                .build();
    }

    private static OidcConfig oidc(boolean withStepUpPath) {
        OidcConfig.OidcConfigBuilder builder = OidcConfig.builder().redirectUri("https://gw.example.com/auth/callback");
        if (withStepUpPath) {
            builder.stepUp(new OidcConfig.StepUp("/auth/step-up"));
        }
        return builder.build();
    }

    private static GatewayConfig gateway(boolean withStepUpPath, AnchorConfig... anchors) {
        GatewayConfig.GatewayConfigBuilder builder = GatewayConfig.builder().version(1)
                .oidc(oidc(withStepUpPath))
                .tokenValidation(new TokenValidationConfig(List.of(
                        IssuerConfig.builder().name("main").issuer("https://idp.example").build())));
        if (anchors.length > 0) {
            builder.anchors(Arrays.stream(anchors).collect(Collectors.toMap(AnchorConfig::name, anchor -> anchor)));
        }
        return builder.build();
    }

    private static AnchorConfig anchor(String name, AuthConfig auth) {
        return AnchorConfig.builder()
                .name(name)
                .pathPrefix("/" + name)
                .type(AnchorType.PROXY)
                .access(AccessLevel.AUTHENTICATED)
                .auth(auth)
                .build();
    }

    private static RouteConfig route(String routeId, String prefix, @Nullable AuthConfig auth) {
        return RouteConfig.builder()
                .id(routeId)
                .match(MatchConfig.builder().pathPrefix(prefix).build())
                .redirect(RedirectConfig.builder().location("/elsewhere").status(302).build())
                .auth(auth)
                .build();
    }

    private static EndpointConfig endpoint(String endpointId, @Nullable String anchorName, @Nullable AuthConfig auth,
            RouteConfig... routes) {
        return EndpointConfig.builder()
                .id(endpointId)
                .enabled(true)
                .anchor(anchorName)
                .auth(auth)
                .routes(List.of(routes))
                .build();
    }

    private List<ConfigError> validate(GatewayConfig gateway, EndpointConfig... endpoints) {
        return validator.validate(gateway, List.of(endpoints), new ResolvedTopology(Map.of()));
    }

    private static List<ConfigError> upstreamStepUpErrors(List<ConfigError> errors) {
        return errors.stream().filter(error -> error.message().contains(UPSTREAM_STEP_UP_KEY)).toList();
    }

    private static void assertSingleRefusal(List<ConfigError> errors, String file, String pointer, String owner,
            String detail) {
        List<ConfigError> refusals = upstreamStepUpErrors(errors);
        assertEquals(1, refusals.size(), () -> "expected exactly one upstream_step_up refusal, got: " + errors);
        ConfigError refusal = refusals.getFirst();
        assertAll(
                () -> assertEquals(file, refusal.file()),
                () -> assertEquals(pointer, refusal.pointer()),
                () -> assertTrue(refusal.message().startsWith(owner + " "), refusal::message),
                () -> assertTrue(refusal.message().contains(detail), refusal::message));
    }

    @Nested
    @DisplayName("refused postures")
    class RefusedPostures {

        @Test
        @DisplayName("refuses the key on require: none")
        void refusesOnRequireNone() {
            String endpointId = id();
            String routeId = id();
            EndpointConfig endpoint = endpoint(endpointId, null, null,
                    route(routeId, "/" + routeId, auth(Require.NONE, null, true)));

            List<ConfigError> errors = validate(gateway(true), endpoint);

            assertSingleRefusal(errors, "endpoints/" + endpointId + ".yaml", ROUTES_POINTER,
                    "route '" + routeId + "'", NO_SESSION);
        }

        @Test
        @DisplayName("refuses the key on require: bearer without session_fallback")
        void refusesOnBearerWithoutFallback() {
            String endpointId = id();
            String routeId = id();
            EndpointConfig endpoint = endpoint(endpointId, null, null,
                    route(routeId, "/" + routeId, auth(Require.BEARER, null, true)));

            List<ConfigError> errors = validate(gateway(true), endpoint);

            assertSingleRefusal(errors, "endpoints/" + endpointId + ".yaml", ROUTES_POINTER,
                    "route '" + routeId + "'", NO_SESSION);
        }

        @Test
        @DisplayName("refuses the key on require: bearer with an explicit session_fallback: false")
        void refusesOnBearerWithExplicitFallbackFalse() {
            String endpointId = id();
            String routeId = id();
            EndpointConfig endpoint = endpoint(endpointId, null, null,
                    route(routeId, "/" + routeId, auth(Require.BEARER, false, true)));

            List<ConfigError> errors = validate(gateway(true), endpoint);

            assertSingleRefusal(errors, "endpoints/" + endpointId + ".yaml", ROUTES_POINTER,
                    "route '" + routeId + "'", NO_SESSION);
        }

        @Test
        @DisplayName("refuses the key on a session route when oidc.step_up.path is not configured")
        void refusesWithoutStepUpPath() {
            String endpointId = id();
            String routeId = id();
            EndpointConfig endpoint = endpoint(endpointId, null, null,
                    route(routeId, "/" + routeId, auth(Require.SESSION, null, true)));

            List<ConfigError> errors = validate(gateway(false), endpoint);

            assertSingleRefusal(errors, "endpoints/" + endpointId + ".yaml", ROUTES_POINTER,
                    "route '" + routeId + "'", NO_STEP_UP_PATH);
        }

        @Test
        @DisplayName("reports both refusals independently")
        void reportsBothRefusalsIndependently() {
            String routeId = id();
            EndpointConfig endpoint = endpoint(id(), null, null,
                    route(routeId, "/" + routeId, auth(Require.NONE, null, true)));

            List<ConfigError> refusals = upstreamStepUpErrors(validate(gateway(false), endpoint));

            assertAll(
                    () -> assertEquals(2, refusals.size(), refusals::toString),
                    () -> assertTrue(refusals.stream().anyMatch(error -> error.message().contains(NO_SESSION)),
                            refusals::toString),
                    () -> assertTrue(refusals.stream().anyMatch(error -> error.message().contains(NO_STEP_UP_PATH)),
                            refusals::toString));
        }
    }

    @Nested
    @DisplayName("accepted postures")
    class AcceptedPostures {

        @Test
        @DisplayName("accepts the key on require: session with oidc.step_up.path configured")
        void acceptsOnSession() {
            String routeId = id();
            EndpointConfig endpoint = endpoint(id(), null, null,
                    route(routeId, "/" + routeId, auth(Require.SESSION, null, true)));

            assertEquals(List.of(), validate(gateway(true), endpoint));
        }

        @Test
        @DisplayName("accepts the key on require: bearer with session_fallback: true")
        void acceptsOnBearerWithSessionFallback() {
            String routeId = id();
            EndpointConfig endpoint = endpoint(id(), null, null,
                    route(routeId, "/" + routeId, auth(Require.BEARER, true, true)));

            assertEquals(List.of(), validate(gateway(true), endpoint));
        }

        @Test
        @DisplayName("an explicit false or an omitted key is never refused, whatever the posture")
        void falseOrOmittedNeverRefused() {
            String routeId = id();
            String otherRouteId = id();
            EndpointConfig endpoint = endpoint(id(), null, null,
                    route(routeId, "/" + routeId, auth(Require.NONE, null, false)),
                    route(otherRouteId, "/" + otherRouteId, auth(Require.BEARER, null, null)));

            assertEquals(List.of(), upstreamStepUpErrors(validate(gateway(false), endpoint)));
        }
    }

    @Nested
    @DisplayName("resolution through the auth policy block")
    class Resolution {

        @Test
        @DisplayName("an endpoint-level declaration is refused once on the endpoint pointer, however many routes inherit it")
        void endpointDeclarationRefusedOnce() {
            String endpointId = id();
            String routeId = id();
            String otherRouteId = id();
            EndpointConfig endpoint = endpoint(endpointId, null, auth(Require.BEARER, null, true),
                    route(routeId, "/" + routeId, null),
                    route(otherRouteId, "/" + otherRouteId, null));

            List<ConfigError> errors = validate(gateway(true), endpoint);

            assertSingleRefusal(errors, "endpoints/" + endpointId + ".yaml", ENDPOINT_AUTH_POINTER,
                    "endpoint '" + endpointId + "'", NO_SESSION);
        }

        @Test
        @DisplayName("an anchor-level declaration a route inherits is refused on the anchor pointer")
        void anchorDeclarationRefusedOnAnchorPointer() {
            String anchorName = id();
            String routeId = id();
            AnchorConfig anchor = anchor(anchorName, auth(Require.SESSION, null, true));
            EndpointConfig endpoint = endpoint(id(), anchorName, null,
                    route(routeId, "/" + anchorName + "/" + routeId, null));

            List<ConfigError> errors = validate(gateway(false, anchor), endpoint);

            assertSingleRefusal(errors, GATEWAY_FILE, "/anchors/" + anchorName + "/auth",
                    "anchor '" + anchorName + "'", NO_STEP_UP_PATH);
        }

        @Test
        @DisplayName("an anchor-level declaration inherited by a session route is accepted")
        void anchorDeclarationAccepted() {
            String anchorName = id();
            String routeId = id();
            AnchorConfig anchor = anchor(anchorName, auth(Require.SESSION, null, true));
            EndpointConfig endpoint = endpoint(id(), anchorName, null,
                    route(routeId, "/" + anchorName + "/" + routeId, null));

            assertEquals(List.of(), upstreamStepUpErrors(validate(gateway(true, anchor), endpoint)));
        }

        @Test
        @DisplayName("a route-level block that omits the key replaces an endpoint-level true and turns the leg off")
        void routeBlockReplacesEndpointDeclaration() {
            String routeId = id();
            EndpointConfig endpoint = endpoint(id(), null, auth(Require.SESSION, null, true),
                    route(routeId, "/" + routeId, auth(Require.NONE, null, null)));

            assertEquals(List.of(), upstreamStepUpErrors(validate(gateway(false), endpoint)));
        }

        @Test
        @DisplayName("an endpoint-level block that omits the key replaces an anchor-level true and turns the leg off")
        void endpointBlockReplacesAnchorDeclaration() {
            String anchorName = id();
            String routeId = id();
            AnchorConfig anchor = anchor(anchorName, auth(Require.SESSION, null, true));
            EndpointConfig endpoint = endpoint(id(), anchorName, auth(Require.SESSION, null, null),
                    route(routeId, "/" + anchorName + "/" + routeId, null));

            assertEquals(List.of(), upstreamStepUpErrors(validate(gateway(false, anchor), endpoint)));
        }

        @Test
        @DisplayName("a route-level true under an endpoint-level block without the key is refused on the route pointer")
        void routeDeclarationUnderEndpointBlock() {
            String endpointId = id();
            String routeId = id();
            EndpointConfig endpoint = endpoint(endpointId, null, auth(Require.SESSION, null, null),
                    route(routeId, "/" + routeId, auth(Require.SESSION, null, true)));

            List<ConfigError> errors = validate(gateway(false), endpoint);

            assertSingleRefusal(errors, "endpoints/" + endpointId + ".yaml", ROUTES_POINTER,
                    "route '" + routeId + "'", NO_STEP_UP_PATH);
        }
    }
}
