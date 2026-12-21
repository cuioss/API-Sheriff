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

import static de.cuioss.sheriff.gateway.testsupport.ConfigFixtures.issuer;
import static de.cuioss.sheriff.gateway.testsupport.ConfigFixtures.issuerName;
import static de.cuioss.sheriff.gateway.testsupport.ValidationAsserts.assertSingleRefusal;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;


import de.cuioss.sheriff.gateway.config.load.ConfigError;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.IssuerConfig;
import de.cuioss.sheriff.gateway.config.model.ResolvedTopology;
import de.cuioss.sheriff.gateway.config.model.TokenValidationConfig;
import de.cuioss.sheriff.gateway.config.validation.ConfigValidator;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for the {@link TokenValidationRules} rule the {@link ConfigValidator} runs that refuses an unusable
 * {@code token_validation.issuers[].jwks.allowed_egress_hosts} entry of an {@code http}-sourced issuer:
 * a blank or whitespace-only entry, a {@code host:port} entry, and every other entry the egress guard's
 * shape check refuses.
 * <p>
 * Every case drives the full default validator, so a rule dropped from its registration fails here as
 * surely as a rule whose body is removed. Errors are filtered to the allowlist pointers, because the
 * fixtures are deliberately minimal and other rules may report unrelated gaps in them. The entries are
 * literals on purpose: each is a specific shape the rule exists to refuse or to admit, so the exact
 * string is the contract under test. Every refusal has a matched admission that differs from it only in
 * the entry's shape, so the refusal is attributable to that shape.
 */
@EnableGeneratorController
@DisplayName("ConfigValidator — jwks.allowed_egress_hosts entry shape")
class TokenValidationRulesJwksEgressTest {

    private static final String GATEWAY_FILE = "gateway.yaml";
    private static final String POINTER_PREFIX = "/token_validation/issuers/";
    private static final String POINTER_SUFFIX = "/jwks/allowed_egress_hosts";
    private static final String HOST_EXACT = "host-exact";
    private static final String BLANK = "blank";

    private final ConfigValidator validator = new ConfigValidator();

    private static String pointer(int index) {
        return POINTER_PREFIX + index + POINTER_SUFFIX;
    }

    private static IssuerConfig httpIssuer(String name, List<String> allowedEgressHosts) {
        return issuer(name, IssuerConfig.Jwks.builder()
                .source("http")
                .url("https://idp.example/jwks")
                .allowedEgressHosts(allowedEgressHosts)
                .build());
    }

    private List<ConfigError> egressErrors(GatewayConfig gateway) {
        return validator.validate(gateway, List.of(), new ResolvedTopology(Map.of())).stream()
                .filter(error -> error.pointer().startsWith(POINTER_PREFIX) && error.pointer().endsWith(POINTER_SUFFIX))
                .toList();
    }

    private List<ConfigError> egressErrors(IssuerConfig... issuers) {
        return egressErrors(GatewayConfig.builder()
                .version(1)
                .tokenValidation(new TokenValidationConfig(List.of(issuers)))
                .build());
    }

    @Nested
    @DisplayName("a blank entry names no host")
    class BlankEntry {

        @ParameterizedTest(name = "refuses ''{0}''")
        @ValueSource(strings = {"", " ", "\t", "   \t  "})
        void refusesBlankOrWhitespaceOnlyEntry(String entry) {
            List<ConfigError> errors = egressErrors(httpIssuer(issuerName(), List.of(entry)));

            assertSingleRefusal(errors, GATEWAY_FILE, pointer(0), BLANK);
        }

        @Test
        @DisplayName("the same issuer declaring a bare host instead is admitted (matched control)")
        void admitsTheSameIssuerWithABareHost() {
            assertEquals(List.of(), egressErrors(httpIssuer(issuerName(), List.of("keycloak"))));
        }
    }

    @Nested
    @DisplayName("a host:port entry never matches the host-exact allowlist")
    class HostWithPort {

        @ParameterizedTest(name = "refuses {0}")
        @ValueSource(strings = {"keycloak:8443", "idp.example.com:443", "10.0.0.5:8443", "[fd00::1]:8443"})
        void refusesHostWithPort(String entry) {
            String name = issuerName();

            List<ConfigError> errors = egressErrors(httpIssuer(name, List.of(entry)));

            assertSingleRefusal(errors, GATEWAY_FILE, pointer(0), HOST_EXACT);
            String message = errors.getFirst().message();
            assertAll(
                    () -> assertTrue(message.contains(entry), () -> "the entry must be echoed: " + message),
                    () -> assertTrue(message.contains(name), () -> "the issuer must be named: " + message));
        }

        @ParameterizedTest(name = "admits {0}")
        @ValueSource(strings = {"keycloak", "idp.example.com", "10.0.0.5", "fd00::1", "::1", "[fd00::1]"})
        void admitsBareHost(String entry) {
            assertEquals(List.of(), egressErrors(httpIssuer(issuerName(), List.of(entry))));
        }

        /**
         * The entry carries a port and a CR/LF pair. The engine's shape check judges the characters
         * before the port, so the entry is refused for its control characters — still refused, still
         * under the host-exact remedy, and still echoed escaped.
         */
        @Test
        @DisplayName("a CR/LF-bearing entry is refused for its control characters and echoed escaped, never raw")
        void echoesControlCharactersEscaped() {
            List<ConfigError> errors = egressErrors(httpIssuer(issuerName(), List.of("keycloak\r\nforged:8443")));

            assertSingleRefusal(errors, GATEWAY_FILE, pointer(0), HOST_EXACT);
            String message = errors.getFirst().message();
            assertAll(
                    () -> assertTrue(message.contains("must not contain control characters"), message),
                    () -> assertTrue(message.contains("keycloak\\u000D\\u000Aforged:8443"),
                            () -> "the entry must be echoed with CR and LF escaped: " + message),
                    () -> assertFalse(message.contains("\r"), "no raw CR may reach the boot log"),
                    () -> assertFalse(message.contains("\n"), "no raw LF may reach the boot log"));
        }
    }

    /**
     * The refusal classes the egress guard's own shape check adds to the blank and {@code host:port}
     * entries the gateway refused before it adopted that check. Each refused entry has a matched twin
     * that differs from it only in the defect and is admitted, so the refusal is attributable to the
     * defect; each refusal names the engine's reason and closes with the host-exact remedy.
     */
    @Nested
    @DisplayName("every other entry the egress guard's shape check refuses")
    class EngineRefusalClasses {

        static Stream<Arguments> refusedEntries() {
            return Stream.of(
                    Arguments.of("a control character", "keycloak" + (char) 0x07, "must not contain control characters",
                            "keycloak"),
                    Arguments.of("inner whitespace", "key cloak", "must not contain whitespace", "keycloak"),
                    Arguments.of("a non-ASCII character", "kéycloak", "must contain ASCII characters only",
                            "keycloak"),
                    Arguments.of("a URL", "https://keycloak", "must be a bare host, not a URL", "keycloak"),
                    Arguments.of("user-info", "admin@keycloak", "must be a bare host, not a URL", "keycloak"),
                    Arguments.of("a non-numeric port", "keycloak:https", "must be a bare host without a port",
                            "keycloak"),
                    Arguments.of("an unterminated IPv6 literal", "[fd00::1", "is not a valid IPv6 literal",
                            "[fd00::1]"),
                    Arguments.of("a label starting with a hyphen", "-keycloak",
                            "is not a valid host name or IPv4 literal", "keycloak"),
                    Arguments.of("an IPv4 octet above 255", "10.0.0.256",
                            "is not a valid host name or IPv4 literal", "10.0.0.255"));
        }

        @ParameterizedTest(name = "refuses {0}")
        @MethodSource("refusedEntries")
        void refusesTheEntry(String defect, String entry, String engineReason, String admittedTwin) {
            List<ConfigError> errors = egressErrors(httpIssuer(issuerName(), List.of(entry)));

            assertSingleRefusal(errors, GATEWAY_FILE, pointer(0), engineReason);
            String message = errors.getFirst().message();
            assertAll("the refusal of " + defect,
                    () -> assertTrue(message.contains(HOST_EXACT), message),
                    () -> assertTrue(message.contains("declare the bare host"), message));
        }

        @ParameterizedTest(name = "admits the twin of {0}")
        @MethodSource("refusedEntries")
        void admitsTheMatchedTwin(String defect, String entry, String engineReason, String admittedTwin) {
            assertEquals(List.of(), egressErrors(httpIssuer(issuerName(), List.of(admittedTwin))),
                    "the entry without " + defect + " is admitted");
        }
    }

    @Nested
    @DisplayName("scope — only http issuers' declared entries are inspected, every violation in one pass")
    class Scope {

        private static final List<String> UNUSABLE = List.of("", "keycloak:8443");

        @Test
        @DisplayName("a file issuer's list is not inspected")
        void fileIssuerIsNotInspected() {
            IssuerConfig fileIssuer = issuer(issuerName(), IssuerConfig.Jwks.builder()
                    .source("file")
                    .file("/etc/sheriff/jwks.json")
                    .allowedEgressHosts(UNUSABLE)
                    .build());

            assertEquals(List.of(), egressErrors(fileIssuer));
        }

        @Test
        @DisplayName("the same list on an http issuer is refused entry by entry (matched control)")
        void httpIssuerWithTheSameListIsRefused() {
            List<ConfigError> errors = egressErrors(httpIssuer(issuerName(), UNUSABLE));

            assertEquals(List.of(pointer(0), pointer(0)), errors.stream().map(ConfigError::pointer).toList(),
                    errors::toString);
        }

        @Test
        @DisplayName("an absent list is admitted — the allowance is derived from jwks.url")
        void absentListIsAdmitted() {
            IssuerConfig withoutList = issuer(issuerName(), IssuerConfig.Jwks.builder()
                    .source("http")
                    .url("https://idp.example/jwks")
                    .build());

            assertEquals(List.of(), egressErrors(withoutList));
        }

        @Test
        @DisplayName("an issuer without a jwks block and an absent token_validation block are skipped")
        void missingBlocksAreSkipped() {
            IssuerConfig withoutJwks = IssuerConfig.builder().name(issuerName()).issuer("https://idp.example").build();

            assertAll(
                    () -> assertEquals(List.of(), egressErrors(withoutJwks)),
                    () -> assertEquals(List.of(), egressErrors(GatewayConfig.builder().version(1).build())));
        }

        @Test
        @DisplayName("violations across two issuers are all reported in one pass")
        void collectsEveryViolationAcrossIssuers() {
            IssuerConfig first = httpIssuer(issuerName(), List.of(" ", "keycloak"));
            IssuerConfig second = httpIssuer(issuerName(), List.of("keycloak:8443", "idp.example.com", "[fd00::1]:8443"));

            List<ConfigError> errors = egressErrors(first, second);

            assertEquals(List.of(pointer(0), pointer(1), pointer(1)),
                    errors.stream().map(ConfigError::pointer).toList(), errors::toString);
        }
    }
}
