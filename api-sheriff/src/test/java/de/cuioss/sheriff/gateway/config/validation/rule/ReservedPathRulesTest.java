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

import static de.cuioss.sheriff.gateway.testsupport.ConfigFixtures.topologyWith;
import static de.cuioss.sheriff.gateway.testsupport.ConfigFixtures.validGateway;
import static de.cuioss.sheriff.gateway.testsupport.ValidationAsserts.assertHasError;
import static de.cuioss.sheriff.gateway.testsupport.ValidationAsserts.singleRefusalAt;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.stream.Stream;


import de.cuioss.sheriff.gateway.bff.reserved.ReservedPathRegistry;
import de.cuioss.sheriff.gateway.config.load.ConfigError;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.OidcConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityDefaultsConfig;
import de.cuioss.sheriff.gateway.config.validation.ConfigValidator;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for the reserved OIDC path rules the {@link ConfigValidator} runs through
 * {@link ReservedPathRules}: the {@code oidc.user_info} block and the shape of
 * {@code oidc.user_info.path}, {@code oidc.login.path} and {@code oidc.step_up.path}, the canonical
 * form those three paths are held to, and the client JWKS path rule that refuses a non-canonical
 * {@code oidc.client_authentication.jwks_path} or one another reserved OIDC endpoint already claims.
 * <p>
 * Every rule case drives the full default validator, so a rule dropped from its registration fails here as
 * surely as a rule whose body is removed. The one other case, {@code shouldCoverEveryOtherReservedKind},
 * reads the registry instead: it pins the enum the rule cases run over.
 */
@EnableGeneratorController
@DisplayName("ConfigValidator — reserved OIDC path rules")
class ReservedPathRulesTest {

    /**
     * The part of a reserved-path refusal that names the query and fragment restriction. The three
     * reserved-path keys share one rule, so the groups testing them share this expectation.
     */
    private static final String QUERY_OR_FRAGMENT_REFUSAL = "carrying no query ('?') and no fragment ('#')";

    /**
     * The part of a reserved-path refusal that names the backslash, control-character and whitespace
     * restriction, shared by the groups testing the three reserved-path keys.
     */
    private static final String BACKSLASH_CONTROL_OR_WHITESPACE_REFUSAL =
            "no backslash ('\\'), no control character and no whitespace";

    /** {@code /\host}: a browser parses the backslash as {@code /} and reads {@code //host}. */
    private static final String BACKSLASH_AUTHORITY_PATH = "/\\evil.example";

    /** A backslash inside an otherwise plain reserved path. */
    private static final String BACKSLASH_SEGMENT_PATH = "/auth\\reserved";

    /** {@code /<TAB>/host}: a browser removes the tab before parsing and reads {@code //host}. */
    private static final String TAB_AUTHORITY_PATH = "/\t/evil.example";

    /** A tab inside an otherwise plain reserved path. */
    private static final String TAB_SEGMENT_PATH = "/auth/re\tserved";

    /** {@code /<LF>/host}: a browser removes the line break before parsing and reads {@code //host}. */
    private static final String LINE_BREAK_AUTHORITY_PATH = "/\n/evil.example";

    /** A plain space inside an otherwise plain reserved path. */
    private static final String SPACE_PATH = "/auth/re served";

    /**
     * A trailing no-break space (U+00A0, written as the octal escape {@code \240}) — a Unicode space
     * separator Java does not class as whitespace.
     */
    private static final String NO_BREAK_SPACE_PATH = "/auth/reserved\240";

    /**
     * A relative reserved path — refused whatever else it holds — that carries a CR/LF and a forged
     * header line, to observe how the refusal echoes it.
     */
    private static final String FORGED_LINE_PATH = "reserved\r\nX-Forged: 1";

    /** How a refusal message renders the CR/LF of {@link #FORGED_LINE_PATH}. */
    private static final String ESCAPED_CARRIAGE_RETURN_LINE_FEED = "\\u000D\\u000A";

    private final ConfigValidator validator = new ConfigValidator();

    /**
     * Asserts that a reserved path holding a backslash, a control character or whitespace is refused
     * once at {@code pointer}, that the refusal names that restriction, and that the message echoes no
     * control character raw.
     */
    private static void assertBackslashControlOrWhitespaceRefusal(List<ConfigError> errors, String pointer) {
        String message = singleRefusalAt(errors, pointer).message();

        assertAll(pointer,
                () -> assertTrue(message.contains(BACKSLASH_CONTROL_OR_WHITESPACE_REFUSAL),
                        () -> "the refusal names the backslash, control-character and whitespace restriction: "
                                + message),
                () -> assertTrue(message.chars().noneMatch(Character::isISOControl),
                        () -> "the refusal echoes no control character raw: " + message));
    }

    /**
     * Asserts that the refusal of {@link #FORGED_LINE_PATH} at {@code pointer} renders its CR/LF as
     * escapes and so stays on one log line.
     */
    private static void assertForgedLineEchoedEscaped(List<ConfigError> errors, String pointer) {
        String message = singleRefusalAt(errors, pointer).message();

        assertAll(pointer,
                () -> assertTrue(message.contains(ESCAPED_CARRIAGE_RETURN_LINE_FEED),
                        () -> "the CR/LF is rendered as an escape: " + message),
                () -> assertTrue(message.indexOf('\r') < 0 && message.indexOf('\n') < 0,
                        () -> "the refusal carries no raw line break: " + message));
    }

    @Nested
    @DisplayName("The BFF OIDC/session fold rules (D1)")
    class BffOidcFoldRules {

        private static final String USER_INFO_PATH_POINTER = "/oidc/user_info/path";

        private static GatewayConfig gatewayWithOidc(OidcConfig oidc) {
            return validGateway().oidc(oidc).build();
        }

        private static List<ConfigError> errorsAt(List<ConfigError> errors, String pointer) {
            return errors.stream().filter(error -> pointer.equals(error.pointer())).toList();
        }

        @Test
        @DisplayName("Should accept a user_info block whose default_view claims all lie within the allowlist")
        void shouldAcceptUserInfoWithDefaultViewWithinAllowlist() {
            GatewayConfig gateway = gatewayWithOidc(OidcConfig.builder()
                    .userInfo(OidcConfig.UserInfo.builder()
                            .path("/session/userinfo")
                            .allowedClaims(List.of("sub", "name", "roles"))
                            .defaultView(List.of("sub", "name"))
                            .build())
                    .build());

            List<ConfigError> errors = validator.validate(gateway, List.of(), topologyWith());

            assertTrue(errors.isEmpty(), () -> "expected no violations, got: " + errors);
        }

        @Test
        @DisplayName("Should accept a user_info block with an empty allowlist as the secure closed default")
        void shouldAcceptUserInfoWithEmptyAllowlistSecureDefault() {
            GatewayConfig gateway = gatewayWithOidc(OidcConfig.builder()
                    .userInfo(OidcConfig.UserInfo.builder()
                            .path("/session/userinfo")
                            .build())
                    .build());

            List<ConfigError> errors = validator.validate(gateway, List.of(), topologyWith());

            assertTrue(errors.isEmpty(),
                    () -> "an empty allowlist is the secure closed default and must not be an error, got: " + errors);
        }

        @Test
        @DisplayName("Should reject a default_view claim that lies outside the operator allowlist")
        void shouldRejectDefaultViewClaimOutsideAllowlist() {
            GatewayConfig gateway = gatewayWithOidc(OidcConfig.builder()
                    .userInfo(OidcConfig.UserInfo.builder()
                            .path("/session/userinfo")
                            .allowedClaims(List.of("sub", "name"))
                            .defaultView(List.of("sub", "email"))
                            .build())
                    .build());

            List<ConfigError> errors = validator.validate(gateway, List.of(), topologyWith());

            assertHasError(errors, "/oidc/user_info/default_view", "not in allowed_claims");
        }

        @ParameterizedTest(name = "user_info path \"{0}\" is rejected as non-absolute")
        @ValueSource(strings = {"session/userinfo", "//evil.example.com", "https://evil.example.com"})
        @DisplayName("Should reject a malformed user_info path that is not an absolute gateway path")
        void shouldRejectNonAbsoluteUserInfoPath(String path) {
            GatewayConfig gateway = gatewayWithOidc(OidcConfig.builder()
                    .userInfo(OidcConfig.UserInfo.builder().path(path).build())
                    .build());

            List<ConfigError> errors = validator.validate(gateway, List.of(), topologyWith());

            assertHasError(errors, "/oidc/user_info/path", "must be an absolute gateway path");
        }

        @ParameterizedTest(name = "user_info path \"{0}\" is accepted")
        @ValueSource(strings = {"/session/userinfo", "/userinfo", "/"})
        @DisplayName("Should accept a plain absolute user_info path")
        void shouldAcceptPlainAbsoluteUserInfoPath(String path) {
            GatewayConfig gateway = gatewayWithOidc(OidcConfig.builder()
                    .userInfo(OidcConfig.UserInfo.builder().path(path).build())
                    .build());

            List<ConfigError> errors = validator.validate(gateway, List.of(), topologyWith());

            assertTrue(errorsAt(errors, USER_INFO_PATH_POINTER).isEmpty(),
                    () -> path + " carries no query and no fragment and must not be refused, got: " + errors);
        }

        @ParameterizedTest(name = "login path \"{0}\" is accepted")
        @ValueSource(strings = {"/session/login", "/login", "/"})
        @DisplayName("Should accept a plain absolute login path")
        void shouldAcceptPlainAbsoluteLoginPath(String path) {
            // A declared landing page keeps the default '/' of default_return_url out of the case: with
            // the login path at '/', that default would name the login path and be refused for it.
            GatewayConfig gateway = gatewayWithOidc(OidcConfig.builder()
                    .login(OidcConfig.Login.builder().path(path).defaultReturnUrl("/app").build())
                    .build());

            List<ConfigError> errors = validator.validate(gateway, List.of(), topologyWith());

            assertTrue(errors.isEmpty(),
                    () -> path + " carries no query and no fragment and must not be refused, got: " + errors);
        }

        @ParameterizedTest(name = "off-path login value \"{0}\" is rejected")
        @ValueSource(strings = {"login", "//evil.example.com", "https://evil.example.com"})
        @DisplayName("Should reject an off-path login value")
        void shouldRejectOffPathLoginValue(String path) {
            GatewayConfig gateway = gatewayWithOidc(OidcConfig.builder()
                    .login(OidcConfig.Login.builder().path(path).build())
                    .build());

            List<ConfigError> errors = validator.validate(gateway, List.of(), topologyWith());

            assertHasError(errors, "/oidc/login/path", "must be an absolute gateway path");
        }

    }

    /**
     * The client JWKS path must not be the path of another reserved OIDC endpoint. The registry keeps
     * the first registration for a path and registers the client JWKS path last, so a collision would
     * drop the key-set endpoint without a diagnostic; the rule refuses it instead, naming both keys.
     * It reads the effective path, so the default is covered exactly as a declared path is.
     */
    @Nested
    @DisplayName("oidc.client_authentication.jwks_path must differ from every other reserved OIDC path")
    class ClientJwksPathCollision {

        private static final String POINTER = "/oidc/client_authentication/jwks_path";
        private static final String JWKS_PATH_KEY = "oidc.client_authentication.jwks_path";
        private static final String ORIGIN = "https://gateway.example.com";
        private static final String DEFAULT_JWKS_PATH = "/bff/jwks";
        private static final String DECLARED_JWKS_PATH = "/auth/client-keys";

        /** The seven reserved keys a JWKS path can collide with, each placing a path under its own key. */
        enum ReservedKey {

            REDIRECT_URI("oidc.redirect_uri") {
            @Override
            OidcConfig.OidcConfigBuilder declare(OidcConfig.OidcConfigBuilder oidc, String path) {
                return oidc.redirectUri(ORIGIN + path);
            }
        },

            LOGOUT_PATH("oidc.logout.path") {
                @Override
                OidcConfig.OidcConfigBuilder declare(OidcConfig.OidcConfigBuilder oidc, String path) {
                    return oidc.logout(OidcConfig.Logout.builder().path(path).build());
                }
            },

            POST_LOGOUT_REDIRECT_URI("oidc.logout.post_logout_redirect_uri") {
                @Override
                OidcConfig.OidcConfigBuilder declare(OidcConfig.OidcConfigBuilder oidc, String path) {
                    return oidc.logout(OidcConfig.Logout.builder().postLogoutRedirectUri(ORIGIN + path).build());
                }
            },

            BACKCHANNEL_PATH("oidc.logout.backchannel_path") {
                @Override
                OidcConfig.OidcConfigBuilder declare(OidcConfig.OidcConfigBuilder oidc, String path) {
                    return oidc.logout(OidcConfig.Logout.builder().backchannelPath(path).build());
                }
            },

            USER_INFO_PATH("oidc.user_info.path") {
                @Override
                OidcConfig.OidcConfigBuilder declare(OidcConfig.OidcConfigBuilder oidc, String path) {
                    return oidc.userInfo(OidcConfig.UserInfo.builder().path(path).build());
                }
            },

            LOGIN_PATH("oidc.login.path") {
                @Override
                OidcConfig.OidcConfigBuilder declare(OidcConfig.OidcConfigBuilder oidc, String path) {
                    return oidc.login(OidcConfig.Login.builder().path(path).build());
                }
            },

            STEP_UP_PATH("oidc.step_up.path") {
                @Override
                OidcConfig.OidcConfigBuilder declare(OidcConfig.OidcConfigBuilder oidc, String path) {
                    return oidc.stepUp(OidcConfig.StepUp.builder().path(path).build());
                }
            };

            private final String key;

            ReservedKey(String key) {
                this.key = key;
            }

            abstract OidcConfig.OidcConfigBuilder declare(OidcConfig.OidcConfigBuilder oidc, String path);
        }

        private List<ConfigError> jwksPathErrors(OidcConfig oidc) {
            return validator.validate(validGateway().oidc(oidc).build(), List.of(), topologyWith()).stream()
                    .filter(error -> POINTER.equals(error.pointer()))
                    .toList();
        }

        private static OidcConfig.ClientAuthenticationSettings declaring(String jwksPath) {
            return OidcConfig.ClientAuthenticationSettings.builder().jwksPath(jwksPath).build();
        }

        /** A document declaring all seven other reserved paths, none of them the default JWKS path. */
        private static OidcConfig.OidcConfigBuilder everyOtherReservedPath() {
            return OidcConfig.builder()
                    .redirectUri(ORIGIN + "/auth/callback")
                    .logout(OidcConfig.Logout.builder()
                            .path("/auth/logout")
                            .postLogoutRedirectUri(ORIGIN + "/auth/logout/return")
                            .backchannelPath("/auth/backchannel")
                            .build())
                    .userInfo(OidcConfig.UserInfo.builder().path("/auth/userinfo").build())
                    .login(OidcConfig.Login.builder().path("/auth/login").build())
                    .stepUp(OidcConfig.StepUp.builder().path("/auth/step-up").build());
        }

        /**
         * What makes "every other reserved key" true, and keeps it true: one enum constant per
         * reserved kind other than the client JWKS path itself. A reserved kind added to the registry
         * fails here until the enum carries the key it is declared under.
         */
        @Test
        @DisplayName("Should cover one colliding key per reserved kind other than the client JWKS path")
        void shouldCoverEveryOtherReservedKind() {
            assertEquals(ReservedPathRegistry.ReservedEndpoint.values().length - 1, ReservedKey.values().length,
                    "one colliding key per reserved kind, the client JWKS path excepted");
            assertEquals(ReservedKey.values().length,
                    ReservedPathRegistry.reservedPaths(everyOtherReservedPath()
                            .clientAuthentication(declaring(DECLARED_JWKS_PATH)).build()).size() - 1,
                    "the admitted fixture declares a distinct path under every one of those keys");
        }

        @Test
        @DisplayName("Should admit the default and a declared JWKS path beside seven distinct reserved paths")
        void shouldAdmitDistinctPaths() {
            assertAll("no reserved path equals the client JWKS path",
                    () -> assertEquals(List.of(), jwksPathErrors(everyOtherReservedPath().build()),
                            "the default path"),
                    () -> assertEquals(List.of(), jwksPathErrors(
                            everyOtherReservedPath().clientAuthentication(declaring(DECLARED_JWKS_PATH)).build()),
                            "a declared path"));
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(ReservedKey.class)
        @DisplayName("Should refuse a declared JWKS path that another reserved key names, naming both keys")
        void shouldRefuseADeclaredPathAnotherKeyNames(ReservedKey reservedKey) {
            OidcConfig oidc = reservedKey.declare(OidcConfig.builder(), DECLARED_JWKS_PATH)
                    .clientAuthentication(declaring(DECLARED_JWKS_PATH)).build();

            List<ConfigError> errors = jwksPathErrors(oidc);

            assertEquals(1, errors.size(), () -> "exactly one refusal at " + POINTER + ", got: " + errors);
            assertAll("the refusal names both colliding keys",
                    () -> assertEquals("gateway.yaml", errors.getFirst().file()),
                    () -> assertTrue(errors.getFirst().message().contains(JWKS_PATH_KEY),
                            () -> "the refusal must name " + JWKS_PATH_KEY + ": " + errors.getFirst().message()),
                    () -> assertTrue(errors.getFirst().message().contains(reservedKey.key),
                            () -> "the refusal must name " + reservedKey.key + ": " + errors.getFirst().message()));
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(ReservedKey.class)
        @DisplayName("Should refuse another reserved key that names the default JWKS path while no jwks_path is declared")
        void shouldRefuseACollisionWithTheDefaultPath(ReservedKey reservedKey) {
            OidcConfig oidc = reservedKey.declare(OidcConfig.builder(), DEFAULT_JWKS_PATH).build();

            List<ConfigError> errors = jwksPathErrors(oidc);

            assertEquals(1, errors.size(),
                    () -> "the default path is covered exactly as a declared one, got: " + errors);
            assertAll("the refusal names both keys and the default the omitted key resolves to",
                    () -> assertTrue(errors.getFirst().message().contains(JWKS_PATH_KEY)),
                    () -> assertTrue(errors.getFirst().message().contains(reservedKey.key),
                            () -> "the refusal must name " + reservedKey.key + ": " + errors.getFirst().message()),
                    () -> assertTrue(errors.getFirst().message().contains(DEFAULT_JWKS_PATH),
                            () -> "the refusal must name the default: " + errors.getFirst().message()));
        }

        /**
         * The matched control for the default-path refusal: the same {@code logout.path} is admitted
         * once the JWKS path is declared elsewhere, so the refusal above is about the two endpoints
         * sharing a path and not about the literal {@code /bff/jwks}.
         */
        @Test
        @DisplayName("Should admit another key on the default JWKS path once jwks_path is declared elsewhere (matched control)")
        void shouldAdmitTheDefaultPathUnderAnotherKeyOnceJwksPathMoves() {
            OidcConfig oidc = ReservedKey.LOGOUT_PATH.declare(OidcConfig.builder(), DEFAULT_JWKS_PATH)
                    .clientAuthentication(declaring(DECLARED_JWKS_PATH)).build();

            assertEquals(List.of(), jwksPathErrors(oidc));
        }

        @Test
        @DisplayName("Should hold the rule with a client secret configured — the path stays reserved in that mode")
        void shouldRefuseTheCollisionInClientSecretMode() {
            OidcConfig oidc = ReservedKey.LOGIN_PATH.declare(OidcConfig.builder(), DEFAULT_JWKS_PATH)
                    .clientSecret("configured-secret-value").build();

            assertEquals(1, jwksPathErrors(oidc).size(), "the rule does not read the client-authentication mode");
        }

        @Test
        @DisplayName("Should report nothing without an oidc block")
        void shouldReportNothingWithoutOidc() {
            List<ConfigError> errors = validator.validate(validGateway().build(), List.of(), topologyWith());

            assertTrue(errors.stream().noneMatch(error -> POINTER.equals(error.pointer())), errors::toString);
        }
    }

    /**
     * The client JWKS path is registered verbatim and matched by exact equality with the canonical
     * request path. A non-canonical path is therefore not reliably answered by the key-set endpoint,
     * and the canonical path a request for it resolves to is left to the route table; the rule refuses
     * such a path at boot instead. What a request can and cannot reach is
     * proven on the request side, in {@code GatewayEdgeRouteBffWiringTest.NonCanonicalClientJwksPath}.
     * <p>
     * The parameterized cases run in both client-authentication modes, because the path is reserved in
     * both. The refused spellings are literals on purpose: each is one specific shape the rule exists to refuse,
     * so the exact string is the contract under test. Each row also names the reason it must be
     * refused for, so a spelling that one check stopped catching cannot pass on another's account.
     */
    @Nested
    @DisplayName("oidc.client_authentication.jwks_path must be a canonical gateway path")
    class ClientJwksPathCanonicalForm {

        private static final String POINTER = "/oidc/client_authentication/jwks_path";
        private static final String JWKS_PATH_KEY = "oidc.client_authentication.jwks_path";
        private static final String ORIGIN = "https://gateway.example.com";
        private static final String DEFAULT_JWKS_PATH = "/bff/jwks";

        /** Each refused spelling with a fragment of the reason it must be refused for. */
        private static final List<List<String>> NON_CANONICAL_PATHS = List.of(
                List.of("/keys/./client", "dot-segment"),
                List.of("/keys/../client", "dot-segment"),
                List.of("/keys/%2e/client", "dot-segment"),
                List.of("/keys//client", "must not contain '//'"),
                List.of("/keys/client;v=1", "matrix parameter"),
                List.of("/keys/client%3Bv=1", "matrix parameter"),
                List.of("/keys/client%3bv=1", "matrix parameter"),
                List.of("/keys/%63lient", "percent-encoded character"),
                List.of("/keys/client%20set", "percent-encoded character"),
                List.of("/keys%2Fclient", "percent-encoded '/'"),
                List.of("/keys/client?v=1", "query or a fragment"),
                List.of("/keys/client#set", "query or a fragment"),
                List.of("keys/client", "must start with '/'"));

        /** The two client-authentication modes; the path is reserved, and so judged, in both. */
        enum Mode {

            KEY {
            @Override
            OidcConfig.OidcConfigBuilder select(OidcConfig.OidcConfigBuilder oidc) {
                return oidc;
            }
        },

            CLIENT_SECRET {
                @Override
                OidcConfig.OidcConfigBuilder select(OidcConfig.OidcConfigBuilder oidc) {
                    return oidc.clientSecret("configured-secret-value");
                }
            };

            abstract OidcConfig.OidcConfigBuilder select(OidcConfig.OidcConfigBuilder oidc);
        }

        static Stream<Arguments> nonCanonicalPathsInBothModes() {
            return Stream.of(Mode.values()).flatMap(mode -> NON_CANONICAL_PATHS.stream()
                    .map(row -> Arguments.of(mode, row.getFirst(), row.getLast())));
        }

        static Stream<Arguments> canonicalPathsInBothModes() {
            return Stream.of(Mode.values()).flatMap(mode -> Stream
                    .of("/bff/jwks", "/keys/client.jwks", "/auth/client-keys", "/.well-known/client-jwks.json", "/jwks")
                    .map(path -> Arguments.of(mode, path)));
        }

        private List<ConfigError> jwksPathErrors(OidcConfig.OidcConfigBuilder oidc) {
            return validator.validate(validGateway().oidc(oidc.build()).build(), List.of(), topologyWith()).stream()
                    .filter(error -> POINTER.equals(error.pointer()))
                    .toList();
        }

        /** An {@code oidc} block in the given mode that reserves a callback and declares no JWKS path. */
        private static OidcConfig.OidcConfigBuilder inMode(Mode mode) {
            return mode.select(OidcConfig.builder().redirectUri(ORIGIN + "/auth/callback"));
        }

        private static OidcConfig.OidcConfigBuilder declaring(Mode mode, String jwksPath) {
            return inMode(mode).clientAuthentication(
                    OidcConfig.ClientAuthenticationSettings.builder().jwksPath(jwksPath).build());
        }

        @ParameterizedTest(name = "{0}: {1}")
        @MethodSource("nonCanonicalPathsInBothModes")
        @DisplayName("Should refuse a non-canonical path at the jwks_path pointer, for its own reason and without echoing it")
        void shouldRefuseANonCanonicalPath(Mode mode, String path, String reason) {
            List<ConfigError> errors = jwksPathErrors(declaring(mode, path));

            assertEquals(1, errors.size(), () -> "exactly one refusal at " + POINTER + ", got: " + errors);
            ConfigError refusal = errors.getFirst();
            assertAll("the refusal of a non-canonical client JWKS path",
                    () -> assertEquals("gateway.yaml", refusal.file()),
                    () -> assertTrue(refusal.message().contains(JWKS_PATH_KEY),
                            () -> "the refusal must name " + JWKS_PATH_KEY + ": " + refusal.message()),
                    () -> assertTrue(refusal.message().contains("canonical gateway path"),
                            () -> "the refusal must name the defect: " + refusal.message()),
                    () -> assertTrue(refusal.message().contains(
                                    "would not reliably answer at the configured path"),
                            () -> "the consequence must hold under every profile — on a lenient gateway a "
                                    + "matrix parameter path is reached by every spelling of the request: "
                                    + refusal.message()),
                    () -> assertTrue(refusal.message().contains(reason),
                            () -> "the refusal must carry the reason '" + reason + "': " + refusal.message()),
                    () -> assertFalse(refusal.message().contains(path),
                            () -> "the configured value must not be echoed: " + refusal.message()));
        }

        @ParameterizedTest(name = "{0}: {1}")
        @MethodSource("canonicalPathsInBothModes")
        @DisplayName("Should admit the default spelling and an ordinary custom path")
        void shouldAdmitACanonicalPath(Mode mode, String path) {
            assertEquals(List.of(), jwksPathErrors(declaring(mode, path)));
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(Mode.class)
        @DisplayName("Should admit the default path when jwks_path is omitted, with and without a client_authentication block")
        void shouldAdmitTheDefaultPath(Mode mode) {
            OidcConfig.OidcConfigBuilder noBlock = inMode(mode);
            OidcConfig.OidcConfigBuilder emptyBlock = inMode(mode)
                    .clientAuthentication(OidcConfig.ClientAuthenticationSettings.builder().build());

            assertAll("the default " + DEFAULT_JWKS_PATH + " is canonical",
                    () -> assertEquals(List.of(), jwksPathErrors(noBlock), "no client_authentication block"),
                    () -> assertEquals(List.of(), jwksPathErrors(emptyBlock), "a block that declares no jwks_path"));
        }

        /**
         * The two refusals of the rule are independent: a path that is not canonical and that another
         * reserved key also names is reported for both, in one pass.
         */
        @Test
        @DisplayName("Should report a non-canonical path and its collision together rather than stopping at the first")
        void shouldCollectTheCanonicalAndTheCollisionRefusalTogether() {
            String shared = "/keys//client";
            OidcConfig.OidcConfigBuilder oidc = declaring(Mode.KEY, shared)
                    .logout(OidcConfig.Logout.builder().path(shared).build());

            List<ConfigError> errors = jwksPathErrors(oidc);

            assertAll("both violations of one jwks_path are reported",
                    () -> assertEquals(2, errors.size(), () -> "two refusals at " + POINTER + ", got: " + errors),
                    () -> assertTrue(errors.stream()
                                    .anyMatch(error -> error.message().contains("canonical gateway path")),
                            () -> "the canonical-form refusal is reported, got: " + errors),
                    () -> assertTrue(errors.stream()
                                    .anyMatch(error -> error.message().contains("oidc.logout.path")),
                            () -> "the collision refusal is reported, got: " + errors));
        }
    }

    @Nested
    @DisplayName("oidc.step_up.path must be an absolute gateway path and not collide with the portal")
    class StepUpPath {

        private static final String REDIRECT_URI = "https://gateway.example.com/callback";
        private static final String POINTER = "/oidc/step_up/path";
        private static final String MESSAGE = "must be an absolute gateway path starting with a single '/'";

        private OidcConfig oidcWithStepUpPath(String path) {
            return OidcConfig.builder().redirectUri(REDIRECT_URI)
                    .stepUp(OidcConfig.StepUp.builder().path(path).build()).build();
        }

        private List<ConfigError> validateStepUpPath(String path) {
            return validator.validate(validGateway().oidc(oidcWithStepUpPath(path)).build(), List.of(),
                    topologyWith());
        }

        private boolean refused(List<ConfigError> errors) {
            return errors.stream().anyMatch(error -> POINTER.equals(error.pointer()));
        }

        @ParameterizedTest
        @ValueSource(strings = {"/auth/step-up", "/step-up", "/"})
        @DisplayName("Should accept an absolute gateway path")
        void shouldAcceptAbsolutePath(String path) {
            List<ConfigError> errors = validateStepUpPath(path);

            assertFalse(refused(errors), () -> path + " is an absolute gateway path, got: " + errors);
        }

        @ParameterizedTest
        @ValueSource(strings = {"auth/step-up", "step-up", "//evil.example/step-up", "", "   "})
        @DisplayName("Should refuse a relative, scheme-relative or blank path")
        void shouldRefuseNonAbsolutePath(String path) {
            List<ConfigError> errors = validateStepUpPath(path);

            assertHasError(errors, POINTER, MESSAGE);
            assertTrue(errors.stream().filter(error -> POINTER.equals(error.pointer()))
                            .allMatch(error -> "gateway.yaml".equals(error.file())),
                    () -> "the refusal names gateway.yaml, got: " + errors);
        }

        @Test
        @DisplayName("Should not refuse an omitted step-up path or step_up block")
        void shouldAcceptOmittedPath() {
            OidcConfig withoutPath = OidcConfig.builder().redirectUri(REDIRECT_URI)
                    .stepUp(new OidcConfig.StepUp(null)).build();
            OidcConfig withoutBlock = OidcConfig.builder().redirectUri(REDIRECT_URI).build();

            assertAll(
                    () -> assertFalse(refused(validator.validate(validGateway().oidc(withoutPath).build(),
                            List.of(), topologyWith()))),
                    () -> assertFalse(refused(validator.validate(validGateway().oidc(withoutBlock).build(),
                            List.of(), topologyWith()))));
        }

    }

    /**
     * The canonical-form refusal of the three operator-declared reserved paths
     * {@code oidc.login.path}, {@code oidc.user_info.path} and {@code oidc.step_up.path}: a path that
     * passes the absolute-path shape check but is not canonical — an inner {@code //}, a dot segment,
     * a matrix parameter or a percent-encoded character — is refused at the key's own pointer, naming
     * the key, because a reserved path is matched by exact equality with the canonical request path.
     * <p>
     * Every refused value starts with a single {@code /} and carries no query, fragment, backslash,
     * control character or whitespace, so the shape check admits it and the canonical-form check is
     * the only rule that can refuse it. The values are literals: each is the spelling the rule names.
     * <p>
     * The shape refusals these keys share — a query or fragment, a backslash, a control character or
     * whitespace, and a CR/LF that must not reach the boot log raw — run over the same keys here, so a
     * restriction cannot hold for one reserved path and lapse for another.
     */
    @Nested
    @DisplayName("Reserved paths must be canonical")
    class ReservedPathCanonicalForm {

        private static final String CANONICAL_REFUSAL = "must be a canonical gateway path";
        private static final String SHAPE_REFUSAL = "must be an absolute gateway path starting with a single '/'";

        /** The three operator-declared reserved paths, each with the key, pointer and fixture it needs. */
        enum ReservedPathKey {
            LOGIN("oidc.login.path", "/oidc/login/path", "/bff/login"),
            USER_INFO("oidc.user_info.path", "/oidc/user_info/path", "/bff/session"),
            STEP_UP("oidc.step_up.path", "/oidc/step_up/path", "/bff/step-up");

            private final String key;
            private final String pointer;
            private final String canonicalPath;

            ReservedPathKey(String key, String pointer, String canonicalPath) {
                this.key = key;
                this.pointer = pointer;
                this.canonicalPath = canonicalPath;
            }

            GatewayConfig gatewayDeclaring(String path) {
                OidcConfig.OidcConfigBuilder oidc = OidcConfig.builder();
                switch (this) {
                    case LOGIN -> oidc.login(new OidcConfig.Login(path, null));
                    case USER_INFO -> oidc.userInfo(new OidcConfig.UserInfo(path, List.of(), List.of()));
                    case STEP_UP -> oidc.stepUp(new OidcConfig.StepUp(path));
                }
                return validGateway().oidc(oidc.build()).build();
            }
        }

        static Stream<Arguments> nonCanonicalPaths() {
            Stream.Builder<Arguments> cases = Stream.builder();
            for (ReservedPathKey reservedPath : ReservedPathKey.values()) {
                cases.add(Arguments.of(reservedPath, "/bff/./login"));
                cases.add(Arguments.of(reservedPath, "/bff/../session"));
                cases.add(Arguments.of(reservedPath, "/bff//step-up"));
                cases.add(Arguments.of(reservedPath, "/bff/step-up;x"));
                cases.add(Arguments.of(reservedPath, "/bff/%2e/login"));
                cases.add(Arguments.of(reservedPath, "/bff/sess%69on"));
            }
            return cases.build();
        }

        static Stream<Arguments> pathsWithQueryOrFragment() {
            return Stream.of(ReservedPathKey.values()).flatMap(reservedPath -> Stream.of("?x=1", "#part", "?", "#")
                    .map(suffix -> Arguments.of(reservedPath, reservedPath.canonicalPath + suffix)));
        }

        static Stream<Arguments> pathsWithBackslashControlOrWhitespace() {
            return Stream.of(ReservedPathKey.values()).flatMap(reservedPath -> Stream
                    .of(BACKSLASH_AUTHORITY_PATH, BACKSLASH_SEGMENT_PATH, TAB_AUTHORITY_PATH, TAB_SEGMENT_PATH,
                            LINE_BREAK_AUTHORITY_PATH, SPACE_PATH, NO_BREAK_SPACE_PATH)
                    .map(path -> Arguments.of(reservedPath, path)));
        }

        private List<ConfigError> refusalsAt(ReservedPathKey reservedPath, String path) {
            return validator.validate(reservedPath.gatewayDeclaring(path), List.of(), topologyWith()).stream()
                    .filter(error -> reservedPath.pointer.equals(error.pointer()))
                    .toList();
        }

        @ParameterizedTest(name = "{0}: {1}")
        @MethodSource("nonCanonicalPaths")
        @DisplayName("Should refuse a non-canonical reserved path at the key's pointer, naming the key")
        void shouldRefuseANonCanonicalReservedPath(ReservedPathKey reservedPath, String path) {
            List<ConfigError> refusals = refusalsAt(reservedPath, path);

            assertEquals(1, refusals.size(), () -> "exactly one refusal at " + reservedPath.pointer + ", got: "
                    + refusals);
            String message = refusals.getFirst().message();
            assertAll(path,
                    () -> assertTrue(message.contains(reservedPath.key + " " + CANONICAL_REFUSAL),
                            () -> "the refusal names the key and the canonical-form requirement: " + message),
                    () -> assertFalse(message.contains(path),
                            () -> "the canonical-form refusal echoes no configured value: " + message));
        }

        @ParameterizedTest(name = "{0}: {1}")
        @MethodSource("pathsWithQueryOrFragment")
        @DisplayName("Should refuse a path carrying a query or a fragment, at its own pointer in gateway.yaml")
        void shouldRefuseAPathWithQueryOrFragment(ReservedPathKey reservedPath, String path) {
            List<ConfigError> refusals = refusalsAt(reservedPath, path);

            assertEquals(1, refusals.size(), () -> path + " must yield exactly one refusal, got: " + refusals);
            ConfigError refusal = refusals.getFirst();
            assertAll(path,
                    () -> assertEquals("gateway.yaml", refusal.file()),
                    () -> assertTrue(refusal.message().contains(SHAPE_REFUSAL),
                            () -> "the refusal keeps its leading wording: " + refusal.message()),
                    () -> assertTrue(refusal.message().contains(QUERY_OR_FRAGMENT_REFUSAL),
                            () -> "the refusal names the query and fragment restriction: " + refusal.message()));
        }

        @ParameterizedTest(name = "{0}: path #{index}")
        @MethodSource("pathsWithBackslashControlOrWhitespace")
        @DisplayName("Should refuse a path carrying a backslash, a control character or whitespace")
        void shouldRefuseAPathWithBackslashControlOrWhitespace(ReservedPathKey reservedPath, String path) {
            List<ConfigError> errors = validator.validate(reservedPath.gatewayDeclaring(path), List.of(),
                    topologyWith());

            assertBackslashControlOrWhitespaceRefusal(errors, reservedPath.pointer);
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(ReservedPathKey.class)
        @DisplayName("Should refuse a CR/LF in the path without echoing it raw into the boot log")
        void shouldRenderControlCharactersEscaped(ReservedPathKey reservedPath) {
            List<ConfigError> errors = validator.validate(reservedPath.gatewayDeclaring(FORGED_LINE_PATH), List.of(),
                    topologyWith());

            assertHasError(errors, reservedPath.pointer, SHAPE_REFUSAL);
            assertForgedLineEchoedEscaped(errors, reservedPath.pointer);
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(ReservedPathKey.class)
        @DisplayName("Should accept the canonical /bff/* form of each reserved path (matched control)")
        void shouldAcceptTheCanonicalForm(ReservedPathKey reservedPath) {
            assertEquals(List.of(), refusalsAt(reservedPath, reservedPath.canonicalPath),
                    "the refusals above are about the canonical form, not about declaring the key");
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(ReservedPathKey.class)
        @DisplayName("Should report a scheme-relative path once, as a shape refusal, not twice")
        void shouldReportASchemeRelativePathOnce(ReservedPathKey reservedPath) {
            List<ConfigError> refusals = refusalsAt(reservedPath, "//bff/session");

            assertEquals(1, refusals.size(), () -> "one defect is reported once, got: " + refusals);
            assertTrue(refusals.getFirst().message().contains(SHAPE_REFUSAL), () -> refusals.getFirst().message());
        }
    }

    /**
     * The canonical-form and shape review the four reserved paths of the {@code redirect_uri} and
     * {@code logout} keys are held to: the callback path of {@code oidc.redirect_uri},
     * {@code oidc.logout.path}, the path of {@code oidc.logout.post_logout_redirect_uri} and
     * {@code oidc.logout.backchannel_path}. A path-valued key is judged on its declared value, a
     * URI-valued key on its path as the browser sends it — the raw, still percent-encoded path — each at
     * the key's own pointer; a declared value that registers no path is refused, an omitted key is not.
     * <p>
     * The refused spellings are literals: each is one shape the rule exists to refuse. The per-key
     * percent cases below pin the percent-encoded spelling separately for the path-valued keys and for
     * the URI-valued ones, whose registered path is decoded while the browser sends the raw one.
     */
    @Nested
    @DisplayName("The callback and logout paths must be canonical")
    class CallbackAndLogoutPathCanonicalForm {

        private static final String ORIGIN = "https://gateway.example.com";
        private static final String CANONICAL_REFUSAL = "must be a canonical gateway path";
        private static final String SHAPE_REFUSAL = "must be an absolute gateway path starting with a single '/'";
        private static final String LOGOUT_RETURN_REFUSAL = "registers no logout return endpoint";
        private static final String CALLBACK_REFUSAL = "registers no callback endpoint";

        /** The four keys, each placing a path where it registers one, with its pointer. */
        enum CallbackOrLogoutKey {

            REDIRECT_URI("oidc.redirect_uri", "/oidc/redirect_uri") {
            @Override
            OidcConfig declaring(String path) {
                return OidcConfig.builder().redirectUri(ORIGIN + path).build();
            }
        },

            LOGOUT_PATH("oidc.logout.path", "/oidc/logout/path") {
                @Override
                OidcConfig declaring(String path) {
                    return OidcConfig.builder().logout(OidcConfig.Logout.builder().path(path).build()).build();
                }
            },

            POST_LOGOUT_REDIRECT_URI("oidc.logout.post_logout_redirect_uri", "/oidc/logout/post_logout_redirect_uri") {
                @Override
                OidcConfig declaring(String path) {
                    return OidcConfig.builder()
                            .logout(OidcConfig.Logout.builder().postLogoutRedirectUri(ORIGIN + path).build()).build();
                }
            },

            BACKCHANNEL_PATH("oidc.logout.backchannel_path", "/oidc/logout/backchannel_path") {
                @Override
                OidcConfig declaring(String path) {
                    return OidcConfig.builder().logout(OidcConfig.Logout.builder().backchannelPath(path).build())
                            .build();
                }
            };

            private final String key;
            private final String pointer;

            CallbackOrLogoutKey(String key, String pointer) {
                this.key = key;
                this.pointer = pointer;
            }

            abstract OidcConfig declaring(String path);
        }

        static Stream<Arguments> nonCanonicalPaths() {
            return Stream.of(CallbackOrLogoutKey.values()).flatMap(key -> Stream
                    .of("/bff/./logout", "/bff/../logout", "/bff//logout", "/bff/logout;x")
                    .map(path -> Arguments.of(key, path)));
        }

        private List<ConfigError> refusalsAt(CallbackOrLogoutKey key, String path, String refusal) {
            return validator.validate(validGateway().oidc(key.declaring(path)).build(), List.of(), topologyWith())
                    .stream()
                    .filter(error -> key.pointer.equals(error.pointer()) && error.message().contains(refusal))
                    .toList();
        }

        @ParameterizedTest(name = "{0}: {1}")
        @MethodSource("nonCanonicalPaths")
        @DisplayName("Should refuse a non-canonical callback or logout path at the key's pointer, naming the key")
        void shouldRefuseANonCanonicalPath(CallbackOrLogoutKey key, String path) {
            List<ConfigError> refusals = refusalsAt(key, path, CANONICAL_REFUSAL);

            assertEquals(1, refusals.size(), () -> "exactly one refusal at " + key.pointer + ", got: " + refusals);
            ConfigError refusal = refusals.getFirst();
            assertAll(path,
                    () -> assertEquals("gateway.yaml", refusal.file()),
                    () -> assertTrue(refusal.message().startsWith(key.key + " " + CANONICAL_REFUSAL),
                            () -> "the refusal names the key and the canonical-form requirement: "
                                    + refusal.message()),
                    () -> assertFalse(refusal.message().contains(path),
                            () -> "the canonical-form refusal echoes no configured value: " + refusal.message()));
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(CallbackOrLogoutKey.class)
        @DisplayName("Should admit a canonical callback or logout path (matched control)")
        void shouldAdmitACanonicalPath(CallbackOrLogoutKey key) {
            assertAll(key.key,
                    () -> assertEquals(List.of(), refusalsAt(key, "/bff/logout", CANONICAL_REFUSAL)),
                    () -> assertEquals(List.of(), refusalsAt(key, "/bff/logout", SHAPE_REFUSAL)));
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = CallbackOrLogoutKey.class, names = {"LOGOUT_PATH", "BACKCHANNEL_PATH"})
        @DisplayName("Should refuse a percent-encoded character in a path-valued logout key")
        void shouldRefuseAPercentEncodedPathValuedKey(CallbackOrLogoutKey key) {
            List<ConfigError> refusals = refusalsAt(key, "/bff/l%6fgout", CANONICAL_REFUSAL);

            assertEquals(1, refusals.size(), () -> "exactly one refusal at " + key.pointer + ", got: " + refusals);
            assertTrue(refusals.getFirst().message().contains("percent-encoded character"),
                    () -> refusals.getFirst().message());
        }

        static Stream<Arguments> percentEncodedSeparatorsInAUriValuedKey() {
            return Stream.of(CallbackOrLogoutKey.REDIRECT_URI, CallbackOrLogoutKey.POST_LOGOUT_REDIRECT_URI)
                    .flatMap(key -> Stream.of("/bff%2Fcallback", "/bff%2fcallback", "/bff%5Ccallback")
                            .map(path -> Arguments.of(key, path)));
        }

        /**
         * The registry registers the decoded path ({@code /bff/callback}), but the browser sends the raw
         * {@code /bff%2Fcallback}, which the canonical-path guard refuses before reserved dispatch — so the
         * endpoint could never be reached. A raw path with an encoded separator is what the rule judges,
         * and the canonical-form review refuses it.
         */
        @ParameterizedTest(name = "{0}: {1}")
        @MethodSource("percentEncodedSeparatorsInAUriValuedKey")
        @DisplayName("Should refuse a percent-encoded separator in the raw path of a URI-valued key")
        void shouldRefuseAPercentEncodedSeparatorInAUriValuedKey(CallbackOrLogoutKey key, String path) {
            List<ConfigError> refusals = refusalsAt(key, path, CANONICAL_REFUSAL);

            assertEquals(1, refusals.size(), () -> "exactly one refusal at " + key.pointer + ", got: " + refusals);
            String message = refusals.getFirst().message();
            assertAll(path,
                    () -> assertTrue(message.startsWith(key.key + " " + CANONICAL_REFUSAL), () -> message),
                    () -> assertTrue(message.contains("percent-encoded '/' or '\\'"),
                            () -> "the refusal names the encoded separator: " + message),
                    () -> assertFalse(message.contains(path), () -> "echoes no configured value: " + message));
        }

        static Stream<Arguments> percentEncodedNonSeparatorsInAUriValuedKey() {
            return Stream.of(CallbackOrLogoutKey.REDIRECT_URI, CallbackOrLogoutKey.POST_LOGOUT_REDIRECT_URI)
                    .flatMap(key -> Stream.of("/bff/%7Euser/callback", "/bff/%41/callback", "/bff/%7euser/callback")
                            .map(path -> Arguments.of(key, path)));
        }

        /**
         * The edge's canonical-path guard refuses an encoded {@code /} or {@code \} and a {@code ;}, and
         * nothing else of the raw path: a {@code %7E} is decoded once and the request reaches the
         * endpoint the registry registered. The rule must not refuse what works; the matched control of
         * the separator cases above.
         */
        @ParameterizedTest(name = "{0}: {1}")
        @MethodSource("percentEncodedNonSeparatorsInAUriValuedKey")
        @DisplayName("Should admit a non-separator escape whose decoded path is canonical in a URI-valued key")
        void shouldAdmitAPercentEncodedNonSeparatorInAUriValuedKey(CallbackOrLogoutKey key, String path) {
            assertEquals(List.of(), refusalsAt(key, path, CANONICAL_REFUSAL),
                    () -> key.key + " " + path + " booted before the raw-path review and still must");
        }

        @Test
        @DisplayName("Should admit the decoded spelling of a URI-valued key's path (matched control)")
        void shouldAdmitTheDecodedSpellingOfAUriValuedKey() {
            assertAll(
                    () -> assertEquals(List.of(),
                            refusalsAt(CallbackOrLogoutKey.REDIRECT_URI, "/bff/callback", CANONICAL_REFUSAL)),
                    () -> assertEquals(List.of(),
                            refusalsAt(CallbackOrLogoutKey.POST_LOGOUT_REDIRECT_URI, "/bff/callback",
                                    CANONICAL_REFUSAL)));
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = CallbackOrLogoutKey.class, names = {"LOGOUT_PATH", "BACKCHANNEL_PATH"})
        @DisplayName("Should refuse a path-valued logout key that carries a query, as a shape refusal")
        void shouldRefuseAQueryInAPathValuedKey(CallbackOrLogoutKey key) {
            List<ConfigError> refusals = refusalsAt(key, "/bff/logout?x=1", SHAPE_REFUSAL);

            assertEquals(1, refusals.size(), () -> "exactly one refusal at " + key.pointer + ", got: " + refusals);
            assertTrue(refusals.getFirst().message().contains(QUERY_OR_FRAGMENT_REFUSAL),
                    () -> refusals.getFirst().message());
        }

        static Stream<Arguments> declaredValuesRegisteringNoPath() {
            return Stream.of(
                    Arguments.of("/oidc/logout/path", "", SHAPE_REFUSAL,
                            OidcConfig.Logout.builder().path("").build()),
                    Arguments.of("/oidc/logout/path", "bff/logout", SHAPE_REFUSAL,
                            OidcConfig.Logout.builder().path("bff/logout").build()),
                    Arguments.of("/oidc/logout/backchannel_path", "", SHAPE_REFUSAL,
                            OidcConfig.Logout.builder().backchannelPath("").build()),
                    Arguments.of("/oidc/logout/backchannel_path", "bff/backchannel", SHAPE_REFUSAL,
                            OidcConfig.Logout.builder().backchannelPath("bff/backchannel").build()),
                    Arguments.of("/oidc/logout/post_logout_redirect_uri", "", LOGOUT_RETURN_REFUSAL,
                            OidcConfig.Logout.builder().postLogoutRedirectUri("").build()),
                    Arguments.of("/oidc/logout/post_logout_redirect_uri", "bff/logged-out", LOGOUT_RETURN_REFUSAL,
                            OidcConfig.Logout.builder().postLogoutRedirectUri("bff/logged-out").build()));
        }

        /**
         * A declared blank or relative value registers no path at the reserved-path registry, so it would
         * boot with the endpoint silently unregistered; it is refused on the key's own pointer instead.
         */
        @ParameterizedTest(name = "{0} = ''{1}''")
        @MethodSource("declaredValuesRegisteringNoPath")
        @DisplayName("Should refuse a declared logout key that registers no path, on the key's own pointer")
        void shouldRefuseADeclaredKeyThatRegistersNoPath(String pointer, String declared, String refusal,
                OidcConfig.Logout logout) {
            List<ConfigError> errors = validator.validate(
                    validGateway().oidc(OidcConfig.builder().logout(logout).build()).build(), List.of(),
                    topologyWith());

            List<ConfigError> refusals = errors.stream()
                    .filter(error -> pointer.equals(error.pointer()) && error.message().contains(refusal))
                    .toList();
            assertEquals(1, refusals.size(),
                    () -> "exactly one refusal of '" + declared + "' at " + pointer + ", got: " + errors);
            assertEquals("gateway.yaml", refusals.getFirst().file());
        }

        @Test
        @DisplayName("Should refuse a relative post_logout_redirect_uri in fixed text that echoes no configured value")
        void shouldRefuseARelativeLogoutReturnWithoutEchoingIt() {
            String declared = "logged-out-" + Generators.letterStrings(6, 12).next();

            List<ConfigError> errors = validator.validate(validGateway().oidc(OidcConfig.builder()
                            .logout(OidcConfig.Logout.builder().postLogoutRedirectUri(declared).build()).build()).build(),
                    List.of(), topologyWith());

            ConfigError refusal = errors.stream()
                    .filter(error -> "/oidc/logout/post_logout_redirect_uri".equals(error.pointer()))
                    .findFirst().orElseThrow(() -> new AssertionError("a refusal is reported: " + errors));
            assertFalse(refusal.message().contains(declared), refusal::message);
        }

        /**
         * A declared {@code oidc.redirect_uri} that registers no callback path boots with the callback
         * endpoint unregistered, so every session login would redirect to a callback the gateway never
         * answers; it is refused on its own pointer in fixed text instead.
         */
        @ParameterizedTest(name = "redirect_uri = ''{0}''")
        @ValueSource(strings = {ORIGIN, ORIGIN + "?x=1", "", "bff/callback", "https://gateway example.com/bff"})
        @DisplayName("Should refuse a declared redirect_uri that registers no callback path, on its own pointer")
        void shouldRefuseARedirectUriThatRegistersNoPath(String declared) {
            List<ConfigError> errors = validator.validate(
                    validGateway().oidc(OidcConfig.builder().redirectUri(declared).build()).build(), List.of(),
                    topologyWith());

            List<ConfigError> refusals = errors.stream()
                    .filter(error -> "/oidc/redirect_uri".equals(error.pointer())
                            && error.message().contains(CALLBACK_REFUSAL))
                    .toList();
            assertEquals(1, refusals.size(),
                    () -> "exactly one refusal of '" + declared + "' at /oidc/redirect_uri, got: " + errors);
            String message = refusals.getFirst().message();
            assertAll(declared,
                    () -> assertEquals("gateway.yaml", refusals.getFirst().file()),
                    () -> assertTrue(message.startsWith("oidc.redirect_uri must be an absolute URI with a path"),
                            () -> message),
                    () -> assertTrue(declared.isEmpty() || !message.contains(declared),
                            () -> "the refusal echoes no configured value: " + message));
        }

        @Test
        @DisplayName("Should admit a redirect_uri with a canonical callback path (matched control)")
        void shouldAdmitARedirectUriWithACallbackPath() {
            List<ConfigError> errors = validator.validate(
                    validGateway().oidc(OidcConfig.builder().redirectUri(ORIGIN + "/bff/callback").build()).build(),
                    List.of(), topologyWith());

            assertTrue(errors.stream().noneMatch(error -> "/oidc/redirect_uri".equals(error.pointer())),
                    errors::toString);
        }

        @Test
        @DisplayName("Should not judge an omitted redirect_uri (matched control)")
        void shouldIgnoreAnOmittedRedirectUri() {
            List<ConfigError> errors = validator.validate(
                    validGateway().oidc(OidcConfig.builder().build()).build(), List.of(), topologyWith());

            assertTrue(errors.stream().noneMatch(error -> error.message().contains(CALLBACK_REFUSAL)),
                    errors::toString);
        }

        @Test
        @DisplayName("Should not refuse an omitted logout key (matched control)")
        void shouldIgnoreAnOmittedKey() {
            List<ConfigError> errors = validator.validate(
                    validGateway().oidc(OidcConfig.builder().logout(OidcConfig.Logout.builder().build()).build())
                            .build(),
                    List.of(), topologyWith());

            assertTrue(errors.stream().noneMatch(error -> error.pointer().startsWith("/oidc/logout/")),
                    errors::toString);
        }
    }

    /**
     * No two reserved OIDC endpoints may resolve to one path. The registry keeps the first
     * registration in {@link ReservedPathRegistry.ReservedEndpoint} order and would drop the later
     * endpoint without a diagnostic, so the rule refuses the collision on the losing key's pointer,
     * naming both keys. Each row places the two keys in a different pair of blocks, so the refusal is
     * not tied to one block.
     */
    @Nested
    @DisplayName("Reserved OIDC paths must be distinct")
    class ReservedPathsDistinct {

        private static final String ORIGIN = "https://gateway.example.com";
        private static final String SHARED = "/auth/shared";
        private static final String COLLISION_REFUSAL = "resolve to the same gateway path";

        private List<ConfigError> collisionRefusals(OidcConfig oidc) {
            return validator.validate(validGateway().oidc(oidc).build(), List.of(), topologyWith()).stream()
                    .filter(error -> error.message().contains(COLLISION_REFUSAL))
                    .toList();
        }

        private static void assertSingleCollision(List<ConfigError> refusals, String pointer, String loserKey,
                String winnerKey) {
            assertEquals(1, refusals.size(), () -> "exactly one collision refusal, got: " + refusals);
            ConfigError refusal = refusals.getFirst();
            assertAll(pointer,
                    () -> assertEquals("gateway.yaml", refusal.file()),
                    () -> assertEquals(pointer, refusal.pointer()),
                    () -> assertTrue(refusal.message().startsWith(loserKey + " and " + winnerKey + " "),
                            () -> "the refusal names the losing key first and the winning key second: "
                                    + refusal.message()),
                    () -> assertFalse(refusal.message().contains(SHARED),
                            () -> "the refusal echoes no configured value: " + refusal.message()));
        }

        @Test
        @DisplayName("Should refuse a logout path equal to the callback path, on the logout pointer")
        void shouldRefuseLogoutEqualToCallback() {
            OidcConfig oidc = OidcConfig.builder().redirectUri(ORIGIN + SHARED)
                    .logout(OidcConfig.Logout.builder().path(SHARED).build()).build();

            assertSingleCollision(collisionRefusals(oidc), "/oidc/logout/path", "oidc.logout.path",
                    "oidc.redirect_uri");
        }

        @Test
        @DisplayName("Should refuse a logout return path equal to the logout path, on the return pointer")
        void shouldRefuseLogoutReturnEqualToLogout() {
            OidcConfig oidc = OidcConfig.builder()
                    .logout(OidcConfig.Logout.builder().path(SHARED).postLogoutRedirectUri(ORIGIN + SHARED).build())
                    .build();

            assertSingleCollision(collisionRefusals(oidc), "/oidc/logout/post_logout_redirect_uri",
                    "oidc.logout.post_logout_redirect_uri", "oidc.logout.path");
        }

        @Test
        @DisplayName("Should refuse a user_info path equal to the back-channel logout path, on the user_info pointer")
        void shouldRefuseUserInfoEqualToBackchannel() {
            OidcConfig oidc = OidcConfig.builder()
                    .logout(OidcConfig.Logout.builder().backchannelPath(SHARED).build())
                    .userInfo(OidcConfig.UserInfo.builder().path(SHARED).build()).build();

            assertSingleCollision(collisionRefusals(oidc), "/oidc/user_info/path", "oidc.user_info.path",
                    "oidc.logout.backchannel_path");
        }

        @Test
        @DisplayName("Should refuse a step_up path equal to the login path, on the step_up pointer")
        void shouldRefuseStepUpEqualToLogin() {
            OidcConfig oidc = OidcConfig.builder()
                    .login(OidcConfig.Login.builder().path(SHARED).build())
                    .stepUp(OidcConfig.StepUp.builder().path(SHARED).build()).build();

            assertSingleCollision(collisionRefusals(oidc), "/oidc/step_up/path", "oidc.step_up.path",
                    "oidc.login.path");
        }

        @Test
        @DisplayName("Should admit seven distinct reserved paths beside the default client JWKS path (matched control)")
        void shouldAdmitDistinctPaths() {
            OidcConfig oidc = OidcConfig.builder()
                    .redirectUri(ORIGIN + "/auth/callback")
                    .logout(OidcConfig.Logout.builder()
                            .path("/auth/logout")
                            .postLogoutRedirectUri(ORIGIN + "/auth/logout/return")
                            .backchannelPath("/auth/backchannel")
                            .build())
                    .userInfo(OidcConfig.UserInfo.builder().path("/auth/userinfo").build())
                    .login(OidcConfig.Login.builder().path("/auth/login").build())
                    .stepUp(OidcConfig.StepUp.builder().path("/auth/step-up").build())
                    .build();

            assertEquals(List.of(), collisionRefusals(oidc));
        }

        @Test
        @DisplayName("Should leave a collision the client JWKS path loses to the client JWKS rule, reported once")
        void shouldReportAClientJwksCollisionOnce() {
            OidcConfig oidc = OidcConfig.builder()
                    .logout(OidcConfig.Logout.builder().path("/bff/jwks").build()).build();

            List<ConfigError> errors = validator.validate(validGateway().oidc(oidc).build(), List.of(),
                    topologyWith());

            assertAll(
                    () -> assertEquals(1, errors.size(), () -> "one collision, one refusal, got: " + errors),
                    () -> assertEquals("/oidc/client_authentication/jwks_path", errors.getFirst().pointer()));
        }
    }

    /**
     * A matrix parameter in a path the gateway itself serves is refused under every security profile,
     * in the literal and in both percent-encoded spellings (ADR-0089).
     * <p>
     * The reason differs by profile and the refusal does not: under {@code strict} no spelling of such a
     * request passes the pre-route path check, so the endpoint would never be reached; under
     * {@code lenient} every spelling passes and reaches it, but the path is matched by exact equality
     * and a hop that strips path parameters would ask for another one. The {@code lenient} rows are the
     * ones a refusal that followed the gateway-wide profile would lose. What a request reaches is proven
     * on the request side, in {@code GatewayEdgeRouteBffWiringTest.NonCanonicalClientJwksPath}.
     * <p>
     * The suffixes are literals on purpose: each is one spelling the rule is about.
     */
    @Nested
    @DisplayName("A matrix parameter in a reserved path is refused under every profile")
    class MatrixParameterUnderEveryProfile {

        private static final String ORIGIN = "https://gateway.example.com";
        private static final String MATRIX_REFUSAL = "matrix parameter (';'";

        /** Every key that names a reserved path, by the pointer its refusal is reported on. */
        private static final List<String> POINTERS = List.of(
                "/oidc/redirect_uri",
                "/oidc/login/path",
                "/oidc/user_info/path",
                "/oidc/step_up/path",
                "/oidc/logout/path",
                "/oidc/logout/backchannel_path",
                "/oidc/logout/post_logout_redirect_uri",
                "/oidc/client_authentication/jwks_path");

        private GatewayConfig gatewayDeclaringEveryPathWith(String profile, String suffix) {
            OidcConfig oidc = OidcConfig.builder()
                    .redirectUri(ORIGIN + "/bff/callback" + suffix)
                    .login(new OidcConfig.Login("/bff/login" + suffix, null))
                    .userInfo(new OidcConfig.UserInfo("/bff/session" + suffix, List.of(), List.of()))
                    .stepUp(new OidcConfig.StepUp("/bff/step-up" + suffix))
                    .logout(OidcConfig.Logout.builder()
                            .path("/bff/logout" + suffix)
                            .backchannelPath("/bff/backchannel" + suffix)
                            .postLogoutRedirectUri(ORIGIN + "/bff/logged-out" + suffix)
                            .build())
                    .clientAuthentication(OidcConfig.ClientAuthenticationSettings.builder()
                            .jwksPath("/bff/jwks" + suffix).build())
                    .build();
            return validGateway().oidc(oidc)
                    .securityDefaults(SecurityDefaultsConfig.builder().profile(profile).build()).build();
        }

        @ParameterizedTest(name = "profile {0}, suffix {1}")
        @CsvSource({
                "strict,;x",
                "strict,%3Bx",
                "strict,%3bx",
                "lenient,;x",
                "lenient,%3Bx",
                "lenient,%3bx"})
        @DisplayName("Should refuse the ';' at the pointer of every reserved-path key, naming the matrix parameter")
        void shouldRefuseAMatrixParameterInEveryReservedPath(String profile, String suffix) {
            List<ConfigError> errors = validator.validate(gatewayDeclaringEveryPathWith(profile, suffix), List.of(),
                    topologyWith());

            assertAll(profile + " " + suffix, POINTERS.stream().<Executable>map(pointer -> () -> {
                List<String> refusals = errors.stream()
                        .filter(error -> pointer.equals(error.pointer()))
                        .map(ConfigError::message)
                        .filter(message -> message.contains(MATRIX_REFUSAL))
                        .toList();
                assertEquals(1, refusals.size(), () -> "exactly one matrix-parameter refusal at " + pointer
                        + ", got: " + errors);
                assertFalse(refusals.getFirst().contains("MATRIX_PARAMETER_DETECTED"),
                        () -> "the refusal names the construct, not the library's failure type: " + refusals);
            }));
        }

        @ParameterizedTest(name = "profile {0}")
        @ValueSource(strings = {"strict", "lenient"})
        @DisplayName("Should admit the same keys without the ';' (matched control)")
        void shouldAdmitTheSameKeysWithoutAMatrixParameter(String profile) {
            List<ConfigError> errors = validator.validate(gatewayDeclaringEveryPathWith(profile, ""), List.of(),
                    topologyWith());

            assertEquals(List.of(), errors.stream().filter(error -> POINTERS.contains(error.pointer())).toList(),
                    "the refusals above are about the ';', not about declaring the keys");
        }
    }
}
