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

import static de.cuioss.sheriff.gateway.testsupport.ValidationAsserts.assertRefused;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;


import de.cuioss.sheriff.gateway.bff.reserved.ReservedPathRegistry;
import de.cuioss.sheriff.gateway.bff.reserved.ReservedPathRegistry.ReservedEndpoint;
import de.cuioss.sheriff.gateway.config.load.ConfigError;
import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.CatalogConfig;
import de.cuioss.sheriff.gateway.config.model.EndpointConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.MatchConfig;
import de.cuioss.sheriff.gateway.config.model.OidcConfig;
import de.cuioss.sheriff.gateway.config.model.PortalConfig;
import de.cuioss.sheriff.gateway.config.model.RedirectConfig;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.ResolvedTopology;
import de.cuioss.sheriff.gateway.config.model.RouteConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityDefaultsConfig;
import de.cuioss.sheriff.gateway.config.validation.ConfigValidator;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for the application-portal rules the {@link ConfigValidator} runs through {@link PortalRules}:
 * a canonical {@code portal.path}, no collision with a reserved OIDC path or an enabled exact route, and
 * an origin-relative {@code catalog.entry}.
 * <p>
 * Every rule case drives the full default validator, so a rule dropped from its registration fails here as
 * surely as a rule whose body is removed; the one other case, {@code everyReservedPathCoversOnePathPerReservedKind},
 * reads the registry instead, because it pins the parameter list the rule cases run over. Errors are filtered to the two portal pointers, because the
 * fixtures are deliberately minimal and other rules may report unrelated gaps in them. The refused
 * spellings are literals on purpose: each is a specific shape the rule exists to refuse, so the exact
 * string is the contract under test.
 */
@EnableGeneratorController
@DisplayName("ConfigValidator — application portal")
class PortalRulesTest {

    private static final String OIDC_HOST = "gw.example.com";

    private final ConfigValidator validator = new ConfigValidator();

    private static String endpointId() {
        return Generators.letterStrings(4, 10).next().toLowerCase(Locale.ROOT);
    }

    private static PortalConfig portal(String path) {
        return PortalConfig.builder().path(path).title(Generators.nonBlankStrings().next()).build();
    }

    private static GatewayConfig gateway(@Nullable PortalConfig portal, @Nullable OidcConfig oidc) {
        return GatewayConfig.builder().version(1).portal(portal).oidc(oidc).build();
    }

    /** A gateway declaring the portal under the given gateway-wide {@code security_defaults.profile}. */
    private static GatewayConfig gatewayUnder(String profile, @Nullable PortalConfig portal) {
        return GatewayConfig.builder().version(1).portal(portal)
                .securityDefaults(SecurityDefaultsConfig.builder().profile(profile).build()).build();
    }

    private static RouteConfig exactRedirectRoute(String path) {
        return RouteConfig.builder()
                .id(endpointId())
                .match(MatchConfig.builder().path(path).build())
                .redirect(RedirectConfig.builder().location("/elsewhere").status(302).build())
                .build();
    }

    private static RouteConfig prefixRedirectRoute(String prefix) {
        return RouteConfig.builder()
                .id(endpointId())
                .match(MatchConfig.builder().pathPrefix(prefix).build())
                .redirect(RedirectConfig.builder().location("/elsewhere").status(302).build())
                .build();
    }

    private static EndpointConfig endpoint(boolean enabled, @Nullable CatalogConfig catalog, RouteConfig route) {
        return EndpointConfig.builder()
                .id(endpointId())
                .enabled(enabled)
                .auth(AuthConfig.builder().require(Require.NONE).build())
                .routes(List.of(route))
                .catalog(catalog)
                .build();
    }

    private static CatalogConfig catalog(String entry) {
        return CatalogConfig.builder().title(Generators.nonBlankStrings().next()).entry(entry).build();
    }

    private List<ConfigError> portalErrors(GatewayConfig gateway, List<EndpointConfig> endpoints) {
        return validator.validate(gateway, endpoints, new ResolvedTopology(Map.of())).stream()
                .filter(error -> PortalRules.PORTAL_PATH_POINTER.equals(error.pointer())
                        || PortalRules.CATALOG_ENTRY_POINTER.equals(error.pointer()))
                .toList();
    }

    @Nested
    @DisplayName("portal.path must be canonical")
    class CanonicalPath {

        @ParameterizedTest(name = "accepts {0}")
        @ValueSource(strings = {"/", "/portal", "/apps/overview", "/start-page"})
        void acceptsCanonicalPath(String path) {
            assertEquals(List.of(), portalErrors(gateway(portal(path), null), List.of()));
        }

        @ParameterizedTest(name = "refuses {0}")
        @ValueSource(strings = {"portal", "//portal", "/apps//overview", "/apps/./overview", "/apps/../overview",
                "/portal?x=1", "/portal#top", "/apps%2foverview", "/apps%5Coverview", "/%2e/portal"})
        void refusesNonCanonicalPath(String path) {
            List<ConfigError> errors = portalErrors(gateway(portal(path), null), List.of());

            assertRefused(errors, PortalRules.PORTAL_PATH_POINTER, "canonical gateway path");
            assertTrue(errors.stream().allMatch(error -> "gateway.yaml".equals(error.file())), errors::toString);
        }

        @Test
        void noPortalBlockReportsNothing() {
            assertEquals(List.of(), portalErrors(gateway(null, null), List.of()));
        }

        /**
         * {@code portal.path} is a path the gateway itself serves, matched by exact equality, so a
         * matrix parameter is refused under every profile: a {@code strict} gateway never receives
         * such a request, and in front of a {@code lenient} one a hop that strips path parameters
         * would ask for another path. The spellings are literals on purpose.
         */
        @ParameterizedTest(name = "profile {0} refuses {1}")
        @CsvSource({
                "strict,/portal;v=1",
                "strict,/portal%3Bv=1",
                "strict,/portal%3bv=1",
                "lenient,/portal;v=1",
                "lenient,/portal%3Bv=1",
                "lenient,/portal%3bv=1"})
        @DisplayName("Should refuse a matrix parameter under every profile, naming it")
        void refusesAMatrixParameterUnderEveryProfile(String profile, String path) {
            List<ConfigError> errors = portalErrors(gatewayUnder(profile, portal(path)), List.of());

            assertRefused(errors, PortalRules.PORTAL_PATH_POINTER, "matrix parameter (';'");
            assertTrue(errors.stream().noneMatch(error -> error.message().contains("MATRIX_PARAMETER_DETECTED")),
                    () -> "the refusal names the construct, not the library's failure type: " + errors);
        }

        @ParameterizedTest(name = "profile {0} refuses {1}")
        @CsvSource({
                "strict,/p%6frtal",
                "strict,/portal%20page",
                "lenient,/p%6frtal",
                "lenient,/portal%20page"})
        @DisplayName("Should refuse a percent-encoded character, as the reserved paths do")
        void refusesAPercentEncodedCharacter(String profile, String path) {
            List<ConfigError> errors = portalErrors(gatewayUnder(profile, portal(path)), List.of());

            assertRefused(errors, PortalRules.PORTAL_PATH_POINTER, "percent-encoded character");
        }

        @ParameterizedTest(name = "profile {0}")
        @ValueSource(strings = {"strict", "lenient"})
        @DisplayName("Should accept a canonical path under either profile (matched control)")
        void acceptsACanonicalPathUnderEitherProfile(String profile) {
            assertEquals(List.of(), portalErrors(gatewayUnder(profile, portal("/portal")), List.of()));
        }
    }

    @Nested
    @DisplayName("portal.path must not equal a reserved OIDC path")
    class ReservedOidcPath {

        private static final String CALLBACK = "/auth/callback";
        private static final String LOGOUT = "/auth/logout";
        private static final String LOGOUT_RETURN = "/auth/logout/return";
        private static final String BACKCHANNEL = "/auth/backchannel";
        private static final String USER_INFO = "/session/userinfo";
        private static final String LOGIN = "/session/login";
        private static final String STEP_UP = "/session/step-up";
        /** The path the client JWKS endpoint is reserved at when {@code jwks_path} is omitted. */
        private static final String DEFAULT_CLIENT_JWKS = "/bff/jwks";
        private static final String DECLARED_CLIENT_JWKS = "/keys/client";

        private OidcConfig oidc() {
            return OidcConfig.builder()
                    .redirectUri("https://" + OIDC_HOST + CALLBACK)
                    .logout(OidcConfig.Logout.builder()
                            .path(LOGOUT)
                            .postLogoutRedirectUri("https://" + OIDC_HOST + LOGOUT_RETURN)
                            .backchannelPath(BACKCHANNEL)
                            .build())
                    .userInfo(OidcConfig.UserInfo.builder().path(USER_INFO).build())
                    .login(new OidcConfig.Login(LOGIN, null))
                    .stepUp(OidcConfig.StepUp.builder().path(STEP_UP).build())
                    .build();
        }

        /**
         * The paths {@link #oidc()} reserves, one per reserved kind: the seven it declares, and the
         * client JWKS path, which it reserves at the default without declaring it.
         */
        private static final List<String> EVERY_RESERVED_PATH =
                List.of(CALLBACK, LOGOUT, LOGOUT_RETURN, BACKCHANNEL, USER_INFO, LOGIN, STEP_UP, DEFAULT_CLIENT_JWKS);

        static Stream<String> everyReservedPath() {
            return EVERY_RESERVED_PATH.stream();
        }

        @ParameterizedTest(name = "refuses the reserved path {0}")
        @MethodSource("everyReservedPath")
        void refusesEveryReservedPathKind(String reserved) {
            assertRefused(portalErrors(gateway(portal(reserved), oidc()), List.of()),
                    PortalRules.PORTAL_PATH_POINTER, "reserved OIDC path");
        }

        /**
         * What makes "every" in the test above true, and keeps it true: the parameter list is exactly
         * the set the registry derives from the fixture, and that set holds one path per reserved
         * kind. A reserved kind added to the registry fails here until the fixture and the list carry
         * its path.
         */
        @Test
        void everyReservedPathCoversOnePathPerReservedKind() {
            assertEquals(ReservedPathRegistry.reservedPaths(oidc()), Set.copyOf(EVERY_RESERVED_PATH),
                    "the parameter list is exactly what the fixture reserves");
            assertEquals(ReservedEndpoint.values().length, EVERY_RESERVED_PATH.size(),
                    "one path per reserved kind");
        }

        @ParameterizedTest(name = "accepts the non-reserved path {0}")
        @ValueSource(strings = {"/", "/auth", "/auth/callback/extra", "/session"})
        void acceptsPathNextToReservedPaths(String path) {
            assertEquals(List.of(), portalErrors(gateway(portal(path), oidc()), List.of()));
        }

        @Test
        void acceptsAnyPathWithoutOidcBlock() {
            assertEquals(List.of(), portalErrors(gateway(portal(CALLBACK), null), List.of()));
        }

        /**
         * A declared {@code jwks_path} moves the reservation: the portal is refused on the declared
         * path and admitted on the default one, which that document no longer reserves.
         */
        @Test
        void refusesTheDeclaredClientJwksPathAndReleasesTheDefault() {
            OidcConfig declaring = OidcConfig.builder()
                    .redirectUri("https://" + OIDC_HOST + CALLBACK)
                    .clientAuthentication(OidcConfig.ClientAuthenticationSettings.builder()
                            .jwksPath(DECLARED_CLIENT_JWKS).build())
                    .build();

            assertRefused(portalErrors(gateway(portal(DECLARED_CLIENT_JWKS), declaring), List.of()),
                    PortalRules.PORTAL_PATH_POINTER, "reserved OIDC path");
            assertEquals(List.of(), portalErrors(gateway(portal(DEFAULT_CLIENT_JWKS), declaring), List.of()),
                    "the default path is not reserved once jwks_path names another");
        }

        @Test
        void refusesTheClientJwksPathWithAClientSecretConfigured() {
            OidcConfig secretMode = OidcConfig.builder()
                    .redirectUri("https://" + OIDC_HOST + CALLBACK)
                    .clientSecret(Generators.letterStrings(16, 32).next())
                    .build();

            assertRefused(portalErrors(gateway(portal(DEFAULT_CLIENT_JWKS), secretMode), List.of()),
                    PortalRules.PORTAL_PATH_POINTER, "reserved OIDC path");
        }
    }

    @Nested
    @DisplayName("portal.path must not equal an enabled exact route")
    class ExactRouteCollision {

        @Test
        void refusesEqualExactRoute() {
            String path = "/" + endpointId();
            EndpointConfig endpoint = endpoint(true, null, exactRedirectRoute(path));

            List<ConfigError> errors = portalErrors(gateway(portal(path), null), List.of(endpoint));

            assertRefused(errors, PortalRules.PORTAL_PATH_POINTER, "unreachable");
            assertRefused(errors, PortalRules.PORTAL_PATH_POINTER, endpoint.id());
        }

        @Test
        @DisplayName("Should escape CR and LF of the colliding route id echoed into the refusal")
        void escapesLineBreaksInEchoedRouteId() {
            String path = "/" + endpointId();
            String label = endpointId();
            RouteConfig route = RouteConfig.builder()
                    .id(label + "\r\nforged")
                    .match(MatchConfig.builder().path(path).build())
                    .redirect(RedirectConfig.builder().location("/elsewhere").status(302).build())
                    .build();
            EndpointConfig endpoint = endpoint(true, null, route);

            List<ConfigError> errors = portalErrors(gateway(portal(path), null), List.of(endpoint));

            List<String> refusals = errors.stream().map(ConfigError::message)
                    .filter(message -> message.contains("unreachable")).toList();
            assertEquals(1, refusals.size(), () -> "Exactly one exact-route refusal expected, got: " + errors);
            String message = refusals.getFirst();
            assertAll("The route id is echoed escaped, never as a raw line break",
                    () -> assertTrue(message.contains("'" + label + "\\u000D\\u000Aforged'"),
                            () -> "escaped route id missing: " + message),
                    () -> assertFalse(message.contains("\r"), () -> "raw CR echoed: " + message),
                    () -> assertFalse(message.contains("\n"), () -> "raw LF echoed: " + message));
        }

        @Test
        void acceptsPrefixRouteCoveringThePortalPath() {
            EndpointConfig root = endpoint(true, null, prefixRedirectRoute("/"));

            assertEquals(List.of(), portalErrors(gateway(portal("/"), null), List.of(root)),
                    "claiming the context root next to a prefix route is the purpose of the portal seam");
        }

        @Test
        void acceptsExactRouteOnAnotherPath() {
            EndpointConfig endpoint = endpoint(true, null, exactRedirectRoute("/portal/"));

            assertEquals(List.of(), portalErrors(gateway(portal("/portal"), null), List.of(endpoint)),
                    "exact matching is un-normalized, so /portal and /portal/ are distinct addresses");
        }

        @Test
        void doesNotEvaluateDisabledEndpoint() {
            EndpointConfig disabled = endpoint(false, null, exactRedirectRoute("/portal"));

            assertEquals(List.of(), portalErrors(gateway(portal("/portal"), null), List.of(disabled)));
        }
    }

    @Nested
    @DisplayName("catalog.entry must stay on the gateway's own origin")
    class CatalogEntry {

        @ParameterizedTest(name = "refuses {0}")
        @ValueSource(strings = {"https://evil.example/", "//evil.example", "/\\evil.example", "/%5Cevil.example",
                "/%5cevil.example", "/%2F%2Fevil.example", "evil.example", "/apps/../admin", "/apps/%2e%2e/admin",
                "/apps%2fx"})
        void refusesCrossOriginSpelling(String entry) {
            EndpointConfig endpoint = endpoint(true, catalog(entry), prefixRedirectRoute("/apps"));

            List<ConfigError> errors = portalErrors(gateway(null, null), List.of(endpoint));

            assertRefused(errors, PortalRules.CATALOG_ENTRY_POINTER, "outside the gateway's own origin");
            assertTrue(errors.stream().allMatch(error -> ("endpoints/" + endpoint.id() + ".yaml").equals(error.file())),
                    errors::toString);
        }

        @ParameterizedTest(name = "accepts {0}")
        @ValueSource(strings = {"/", "/apps/", "/apps/orders", "/apps/orders?tab=open", "/apps/orders#list"})
        void acceptsOriginRelativeEntry(String entry) {
            EndpointConfig endpoint = endpoint(true, catalog(entry), prefixRedirectRoute("/apps"));

            assertEquals(List.of(), portalErrors(gateway(null, null), List.of(endpoint)));
        }

        /**
         * An entry is a path a client will request, so a matrix parameter in it follows the
         * gateway-wide profile: a {@code strict} gateway would answer the link {@code 400}, a
         * {@code lenient} one serves it. The spellings are literals on purpose.
         */
        @ParameterizedTest(name = "refuses {0}")
        @ValueSource(strings = {"/apps/orders;v=1", "/apps/orders%3Bv=1", "/apps/orders%3bv=1",
                "/apps;jsessionid=0A/orders?tab=open"})
        @DisplayName("Should refuse a matrix parameter in the path on a strict gateway, naming it")
        void refusesAMatrixParameterOnAStrictGateway(String entry) {
            EndpointConfig endpoint = endpoint(true, catalog(entry), prefixRedirectRoute("/apps"));

            List<ConfigError> errors = portalErrors(gatewayUnder("strict", null), List.of(endpoint));

            assertRefused(errors, PortalRules.CATALOG_ENTRY_POINTER, "matrix parameter (';'");
        }

        @ParameterizedTest(name = "accepts {0}")
        @ValueSource(strings = {"/apps/orders;v=1", "/apps/orders%3Bv=1", "/apps/orders%3bv=1",
                "/apps;jsessionid=0A/orders?tab=open"})
        @DisplayName("Should accept a matrix parameter in the path on a lenient gateway")
        void acceptsAMatrixParameterOnALenientGateway(String entry) {
            EndpointConfig endpoint = endpoint(true, catalog(entry), prefixRedirectRoute("/apps"));

            // Admitted on purpose: a lenient gateway answers a request for this path (ADR-0024).
            assertEquals(List.of(), portalErrors(gatewayUnder("lenient", null), List.of(endpoint)));
        }

        @ParameterizedTest(name = "profile {0}")
        @ValueSource(strings = {"strict", "lenient"})
        @DisplayName("Should accept a ';' in the query under either profile: only the path is reviewed")
        void acceptsASemicolonInTheQuery(String profile) {
            EndpointConfig endpoint = endpoint(true, catalog("/apps/orders?a=1;b=2"), prefixRedirectRoute("/apps"));

            assertEquals(List.of(), portalErrors(gatewayUnder(profile, null), List.of(endpoint)));
        }

        @ParameterizedTest(name = "refuses {0}")
        @ValueSource(strings = {"//evil.example;x", "/apps;x/../admin", "/apps;x%2fy"})
        @DisplayName("Should keep every other refusal on a lenient gateway")
        void keepsEveryOtherRefusalOnALenientGateway(String entry) {
            EndpointConfig endpoint = endpoint(true, catalog(entry), prefixRedirectRoute("/apps"));

            List<ConfigError> errors = portalErrors(gatewayUnder("lenient", null), List.of(endpoint));

            assertRefused(errors, PortalRules.CATALOG_ENTRY_POINTER, "outside the gateway's own origin");
        }

        @Test
        void doesNotEvaluateDisabledEndpoint() {
            EndpointConfig disabled = endpoint(false, catalog("https://evil.example/"), prefixRedirectRoute("/apps"));

            assertEquals(List.of(), portalErrors(gateway(null, null), List.of(disabled)));
        }

        @Test
        void reportsEveryOffendingEndpoint() {
            EndpointConfig first = endpoint(true, catalog("//a.example"), prefixRedirectRoute("/a"));
            EndpointConfig second = endpoint(true, catalog("https://b.example/"), prefixRedirectRoute("/b"));

            assertEquals(2, portalErrors(gateway(null, null), List.of(first, second)).size(),
                    "the rule never fails fast");
        }
    }
}
