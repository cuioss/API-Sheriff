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
package de.cuioss.sheriff.gateway.config.load;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;


import de.cuioss.sheriff.gateway.config.model.AccessLevel;
import de.cuioss.sheriff.gateway.config.model.AnchorConfig;
import de.cuioss.sheriff.gateway.config.model.AnchorType;
import de.cuioss.sheriff.gateway.config.model.CatalogConfig;
import de.cuioss.sheriff.gateway.config.model.CookieAllow;
import de.cuioss.sheriff.gateway.config.model.CookiesConfig;
import de.cuioss.sheriff.gateway.config.model.EgressTlsConfig;
import de.cuioss.sheriff.gateway.config.model.EndpointConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.IssuerConfig;
import de.cuioss.sheriff.gateway.config.model.MatchConfig;
import de.cuioss.sheriff.gateway.config.model.OidcConfig;
import de.cuioss.sheriff.gateway.config.model.PortalConfig;
import de.cuioss.sheriff.gateway.config.model.Protocol;
import de.cuioss.sheriff.gateway.config.model.RedirectConfig;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.RouteConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityDefaultsConfig;
import de.cuioss.sheriff.gateway.config.model.ThreatClassificationConfig;
import de.cuioss.sheriff.gateway.config.model.UpstreamDefaultsConfig;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link ConfigLoader}: binding a valid {@code gateway.yaml} (including
 * secret resolution and the flattened {@code upstream_defaults} block), endpoint
 * binding with the {@code enabled} default, and the aggregated, path-annotated error
 * reporting for schema violations, missing secrets, and a missing gateway file, and the
 * name-only reporting of unset and defaulted placeholders.
 */
@EnableGeneratorController
class ConfigLoaderTest {

    /**
     * The operator-facing sentence {@code gateway.schema.json} attaches to the always-failing
     * {@code management.port} subschema through the {@code errorMessage} extension. Copied verbatim
     * from the schema — the point of the assertion is that the schema's own sentence, not a generic
     * unknown-key message, reaches the operator.
     */
    private static final String MANAGEMENT_PORT_REJECTION =
            "the management port is deployment-bound and is not settable in gateway.yaml: "
                    + "set quarkus.management.port (environment QUARKUS_MANAGEMENT_PORT, default 9000) "
                    + "instead — see ADR-0025";

    /**
     * Mirrors the loader's private {@code MAX_CONFIG_FILE_BYTES}. The value is pinned from both
     * directions rather than by widening the constant's visibility:
     * {@link #bindsAConfigFileExactlyAtTheByteCap} fails if the loader's cap ever drops below this
     * number, and {@link #rejectsAConfigFileOneByteOverTheByteCap} fails if it ever rises above it.
     */
    private static final int MAX_CONFIG_FILE_BYTES = 512 * 1024;

    /** The sink of a test that asserts the bound model or the errors, not the applied defaults. */
    private static final Consumer<DefaultedPlaceholder> IGNORE_DEFAULTED = defaulted -> {
        // Applied in-file defaults are not what these tests assert.
    };

    @TempDir
    Path configDir;

    private ConfigLoader loader(Map<String, String> environment) {
        return new ConfigLoader(configDir, new EnvSecretResolver(environment::get));
    }

    private void copyFixtureAs(String resource, String relativeTarget) throws IOException {
        Path target = configDir.resolve(relativeTarget);
        Files.createDirectories(target.getParent());
        try (InputStream in = getClass().getResourceAsStream(resource)) {
            assertNotNull(in, "fixture not on classpath: " + resource);
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void writeConfig(String relativeTarget, String content) throws IOException {
        Path target = configDir.resolve(relativeTarget);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content);
    }

    /**
     * Builds a {@code gateway.yaml}-shaped document of exactly {@code totalBytes} bytes by padding a
     * YAML comment. A comment contributes no keys, so the padding cannot perturb schema validation or
     * binding — only the document's size. The text is pure ASCII, so its character count is its UTF-8
     * byte count. Under the cap the document binds; over it, size is the only thing about it that is
     * ever examined.
     */
    private static String configDocumentOfExactly(int totalBytes) {
        String head = "version: 1\n# ";
        int padding = totalBytes - head.length() - 1;
        assertTrue(padding > 0, "requested size is too small to hold the padded document");
        return head + "x".repeat(padding) + "\n";
    }

    @Test
    void bindsValidGatewayConfigAndResolvesSecrets() throws Exception {
        copyFixtureAs("/config/valid/gateway.yaml", "gateway.yaml");

        ConfigLoader.LoadedConfig loaded = loader(Map.of("OIDC_CLIENT_SECRET", "s3cr3t")).load(IGNORE_DEFAULTED);

        GatewayConfig gateway = loaded.gateway();
        assertEquals(1, gateway.version());
        assertEquals(List.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE),
                gateway.allowedMethods());
        assertEquals("1.3", gateway.tls().minVersion());
        assertEquals(List.of("TLS_AES_256_GCM_SHA384", "TLS_CHACHA20_POLY1305_SHA256"),
                gateway.tls().cipherSuites(),
                "the neutral tls.cipher_suites allowlist must bind from gateway.yaml");
        assertEquals(List.of("h2", "http/1.1"), gateway.tls().alpn());
        assertEquals(UpstreamDefaultsConfig.builder().retryEnabled(true).notModifiedEnabled(false).build(), gateway.upstreamDefaults());
        assertEquals("s3cr3t", gateway.oidc().clientSecret());
        assertNotNull(gateway.oidc().senderConstraint(), "the sender_constraint block must bind from gateway.yaml");
        assertEquals("/etc/sheriff/keys/dpop.pem", gateway.oidc().senderConstraint().keyFile(),
                "sender_constraint.key_file is a location, bound as written and never resolved as a secret");
        assertEquals(1, gateway.tokenValidation().issuers().size());
        assertEquals("primary", gateway.tokenValidation().issuers().getFirst().name());
        assertTrue(loaded.endpoints().isEmpty());
    }

    /** A server-mode {@code oidc} block whose {@code session} block ends with {@code sessionMember}. */
    private static String gatewayWithSessionMember(String sessionMember) {
        return """
                version: 1
                oidc:
                  issuer: "https://issuer.example.com"
                  client_id: "sheriff"
                  client_secret: "${OIDC_CLIENT_SECRET}"
                  scopes: ["openid"]
                  redirect_uri: "https://gw.example.com/callback"
                  session:
                    mode: "server"
                    %s
                """.formatted(sessionMember);
    }

    @Test
    void bindsTheDeclaredPerSubjectSessionBound() throws Exception {
        writeConfig("gateway.yaml", gatewayWithSessionMember("max_sessions_per_subject: 2"));

        GatewayConfig gateway = loader(Map.of("OIDC_CLIENT_SECRET", "s3cr3t")).load(IGNORE_DEFAULTED).gateway();

        assertEquals(2, gateway.oidc().session().maxSessionsPerSubject(),
                "oidc.session.max_sessions_per_subject binds to the session model");
        assertEquals(2, gateway.oidc().session().effectiveMaxSessionsPerSubject(),
                "and is the bound the model resolves");
    }

    @Test
    void leavesAnOmittedPerSubjectSessionBoundAbsentAndResolvesTheDefault() throws Exception {
        writeConfig("gateway.yaml", gatewayWithSessionMember("max_sessions: 10000"));

        GatewayConfig gateway = loader(Map.of("OIDC_CLIENT_SECRET", "s3cr3t")).load(IGNORE_DEFAULTED).gateway();

        assertNull(gateway.oidc().session().maxSessionsPerSubject(),
                "control: nothing is bound when the key is not declared");
        assertEquals(10, gateway.oidc().session().effectiveMaxSessionsPerSubject(),
                "the omitted key resolves to the default of ten");
    }

    @ParameterizedTest
    @ValueSource(strings = {"max_sessions_per_subject: 0", "max_sessions_per_subject: -1",
            "max_sessions_per_subject: \"2\"", "max_sessions_per_subject: 1.5"})
    void schemaRefusesAPerSubjectSessionBoundThatIsNotAPositiveInteger(String sessionMember) throws Exception {
        writeConfig("gateway.yaml", gatewayWithSessionMember(sessionMember));

        ConfigLoader loader = loader(Map.of("OIDC_CLIENT_SECRET", "s3cr3t"));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> error.pointer().contains("max_sessions_per_subject")),
                () -> "expected an error pointing at the key, got: " + exception.errors());
    }

    /**
     * The {@code threat_classification} block through the schema-validating loader: a declared block
     * binds member for member, an omitted one stays absent, and the schema refuses an unknown key inside
     * the block or its {@code weights} and a negative weight.
     */
    @Nested
    class ThreatClassificationBlock {

        private static String gatewayWithThreatClassification(String block) {
            return """
                    version: 1
                    threat_classification:
                    %s
                    """.formatted(block.indent(2).stripTrailing());
        }

        @Test
        void bindsADeclaredBlockMemberForMember() throws Exception {
            writeConfig("gateway.yaml", gatewayWithThreatClassification("""
                    enabled: true
                    threshold: 40
                    window_seconds: 120
                    weights:
                      input_validation: 8
                      routing: 0
                      authentication: 3
                      authorization: 4
                      recon_trip: 20
                    """));

            GatewayConfig gateway = loader(Map.of()).load(IGNORE_DEFAULTED).gateway();

            assertEquals(new ThreatClassificationConfig(true, 40, 120,
                            new ThreatClassificationConfig.Weights(8, 0, 3, 4, 20)), gateway.threatClassification(),
                    "every snake_case key binds to its record component");
        }

        @Test
        void leavesAnOmittedBlockAbsentAndAPartialBlockToItsDefaults() throws Exception {
            writeConfig("gateway.yaml", "version: 1\n");
            GatewayConfig omitted = loader(Map.of()).load(IGNORE_DEFAULTED).gateway();
            writeConfig("gateway.yaml", gatewayWithThreatClassification("""
                    weights:
                      input_validation: 25
                    """));
            GatewayConfig partial = loader(Map.of()).load(IGNORE_DEFAULTED).gateway();

            assertAll(
                    () -> assertNull(omitted.threatClassification(), "control: nothing binds when undeclared"),
                    () -> assertEquals(25, partial.threatClassification().effectiveWeights().effectiveInputValidation()),
                    () -> assertEquals(ThreatClassificationConfig.Weights.DEFAULT_RECON_TRIP,
                            partial.threatClassification().effectiveWeights().effectiveReconTrip(),
                            "an omitted weight resolves to its default"),
                    () -> assertEquals(ThreatClassificationConfig.DEFAULT_THRESHOLD,
                            partial.threatClassification().effectiveThreshold()));
        }

        @ParameterizedTest
        @ValueSource(strings = {"action: block", "rate_limiting: 5", "upstream: 1",
                "weights:\n  rate_limiting: 5", "weights:\n  upstream: 1", "weights:\n  configuration: 1"})
        void schemaRefusesAnUnknownKey(String block) throws Exception {
            writeConfig("gateway.yaml", gatewayWithThreatClassification(block));

            ConfigLoader loader = loader(Map.of());
            ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

            assertTrue(exception.errors().stream()
                            .anyMatch(error -> error.pointer().contains("threat_classification")),
                    () -> "expected an error inside the threat_classification block, got: " + exception.errors());
        }

        @ParameterizedTest
        @ValueSource(strings = {"input_validation", "routing", "authentication", "authorization", "recon_trip"})
        void schemaRefusesANegativeWeight(String member) throws Exception {
            writeConfig("gateway.yaml", gatewayWithThreatClassification("weights:\n  " + member + ": -1"));

            ConfigLoader loader = loader(Map.of());
            ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

            assertTrue(exception.errors().stream().anyMatch(error -> error.pointer().contains(member)),
                    () -> "expected an error pointing at weights." + member + ", got: " + exception.errors());
        }

        @ParameterizedTest
        @ValueSource(strings = {"threshold: 0", "window_seconds: 0"})
        void schemaRefusesAThresholdOrWindowBelowOne(String member) throws Exception {
            writeConfig("gateway.yaml", gatewayWithThreatClassification(member));

            ConfigLoader loader = loader(Map.of());
            ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

            String key = member.substring(0, member.indexOf(':'));
            assertTrue(exception.errors().stream().anyMatch(error -> error.pointer().contains(key)),
                    () -> "expected an error pointing at " + key + ", got: " + exception.errors());
        }
    }

    /**
     * The {@code cookies} block through the schema-validating loader: the scalar and the list form of
     * {@code allow} at every scope, a {@code ${VAR}} supplying the scalar, and the refusal of a
     * declared {@code allow: []}.
     */
    @Nested
    class CookiesBlock {

        private static String endpointWithCookies(String endpointCookies, String routeCookies) {
            return """
                    endpoint:
                      id: app
                      base_url: APP
                      auth: { require: none }
                      cookies: %s
                      routes:
                        - id: proxied
                          match: { path_prefix: /app }
                          cookies: %s
                    """.formatted(endpointCookies, routeCookies);
        }

        @Test
        void bindsTheScalarAndTheListFormAtEveryScope() throws Exception {
            writeConfig("gateway.yaml", """
                    version: 1
                    cookies: { allow: none }
                    anchors:
                      api:
                        path_prefix: /api
                        type: proxy
                        access: public
                        cookies: { allow: all, same_origin_check: false }
                    """);
            writeConfig("endpoints/app.yaml", endpointWithCookies("{ allow: [theme, app_session] }",
                    "{ allow: [all], additional_origins: [\"https://app.example.com\"] }"));

            ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

            EndpointConfig endpoint = loaded.endpoints().getFirst();
            assertAll("each scope binds its own block",
                    () -> assertEquals(CookiesConfig.NONE, loaded.gateway().cookies()),
                    () -> assertEquals(new CookiesConfig(CookieAllow.ALL, false, null),
                            loaded.gateway().anchors().get("api").cookies()),
                    () -> assertEquals(new CookieAllow.Named(List.of("theme", "app_session")),
                            endpoint.cookies().allow()),
                    () -> assertEquals(new CookiesConfig(new CookieAllow.Named(List.of("all")), null,
                                    List.of("https://app.example.com")), endpoint.routes().getFirst().cookies(),
                            "[all] is the cookie named all"));
        }

        @Test
        void bindsAScalarSuppliedByAPlaceholder() throws Exception {
            writeConfig("gateway.yaml", "version: 1\ncookies: { allow: \"${GATEWAY_COOKIES}\" }\n");

            GatewayConfig gateway = loader(Map.of("GATEWAY_COOKIES", "none")).load(IGNORE_DEFAULTED).gateway();

            assertEquals(CookiesConfig.NONE, gateway.cookies(), "a resolved scalar binds to its mode");
        }

        @Test
        void refusesADeclaredEmptyAllowList() throws Exception {
            writeConfig("gateway.yaml", "version: 1\n");
            writeConfig("endpoints/app.yaml", endpointWithCookies("{ allow: [] }", "{ allow: none }"));

            ConfigLoader loader = loader(Map.of());
            ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

            assertTrue(exception.errors().stream().anyMatch(error -> "endpoints/app.yaml".equals(error.file())
                            && error.pointer().contains("/endpoint/cookies/allow")),
                    () -> "an empty list names no cookie and is refused at load, got: " + exception.errors());
        }

        @ParameterizedTest
        @ValueSource(strings = {"{ allow: some }", "{ same_origin_check: true }", "{ allow: none, extra: 1 }",
                "{ allow: [1] }"})
        void refusesAMalformedBlockAtLoad(String cookies) throws Exception {
            writeConfig("gateway.yaml", "version: 1\ncookies: " + cookies + "\n");

            ConfigLoader loader = loader(Map.of());

            assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));
        }
    }

    /**
     * The per-route {@code keep_identity_headers} scalar through the schema-validating loader: a
     * declared boolean binds onto the route, an omitted key stays absent, and a non-boolean value is
     * refused by the endpoint schema.
     */
    @Nested
    class KeepIdentityHeaders {

        private static String endpointWithRouteMember(String routeMember) {
            return """
                    endpoint:
                      id: app
                      base_url: APP
                      auth: { require: none }
                      routes:
                        - id: proxied
                          match: { path_prefix: /app }
                          %s
                    """.formatted(routeMember);
        }

        @Test
        void bindsADeclaredTrue() throws Exception {
            writeConfig("gateway.yaml", "version: 1\n");
            writeConfig("endpoints/app.yaml", endpointWithRouteMember("keep_identity_headers: true"));

            RouteConfig route = loader(Map.of()).load(IGNORE_DEFAULTED).endpoints().getFirst().routes().getFirst();

            assertEquals(Boolean.TRUE, route.keepIdentityHeaders(),
                    "keep_identity_headers binds through the SNAKE_CASE strategy onto the route record");
        }

        @Test
        void leavesAnOmittedKeyAbsent() throws Exception {
            writeConfig("gateway.yaml", "version: 1\n");
            writeConfig("endpoints/app.yaml", endpointWithRouteMember("protocol: http"));

            RouteConfig route = loader(Map.of()).load(IGNORE_DEFAULTED).endpoints().getFirst().routes().getFirst();

            assertNull(route.keepIdentityHeaders(), "control: nothing is bound when the key is not declared");
        }

        @ParameterizedTest
        @ValueSource(strings = {"keep_identity_headers: \"true\"", "keep_identity_headers: 1",
                "keep_identity_headers: [true]"})
        void schemaRefusesANonBooleanValue(String routeMember) throws Exception {
            writeConfig("gateway.yaml", "version: 1\n");
            writeConfig("endpoints/app.yaml", endpointWithRouteMember(routeMember));

            ConfigLoader loader = loader(Map.of());
            ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

            assertTrue(exception.errors().stream().anyMatch(error -> "endpoints/app.yaml".equals(error.file())
                            && error.pointer().contains("keep_identity_headers")),
                    () -> "expected a schema error pointing at the key, got: " + exception.errors());
        }
    }

    /** One {@code http} issuer whose {@code jwks} block ends with {@code jwksMembers}. */
    private static String gatewayWithJwksMembers(String jwksMembers) {
        return """
                version: 1
                token_validation:
                  issuers:
                    - name: "primary"
                      issuer: "https://issuer.example.com"
                      jwks:
                        source: "http"
                        url: "https://issuer.example.com/jwks"
                %s
                """.formatted(jwksMembers.indent(8).stripTrailing());
    }

    @Test
    void bindsTheThreeDeclaredJwksRefreshKeys() throws Exception {
        writeConfig("gateway.yaml", gatewayWithJwksMembers("""
                refresh_interval_seconds: 900
                key_rotation_grace_period_seconds: 120
                unknown_kid_refresh_window_seconds: 15
                """));

        IssuerConfig.Jwks jwks = loader(Map.of()).load(IGNORE_DEFAULTED).gateway().tokenValidation().issuers()
                .getFirst().jwks();

        assertAll("each snake-case key binds to its own component",
                () -> assertEquals(900, jwks.refreshIntervalSeconds()),
                () -> assertEquals(120, jwks.keyRotationGracePeriodSeconds()),
                () -> assertEquals(15, jwks.unknownKidRefreshWindowSeconds()));
    }

    @Test
    void leavesTheOmittedJwksRefreshKeysAbsent() throws Exception {
        writeConfig("gateway.yaml", gatewayWithJwksMembers("allowed_egress_hosts: [\"issuer.example.com\"]"));

        IssuerConfig.Jwks jwks = loader(Map.of()).load(IGNORE_DEFAULTED).gateway().tokenValidation().issuers()
                .getFirst().jwks();

        assertAll("control: nothing is bound when a key is not declared",
                () -> assertNull(jwks.refreshIntervalSeconds()),
                () -> assertNull(jwks.keyRotationGracePeriodSeconds()),
                () -> assertNull(jwks.unknownKidRefreshWindowSeconds()));
    }

    /**
     * An endpoint document whose {@code endpoint} block ends with {@code endpointMembers}, carrying
     * one plain route.
     */
    private static String endpointWithMembers(String endpointMembers) {
        return """
                endpoint:
                  id: "orders"
                  base_url: "ORDERS"
                  auth: { require: "none" }
                %s
                  routes:
                    - id: "orders-read"
                      match: { path_prefix: "/orders" }
                """.formatted(endpointMembers.indent(2).stripTrailing());
    }

    @Test
    void bindsEndpointLevelSecurityFilterAndForwardBlocks() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/orders.yaml", endpointWithMembers("""
                security_filter:
                  profile: "lenient"
                  max_body_bytes: 4096
                forward:
                  headers_allow: ["Accept"]
                  query_deny: ["debug"]
                """));

        EndpointConfig endpoint = loader(Map.of()).load(IGNORE_DEFAULTED).endpoints().getFirst();

        assertAll("both endpoint-level blocks bind",
                () -> assertNotNull(endpoint.securityFilter(), "endpoint security_filter binds"),
                () -> assertEquals("lenient", endpoint.securityFilter().profile()),
                () -> assertEquals(4096, endpoint.securityFilter().maxBodyBytes()),
                () -> assertNotNull(endpoint.forward(), "endpoint forward binds"),
                () -> assertEquals(List.of("Accept"), endpoint.forward().headersAllow()),
                () -> assertEquals(List.of("debug"), endpoint.forward().queryDeny()),
                () -> assertNull(endpoint.forward().headersDeny(), "an undeclared list stays absent"));
    }

    @Test
    void leavesUndeclaredEndpointLevelSecurityFilterAndForwardAbsent() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/orders.yaml", endpointWithMembers("enabled: true"));

        EndpointConfig endpoint = loader(Map.of()).load(IGNORE_DEFAULTED).endpoints().getFirst();

        assertAll("control: nothing is bound when neither block is declared",
                () -> assertNull(endpoint.securityFilter()),
                () -> assertNull(endpoint.forward()));
    }

    @Test
    void reportsMissingEnvSecretWithPointer() throws Exception {
        copyFixtureAs("/config/valid/gateway.yaml", "gateway.yaml");

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> error.pointer().contains("client_secret")
                                && error.message().contains("OIDC_CLIENT_SECRET")),
                () -> "expected a pointer-annotated missing-secret error, got: " + exception.errors());
    }

    @Test
    void aggregatesSchemaErrorsWithPathAnnotation() throws Exception {
        copyFixtureAs("/config/invalid/unknown-key.yaml", "gateway.yaml");

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertFalse(exception.errors().isEmpty());
        assertTrue(exception.errors().stream().allMatch(error -> "gateway.yaml".equals(error.file())));
        assertTrue(exception.errors().stream().anyMatch(error -> error.pointer().contains("min_version")),
                () -> "expected a path-annotated enum violation, got: " + exception.errors());
    }

    @Test
    void reportsMissingGatewayFile() {
        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && error.message().contains("not found")),
                () -> "expected a missing-file error, got: " + exception.errors());
    }

    @Test
    void bindsEndpointApplyingEnabledDefaultAndFlattenedUpstreamDefaults() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/orders.yaml", """
                endpoint:
                  id: orders
                  base_url: ORDERS
                  auth:
                    require: session
                    token_relay: false
                  scopes: ["orders.read", "orders.write"]
                  allowed_methods: ["GET", "POST"]
                  upstream_defaults:
                    retry:
                      enabled: false
                    not_modified:
                      enabled: true
                  routes:
                    - id: orders-read
                      protocol: http
                      match:
                        path_prefix: /orders
                        methods: ["GET"]
                      auth:
                        require: bearer
                      upstream:
                        path: /v1/orders
                        retry:
                          enabled: true
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertEquals(1, loaded.endpoints().size());
        EndpointConfig endpoint = loaded.endpoints().getFirst();
        assertEquals("orders", endpoint.id());
        assertTrue(endpoint.enabled(), "an endpoint omitting 'enabled' defaults to enabled");
        assertEquals(List.of(HttpMethod.GET, HttpMethod.POST), endpoint.allowedMethods());
        assertEquals(UpstreamDefaultsConfig.builder().retryEnabled(false).notModifiedEnabled(true).build(), endpoint.upstreamDefaults());
        assertEquals(List.of("orders.read", "orders.write"), endpoint.scopes(),
                "endpoint.scopes must bind outside the auth block");
        assertEquals(Boolean.FALSE, endpoint.auth().tokenRelay(), "a declared token_relay: false must bind");
        assertEquals(1, endpoint.routes().size());
        RouteConfig route = endpoint.routes().getFirst();
        assertEquals("orders-read", route.id());
        assertEquals(Protocol.HTTP, route.protocol());
        assertNull(route.auth().tokenRelay(), "an omitted token_relay binds as absent");
        assertEquals(Boolean.TRUE, route.upstream().retry().enabled(),
                "a declared upstream.retry.enabled: true must bind onto the route");
    }

    @Test
    void bindsDeclaredSessionFallbackAndLeavesAnOmittedKeyAbsent() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/orders.yaml", """
                endpoint:
                  id: orders
                  base_url: ORDERS
                  auth:
                    require: bearer
                    session_fallback: true
                  routes:
                    - id: orders-read
                      match:
                        path_prefix: /orders
                      auth:
                        require: bearer
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        EndpointConfig endpoint = loaded.endpoints().getFirst();
        RouteConfig route = endpoint.routes().getFirst();
        assertAll("session_fallback binds through the SNAKE_CASE strategy onto the auth record",
                () -> assertEquals(Boolean.TRUE, endpoint.auth().sessionFallback(),
                        "a declared session_fallback: true must bind"),
                () -> assertNull(route.auth().sessionFallback(), "an omitted session_fallback binds as absent"));
    }

    @Test
    void bindsOidcLoginDefaultReturnUrl() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  redirect_uri: https://gateway.example.com/callback
                  login:
                    path: /auth/login
                    default_return_url: /app/home?tab=overview
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertEquals("/app/home?tab=overview", loaded.gateway().oidc().login().defaultReturnUrl());
    }

    @Test
    void omittedOidcLoginDefaultReturnUrlBindsAsAbsent() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  login:
                    path: /auth/login
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertNull(loaded.gateway().oidc().login().defaultReturnUrl());
    }

    @Test
    void omittedEndpointScopesBindToEmptyList() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/orders.yaml", """
                endpoint:
                  id: orders
                  base_url: ORDERS
                  auth:
                    require: bearer
                  routes:
                    - id: orders-read
                      match:
                        path_prefix: /orders
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertEquals(List.of(), loaded.endpoints().getFirst().scopes());
    }

    /**
     * One case per {@code endpoints/orders.yaml} document the bundled endpoint schema must refuse,
     * each carrying the JSON pointer the refusal has to name. The cases share a byte-identical body
     * -- a bare {@code gateway.yaml}, the endpoint document, a collected refusal at a pointer -- so
     * they are one parameterized test; each case's own reason is recorded at its row. The gateway-level
     * counterpart is {@link #refusedGatewayBlocks()}.
     *
     * @return (case description, {@code endpoints/orders.yaml} text, the full JSON pointer prefix the
     *         refusal starts with)
     */
    static Stream<Arguments> refusedEndpointDocuments() {
        return Stream.of(
                // required_scopes is removed, not renamed: the scopes a route needs are now declared
                // additively by endpoint.scopes, outside auth. A lingering declaration must fail the
                // boot rather than parse and act nowhere.
                Arguments.of("a removed required_scopes key in the endpoint auth block",
                        """
                                endpoint:
                                  id: orders
                                  base_url: ORDERS
                                  auth:
                                    require: bearer
                                    required_scopes: ["orders.read"]
                                  routes:
                                    - id: orders-read
                                      match:
                                        path_prefix: /orders
                                """,
                        "/endpoint/auth"),
                // session_fallback is a boolean: a non-boolean value is refused by the schema rather
                // than coerced, so an operator typo can never silently select a posture.
                Arguments.of("a non-boolean session_fallback in the endpoint auth block",
                        """
                                endpoint:
                                  id: orders
                                  base_url: ORDERS
                                  auth:
                                    require: bearer
                                    session_fallback: sometimes
                                  routes:
                                    - id: orders-read
                                      match:
                                        path_prefix: /orders
                                """,
                        "/endpoint/auth/session_fallback"),
                // upstream.circuit_breaker is removed, not renamed: no code ever read it, and the
                // breaker in front of an upstream is the gateway's fixed policy (ADR-0064). A lingering
                // declaration must fail the boot rather than parse and act nowhere — this row is what
                // keeps the key from coming back inert.
                Arguments.of("a removed circuit_breaker block in a route's upstream block",
                        """
                                endpoint:
                                  id: orders
                                  base_url: ORDERS
                                  auth:
                                    require: bearer
                                  routes:
                                    - id: orders-read
                                      match:
                                        path_prefix: /orders
                                      upstream:
                                        path: /v1/orders
                                        circuit_breaker:
                                          failures: 5
                                          reset_ms: 30000
                                """,
                        "/endpoint/routes/0/upstream"),
                // upstream.connect_timeout_ms and read_timeout_ms are removed, not renamed: no code ever
                // read them, and each attempt runs under the gateway's fixed upstream timeout
                // (ADR-0064). A lingering declaration must fail the boot rather than parse and act
                // nowhere — these rows are what keep the keys from coming back inert.
                Arguments.of("a removed connect_timeout_ms in a route's upstream block",
                        endpointWithUpstreamMembers("connect_timeout_ms: 2000"), "/endpoint/routes/0/upstream"),
                Arguments.of("a removed read_timeout_ms in a route's upstream block",
                        endpointWithUpstreamMembers("read_timeout_ms: 5000"), "/endpoint/routes/0/upstream"),
                // upstream.retry.max_attempts and idempotent_only are removed, not renamed: no code ever
                // read them, and a route that enables retry gets the gateway's fixed retry policy
                // (ADR-0064). A lingering declaration must fail the boot rather than parse and act
                // nowhere — these rows are what keep the keys from coming back inert. The still-valid
                // enabled: true beside each keeps the removed key the only possible cause of the refusal.
                Arguments.of("a removed max_attempts in a route's upstream retry block",
                        endpointWithUpstreamMembers("retry:\n  enabled: true\n  max_attempts: 3"),
                        "/endpoint/routes/0/upstream/retry"),
                Arguments.of("a removed idempotent_only in a route's upstream retry block",
                        endpointWithUpstreamMembers("retry:\n  enabled: true\n  idempotent_only: true"),
                        "/endpoint/routes/0/upstream/retry"),
                // AS-3: a matcher carries exactly one path form, so declaring both is refused at load.
                Arguments.of("a matcher declaring both path and path_prefix",
                        """
                                endpoint:
                                  id: orders
                                  base_url: ORDERS
                                  auth:
                                    require: none
                                  routes:
                                    - id: orders-read
                                      match:
                                        path_prefix: /orders
                                        path: /orders
                                """,
                        "/endpoint/routes/0/match"),
                // AS-3: the other half of "exactly one" -- a matcher naming no path form is refused too.
                Arguments.of("a matcher declaring neither path nor path_prefix",
                        """
                                endpoint:
                                  id: orders
                                  base_url: ORDERS
                                  auth:
                                    require: none
                                  routes:
                                    - id: orders-read
                                      match:
                                        methods: ["GET"]
                                """,
                        "/endpoint/routes/0/match"),
                // RFC 6749 section 3.3: a scope-token is printable ASCII without space, double quote
                // or backslash. The three excluded characters each fail the load at the item pointer.
                Arguments.of("an endpoint scope containing a space",
                        endpointDeclaringScope("\"orders read\""), "/endpoint/scopes/0"),
                Arguments.of("an endpoint scope containing a double quote",
                        endpointDeclaringScope("'orders\"read'"), "/endpoint/scopes/0"),
                Arguments.of("an endpoint scope containing a backslash",
                        endpointDeclaringScope("'orders\\read'"), "/endpoint/scopes/0"),
                Arguments.of("an unknown key in an endpoint security_filter",
                        endpointWithMembers("security_filter:\n  unknown_knob: 1\n"), "/endpoint/security_filter"),
                Arguments.of("an unknown key in an endpoint forward block",
                        endpointWithMembers("forward:\n  headers_permit: [\"Accept\"]\n"), "/endpoint/forward"),
                Arguments.of("an unknown endpoint security_filter profile",
                        endpointWithMembers("security_filter:\n  profile: \"permissive\"\n"),
                        "/endpoint/security_filter/profile"),
                // The route half of the three symmetric profile enum sites; the other two are rows of
                // refusedGatewayBlocks(), so a partial edit cannot leave one still accepting the dropped preset.
                Arguments.of("the dropped route security_filter profile 'default'",
                        endpointWithRouteProfile("default"), "/endpoint/routes/0/security_filter/profile"),
                Arguments.of("an unknown route security_filter profile",
                        endpointWithRouteProfile("bogus"), "/endpoint/routes/0/security_filter/profile"),
                // The redirect status value range is owned by the schema, so a status outside it is a boot
                // error at load, before any code rule runs.
                Arguments.of("redirect status 300", endpointWithRedirect("status: 300"),
                        "/endpoint/routes/0/redirect/status"),
                Arguments.of("redirect status 304", endpointWithRedirect("status: 304"),
                        "/endpoint/routes/0/redirect/status"),
                Arguments.of("redirect status 200", endpointWithRedirect("status: 200"),
                        "/endpoint/routes/0/redirect/status"),
                Arguments.of("redirect status 399", endpointWithRedirect("status: 399"),
                        "/endpoint/routes/0/redirect/status"),
                // An omitted status is refused rather than defaulted: permanence is an explicit operator choice.
                Arguments.of("a redirect omitting the mandatory status", endpointWithRedirect(""),
                        "/endpoint/routes/0/redirect"),
                Arguments.of("an unknown key inside the catalog block",
                        endpointWithCatalog("title: Orders\n      entry: /orders/\n      icon: cart.svg"),
                        "/endpoint/catalog"),
                Arguments.of("an absolute catalog entry", endpointWithCatalogEntry("https://evil.example/"),
                        "/endpoint/catalog/entry"),
                Arguments.of("a scheme-relative catalog entry", endpointWithCatalogEntry("//evil.example"),
                        "/endpoint/catalog/entry"),
                Arguments.of("a relative catalog entry", endpointWithCatalogEntry("orders"),
                        "/endpoint/catalog/entry"),
                Arguments.of("a backslash catalog entry", endpointWithCatalogEntry("'/\\\\evil.example'"),
                        "/endpoint/catalog/entry"),
                // The route id names the route in boot refusals and log records, so the schema holds it
                // to the endpoint id's shape. The trailing-line-feed row pins that the pattern's
                // terminator admits no line break after an otherwise well-shaped id.
                Arguments.of("a route id with an upper-case letter and an underscore",
                        endpointWithRouteId("Route_1"), "/endpoint/routes/0/id"),
                Arguments.of("a route id starting with a digit", endpointWithRouteId("1route"),
                        "/endpoint/routes/0/id"),
                Arguments.of("a route id ending in a line feed", endpointWithRouteId("\"orders-read\\n\""),
                        "/endpoint/routes/0/id"),
                Arguments.of("a route id carrying a line feed and a forged line",
                        endpointWithRouteId("\"orders-read\\nX-Forged: 1\""), "/endpoint/routes/0/id"),
                // The endpoint id carries the same terminator as the route id. The pointer alone cannot
                // tell the schema refusal from the name-equals-id one, which reports at /endpoint/id as
                // well; refusesAnEndpointIdEndingInALineFeedAtTheSchema pins which of the two refuses it.
                Arguments.of("an endpoint id ending in a line feed",
                        """
                                endpoint:
                                  id: "orders\\n"
                                  base_url: ORDERS
                                  auth:
                                    require: none
                                  routes:
                                    - id: orders-read
                                      match:
                                        path_prefix: /orders
                                """,
                        "/endpoint/id"));
    }

    /**
     * @param routeIdYaml the route's {@code id} as a YAML scalar, quoted as the case needs
     * @return an otherwise-valid {@code endpoints/orders.yaml} whose single route declares that id
     */
    private static String endpointWithRouteId(String routeIdYaml) {
        return """
                endpoint:
                  id: orders
                  base_url: ORDERS
                  auth:
                    require: none
                  routes:
                    - id: %s
                      match:
                        path_prefix: /orders
                """.formatted(routeIdYaml);
    }

    private static String endpointWithRouteProfile(String profile) {
        return """
                endpoint:
                  id: orders
                  base_url: ORDERS
                  auth:
                    require: none
                  routes:
                    - id: orders-read
                      match:
                        path_prefix: /orders
                      security_filter:
                        profile: %s
                """.formatted(profile);
    }

    /**
     * @param upstreamMembers further members of the route's {@code upstream} block, written at the
     *                        block's own indentation; continuation lines indent relative to it
     * @return an otherwise-valid bearer {@code endpoints/orders.yaml} whose single route's
     *         {@code upstream} block declares {@code path} followed by {@code upstreamMembers}
     */
    private static String endpointWithUpstreamMembers(String upstreamMembers) {
        return """
                endpoint:
                  id: orders
                  base_url: ORDERS
                  auth:
                    require: bearer
                  routes:
                    - id: orders-read
                      match:
                        path_prefix: /orders
                      upstream:
                        path: /v1/orders
                %s
                """.formatted(upstreamMembers.indent(8).stripTrailing());
    }

    /** A redirect route whose {@code redirect} block ends with {@code redirectMember}, which may be empty. */
    private static String endpointWithRedirect(String redirectMember) {
        return """
                endpoint:
                  id: orders
                  auth:
                    require: none
                  routes:
                    - id: orders-home
                      match:
                        path: /
                      redirect:
                        location: /home
                        %s
                """.formatted(redirectMember);
    }

    /** @param catalogMembers the members of the {@code catalog} block, each continuation line indented six */
    private static String endpointWithCatalog(String catalogMembers) {
        return CATALOG_ENDPOINT.formatted("catalog:\n      " + catalogMembers);
    }

    private static String endpointWithCatalogEntry(String entry) {
        return endpointWithCatalog("title: Orders\n      entry: " + entry);
    }

    /**
     * @param scopeYaml one YAML flow-sequence entry, quoted as the case needs
     * @return an otherwise-valid bearer {@code endpoints/orders.yaml} declaring that single scope
     */
    private static String endpointDeclaringScope(String scopeYaml) {
        return """
                endpoint:
                  id: orders
                  base_url: ORDERS
                  auth:
                    require: bearer
                  scopes: [%s]
                  routes:
                    - id: orders-read
                      match:
                        path_prefix: /orders
                """.formatted(scopeYaml);
    }

    /**
     * @param scopeYaml one YAML flow-sequence entry, quoted as the case needs
     * @return a {@code gateway.yaml} declaring that single {@code oidc.scopes} entry
     */
    private static String gatewayDeclaringOidcScope(String scopeYaml) {
        return """
                version: 1
                oidc:
                  scopes: [%s]
                """.formatted(scopeYaml);
    }

    /**
     * The RFC 6749 section 3.3 scope-token pattern on {@code oidc.scopes} and {@code endpoint.scopes}
     * must admit real-world names — a colon-separated scope and an underscore-separated one — and the
     * two boundary characters of the admitted range, {@code !} (0x21) and {@code ~} (0x7E), together
     * with the characters immediately around the excluded double quote and backslash.
     */
    @Test
    void bindsScopeTokensAdmittedByRfc6749() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  scopes: ["openid", "orders:read", "k_beispiel_token_permissions", "!#[]~"]
                """);
        writeConfig("endpoints/orders.yaml",
                endpointDeclaringScope("\"orders:read\", \"k_beispiel_token_permissions\""));

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertEquals(List.of("openid", "orders:read", "k_beispiel_token_permissions", "!#[]~"),
                loaded.gateway().oidc().scopes(), "well-formed oidc.scopes entries must bind");
        assertEquals(List.of("orders:read", "k_beispiel_token_permissions"), loaded.endpoints().getFirst().scopes(),
                "well-formed endpoint.scopes entries must bind");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusedEndpointDocuments")
    void rejectsRefusedEndpointDocument(String description, String endpointYaml, String pointerPrefix)
            throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/orders.yaml", endpointYaml);

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "endpoints/orders.yaml".equals(error.file())
                                && error.pointer().startsWith(pointerPrefix)),
                () -> "expected " + description + " to be refused under the pointer '" + pointerPrefix
                        + "', got: " + exception.errors());
    }

    /**
     * An endpoint id ending in a line feed must be refused by the schema's pattern, before the
     * name-equals-id rule ever runs: were the pattern to admit it, the id would fail only as differing
     * from its file name — a refusal that echoes the raw id and names the wrong cause. The pointer row
     * in {@link #refusedEndpointDocuments()} cannot tell the two apart, because both report at
     * {@code /endpoint/id}; this case can.
     */
    @Test
    void refusesAnEndpointIdEndingInALineFeedAtTheSchema() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/orders.yaml", """
                endpoint:
                  id: "orders\\n"
                  base_url: ORDERS
                  auth:
                    require: none
                  routes:
                    - id: orders-read
                      match:
                        path_prefix: /orders
                """);

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertAll("the schema pattern, not the name-equals-id rule, refuses the id",
                () -> assertTrue(exception.errors().stream().anyMatch(error -> "/endpoint/id".equals(error.pointer())),
                        () -> "expected a refusal at /endpoint/id, got: " + exception.errors()),
                () -> assertTrue(exception.errors().stream()
                                .noneMatch(error -> error.message().contains("differs from its file name")),
                        () -> "the id must never reach the name-equals-id rule, got: " + exception.errors()));
    }

    /**
     * The matched control of the route-id rows above: the tightened schema must still accept every
     * endpoint file the repository ships — the compose sample, the integration-test stack, the
     * benchmark stack and this module's test fixtures. The set is discovered by walking the repository
     * for {@code endpoints/*.yaml}, not listed, so an endpoint file added later is held to the pattern
     * without anyone remembering to register it here.
     */
    @Nested
    class ShippedEndpointFiles {

        /** The repository root; surefire runs with the module root as the working directory. */
        private static final Path REPOSITORY = Path.of(System.getProperty("user.dir")).toAbsolutePath().getParent();

        /** Directories the walk never enters: build output, npm installs, and dot-directories. */
        private static final Set<String> SKIPPED_DIRECTORIES = Set.of("target", "node_modules");

        /**
         * Every {@code endpoints/*.yaml} under the repository root, skipping build output, npm installs
         * and dot-directories (which hold the plan workspace, never a shipped file).
         */
        static List<Path> discover() throws IOException {
            List<Path> found = new ArrayList<>();
            Files.walkFileTree(REPOSITORY, new SimpleFileVisitor<>() {

                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                    boolean skipped = !dir.equals(REPOSITORY)
                            && (name.startsWith(".") || SKIPPED_DIRECTORIES.contains(name));
                    return skipped ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    Path parent = file.getParent();
                    if (attributes.isRegularFile() && file.getFileName().toString().endsWith(".yaml")
                            && parent != null && "endpoints".equals(parent.getFileName().toString())) {
                        found.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
            found.sort(Comparator.naturalOrder());
            return found;
        }

        static Stream<Arguments> shippedEndpointFiles() throws IOException {
            return discover().stream().map(file -> Arguments.of(REPOSITORY.relativize(file).toString(), file));
        }

        @Test
        void discoversTheEndpointFilesOfEveryShippedConfigurationSet() throws Exception {
            List<String> discovered = discover().stream().map(file -> REPOSITORY.relativize(file).toString())
                    .map(path -> path.replace('\\', '/')).toList();

            assertAll("the walk reaches every shipped set, so the control below is not vacuous",
                    () -> assertTrue(discovered.stream().anyMatch(path -> path.startsWith("deployment/")),
                            () -> "no compose-sample endpoint file was discovered: " + discovered),
                    () -> assertTrue(discovered.stream().anyMatch(path -> path.startsWith("integration-tests/")),
                            () -> "no integration-test endpoint file was discovered: " + discovered),
                    () -> assertTrue(discovered.stream().anyMatch(path -> path.startsWith("api-sheriff/src/test/")),
                            () -> "no test-fixture endpoint file was discovered: " + discovered));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("shippedEndpointFiles")
        void loadsTheShippedEndpointFileUnderTheTightenedIdPattern(String relativePath, Path file) throws Exception {
            // Arrange — the file alone beside a bare gateway.yaml, every placeholder on its in-file default
            writeConfig("gateway.yaml", "version: 1\n");
            Path target = configDir.resolve("endpoints").resolve(file.getFileName());
            Files.createDirectories(target.getParent());
            Files.copy(file, target);
            ConfigLoader loader = loader(Map.of());

            // Act
            EndpointConfig endpoint = assertDoesNotThrow(() -> loader.load(IGNORE_DEFAULTED),
                    () -> "the shipped endpoint file " + relativePath + " must load under the tightened schema")
                    .endpoints().getFirst();

            // Assert — the ids passed the schema and are the ones the file declares
            String stem = file.getFileName().toString().replaceFirst("\\.yaml$", "");
            assertAll(relativePath,
                    () -> assertEquals(stem, endpoint.id(), "the endpoint id is the file stem"),
                    () -> assertFalse(endpoint.routes().isEmpty(), "the file declares at least one route"));
        }
    }

    @Test
    void loadsWithoutEndpointsWhenDirectoryAbsent() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertEquals(1, loaded.gateway().version());
        assertTrue(loaded.endpoints().isEmpty());
    }

    @Test
    void bindsJwksAllowedEgressHosts() throws Exception {
        // Arrange — the shape the benchmark stack's benchmark-keycloak issuer uses
        writeConfig("gateway.yaml", """
                version: 1
                token_validation:
                  issuers:
                    - name: benchmark-keycloak
                      issuer: https://keycloak:8443/realms/benchmark
                      jwks:
                        source: http
                        url: https://keycloak:8443/realms/benchmark/protocol/openid-connect/certs
                        allowed_egress_hosts: ["keycloak"]
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        // Assert — the key is accepted by the schema (additionalProperties: false) and
        // binds through the SNAKE_CASE strategy to the record component
        IssuerConfig issuer = loaded.gateway().tokenValidation().issuers().getFirst();
        assertEquals(List.of("keycloak"), issuer.jwks().allowedEgressHosts());
    }

    @Test
    void omittedAllowedEgressHostsBindsToEmptyList() throws Exception {
        // Arrange — an http issuer that says nothing about egress
        writeConfig("gateway.yaml", """
                version: 1
                token_validation:
                  issuers:
                    - name: primary
                      issuer: https://issuer.example.com
                      jwks:
                        source: http
                        url: https://issuer.example.com/jwks
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        // Assert — no entries means the host of jwks.url is derived as the egress allowance downstream
        IssuerConfig issuer = loaded.gateway().tokenValidation().issuers().getFirst();
        assertEquals(List.of(), issuer.jwks().allowedEgressHosts());
    }

    @Test
    void bindsJwksTlsProfile() throws Exception {
        // Arrange — an IdP presenting a certificate from an internal CA
        writeConfig("gateway.yaml", """
                version: 1
                token_validation:
                  issuers:
                    - name: corporate
                      issuer: https://idp.corp.internal/realms/main
                      jwks:
                        source: http
                        url: https://idp.corp.internal/realms/main/protocol/openid-connect/certs
                        tls_profile: corporate-idp
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        // Assert — the key is accepted by the schema (additionalProperties: false) and binds
        // through the SNAKE_CASE strategy to the record component
        IssuerConfig issuer = loaded.gateway().tokenValidation().issuers().getFirst();
        assertEquals("corporate-idp", issuer.jwks().tlsProfile());
    }

    @Test
    void omittedTlsProfileBindsToNull() throws Exception {
        // Arrange — an http issuer that says nothing about trust
        writeConfig("gateway.yaml", """
                version: 1
                token_validation:
                  issuers:
                    - name: primary
                      issuer: https://issuer.example.com
                      jwks:
                        source: http
                        url: https://issuer.example.com/jwks
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        // Assert — an absent profile binds to null, which the runtime reads as default trust
        IssuerConfig issuer = loaded.gateway().tokenValidation().issuers().getFirst();
        assertNull(issuer.jwks().tlsProfile());
    }

    @Test
    void omittedEgressTlsBlockBindsNullAndResolvesToVerificationOn() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertAll("omitted egress_tls",
                () -> assertNull(loaded.gateway().egressTls(),
                        "an omitted block binds to null so the documented defaults apply"),
                () -> assertEquals(new EgressTlsConfig(true, true, null, true, null), EgressTlsConfig.defaults(),
                        "the block an omitted egress_tls resolves to keeps every hostname-verification "
                                + "flag on and names no trust profile"));
    }

    @Test
    void egressTlsBlockNamingOnlyTheTrustProfileKeepsEveryFlagTrue() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                egress_tls:
                  upstream_tls_profile: corporate-up
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertEquals(new EgressTlsConfig(true, true, "corporate-up", true, null), loaded.gateway().egressTls(),
                "a present block that names no flag must leave every flag on — the BFF back-channel's "
                        + "oidc_verify_hostname included — because Jackson's own binding would resolve an "
                        + "absent boolean to false and silently disable hostname verification from a "
                        + "document that never mentions it");
    }

    @Test
    void bindsOidcVerifyHostnameFalseAndOidcTlsProfile() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                egress_tls:
                  oidc_verify_hostname: false
                  oidc_tls_profile: corporate-idp
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        // Binding only: the pair parses and binds. That the pair is refused at boot, and that each key
        // acts on a real dial, is BffRuntimeProducerTest.OidcBackChannelTls's subject (ADR-0040's
        // parse-vs-act split).
        assertEquals(new EgressTlsConfig(true, true, null, false, "corporate-idp"), loaded.gateway().egressTls(),
                "both BFF back-channel keys bind, and neither disturbs the upstream or JWKS keys");
    }

    @Test
    void absentOidcVerifyHostnameInsidePresentBlockResolvesTrue() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                egress_tls:
                  oidc_tls_profile: corporate-idp
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertAll("a present block naming only the BFF trust profile",
                () -> assertTrue(loaded.gateway().egressTls().oidcVerifyHostname(),
                        "an absent oidc_verify_hostname resolves true, not to Jackson's primitive false"),
                () -> assertEquals("corporate-idp", loaded.gateway().egressTls().oidcTlsProfile(),
                        "the named profile binds verbatim"));
    }

    @Test
    void bindsUpstreamVerifyHostnameFalse() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                egress_tls:
                  upstream_verify_hostname: false
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertEquals(new EgressTlsConfig(false, true, null, true, null), loaded.gateway().egressTls(),
                "an explicit false binds false, and neither sibling key is disturbed by it");
    }

    @Test
    void bindsJwksVerifyHostnameFalse() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                egress_tls:
                  jwks_verify_hostname: false
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        // Binding only, and deliberately still only that. This settles that the key parses,
        // validates and binds — never that the control it names is in force. The behaviour half now
        // exists and lives elsewhere: TokenValidatorProducerTest.JwksVerifyHostname dials a
        // SAN-mismatched TLS server through the public producer path and proves the flag decides the
        // outcome. Keeping the two apart is the point — a binding assertion that also claimed to
        // prove the reader would be exactly the conflation
        // doc/development/declared-limit-assertion-coverage.adoc warns about.
        assertEquals(new EgressTlsConfig(true, false, null, true, null), loaded.gateway().egressTls(),
                "the JWKS flag binds by the same rules as its upstream peer");
    }

    /**
     * One case per gateway-level block the bundled schema must refuse, each carrying the JSON pointer
     * the refusal has to name. The cases previously stood as separate {@code @Test} methods with a
     * byte-identical body: what differs between them is the document and the pointer, which is
     * exactly what an argument row carries, so they are one parameterized test. Each case's own
     * reason is recorded at its row rather than lost in the merge. The endpoint-document counterpart
     * is {@link #refusedEndpointDocuments()}.
     *
     * @return (case description, {@code gateway.yaml} text, the full JSON pointer prefix the refusal
     *         starts with)
     */
    static Stream<Arguments> refusedGatewayBlocks() {
        return Stream.of(
                // The schema must refuse this BEFORE bind, and that ordering is the whole case: the
                // record component is a primitive boolean, so a value reaching the deserializer would
                // be coerced rather than rejected — "no" is a YAML 1.1 boolean and Jackson's
                // asBoolean would be free to read it as false, silently relaxing hostname
                // verification from a document the operator believes disables nothing. The pointer is
                // asserted by name rather than by the enclosing block alone, so a schema that refused
                // the whole egress_tls object for an unrelated reason could not satisfy it.
                Arguments.of("a non-boolean jwks_verify_hostname - refused before bind, never coerced",
                        """
                                version: 1
                                egress_tls:
                                  jwks_verify_hostname: "no"
                                """,
                        "/egress_tls/jwks_verify_hostname"),
                // An unprefixed verify_hostname is a plausible operator abbreviation of any of the
                // three prefixed keys, so it must be refused rather than silently ignored.
                Arguments.of("an unknown key inside egress_tls - a plausible operator abbreviation",
                        """
                                version: 1
                                egress_tls:
                                  verify_hostname: false
                                """,
                        "/egress_tls"),
                Arguments.of("a forwarded block omitting the mandatory trusted_proxies",
                        """
                                version: 1
                                forwarded:
                                  emit: both
                                """,
                        "/forwarded"),
                // required_scopes is removed, not renamed: the scopes a route needs are now declared
                // additively by endpoint.scopes, outside auth — an anchor's auth block included.
                Arguments.of("a removed required_scopes key in an anchor auth block",
                        """
                                version: 1
                                anchors:
                                  api:
                                    path_prefix: /api
                                    type: proxy
                                    access: authenticated
                                    auth:
                                      require: bearer
                                      required_scopes: ["api.read"]
                                """,
                        "/anchors/api/auth"),
                Arguments.of("an unknown key inside an anchor block",
                        """
                                version: 1
                                anchors:
                                  api:
                                    path_prefix: /api
                                    type: proxy
                                    access: authenticated
                                    bogus_key: true
                                """,
                        "/anchors/api"),
                // ADR-0007: CORS is evaluated before route selection, so an anchor can never
                // scope it. The anchor security_headers schema therefore carries only the response
                // security headers, and a cors block there fails the boot at load rather than being
                // accepted and ignored.
                Arguments.of("a cors block under an anchor's security_headers",
                        """
                                version: 1
                                anchors:
                                  frontend:
                                    path_prefix: /app
                                    type: proxy
                                    access: public
                                    security_headers:
                                      frame_deny: true
                                      cors:
                                        enabled: true
                                        allowed_origins: ["https://app.example"]
                                """,
                        "/anchors/frontend/security_headers"),
                // RFC 6749 section 3.3: a scope-token is printable ASCII without space, double quote
                // or backslash. The three excluded characters each fail the load at the item pointer.
                Arguments.of("an oidc scope containing a space",
                        gatewayDeclaringOidcScope("\"orders read\""), "/oidc/scopes/0"),
                Arguments.of("an oidc scope containing a double quote",
                        gatewayDeclaringOidcScope("'orders\"read'"), "/oidc/scopes/0"),
                Arguments.of("an oidc scope containing a backslash",
                        gatewayDeclaringOidcScope("'orders\\read'"), "/oidc/scopes/0"),
                // The scope names reach the WWW-Authenticate challenge and the authorize request, so a
                // CR/LF pair, a non-ASCII letter and an empty name are refused too. The trailing-newline
                // row pins the negative-lookahead terminator: a '$' anchor would admit it.
                Arguments.of("an oidc scope containing a CR/LF pair",
                        gatewayDeclaringOidcScope("\"orders\\r\\nread\""), "/oidc/scopes/0"),
                Arguments.of("an oidc scope ending in a newline",
                        gatewayDeclaringOidcScope("\"orders\\n\""), "/oidc/scopes/0"),
                Arguments.of("an oidc scope containing a non-ASCII letter",
                        gatewayDeclaringOidcScope("\"ord\\u00e9rs\""), "/oidc/scopes/0"),
                Arguments.of("an empty oidc scope",
                        gatewayDeclaringOidcScope("\"\""), "/oidc/scopes/0"),
                // A wrongly typed egress key must be refused rather than ignored: an ignored
                // allowed_egress_hosts would fall back to the derived jwks.url host instead of the set the
                // operator declared, and an ignored tls_profile would leave the issuer on default trust
                // while the operator believes a profile is in force.
                Arguments.of("allowed_egress_hosts as a bare string - a plausible operator typo for a single host",
                        gatewayWithJwksMembers("allowed_egress_hosts: keycloak"),
                        "/token_validation/issuers/0/jwks/allowed_egress_hosts"),
                Arguments.of("tls_profile as a list - a plausible operator confusion with allowed_egress_hosts",
                        gatewayWithJwksMembers("tls_profile: [\"corporate-idp\"]"),
                        "/token_validation/issuers/0/jwks/tls_profile"),
                Arguments.of(
                        "oidc_verify_hostname as a quoted \"no\" - a boolean spelling that must not be coerced to false",
                        """
                                version: 1
                                egress_tls:
                                  oidc_verify_hostname: "no"
                                """,
                        "/egress_tls/oidc_verify_hostname"),
                Arguments.of("a non-integer jwks refresh_interval_seconds",
                        gatewayWithJwksMembers("refresh_interval_seconds: \"soon\""),
                        "/token_validation/issuers/0/jwks/refresh_interval_seconds"),
                Arguments.of("a non-integer jwks key_rotation_grace_period_seconds",
                        gatewayWithJwksMembers("key_rotation_grace_period_seconds: \"soon\""),
                        "/token_validation/issuers/0/jwks/key_rotation_grace_period_seconds"),
                Arguments.of("a non-integer jwks unknown_kid_refresh_window_seconds",
                        gatewayWithJwksMembers("unknown_kid_refresh_window_seconds: \"soon\""),
                        "/token_validation/issuers/0/jwks/unknown_kid_refresh_window_seconds"),
                // The profile value range is owned by the bundled schema, which carries three symmetric enum
                // sites: these two and the endpoint schema's row in refusedEndpointDocuments().
                Arguments.of("the dropped security_defaults profile 'default'",
                        gatewayWithSecurityDefaults("profile: default"), "/security_defaults/profile"),
                Arguments.of("an unknown security_defaults profile",
                        gatewayWithSecurityDefaults("profile: bogus"), "/security_defaults/profile"),
                Arguments.of("the dropped anchor security_filter profile 'default'",
                        gatewayWithAnchorProfile("default"), "/anchors/api/security_filter/profile"),
                Arguments.of("an unknown anchor security_filter profile",
                        gatewayWithAnchorProfile("bogus"), "/anchors/api/security_filter/profile"),
                // The max_authorization_header_value_length range is owned by the schema (integer, minimum 1),
                // so it is refused at bind time, before the validator's baseline comparison ever runs.
                Arguments.of("a zero max_authorization_header_value_length",
                        gatewayWithSecurityDefaults("max_authorization_header_value_length: 0"),
                        "/security_defaults/max_authorization_header_value_length"),
                Arguments.of("a negative max_authorization_header_value_length",
                        gatewayWithSecurityDefaults("max_authorization_header_value_length: -1"),
                        "/security_defaults/max_authorization_header_value_length"),
                Arguments.of("a non-numeric max_authorization_header_value_length",
                        gatewayWithSecurityDefaults("max_authorization_header_value_length: \"not-a-number\""),
                        "/security_defaults/max_authorization_header_value_length"),
                Arguments.of("a non-string step_up.path",
                        """
                                version: 1
                                oidc:
                                  redirect_uri: "https://gw.example.com/callback"
                                  step_up:
                                    path: 42
                                """,
                        "/oidc/step_up/path"),
                // The control for the key_file binding cases: the block declares additionalProperties: false,
                // so a document that binds proves key_file is the declared key and not an unvalidated extra.
                Arguments.of("a misspelt key inside client_authentication",
                        """
                                version: 1
                                oidc:
                                  client_authentication:
                                    keyfile: /etc/sheriff/keys/client-auth.pem
                                """,
                        "/oidc/client_authentication"),
                Arguments.of("an unknown key inside the portal block",
                        gatewayWithPortal("path: /\n  title: Applications\n  theme: dark"), "/portal"),
                Arguments.of("a negative portal cache_seconds",
                        gatewayWithPortal("path: /\n  title: Applications\n  cache_seconds: -1"),
                        "/portal/cache_seconds"),
                Arguments.of("a portal path without a leading slash",
                        gatewayWithPortal("path: portal\n  title: Applications"), "/portal/path"));
    }

    private static String gatewayWithSecurityDefaults(String member) {
        return "version: 1\nsecurity_defaults:\n  " + member + "\n";
    }

    private static String gatewayWithAnchorProfile(String profile) {
        return """
                version: 1
                anchors:
                  api:
                    path_prefix: /api
                    type: proxy
                    access: public
                    security_filter:
                      profile: %s
                """.formatted(profile);
    }

    private static String gatewayWithPortal(String portalMembers) {
        return "version: 1\nportal:\n  " + portalMembers + "\n";
    }

    /**
     * The scope-token pattern must also govern a scope list supplied through a {@code ${VAR}}
     * placeholder: substitution runs before schema validation, so a malformed element resolved from
     * the environment is refused at its own item pointer rather than bypassing the schema.
     */
    @Test
    void rejectsMalformedOidcScopeSuppliedThroughPlaceholder() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  scopes: "${OIDC_SCOPES}"
                """);

        ConfigLoader loader = loader(Map.of("OIDC_SCOPES", "openid,orders\"read"));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && error.pointer().contains("/oidc/scopes/1")),
                () -> "a malformed scope resolved from a placeholder must be refused by the schema, got: "
                        + exception.errors());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusedGatewayBlocks")
    void rejectsRefusedGatewayBlock(String description, String gatewayYaml, String pointerPrefix) throws Exception {
        writeConfig("gateway.yaml", gatewayYaml);

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && error.pointer().startsWith(pointerPrefix)),
                () -> "expected " + description + " to be refused under the pointer '" + pointerPrefix
                        + "', got: " + exception.errors());
    }

    @Test
    void acceptsForwardedBlockDeclaringEmptyTrustedProxies() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                forwarded:
                  trusted_proxies: []
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertTrue(loaded.gateway().forwarded().trustedProxies().isEmpty(),
                "an explicitly empty trusted_proxies list means no proxy is trusted and stays valid");
    }

    /**
     * The {@code forwarded} block of the removed-key pair, with or without the removed key. The two
     * documents differ in that one line only, so the refusal below can be attributed to the key and
     * to nothing else in the block.
     */
    private static String forwardedBlock(String removedKeyLine) {
        return """
                version: 1
                forwarded:
                  trusted_proxies: ["10.0.0.5/32"]
                %s  emit: x-forwarded
                """.formatted(removedKeyLine);
    }

    /**
     * {@code forwarded.trust_scheme_host} was removed, not renamed: it never had a reader, so a
     * document still setting it is refused at load like any other unknown key instead of being
     * accepted and silently ignored.
     */
    @ParameterizedTest(name = "trust_scheme_host: {0} is refused as an unknown key")
    @ValueSource(strings = {"true", "false"})
    void refusesTheRemovedTrustSchemeHostKey(String value) throws Exception {
        // Arrange
        writeConfig("gateway.yaml", forwardedBlock("  trust_scheme_host: " + value + "\n"));

        // Act
        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED),
                "a forwarded block still setting the removed key must fail the load");

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && error.pointer().startsWith("/forwarded")),
                () -> "expected the removed key to be refused inside the forwarded block, got: "
                        + exception.errors());
    }

    @Test
    void loadsTheForwardedBlockWithoutTheRemovedKey() throws Exception {
        // Arrange — the matched control: the same block minus the removed key.
        writeConfig("gateway.yaml", forwardedBlock(""));

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals(List.of("10.0.0.5/32"), loaded.gateway().forwarded().trustedProxies(),
                "the forwarded block without the removed key must load");
        assertEquals("x-forwarded", loaded.gateway().forwarded().emit(),
                "the block's remaining keys must bind as written");
    }

    @Test
    void acceptsPolicyOnlyManagementBlock() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                management:
                  tls:
                    enabled: true
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertTrue(loaded.gateway().management().tls().enabled(),
                "a policy-only management block must bind without a port component");
    }

    @Test
    void rejectsManagementPortNamingTheDeploymentKnobAtItsOwnPointer() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                management:
                  port: 9100
                """);

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && error.pointer().contains("/management/port")
                                && error.message().contains(MANAGEMENT_PORT_REJECTION)),
                () -> "expected the management.port rejection to carry the deployment-knob sentence at "
                        + "its own JSON Pointer, got: " + exception.errors());
    }

    @Test
    void bindsAnchorsBlockAndInjectsTheMapKeyAsName() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                anchors:
                  api:
                    path_prefix: /api
                    type: proxy
                    access: authenticated
                    auth:
                      require: bearer
                    security_filter:
                      profile: strict
                    allowed_methods: ["GET", "POST"]
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        Map<String, AnchorConfig> anchors = loaded.gateway().anchors();
        assertEquals(1, anchors.size(), "the anchors block should bind one anchor");
        AnchorConfig api = anchors.get("api");
        assertNotNull(api, "the anchor keyed 'api' should bind");
        assertEquals("api", api.name(), "the map key is injected as the anchor name");
        assertEquals("/api", api.pathPrefix());
        assertEquals(Require.BEARER, api.auth().require());
        assertEquals("strict", api.securityFilter().profile());
        assertEquals(List.of(HttpMethod.GET, HttpMethod.POST), api.allowedMethods());
        assertEquals(AnchorType.PROXY, api.type(), "the required type axis binds (case-insensitive from 'proxy')");
        assertEquals(AccessLevel.AUTHENTICATED, api.access(),
                "the required access axis binds (case-insensitive from 'authenticated')");
    }

    /**
     * The end-to-end proof that the snake-cased key binds to the record component without an explicit
     * Jackson annotation — {@code ConfigLoader} binds under {@code PropertyNamingStrategies.SNAKE_CASE},
     * so the mapping is by convention and would break silently if that strategy ever changed.
     */
    @Test
    void bindsDeclaredAuthorizationHeaderValueLength() throws Exception {
        // Arrange
        writeConfig("gateway.yaml", """
                version: 1
                security_defaults:
                  profile: strict
                  max_authorization_header_value_length: 12000
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        // Assert
        SecurityDefaultsConfig securityDefaults = loaded.gateway().securityDefaults();
        assertEquals(12000, securityDefaults.maxAuthorizationHeaderValueLength(),
                "the snake_cased key binds to the record component with no explicit annotation");
        assertEquals(12000, securityDefaults.effectiveMaxAuthorizationHeaderValueLength(),
                "a declared budget is what the carve-out enforces");
    }

    @Test
    void resolvesOmittedAuthorizationHeaderValueLengthToTheDefault() throws Exception {
        // Arrange — the matched negative half: an omitted key must bind null and resolve to the
        // documented default rather than to zero or to a bind failure.
        writeConfig("gateway.yaml", """
                version: 1
                security_defaults:
                  profile: strict
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        // Assert
        SecurityDefaultsConfig securityDefaults = loaded.gateway().securityDefaults();
        assertNull(securityDefaults.maxAuthorizationHeaderValueLength());
        assertEquals(SecurityDefaultsConfig.DEFAULT_MAX_AUTHORIZATION_HEADER_VALUE_LENGTH,
                securityDefaults.effectiveMaxAuthorizationHeaderValueLength());
    }

    @Test
    void acceptsTheMinimalProfileAtEveryEnumSite() throws Exception {
        // Arrange — the partial-disable member of the mode set, declared at all three sites at once.
        // The endpoint's `auth.require: none` rides along deliberately: it is a DIFFERENT knob in a
        // different value space, so the profile rename must leave it accepted and unchanged.
        writeConfig("gateway.yaml", """
                version: 1
                security_defaults:
                  profile: minimal
                anchors:
                  api:
                    path_prefix: /api
                    type: proxy
                    access: public
                    security_filter:
                      profile: minimal
                """);
        writeConfig("endpoints/orders.yaml", """
                endpoint:
                  id: orders
                  base_url: ORDERS
                  auth:
                    require: none
                  routes:
                    - id: orders-read
                      match:
                        path_prefix: /orders
                      security_filter:
                        profile: minimal
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals("minimal", loaded.gateway().securityDefaults().profile());
        assertEquals("minimal",
                loaded.gateway().anchors().get("api").securityFilter().profile());
        assertEquals("minimal", loaded.endpoints().getFirst().routes().getFirst()
                .securityFilter().profile());
        assertEquals(Require.NONE, loaded.endpoints().getFirst().auth().require(),
                "auth.require: none is a different knob and survives the profile rename");
    }

    @Test
    void bindsAnchorReferencesOnEndpointAndRoute() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                anchors:
                  api:
                    path_prefix: /api
                    type: proxy
                    access: authenticated
                    auth:
                      require: bearer
                """);
        writeConfig("endpoints/api.yaml", """
                endpoint:
                  id: api
                  base_url: API
                  anchor: api
                  routes:
                    - id: api-read
                      anchor: api
                      match:
                        path_prefix: /api/read
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        EndpointConfig endpoint = loaded.endpoints().getFirst();
        assertEquals("api", endpoint.anchor(), "the endpoint anchor ref should bind");
        RouteConfig route = endpoint.routes().getFirst();
        assertEquals("api", route.anchor(), "the route anchor ref should bind");
    }

    @Test
    void bindsAnEndpointOmittingAuthWhenAnchored() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                anchors:
                  api:
                    path_prefix: /api
                    type: proxy
                    access: authenticated
                    auth:
                      require: bearer
                """);
        writeConfig("endpoints/api.yaml", """
                endpoint:
                  id: api
                  base_url: API
                  anchor: api
                  routes:
                    - id: api-read
                      match:
                        path_prefix: /api/read
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        EndpointConfig endpoint = loaded.endpoints().getFirst();
        assertNull(endpoint.auth(),
                "an anchored endpoint may omit its auth block and still bind at the schema level");
        assertEquals("api", endpoint.anchor());
    }

    // --- Exact routes, redirect action and optional base_url (AS-3/AS-4) ---------------------------
    // The schema owns the shape: exactly one path form per matcher, the redirect block's required
    // keys and its status value range. base_url is no longer schema-required — its conditional
    // mandatoriness (proxy routes only) is a code rule, so a document without it must bind here.
    // The two "exactly one path form" refusals are rows of refusedEndpointDocuments() above.

    @Test
    void bindsAnEndpointWithoutBaseUrlCarryingOnlyAssetAndRedirectRoutes() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/site.yaml", """
                endpoint:
                  id: site
                  auth:
                    require: none
                  routes:
                    - id: site-assets
                      match:
                        path_prefix: /static
                      asset:
                        source: directory
                        directory: /srv/static
                    - id: site-moved
                      match:
                        path: /old-home
                      redirect:
                        location: /new-home
                        status: 308
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        EndpointConfig endpoint = loaded.endpoints().getFirst();
        RouteConfig assets = endpoint.routes().getFirst();
        RouteConfig moved = endpoint.routes().get(1);
        assertAll("an endpoint without proxy routes binds without base_url",
                () -> assertNull(endpoint.baseUrl(), "an omitted base_url binds to null"),
                () -> assertEquals(2, endpoint.routes().size()),
                () -> assertFalse(assets.isProxyRoute(), "the asset route is not a proxy route"),
                () -> assertFalse(moved.isProxyRoute(), "the redirect route is not a proxy route"));
    }

    @Test
    void bindsAnExactMatchPathUnNormalized() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/orders.yaml", """
                endpoint:
                  id: orders
                  base_url: ORDERS
                  auth:
                    require: none
                  routes:
                    - id: orders-root
                      match:
                        path: /orders/
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        MatchConfig match = loaded.endpoints().getFirst().routes().getFirst().match();
        assertAll("match.path binds as an exact matcher",
                () -> assertEquals("/orders/", match.path(), "the exact path keeps its trailing slash"),
                () -> assertNull(match.pathPrefix()),
                () -> assertTrue(match.isExact()),
                () -> assertEquals("/orders/", match.matchKey()));
    }

    @Test
    void bindsARedirectBlockWithEveryKey() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/moved.yaml", """
                endpoint:
                  id: moved
                  auth:
                    require: none
                  routes:
                    - id: moved-docs
                      match:
                        path_prefix: /docs
                      redirect:
                        location: https://docs.example.com/
                        status: 302
                        keep_query: true
                        allow_external: true
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertEquals(new RedirectConfig("https://docs.example.com/", 302, true, true),
                loaded.endpoints().getFirst().routes().getFirst().redirect(),
                "every snake_cased redirect key binds to its record component");
    }

    @Test
    void bindsARedirectBlockOmittingTheFlagsToTheSecureDefaults() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/moved.yaml", """
                endpoint:
                  id: moved
                  auth:
                    require: none
                  routes:
                    - id: moved-home
                      match:
                        path: /
                      redirect:
                        location: /home
                        status: 307
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertEquals(new RedirectConfig("/home", 307, false, false),
                loaded.endpoints().getFirst().routes().getFirst().redirect(),
                "omitted keep_query and allow_external bind to false: no query is carried and no external"
                        + " target is admitted unless the operator opts in");
    }

    @Test
    void substitutedScalarIsSchemaTypeChecked() throws Exception {
        writeConfig("gateway.yaml", "version: \"${CONFIG_VERSION:-1}\"\n");

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertEquals(1, loaded.gateway().version(),
                "a defaulted ${VAR} on an integer field must coerce to an integer and satisfy the schema");
    }

    @Test
    void keepsAnAllDigitSubstitutionTooLargeForALongAsText() throws Exception {
        copyFixtureAs("/config/valid/gateway.yaml", "gateway.yaml");
        String tooLargeForALong = "9".repeat(20);

        ConfigLoader.LoadedConfig loaded = loader(Map.of("OIDC_CLIENT_SECRET", tooLargeForALong)).load(IGNORE_DEFAULTED);

        assertEquals(tooLargeForALong, loaded.gateway().oidc().clientSecret(),
                "client_secret is a schema-declared string, so an all-digit substitution stays text on its "
                        + "destination type alone — the numeric parse is never attempted, let alone allowed to "
                        + "propagate a parse failure");
    }

    @Test
    void bindsTheStepUpPathFromYamlThroughTheSchema() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  redirect_uri: "https://gw.example.com/callback"
                  step_up:
                    path: /auth/step-up
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertEquals(new OidcConfig.StepUp("/auth/step-up"), loaded.gateway().oidc().stepUp(),
                "oidc.step_up.path is admitted by the schema and is the block's one key");
    }

    /**
     * The two keys the {@code oidc.step_up} block carried before {@code auth.upstream_step_up} replaced
     * them never acted, and are refused at load rather than silently ignored. One case per key, so
     * re-admitting either one to the schema turns its own case red.
     */
    @Nested
    class RemovedStepUpKeys {

        private void assertRefusedAtLoad(String removedKey) throws IOException {
            writeConfig("gateway.yaml", """
                    version: 1
                    oidc:
                      redirect_uri: "https://gw.example.com/callback"
                      step_up:
                        %s: true
                        path: /auth/step-up
                    """.formatted(removedKey));

            ConfigLoader loader = loader(Map.of());
            ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

            assertTrue(exception.errors().stream()
                            .anyMatch(error -> "gateway.yaml".equals(error.file())
                                    && (error.pointer() + " " + error.message()).contains(removedKey)),
                    () -> "expected a schema refusal naming " + removedKey + ", got: " + exception.errors());
        }

        @Test
        void refusesOidcStepUpEnabled() throws Exception {
            assertRefusedAtLoad("enabled");
        }

        @Test
        void refusesOidcStepUpHonorUpstreamChallenge() throws Exception {
            assertRefusedAtLoad("honor_upstream_challenge");
        }
    }

    /**
     * {@code auth.upstream_step_up} through the schema-validating loader: admitted in the anchor-level
     * {@code auth} block of {@code gateway.yaml} and in the route-level block of an endpoint file, bound
     * as declared, and absent — resolving to {@code false} — when omitted.
     */
    @Nested
    class UpstreamStepUpKey {

        private static String gatewayWithAnchorAuth(String authMembers) {
            return """
                    version: 1
                    oidc:
                      redirect_uri: "https://gw.example.com/callback"
                      step_up:
                        path: /auth/step-up
                    anchors:
                      app:
                        path_prefix: /app
                        type: bff
                        access: authenticated
                        auth:
                          require: session
                    %s
                    """.formatted(authMembers);
        }

        @Test
        void bindsADeclaredTrueOnAnAnchor() throws Exception {
            writeConfig("gateway.yaml", gatewayWithAnchorAuth("      upstream_step_up: true"));

            GatewayConfig gateway = loader(Map.of()).load(IGNORE_DEFAULTED).gateway();

            assertAll("the anchor-level auth block carries the declared key",
                    () -> assertEquals(Boolean.TRUE, gateway.anchors().get("app").auth().upstreamStepUp()),
                    () -> assertTrue(gateway.anchors().get("app").auth().effectiveUpstreamStepUp()));
        }

        @Test
        void leavesAnOmittedKeyAbsentAndResolvesFalse() throws Exception {
            writeConfig("gateway.yaml", gatewayWithAnchorAuth(""));

            GatewayConfig gateway = loader(Map.of()).load(IGNORE_DEFAULTED).gateway();

            assertAll("an omitted key binds nothing and resolves to the off default",
                    () -> assertNull(gateway.anchors().get("app").auth().upstreamStepUp()),
                    () -> assertFalse(gateway.anchors().get("app").auth().effectiveUpstreamStepUp()));
        }

        @Test
        void bindsADeclaredTrueOnAnEndpointRoute() throws Exception {
            writeConfig("gateway.yaml", gatewayWithAnchorAuth(""));
            writeConfig("endpoints/portal.yaml", """
                    endpoint:
                      id: portal
                      routes:
                        - id: home
                          match:
                            path_prefix: /portal
                          redirect:
                            location: /elsewhere
                            status: 302
                          auth:
                            require: session
                            upstream_step_up: true
                    """);

            ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

            assertEquals(Boolean.TRUE,
                    loaded.endpoints().getFirst().routes().getFirst().auth().upstreamStepUp(),
                    "the endpoint schema admits the key in a route-level auth block and binds it");
        }

        @Test
        void refusesANonBooleanValue() throws Exception {
            writeConfig("gateway.yaml", gatewayWithAnchorAuth("      upstream_step_up: \"yes\""));

            ConfigLoader loader = loader(Map.of());
            ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

            assertTrue(exception.errors().stream()
                            .anyMatch(error -> error.pointer().contains("upstream_step_up")),
                    () -> "expected an error pointing at the key, got: " + exception.errors());
        }
    }

    /**
     * The destination-type contract's core case: a schema-declared STRING field whose placeholder
     * resolves to a value that merely <em>looks</em> boolean or numeric. Shape inference retyped such a
     * value to a boolean or integer node, which schema validation then refused as a type mismatch — so
     * an operator whose client id happened to be {@code true} or {@code 123} could not boot at all, for
     * no reason other than how the value looked. The declared destination type is now what decides.
     */
    @ParameterizedTest(name = "a schema-string field resolving to ''{0}'' binds as a string")
    @ValueSource(strings = {"true", "false", "TRUE", "123", "-7"})
    void schemaStringFieldKeepsAShapeLookalikeSubstitutionAsText(String resolved) throws Exception {
        // Arrange
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  issuer: "https://issuer.example.com"
                  client_id: "${SHERIFF_CLIENT_ID}"
                  client_secret: "${OIDC_CLIENT_SECRET}"
                  redirect_uri: "https://gw.example.com/callback"
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of(
                "SHERIFF_CLIENT_ID", resolved,
                "OIDC_CLIENT_SECRET", "s3cr3t")).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals(resolved, loaded.gateway().oidc().clientId(),
                "a schema-declared string must be typed by its destination, never by the resolved value's shape");
    }

    /**
     * The matched positive control for the rule above: where the schema really does declare a boolean,
     * a substituted {@code true}/{@code false} must still be coerced to one. Fixing the string case by
     * disabling coercion outright would pass the negative test and silently break every genuinely
     * boolean-typed placeholder.
     */
    @ParameterizedTest(name = "a schema-boolean field resolving to ''{0}'' binds as a boolean")
    @ValueSource(strings = {"true", "false"})
    void schemaBooleanFieldStillCoercesASubstitutedBoolean(String resolved) throws Exception {
        // Arrange
        writeConfig("gateway.yaml", """
                version: 1
                egress_tls:
                  upstream_verify_hostname: "${UPSTREAM_VERIFY_HOSTNAME}"
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of("UPSTREAM_VERIFY_HOSTNAME", resolved)).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals(Boolean.valueOf(resolved), loaded.gateway().egressTls().upstreamVerifyHostname(),
                "a schema-declared boolean must still coerce from its substituted value");
    }

    @Test
    void schemaIntegerFieldRefusesANonNumericSubstitutionWithoutEchoingIt() throws Exception {
        // Arrange — the fail-closed leg: a value that cannot carry the declared type is left as text for
        // schema validation to refuse, rather than being force-fitted into the destination type.
        writeConfig("gateway.yaml", "version: \"${CONFIG_VERSION}\"\n");

        // Act
        ConfigLoader loader = loader(Map.of("CONFIG_VERSION", "s3cr3t-topsecret-value"));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert — refused at its own pointer, and the refusal names TYPES rather than the resolved
        // value: a resolved scalar may hold a secret and must never reach a collected error message.
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && error.pointer().contains("version")),
                () -> "a non-numeric substitution on an integer field must be refused, got: "
                        + exception.errors());
        assertTrue(exception.errors().stream()
                        .noneMatch(error -> error.message().contains("s3cr3t-topsecret-value")),
                () -> "no error may echo the resolved scalar, got: " + exception.errors());
    }

    @Test
    void typesASubstitutedScalarInsideAnArrayItemFromItsDeclaredItemType() throws Exception {
        // Arrange — the pointer walk must descend array positions too, not just object properties:
        // /token_validation/issuers/0/name is reached through an `items` schema.
        writeConfig("gateway.yaml", """
                version: 1
                token_validation:
                  issuers:
                    - name: "${ISSUER_NAME}"
                      issuer: https://issuer.example.com
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of("ISSUER_NAME", "123")).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals("123", loaded.gateway().tokenValidation().issuers().getFirst().name(),
                "a schema-string inside an array item must be typed from its declared item type");
    }

    // --- List-valued substitution: one variable supplies a whole schema-declared list --------------
    // /forwarded/trusted_proxies is the mandatory CIDR allow-list ADR-0003 requires before any
    // forwarding header is believed, and it is deployment-bound: the set genuinely differs per
    // environment. Typing a placeholder from its declared `array` destination is what lets one variable
    // supply the whole list, so its cardinality is no longer fixed in the mounted file.

    @Test
    void suppliesAWholeDeclaredListFromOneSubstitutedValue() throws Exception {
        // Arrange
        writeConfig("gateway.yaml", """
                version: 1
                forwarded:
                  trusted_proxies: "${SHERIFF_TRUSTED_PROXIES}"
                """);

        // Act
        ConfigLoader.LoadedConfig loaded =
                loader(Map.of("SHERIFF_TRUSTED_PROXIES", "10.0.0.5/32,10.0.0.6/32")).load(IGNORE_DEFAULTED);

        // Assert — the bound list, not a private return: the point is that the whole list arrived.
        assertEquals(List.of("10.0.0.5/32", "10.0.0.6/32"),
                loaded.gateway().forwarded().trustedProxies(),
                "one resolved ${VAR} must supply every element of a schema-declared list");
    }

    @Test
    void stripsEachElementOfASubstitutedList() throws Exception {
        // Arrange — an operator writing a readable, space-separated list must not thereby ship CIDR
        // entries with leading blanks, which no later CIDR parse would accept.
        writeConfig("gateway.yaml", """
                version: 1
                forwarded:
                  trusted_proxies: "${SHERIFF_TRUSTED_PROXIES}"
                """);

        // Act
        ConfigLoader.LoadedConfig loaded =
                loader(Map.of("SHERIFF_TRUSTED_PROXIES", "10.0.0.5/32 , 10.0.0.6/32")).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals(List.of("10.0.0.5/32", "10.0.0.6/32"),
                loaded.gateway().forwarded().trustedProxies(),
                "each element of a substituted list must be stripped");
    }

    @Test
    void suppliesAListAtAPointerThisPlanNeverNames() throws Exception {
        // Arrange — the un-gated claim, asserted rather than described: the arm is selected by the
        // declared `array` type alone and holds no pointer test and no key name, so it reaches
        // tls.cipher_suites exactly as it reaches forwarded.trusted_proxies. A pointer-gated
        // implementation restricted to the target key would fail here and nowhere else.
        writeConfig("gateway.yaml", """
                version: 1
                tls:
                  cipher_suites: "${SHERIFF_CIPHER_SUITES}"
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of("SHERIFF_CIPHER_SUITES",
                "TLS_AES_256_GCM_SHA384,TLS_CHACHA20_POLY1305_SHA256")).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals(List.of("TLS_AES_256_GCM_SHA384", "TLS_CHACHA20_POLY1305_SHA256"),
                loaded.gateway().tls().cipherSuites(),
                "the list-valued rule keys on the declared array type alone, so it must reach every "
                        + "array-typed pointer and not just the one this plan writes a placeholder into");
    }

    @Test
    void refusesAnEmptyResolutionAtAListDestination() throws Exception {
        // Arrange — the schema declares no minItems here, and
        // acceptsForwardedBlockDeclaringEmptyTrustedProxies pins the explicit [] as legal. A validator
        // reading the bound list therefore cannot tell "the operator wrote []" from "a variable was
        // unset and swallowed"; the substitution site can, which is why the refusal lives there.
        writeConfig("gateway.yaml", """
                version: 1
                forwarded:
                  trusted_proxies: "${SHERIFF_TRUSTED_PROXIES}"
                """);

        // Act
        ConfigLoader loader = loader(Map.of("SHERIFF_TRUSTED_PROXIES", ""));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert — refused at the value's own pointer, so an operator is told which key failed.
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && "/forwarded/trusted_proxies".equals(error.pointer())),
                () -> "an empty resolution at a list destination must fail the boot at the value's own "
                        + "pointer rather than yielding an empty allow-list, got: " + exception.errors());
    }

    @Test
    void refusesADefaultedPlaceholderResolvingToEmptyAtAListDestination() throws Exception {
        // Arrange — the ${VAR:-} shape resolves to its empty default when the variable is unset, which
        // is precisely the silent fallback the boot-failure rule refuses. This is what makes the bare
        // form mandatory at a list destination for the same reason it is mandatory for a secret.
        writeConfig("gateway.yaml", """
                version: 1
                forwarded:
                  trusted_proxies: "${SHERIFF_TRUSTED_PROXIES:-}"
                """);

        // Act
        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && "/forwarded/trusted_proxies".equals(error.pointer())),
                () -> "a defaulted placeholder resolving to empty must be refused exactly as a bare one "
                        + "resolving to empty, got: " + exception.errors());
    }

    @Test
    void refusesABlankListElementWithoutEchoingTheResolvedValue() throws Exception {
        // Arrange — the no-echo leg. The two tests above resolve to the empty string, against which a
        // "no message contains the resolved value" assertion is vacuous, so the discipline is pinned
        // here where the resolved value is non-empty and distinguishable. A blank element is refused
        // for the same reason a wholly blank value is: it would silently shrink the allow-list.
        writeConfig("gateway.yaml", """
                version: 1
                forwarded:
                  trusted_proxies: "${SHERIFF_TRUSTED_PROXIES}"
                """);

        // Act
        ConfigLoader loader = loader(Map.of("SHERIFF_TRUSTED_PROXIES", "10.0.0.5/32,,10.0.0.6/32"));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && "/forwarded/trusted_proxies".equals(error.pointer())),
                () -> "a blank element must be refused rather than silently dropped, got: "
                        + exception.errors());
        assertTrue(exception.errors().stream()
                        .noneMatch(error -> error.message().contains("10.0.0.5/32")),
                () -> "no error may echo the resolved allow-list — a proxy set is topology "
                        + "intelligence, got: " + exception.errors());
    }

    // --- Map-valued substitution: one variable supplies a whole schema-declared object -------------
    // /tls/passthrough_sni is declared `type: object` with `additionalProperties: {type: string}` —
    // a map of SNI hostname to topology alias, and the motivating case: no environment variable could
    // supply it at all before the object arm existed, because the list arm keys on `array` and never
    // matched it. The wire format mirrors the list arm's comma split, with each element then split on
    // its FIRST `=`.

    @Test
    void suppliesAWholeDeclaredMapFromOneSubstitutedValue() throws Exception {
        // Arrange
        writeConfig("gateway.yaml", """
                version: 1
                tls:
                  passthrough_sni: "${SHERIFF_PASSTHROUGH_SNI}"
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of("SHERIFF_PASSTHROUGH_SNI",
                "legacy.example.com=LEGACY,vault.example.com=VAULT")).load(IGNORE_DEFAULTED);

        // Assert — the bound map, not a private return: the point is that the whole map arrived.
        assertEquals(Map.of("legacy.example.com", "LEGACY", "vault.example.com", "VAULT"),
                loaded.gateway().tls().passthroughSni(),
                "one resolved ${VAR} must supply every entry of a schema-declared map");
    }

    @Test
    void stripsEachPairOfASubstitutedMap() throws Exception {
        // Arrange — an operator writing a readable, space-separated map must not thereby ship SNI
        // hostnames with leading blanks, which the case-insensitive host comparison would never match.
        writeConfig("gateway.yaml", """
                version: 1
                tls:
                  passthrough_sni: "${SHERIFF_PASSTHROUGH_SNI}"
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of("SHERIFF_PASSTHROUGH_SNI",
                " legacy.example.com = LEGACY , vault.example.com = VAULT ")).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals(Map.of("legacy.example.com", "LEGACY", "vault.example.com", "VAULT"),
                loaded.gateway().tls().passthroughSni(),
                "both halves of each substituted pair must be stripped");
    }

    @Test
    void splitsEachPairOnItsFirstSeparatorOnly() throws Exception {
        // Arrange — splitting on EVERY '=' would silently truncate a value that legitimately carries
        // one. The key cannot contain '=' (it is a hostname), so the first occurrence is unambiguous
        // and everything after it belongs to the value.
        writeConfig("gateway.yaml", """
                version: 1
                tls:
                  passthrough_sni: "${SHERIFF_PASSTHROUGH_SNI}"
                """);

        // Act
        ConfigLoader.LoadedConfig loaded =
                loader(Map.of("SHERIFF_PASSTHROUGH_SNI", "legacy.example.com=ALIAS=WITH=EQUALS")).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals(Map.of("legacy.example.com", "ALIAS=WITH=EQUALS"),
                loaded.gateway().tls().passthroughSni(),
                "only the FIRST '=' separates the pair — a later one belongs to the value and must "
                        + "survive the round trip rather than being silently dropped");
    }

    /**
     * Round trip of {@code jwks.max_staleness_seconds}: the key passes the bundled schema and binds
     * to the {@code IssuerConfig.Jwks.maxStalenessSeconds} component, and an issuer omitting it binds {@code null}
     * (the bound off) rather than a default.
     */
    @Test
    void bindsTheJwksMaxStalenessKeyAndLeavesAnOmittedOneNull() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                token_validation:
                  issuers:
                    - name: bounded
                      issuer: https://idp.example/realms/bounded
                      jwks:
                        source: http
                        url: https://idp.example/realms/bounded/certs
                        max_staleness_seconds: 1800
                    - name: unbounded
                      issuer: https://idp.example/realms/unbounded
                      jwks:
                        source: http
                        url: https://idp.example/realms/unbounded/certs
                """);

        var loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        List<IssuerConfig> issuers = Objects.requireNonNull(loaded.gateway().tokenValidation()).issuers();
        assertEquals(Integer.valueOf(1800), Objects.requireNonNull(issuers.get(0).jwks()).maxStalenessSeconds(),
                "the declared key binds to the record component");
        assertNull(Objects.requireNonNull(issuers.get(1).jwks()).maxStalenessSeconds(),
                "an omitted key binds null, the bound off");
    }

    @Test
    void refusesAPairCarryingNoSeparatorWithoutEchoingTheResolvedValue() throws Exception {
        // Arrange — the malformed input stays a TextNode and is refused by the schema-validation pass,
        // which is the file's established discipline: the diagnostic names the expected and actual
        // TYPES and never the value, so a resolved secret cannot reach a ConfigError. The no-echo leg
        // is pinned here rather than on the empty-resolution test below, where the resolved value is
        // the empty string and a "no message contains it" assertion would be vacuous.
        writeConfig("gateway.yaml", """
                version: 1
                tls:
                  passthrough_sni: "${SHERIFF_PASSTHROUGH_SNI}"
                """);
        String malformed = "legacy.example.com=LEGACY,vault.example.com";

        // Act
        ConfigLoader loader = loader(Map.of("SHERIFF_PASSTHROUGH_SNI", malformed));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && "/tls/passthrough_sni".equals(error.pointer())),
                () -> "a pair carrying no '=' must leave the value a string and be refused at the key's "
                        + "own pointer rather than binding a partial map, got: " + exception.errors());
        assertTrue(exception.errors().stream()
                        .noneMatch(error -> error.message().contains("LEGACY")
                                || error.message().contains("legacy.example.com")),
                () -> "no error may echo the resolved map — an SNI-to-alias map is topology "
                        + "intelligence, got: " + exception.errors());
    }

    @Test
    void refusesAnEmptyResolutionAtAMapDestination() throws Exception {
        // Arrange — the substitution-site refusal is deliberately NOT widened to object destinations:
        // its argument (a validator cannot tell an explicitly-empty list from one a variable emptied)
        // is a property of lists alone. An empty resolution here therefore fails through the ordinary
        // type-mismatch path instead, which is a weaker diagnostic but still a loud one.
        writeConfig("gateway.yaml", """
                version: 1
                tls:
                  passthrough_sni: "${SHERIFF_PASSTHROUGH_SNI}"
                """);

        // Act
        ConfigLoader loader = loader(Map.of("SHERIFF_PASSTHROUGH_SNI", ""));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && "/tls/passthrough_sni".equals(error.pointer())),
                () -> "an empty resolution at a map destination must fail the boot at the key's own "
                        + "pointer rather than binding an empty map, got: " + exception.errors());
    }

    @Test
    void suppliesAMapAtAPointerThisPlanNeverNames() throws Exception {
        // Arrange — the un-gated claim for the object arm, mirroring
        // suppliesAListAtAPointerThisPlanNeverNames: the arm is selected by the declared `object` type
        // alone, so it reaches routes[].forward.set_headers in an ENDPOINT document exactly as it
        // reaches tls.passthrough_sni in gateway.yaml. A pointer-gated implementation restricted to
        // the motivating key would fail here and nowhere else.
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/api.yaml", """
                endpoint:
                  id: api
                  base_url: alias-api
                  auth:
                    require: bearer
                  routes:
                    - id: r1
                      match:
                        path_prefix: /api
                      forward:
                        set_headers: "${SHERIFF_SET_HEADERS}"
                """);

        // Act
        ConfigLoader.LoadedConfig loaded =
                loader(Map.of("SHERIFF_SET_HEADERS", "x-tenant=acme,x-region=eu")).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals(Map.of("x-tenant", "acme", "x-region", "eu"),
                loaded.endpoints().getFirst().routes().getFirst().forward().setHeaders(),
                "the map-valued rule keys on the declared object type alone, so it must reach every "
                        + "object-typed pointer in BOTH schemas and not just the one this plan names");
    }

    @Test
    void keepsAnArrayOfObjectsPointerFailingLoudlyAfterTheObjectArmExists() throws Exception {
        // Arrange — the regression guard for the interaction the object arm must not cause.
        // coerceList types each element by delegating back into coerce(), so an object arm reachable
        // from the ITEM type would fire for every array-of-objects pointer too, converting each
        // element into a single-entry object. The coerce() Javadoc documents the behaviour at those
        // pointers as a DELIBERATE loud refusal, so that refusal must survive the new arm unchanged.
        //
        // The pointer is chosen so the guard can actually SEE the leak. routes[].match.headers
        // declares object items that are `required: [name]` with everything else optional, so
        // {"name": "..."} is a VALID item: under a leak the document binds and this test goes red.
        // An array-of-objects pointer whose items require several keys would keep failing either way
        // — failing for the wrong reason — and the guard would pass while proving nothing.
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/api.yaml", """
                endpoint:
                  id: api
                  base_url: alias-api
                  auth:
                    require: bearer
                  routes:
                    - id: r1
                      match:
                        path_prefix: /api
                        headers: "${SHERIFF_MATCH_HEADERS}"
                """);

        // Act — shaped as a key=value pair precisely so that an arm leaking onto the item path would
        // produce a schema-valid item; nothing else about this value would be distinguishable.
        ConfigLoader loader = loader(Map.of("SHERIFF_MATCH_HEADERS", "name=x-tenant"));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "endpoints/api.yaml".equals(error.file())
                                && error.pointer().startsWith("/endpoint/routes/0/match/headers")),
                () -> "an array-of-objects pointer supplied from one variable must keep FAILING at its "
                        + "own pointer; binding here would mean the object arm leaked onto the item "
                        + "path and turned a documented loud refusal into a silent acceptance, got: "
                        + exception.errors());
    }

    // --- Map-valued substitution must not defeat the secrets rule ---------------------------------
    // validateSecretReferences enforces the bare-${VAR} rule on the PRE-substitution tree, so it can
    // only see a secret field the operator actually wrote. The object arm can synthesise one AFTER
    // that pass has run, which would let a defaulted placeholder — the exact form the rule refuses —
    // put a literal secret in the mounted file and still boot. The refusal therefore lives at the
    // substitution site: a whole-object substitution is refused at any pointer a SECRET_POINTERS
    // entry lies beneath.

    @Test
    void admitsAWholeSessionObjectSubstitutionBecauseTheKeyFileIsNotASecret() throws Exception {
        // Arrange — /oidc/session is object-typed, and since the sealing key moved into a key file
        // (ADR-0072) nothing beneath it is secret-classified: key_file names a location. The defaulted
        // placeholder the secrets rule refuses at a secret field is therefore admitted for the whole
        // session object, and the key file it carries binds as written.
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  issuer: "https://issuer.example.com"
                  client_id: "sheriff"
                  client_secret: "${OIDC_CLIENT_SECRET}"
                  redirect_uri: "https://gw.example.com/callback"
                  session: "${SHERIFF_SESSION:-key_file=/run/keys/session.key}"
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of("OIDC_CLIENT_SECRET", "s3cr3t")).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals("/run/keys/session.key", loaded.gateway().oidc().session().keyFile(),
                "the session object holds no secret-classified field any more, so supplying it whole from "
                        + "one variable must bind rather than be refused by the secrets rule");
    }

    @Test
    void refusesAWholeObjectSubstitutionThatWouldSynthesiseTheClientSecret() throws Exception {
        // Arrange — /oidc is object-typed and /oidc/client_secret is the one secret-classified pointer,
        // so the enclosing block is refused: the defaulted placeholder would otherwise launder a literal
        // secret past the pre-substitution secrets pass.
        writeConfig("gateway.yaml", """
                version: 1
                oidc: "${SHERIFF_OIDC:-client_secret=s3cr3t}"
                """);

        // Act
        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && "/oidc".equals(error.pointer())
                                && error.message().contains("secret-classified field")),
                () -> "supplying the whole oidc object from one variable must be refused at that "
                        + "pointer by the secrets rule, got: " + exception.errors());
        assertTrue(exception.errors().stream().noneMatch(error -> error.message().contains("s3cr3t")),
                () -> "the refusal must never echo the resolved secret, got: " + exception.errors());
    }

    @Test
    void stillAcceptsABareReferenceWrittenAtTheSecretFieldItself() throws Exception {
        // Arrange — the matched positive control for the refusal above. The refusal is scoped to the
        // ENCLOSING object; the supported form — a bare ${VAR} at the secret field, where the
        // pre-substitution pass can see and check it — must keep working unchanged.
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  issuer: "https://issuer.example.com"
                  client_id: "sheriff"
                  client_secret: "${OIDC_CLIENT_SECRET}"
                  redirect_uri: "https://gw.example.com/callback"
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of("OIDC_CLIENT_SECRET", "s3cr3t")).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals("s3cr3t", loaded.gateway().oidc().clientSecret(),
                "a bare ${VAR} at the secret field itself must keep resolving");
    }

    // --- oidc.client_authentication.key_file: a location, not a secret -----------------------------
    // The key file is a path on a mount, so it is NOT secret-classified: every spelling the secrets
    // rule refuses at /oidc/client_secret — a literal, a defaulted placeholder — is admitted here.
    // Each case asserts the path the bound OidcConfig carries, which is what shows that the
    // client_authentication block binds at all and that its value reaches the model unredacted.

    /**
     * One case per spelling of {@code oidc.client_authentication.key_file}.
     *
     * @return (case description, the YAML scalar written at {@code key_file}, the environment, the path
     *         the bound model must carry)
     */
    static Stream<Arguments> clientAuthenticationKeyFileSpellings() {
        return Stream.of(
                Arguments.of("a literal path", "/etc/sheriff/keys/client-auth.pem", Map.of(),
                        "/etc/sheriff/keys/client-auth.pem"),
                Arguments.of("a bare ${VAR} reference", "\"${SHERIFF_CLIENT_KEY_FILE}\"",
                        Map.of("SHERIFF_CLIENT_KEY_FILE", "/run/keys/from-environment.pem"),
                        "/run/keys/from-environment.pem"),
                Arguments.of("a defaulted ${VAR:-default} placeholder left unset",
                        "\"${SHERIFF_CLIENT_KEY_FILE:-/run/keys/default.pem}\"", Map.of(),
                        "/run/keys/default.pem"));
    }

    @ParameterizedTest(name = "client_authentication.key_file accepts {0}")
    @MethodSource("clientAuthenticationKeyFileSpellings")
    void bindsClientAuthenticationKeyFile(String description, String keyFileYaml, Map<String, String> environment,
            String expectedPath) throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  issuer: "https://issuer.example.com"
                  client_id: "sheriff"
                  redirect_uri: "https://gw.example.com/callback"
                  client_authentication:
                    key_file: %s
                """.formatted(keyFileYaml));

        ConfigLoader.LoadedConfig loaded = loader(environment).load(IGNORE_DEFAULTED);

        assertAll(description,
                () -> assertEquals(expectedPath, loaded.gateway().oidc().clientAuthentication().keyFile(),
                        "the key file is a location: it binds as written or as resolved, never redacted"),
                () -> assertNull(loaded.gateway().oidc().clientSecret(),
                        "a document declaring only the key file carries no client secret"));
    }

    @Test
    void omittedClientAuthenticationBlockBindsAsAbsent() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  issuer: "https://issuer.example.com"
                  client_id: "sheriff"
                  redirect_uri: "https://gw.example.com/callback"
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertNull(loaded.gateway().oidc().clientAuthentication(),
                "an omitted client_authentication block binds as absent, which selects a generated key");
    }

    // --- oidc.session.key_file: a location, not a secret (ADR-0072) --------------------------------
    // The cookie sealing key is read from a file the configuration names by path, so the path is NOT
    // secret-classified: a literal, a bare ${VAR} reference and a defaulted placeholder all bind.

    /**
     * One case per spelling of {@code oidc.session.key_file}.
     *
     * @return (case description, the YAML scalar written at {@code key_file}, the environment, the path
     *         the bound session must carry)
     */
    static Stream<Arguments> sessionKeyFileSpellings() {
        return Stream.of(
                Arguments.of("a literal path", "/etc/sheriff/keys/session.key", Map.of(),
                        "/etc/sheriff/keys/session.key"),
                Arguments.of("a bare ${VAR} reference", "\"${SHERIFF_SESSION_KEY_FILE}\"",
                        Map.of("SHERIFF_SESSION_KEY_FILE", "/run/keys/from-environment.key"),
                        "/run/keys/from-environment.key"),
                Arguments.of("a defaulted ${VAR:-default} placeholder left unset",
                        "\"${SHERIFF_SESSION_KEY_FILE:-/run/keys/default.key}\"", Map.of(),
                        "/run/keys/default.key"));
    }

    @ParameterizedTest(name = "session.key_file accepts {0}")
    @MethodSource("sessionKeyFileSpellings")
    void bindsSessionKeyFile(String description, String keyFileYaml, Map<String, String> environment,
            String expectedPath) throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  issuer: "https://issuer.example.com"
                  client_id: "sheriff"
                  redirect_uri: "https://gw.example.com/callback"
                  session:
                    mode: cookie
                    key_file: %s
                """.formatted(keyFileYaml));

        ConfigLoader.LoadedConfig loaded = loader(environment).load(IGNORE_DEFAULTED);

        assertAll(description,
                () -> assertEquals(expectedPath, loaded.gateway().oidc().session().keyFile(),
                        "the sealing key file is a location: it binds as written or as resolved"),
                () -> assertTrue(loaded.gateway().oidc().session().toString().contains(expectedPath),
                        "a location is rendered as it is, never redacted"));
    }

    /**
     * Pins the observable break of moving the sealing key into a key file: a {@code gateway.yaml}
     * that still declares the removed {@code oidc.session.encryption_key} does not start.
     * <p>
     * Like the removed {@code previous_key}, this is a schema-level refusal — {@code oidc.session}
     * declares {@code additionalProperties: false} — and deliberately a clean break with no
     * accept-and-ignore shim: tolerating the key would leave an operator believing sessions are sealed
     * under the key they passed while a generated one is in force.
     */
    @Test
    void rejectsRemovedEncryptionKeyAtBoot() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  issuer: "https://issuer.example.com"
                  client_id: "sheriff"
                  redirect_uri: "https://gw.example.com/callback"
                  session:
                    mode: cookie
                    encryption_key: "${SHERIFF_SESSION_KEY}"
                """);

        ConfigLoader loader = loader(Map.of("SHERIFF_SESSION_KEY", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertAll(
                () -> assertTrue(exception.errors().stream()
                                .anyMatch(error -> "gateway.yaml".equals(error.file())
                                        && error.pointer().startsWith("/oidc/session")),
                        () -> "a config still declaring the removed oidc.session.encryption_key must fail the "
                                + "boot under additionalProperties: false, got: " + exception.errors()),
                () -> assertTrue(exception.errors().stream()
                                .noneMatch(error -> error.message().contains("AAAAAAAAAAAA")),
                        () -> "the refusal must never echo the resolved key material, got: " + exception.errors()));
    }

    // --- Destination-type walk: $ref, patternProperties, and the numeric arms ---------------------
    // The walk's indirection resolvers had no coverage at all: no test resolved a local $ref, none
    // drove a key described only by patternProperties, and neither numeric arm past the int range was
    // ever reached — so the whole indirection machinery could have been deleted without a test
    // noticing. Each test below asserts the OBSERVABLE consequence (the bound value, or the collected
    // ConfigError), never a private resolver's return.

    @Test
    void typesAScalarReachedThroughALocalSchemaRef() throws Exception {
        // Arrange — /endpoint/routes/*/security_filter is declared as `$ref: #/$defs/securityFilter`,
        // so allowed_paths is only reachable by following the indirection. Stop at the $ref node and
        // the destination type is left unpinned, which sends "123" through shape inference and
        // retypes it to an integer — and the referenced subschema declares the items string, so the
        // document stops binding.
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/api.yaml", """
                endpoint:
                  id: api
                  base_url: alias-api
                  auth:
                    require: bearer
                  routes:
                    - id: r1
                      match:
                        path_prefix: /api
                      security_filter:
                        allowed_paths: ["${SHERIFF_PATH}"]
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of("SHERIFF_PATH", "123")).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals(List.of("123"),
                loaded.endpoints().getFirst().routes().getFirst().securityFilter().allowedPaths(),
                "a scalar behind a local $ref must be typed from the REFERENCED subschema — without "
                        + "following the $ref the type is unpinned, \"123\" is inferred as an integer, "
                        + "and the declared string items refuse the document");
    }

    @Test
    void typesAScalarUnderAKeyDescribedOnlyByPatternProperties() throws Exception {
        // Arrange — /anchors carries no `properties` at all: every anchor is described solely by the
        // patternProperties entry ^[a-z][a-z0-9_-]*$. Reaching max_body_bytes therefore requires
        // matching the anchor's own name against that pattern, and then following a second $ref
        // (security_filter -> #/$defs/securityFilter).
        writeConfig("gateway.yaml", """
                version: 1
                anchors:
                  api-public:
                    path_prefix: /api
                    type: proxy
                    access: public
                    security_filter:
                      max_body_bytes: "${SHERIFF_MAX_BODY}"
                """);

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of("SHERIFF_MAX_BODY", "4096")).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals(4096, loaded.gateway().anchors().get("api-public").securityFilter().maxBodyBytes(),
                "a scalar under a patternProperties-described key must still be typed from the "
                        + "matched subschema — an unmatched key leaves the type unpinned and the "
                        + "integer field unbound");
    }

    @Test
    void refusesAnAnchorKeyNoPatternPropertiesEntryDescribes() throws Exception {
        // Arrange — an uppercase anchor name matches neither the patternProperties entry nor any
        // `properties` key, and /anchors sets additionalProperties: false, so the walk runs off the
        // described schema part-way through the pointer and the document is refused.
        writeConfig("gateway.yaml", """
                version: 1
                anchors:
                  API:
                    path_prefix: /api
                    type: proxy
                    access: public
                    security_filter:
                      max_body_bytes: "${SHERIFF_MAX_BODY}"
                """);

        // Act
        ConfigLoader loader = loader(Map.of("SHERIFF_MAX_BODY", "4096"));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && error.pointer().contains("anchors")),
                () -> "an anchor name outside the declared pattern must be refused at its own "
                        + "pointer rather than silently accepted, got: " + exception.errors());
    }

    @Test
    void keepsAnIntegerBeyondTheIntRangeWideEnoughToBeRefusedRatherThanWrapped() throws Exception {
        // Arrange — the substituted value is a valid JSON integer, so schema validation passes it;
        // the binding to `int version` is what refuses it. That refusal is the observable proof the
        // coercion widened to a long: narrowing it to an int would WRAP this value to -2147483648
        // and bind silently, giving the operator a version they never wrote.
        writeConfig("gateway.yaml", "version: \"${CONFIG_VERSION}\"\n");

        // Act
        ConfigLoader loader = loader(Map.of("CONFIG_VERSION", "2147483648"));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && error.pointer().contains("version")),
                () -> "a beyond-int integer must be carried at full width and refused by the bind AT "
                        + "ITS OWN POINTER — naming only the file would be satisfied by any other "
                        + "refusal path this document could take, got: " + exception.errors());
        assertTrue(exception.errors().stream()
                        .noneMatch(error -> error.message().contains(String.valueOf(Integer.MIN_VALUE))),
                () -> "no error may report the wrapped value a narrowing coercion would have "
                        + "produced — seeing it means the width was lost before the bind refused it, "
                        + "got: " + exception.errors());
    }

    @Test
    void keepsAnAllDigitSubstitutionThatOverflowsALongAsTextOnAnIntegerField() throws Exception {
        // Arrange — all digits, so it matches the integer shape, but too wide for a long. The parse
        // failure must degrade to text for schema validation to refuse, never propagate out of the
        // loader as a NumberFormatException.
        writeConfig("gateway.yaml", "version: \"${CONFIG_VERSION}\"\n");
        String widerThanALong = "9".repeat(25);

        // Act
        ConfigLoader loader = loader(Map.of("CONFIG_VERSION", widerThanALong));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && error.pointer().contains("version")),
                () -> "an all-digit value too wide for a long must be collected as an error at its "
                        + "own pointer, not thrown out of the loader, got: " + exception.errors());
        assertTrue(exception.errors().stream()
                        .noneMatch(error -> error.message().contains(widerThanALong)),
                () -> "no error may echo the resolved scalar, got: " + exception.errors());
    }

    @Test
    void refusesTheManagementPortWhateverShapeItsSubstitutionTakes() throws Exception {
        // Arrange — /management/port declares `not: {}` and no `type`, so the schema pins no scalar
        // type there and the substituted value falls through to shape inference. The refusal must
        // come from the schema's own sentence regardless, so a boolean-looking placeholder cannot
        // slip a deployment-bound knob past the gate.
        writeConfig("gateway.yaml", """
                version: 1
                management:
                  port: "${SHERIFF_MANAGEMENT_PORT}"
                """);

        // Act
        ConfigLoader loader = loader(Map.of("SHERIFF_MANAGEMENT_PORT", "true"));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> MANAGEMENT_PORT_REJECTION.equals(error.message())),
                () -> "the management port must be refused with the schema's own actionable "
                        + "sentence however the placeholder resolves, got: " + exception.errors());
    }

    // --- Read-failure arms -----------------------------------------------------------------------
    // Both file-read failure paths were uncovered, so the loader's collect-all-errors contract was
    // unasserted exactly where it matters most: a read that fails must become a ConfigError, never
    // an exception escaping load().

    @Test
    void collectsAnErrorForAConfigFileThatCannotBeOpened() throws Exception {
        // Arrange — the file exists and stats as a regular file, so the not-found branch is passed;
        // opening it is what fails. Permissions are the deterministic way to stage that.
        Path gateway = configDir.resolve("gateway.yaml");
        Files.writeString(gateway, "version: 1\n");
        try {
            Files.setPosixFilePermissions(gateway, Set.of());
        } catch (IOException | UnsupportedOperationException unsupported) {
            assumeTrue(false, "POSIX permissions are unavailable here: " + unsupported.getMessage());
        }
        assumeTrue(Files.isRegularFile(gateway), "the staged file must still stat as a regular file");
        assumeTrue(!Files.isReadable(gateway),
                "the staged file must be genuinely unreadable — a privileged user bypasses the mode");

        // Act
        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && error.message().contains("cannot read configuration file")),
                () -> "an unopenable file must be COLLECTED as an error — the loader's contract is "
                        + "to aggregate every problem, not to throw the first I/O failure through, "
                        + "got: " + exception.errors());
        Files.setPosixFilePermissions(gateway, PosixFilePermissions.fromString("rw-------"));
    }

    @Test
    void collectsAnErrorForAConfigFileTheParserRejects() throws Exception {
        // Arrange — the bomb pre-pass decodes the snapshot as UTF-8 with replacement, so a malformed
        // byte composes cleanly there; the bind reads the same bytes strictly and fails. That gap is
        // exactly the parse-failure arm, and it must surface as a collected error.
        byte[] malformedUtf8 = {'v', 'e', 'r', 's', 'i', 'o', 'n', ':', ' ', '"', (byte) 0xFF, '"', '\n'};
        Files.write(configDir.resolve("gateway.yaml"), malformedUtf8);

        // Act
        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && error.message().contains("cannot read configuration file")),
                () -> "a file the parser rejects must be collected as the READ-FAILURE error rather "
                        + "than throwing an IOException out of load() — naming only the file would "
                        + "also be satisfied by a schema or secrets refusal this document never "
                        + "reaches, got: " + exception.errors());
    }

    @Test
    void rejectsLiteralSecretValue() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  issuer: "https://issuer.example.com"
                  client_id: "sheriff"
                  client_secret: "literal-not-a-reference"
                  redirect_uri: "https://gw.example.com/callback"
                """);

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> error.pointer().contains("client_secret")
                                && error.message().contains("bare ${VAR}")),
                () -> "a literal client_secret must be rejected by the secrets rule, got: " + exception.errors());
    }

    @Test
    void rejectsDefaultedSecretValue() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  issuer: "https://issuer.example.com"
                  client_id: "sheriff"
                  client_secret: "${OIDC_CLIENT_SECRET:-fallback}"
                  redirect_uri: "https://gw.example.com/callback"
                """);

        ConfigLoader loader = loader(Map.of("OIDC_CLIENT_SECRET", "s3cr3t"));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> error.pointer().contains("client_secret")),
                () -> "a defaulted secret placeholder must be rejected — a secret must be a bare ${VAR} reference, got: "
                        + exception.errors());
    }

    /**
     * Pins the observable break of collapsing the cookie key material to a single key: a
     * {@code gateway.yaml} that still declares the removed {@code oidc.session.previous_key} does
     * not start.
     * <p>
     * This is a schema-level refusal, not a validator rule — {@code oidc.session} declares
     * {@code additionalProperties: false}, so removing the property from the schema converts every
     * lingering declaration into a boot failure. That is deliberately a clean break with no
     * accept-and-ignore shim: silently tolerating the key would leave an operator believing a
     * rotation key is still in force when nothing reads it. The operator remedy is to delete the line.
     */
    @Test
    void rejectsRetiredPreviousKeyAtBoot() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  issuer: "https://issuer.example.com"
                  client_id: "sheriff"
                  client_secret: "${OIDC_CLIENT_SECRET}"
                  redirect_uri: "https://gw.example.com/callback"
                  session:
                    mode: cookie
                    key_file: /run/keys/session.key
                    previous_key: "${SHERIFF_SESSION_KEY_PREVIOUS}"
                """);

        ConfigLoader loader = loader(Map.of(
                "OIDC_CLIENT_SECRET", "s3cr3t",
                "SHERIFF_SESSION_KEY_PREVIOUS", "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && error.pointer().contains("session")),
                () -> "a config still declaring the removed oidc.session.previous_key must fail the boot "
                        + "under additionalProperties: false, got: " + exception.errors());
    }

    @Test
    void strayYmlEndpointFileFailsTheBoot() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/orders.yml", """
                endpoint:
                  id: orders
                  base_url: ORDERS
                """);

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> error.file().contains("orders.yml")
                                && error.message().contains("rename it to '.yaml'")),
                () -> "a stray '.yml' endpoint file must fail the boot, got: " + exception.errors());
    }

    /**
     * An endpoint file must declare the {@code id} it is named after. The validation rules report an
     * endpoint's violations against {@code endpoints/<id>.yaml}, so a file whose id differs would send
     * the operator to a file that does not exist; the loader refuses it against the file it actually
     * read. Exactly one error, so the mismatch is not also reported under the derived name.
     */
    @Test
    void refusesAnEndpointFileWhoseIdDiffersFromItsName() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/legacy.yaml", """
                endpoint:
                  id: redirects
                  auth:
                    require: none
                  routes:
                    - id: redirects-home
                      match:
                        path: /
                      redirect:
                        location: /home
                        status: 307
                """);

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        List<ConfigError> errors = exception.errors();
        assertEquals(1, errors.size(), () -> "expected exactly one error, got: " + errors);
        ConfigError error = errors.getFirst();
        assertAll("the refusal names the file actually loaded, both values and both fixes",
                () -> assertEquals("endpoints/legacy.yaml", error.file()),
                () -> assertEquals("/endpoint/id", error.pointer()),
                () -> assertTrue(error.message().contains("'redirects'"), error::message),
                () -> assertTrue(error.message().contains("'legacy.yaml'"), error::message),
                () -> assertTrue(error.message().contains("endpoints/redirects.yaml"), error::message),
                () -> assertTrue(error.message().contains("set the id to 'legacy'"),
                        () -> "a stem that is itself a legal id is offered as the replacement id: "
                                + error.message()));
    }

    /**
     * The id suggestion is offered only when the file stem is itself a legal endpoint id. A stem the
     * endpoint schema's {@code ^[a-z][a-z0-9-]*$} pattern refuses — the empty stem of a file named
     * exactly {@code .yaml}, an upper-case or underscore stem, a leading digit — would point the
     * operator at a value the next boot refuses, so only the rename is suggested, and the refusal
     * names the actual file rather than an empty or illegal quoted stem.
     */
    @ParameterizedTest(name = "endpoints/{0} declaring id: redirects suggests only the rename")
    @ValueSource(strings = {".yaml", "My_Redirects.yaml", "1redirects.yaml"})
    void neverSuggestsAnIdTheEndpointSchemaRefuses(String fileName) throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/" + fileName, """
                endpoint:
                  id: redirects
                  auth:
                    require: none
                  routes:
                    - id: redirects-home
                      match:
                        path: /
                      redirect:
                        location: /home
                        status: 307
                """);

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        List<ConfigError> errors = exception.errors();
        assertEquals(1, errors.size(), () -> "expected exactly one error, got: " + errors);
        ConfigError error = errors.getFirst();
        assertAll("the refusal names the actual file and suggests only the rename",
                () -> assertEquals("endpoints/" + fileName, error.file()),
                () -> assertEquals("/endpoint/id", error.pointer()),
                () -> assertTrue(error.message().contains("'" + fileName + "'"), error::message),
                () -> assertTrue(error.message().contains("endpoints/redirects.yaml"), error::message),
                () -> assertFalse(error.message().contains("set the id to"),
                        () -> "a stem outside the endpoint-id pattern must not be offered as the id: "
                                + error.message()));
    }

    /** Control: the same endpoint under its own name loads, so the refusal above is the name alone. */
    @Test
    void loadsAnEndpointFileNamedAfterItsId() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/redirects.yaml", """
                endpoint:
                  id: redirects
                  auth:
                    require: none
                  routes:
                    - id: redirects-home
                      match:
                        path: /
                      redirect:
                        location: /home
                        status: 307
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertEquals(List.of("redirects"), loaded.endpoints().stream().map(EndpointConfig::id).toList());
    }

    /**
     * The endpoint id and the route id each pass one schema pattern before any code formats them, and
     * the route-table refusal messages and the route-id log lines format them without escaping. Under
     * {@code java.util.regex}, {@code $} also matches before a final line terminator, so a pattern
     * ending in {@code $} admits a letter followed by one terminator whenever the validator applies it
     * with find semantics. Each case below is that shortest candidate — one letter, one line terminator
     * {@code java.util.regex} recognises — fed through the real loader and schema validation.
     */
    @Nested
    class IdsEndingInALineTerminator {

        private static final String REDIRECTS_ENDPOINT = """
                endpoint:
                  id: "%s"
                  auth:
                    require: none
                  routes:
                    - id: "%s"
                      match:
                        path: /
                      redirect:
                        location: /home
                        status: 307
                """;

        /** @return the YAML double-quoted escape of one code point */
        private static String yamlEscape(int codePoint) {
            return "\\u%04X".formatted(codePoint);
        }

        private static void assertIdPatternRefusalAt(List<ConfigError> errors, String file, String pointer) {
            assertTrue(errors.stream().anyMatch(error -> file.equals(error.file())
                            && pointer.equals(error.pointer())
                            && error.message().contains("a-z0-9-")),
                    () -> "expected the id pattern to refuse " + file + " at " + pointer + ", got: " + errors);
        }

        @ParameterizedTest(name = "route id: a letter followed by code point {0}")
        @ValueSource(ints = {0x0A, 0x0D, 0x85, 0x2028, 0x2029})
        void refusesARouteIdEndingInALineTerminator(int terminator) throws Exception {
            writeConfig("gateway.yaml", "version: 1\n");
            writeConfig("endpoints/redirects.yaml",
                    REDIRECTS_ENDPOINT.formatted("redirects", "a" + yamlEscape(terminator)));

            List<ConfigError> errors = loadErrors();

            assertIdPatternRefusalAt(errors, "endpoints/redirects.yaml", "/endpoint/routes/0/id");
        }

        @ParameterizedTest(name = "endpoint id: a letter followed by code point {0}")
        @ValueSource(ints = {0x0A, 0x0D, 0x85, 0x2028, 0x2029})
        void refusesAnEndpointIdEndingInALineTerminator(int terminator) throws Exception {
            // The file is named after the id, terminator included, so the name-equals-id refusal cannot be
            // what stops it: only the id pattern can.
            String fileName = "endpoints/a" + Character.toString(terminator) + ".yaml";
            writeConfig("gateway.yaml", "version: 1\n");
            writeConfig(fileName, REDIRECTS_ENDPOINT.formatted("a" + yamlEscape(terminator), "home"));

            List<ConfigError> errors = loadErrors();

            assertIdPatternRefusalAt(errors, fileName, "/endpoint/id");
        }

        @Test
        void refusesARouteIdCarryingATab() throws Exception {
            // Control: a control character the id character class itself refuses, so the assertion above
            // is shown to see a pattern refusal at the route-id pointer.
            writeConfig("gateway.yaml", "version: 1\n");
            writeConfig("endpoints/redirects.yaml", REDIRECTS_ENDPOINT.formatted("redirects", "a\\tb"));

            assertIdPatternRefusalAt(loadErrors(), "endpoints/redirects.yaml", "/endpoint/routes/0/id");
        }
    }

    @Test
    void bindingOrSchemaErrorNeverEchoesResolvedSecret() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  issuer: "https://issuer.example.com"
                  client_id: "sheriff"
                  client_secret: "${OIDC_CLIENT_SECRET}"
                  redirect_uri: "https://gw.example.com/callback"
                  bogus_unknown_key: "trigger-an-error"
                """);

        ConfigLoader loader = loader(Map.of("OIDC_CLIENT_SECRET", "s3cr3t-topsecret-value"));
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream()
                        .noneMatch(error -> error.message().contains("s3cr3t-topsecret-value")),
                () -> "no error may echo the resolved secret value, got: " + exception.errors());
    }

    @Test
    void rejectsYamlExceedingAliasExpansionLimit() throws Exception {
        // A collection anchor dereferenced far more than MAX_YAML_ALIASES (50) times. Jackson's YAMLParser
        // consumes SnakeYAML's event stream directly and never runs the Composer, so this bomb is caught
        // ONLY by ConfigLoader's SnakeYAML-native compose pre-pass — assert on the alias-specific diagnostic
        // (not merely "some ConfigLoadException") so the test fails loudly if that guard ever regresses. Were
        // the guard absent, this document would fail solely on the schema's additionalProperties rejection of
        // the unrelated top-level keys, which carries no 'alias' diagnostic.
        StringBuilder yaml = new StringBuilder("version: 1\nanchor_def: &a [1, 2, 3]\naliases:\n");
        for (int i = 0; i < 60; i++) {
            yaml.append("  - *a\n");
        }
        writeConfig("gateway.yaml", yaml.toString());

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED),
                "a YAML document exceeding the alias-expansion limit must fail the boot");

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> error.message().contains("bomb protection tripped")
                                && error.message().contains("alias")),
                () -> "the alias-expansion guard must raise its alias-specific diagnostic, not merely a schema "
                        + "violation for the unrelated top-level keys, got: " + exception.errors());
    }

    @Test
    void rejectsNestedCollectionAliasBomb() throws Exception {
        // The classic billion-laughs shape: collection anchors chained through nested levels, then the
        // deepest level dereferenced past MAX_YAML_ALIASES (50). SnakeYAML's guard counts total non-scalar
        // alias EVENTS (not the exponential expansion), so both this nested form and a flat repeat trip it
        // once the count crosses the limit — and both are missed by Jackson's Composer-less readTree path.
        StringBuilder yaml = new StringBuilder("""
                version: 1
                l0: &l0 ["lol", "lol"]
                l1: &l1 [*l0, *l0]
                l2: &l2 [*l1, *l1]
                boom:
                """);
        for (int i = 0; i < 60; i++) {
            yaml.append("  - *l2\n");
        }
        writeConfig("gateway.yaml", yaml.toString());

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED),
                "a nested/exponential alias bomb must fail the boot");

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> error.message().contains("bomb protection tripped")
                                && error.message().contains("alias")),
                () -> "a nested alias bomb must trip the alias-count guard, got: " + exception.errors());
    }

    @Test
    void acceptsAModestNumberOfCollectionAliasesWithinTheLimit() throws Exception {
        // A handful of legitimate collection aliases (well under MAX_YAML_ALIASES) must NOT trip the guard —
        // the pre-pass rejects bombs, not ordinary anchor reuse. The unrelated top-level keys still fail the
        // schema, but the point is that the compose pre-pass raises no alias diagnostic for this document.
        writeConfig("gateway.yaml", """
                version: 1
                base: &b ["a", "b"]
                reuse: [*b, *b, *b]
                """);

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream().noneMatch(error -> error.message().contains("bomb protection tripped")),
                () -> "a modest number of aliases must not trip the alias-expansion guard, got: "
                        + exception.errors());
    }

    @Test
    void bindsAConfigFileExactlyAtTheByteCap() throws Exception {
        // Arrange — the inclusive boundary: the cap refuses what EXCEEDS it, so a document sitting
        // exactly on it must still load.
        writeConfig("gateway.yaml", configDocumentOfExactly(MAX_CONFIG_FILE_BYTES));
        assertEquals(MAX_CONFIG_FILE_BYTES, Files.size(configDir.resolve("gateway.yaml")),
                "the fixture must sit exactly on the cap for the boundary to be the thing under test");

        // Act
        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        // Assert
        assertEquals(1, loaded.gateway().version(),
                "a document exactly at the byte cap must bind normally");
    }

    @Test
    void rejectsAConfigFileOneByteOverTheByteCap() throws Exception {
        // Arrange — the matched negative half of the boundary pair: one byte more than the cap allows.
        writeConfig("gateway.yaml", configDocumentOfExactly(MAX_CONFIG_FILE_BYTES + 1));

        // Act
        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED),
                "a configuration file one byte over the cap must fail the boot");

        // Assert — the refusal is a collected error, and it is the ONLY error for the file: a schema or
        // binding error alongside it would mean the over-cap document was partially bound anyway.
        List<ConfigError> gatewayErrors = exception.errors().stream()
                .filter(error -> "gateway.yaml".equals(error.file()))
                .toList();
        assertEquals(1, gatewayErrors.size(),
                () -> "the size refusal must be the only error reported for the file, got: "
                        + exception.errors());
        assertTrue(gatewayErrors.getFirst().message().contains(String.valueOf(MAX_CONFIG_FILE_BYTES)),
                () -> "the refusal must name the byte cap it enforced, got: " + gatewayErrors);
    }

    @Test
    void overCapAliasBombIsRefusedBySizeAloneProvingBothPassesShareOneSnapshot() throws Exception {
        // Arrange — an alias bomb padded past the byte cap. The size check gates the ONE snapshot that
        // both the compose-only bomb pre-pass and the bind consume, so this document must never reach
        // the composer. Were the pre-pass to reopen the file itself — the second, unbounded read this
        // deliverable removed — it would compose the whole document and report the alias diagnostic
        // alongside the size refusal. The absence of that diagnostic is what pins the single-read
        // contract against a silent reintroduction.
        StringBuilder yaml = new StringBuilder("version: 1\nanchor_def: &a [1, 2, 3]\naliases:\n");
        for (int i = 0; i < 60; i++) {
            yaml.append("  - *a\n");
        }
        yaml.append("# ").append("x".repeat(MAX_CONFIG_FILE_BYTES)).append('\n');
        writeConfig("gateway.yaml", yaml.toString());

        // Act
        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .noneMatch(error -> error.message().contains("bomb protection tripped")),
                () -> "an over-cap document must be refused before the composer ever sees it; an alias "
                        + "diagnostic here means a second, unbounded read of the file survived, got: "
                        + exception.errors());
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && error.message().contains(String.valueOf(MAX_CONFIG_FILE_BYTES))),
                () -> "expected the byte-cap refusal to be the reported failure, got: "
                        + exception.errors());
    }

    @Test
    void appliesTheByteCapToEndpointFilesToo() throws Exception {
        // Arrange — the cap is a property of "a configuration file", not of gateway.yaml specifically;
        // endpoints/*.yaml are read through the same single-snapshot path and must be bounded alike.
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/orders.yaml", configDocumentOfExactly(MAX_CONFIG_FILE_BYTES + 1));

        // Act
        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // Assert
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "endpoints/orders.yaml".equals(error.file())
                                && error.message().contains(String.valueOf(MAX_CONFIG_FILE_BYTES))),
                () -> "an over-cap endpoint file must be refused by the same byte cap, got: "
                        + exception.errors());
    }

    @Test
    void bindsWellFormedAssetContentTypeAdditions() throws Exception {
        // The schema bound on asset_defaults.content_types refuses malformed values, not the feature:
        // an ordinary addition, with and without a media-type parameter, must still bind.
        writeConfig("gateway.yaml", """
                version: 1
                asset_defaults:
                  content_types:
                    avif: image/avif
                    m4v: video/mp4;codecs=avc1
                """);

        ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(IGNORE_DEFAULTED);

        assertEquals(Map.of("avif", "image/avif", "m4v", "video/mp4;codecs=avc1"),
                loaded.gateway().assetDefaults().contentTypes(),
                "a well-formed media type, with and without a parameter, must still bind");
    }

    @Test
    void bindsAnAnchorResponseHeadersBlockAlongsideGlobalCors() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                security_headers:
                  hsts:
                    max_age: 31536000
                  cors:
                    enabled: true
                    allowed_origins: ["https://app.example"]
                anchors:
                  frontend:
                    path_prefix: /app
                    type: proxy
                    access: public
                    security_headers:
                      hsts:
                        max_age: 600
                        include_subdomains: true
                      content_type_nosniff: true
                      frame_deny: true
                """);

        GatewayConfig gateway = loader(Map.of()).load(IGNORE_DEFAULTED).gateway();

        AnchorConfig frontend = gateway.anchors().get("frontend");
        assertAll("the anchor accepts every response security header and the global block keeps cors",
                () -> assertEquals(600, frontend.securityHeaders().hsts().maxAge()),
                () -> assertTrue(frontend.securityHeaders().contentTypeNosniff()),
                () -> assertTrue(frontend.securityHeaders().frameDeny()),
                () -> assertNull(frontend.securityHeaders().cors(), "the anchor block carries no cors"),
                () -> assertNotNull(gateway.securityHeaders().cors(), "the global block still binds cors"));
    }

    @Test
    void bindsUpstreamRewriteLocationAndAssetIndexAndFallback() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/web.yaml", """
                endpoint:
                  id: web
                  base_url: WEB
                  auth:
                    require: none
                  routes:
                    - id: rewritten
                      match:
                        path_prefix: /api
                      upstream:
                        path: /svc
                        rewrite_location: true
                    - id: verbatim
                      match:
                        path_prefix: /other
                    - id: spa
                      match:
                        path_prefix: /app
                      asset:
                        source: directory
                        directory: /srv/spa
                        index: index.html
                        fallback: index.html
                """);

        EndpointConfig endpoint = loader(Map.of()).load(IGNORE_DEFAULTED).endpoints().getFirst();

        RouteConfig rewritten = endpoint.routes().get(0);
        RouteConfig verbatim = endpoint.routes().get(1);
        RouteConfig spa = endpoint.routes().get(2);
        assertAll("the new keys bind through the schema and the snake_case strategy",
                () -> assertEquals(Boolean.TRUE, rewritten.upstream().rewriteLocation(),
                        "upstream.rewrite_location binds"),
                () -> assertNull(verbatim.upstream(), "a route without an upstream block binds none"),
                () -> assertEquals("index.html", spa.asset().index(), "asset.index binds"),
                () -> assertEquals("index.html", spa.asset().fallback(), "asset.fallback binds"));
    }

    @Test
    void refusesAnUnknownKeyBesideAssetIndexAndFallback() throws Exception {
        // THE CONTROL for the binding test above: the asset block still declares additionalProperties:
        // false, so a misspelt key next to the new ones is refused rather than silently ignored.
        writeConfig("gateway.yaml", "version: 1\n");
        writeConfig("endpoints/web.yaml", """
                endpoint:
                  id: web
                  auth:
                    require: none
                  routes:
                    - id: spa
                      match:
                        path_prefix: /app
                      asset:
                        source: directory
                        directory: /srv/spa
                        index_file: index.html
                """);

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream().anyMatch(error -> error.file().contains("web.yaml")),
                () -> "a misspelt asset key must be refused at schema load, got: " + exception.errors());
    }

    @Test
    void refusesAnAssetContentTypeValueCarryingATrailingNewline() throws Exception {
        // The value is served verbatim as the asset's Content-Type response header, so a trailing CR/LF is a
        // response-header-injection vector. Both patterns in this block terminate with a negative lookahead
        // rather than '$' because '$' also matches before a final line terminator: the validator library
        // currently applies 'pattern' with whole-input semantics, under which '$' would be safe, but the
        // lookahead makes the bound hold under find() semantics too rather than depending on that choice.
        writeConfig("gateway.yaml", """
                version: 1
                asset_defaults:
                  content_types:
                    avif: "image/avif\\n"
                """);

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        // The refusal echoes the offending pattern verbatim, so assert on that rather than on the surrounding
        // sentence — the validator's diagnostics are localized and the sentence changes with the JVM locale.
        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && "/asset_defaults/content_types/avif".equals(error.pointer())
                                && error.message().contains("(?![\\s\\S])")),
                () -> "a content-type value with a trailing newline must be refused by the value pattern at "
                        + "its own pointer, got: " + exception.errors());
    }

    @Test
    void refusesAnAssetContentTypeExtensionKeyCarryingATrailingNewline() throws Exception {
        // The KEY half must close its anchor exactly as the value half does. A 'png\n' key is not the same
        // string as 'png', so it slips past the add-only boot fence (which compares against the built-in
        // extension set) and re-opens the immutability bound that stops an operator remapping a built-in
        // extension — the stored-XSS lever the add-only rule exists to close. Pinned here so the bound is
        // asserted at the gate that actually runs, not inferred from the pattern text.
        writeConfig("gateway.yaml", """
                version: 1
                asset_defaults:
                  content_types:
                    "png\\n": image/png
                """);

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

        assertTrue(exception.errors().stream()
                        .anyMatch(error -> "gateway.yaml".equals(error.file())
                                && "/asset_defaults/content_types".equals(error.pointer())
                                && error.message().contains("^[a-z0-9]+(?![\\s\\S])")),
                () -> "an extension key with a trailing newline must be refused by the propertyNames pattern, "
                        + "got: " + exception.errors());
    }

    @Test
    void scansAnOversizedAssetContentTypeValueWithoutExhaustingTheStack() throws Exception {
        // 50 000 well-formed ';name=value' parameters plus a trailing newline: a ~200 KB value that is both
        // over the schema's maxLength AND malformed, so BOTH keywords must report. The maxLength refusal
        // proves the cap fired; the pattern refusal proves the regex engine actually SCANNED the whole input
        // instead of dying on it. The superseded nested-quantifier pattern compiled to a java.util.regex Loop
        // node that recursed once per parameter, so this input threw StackOverflowError out of the schema
        // gate — which runs BEFORE bind, and therefore before ConfigValidator's hardened possessive pattern
        // is ever reached. A StackOverflowError escaping here is the regression.
        writeConfig("gateway.yaml", """
                version: 1
                asset_defaults:
                  content_types:
                    avif: "text/plain%s\\n"
                """.formatted(";a=b".repeat(50_000)));

        ConfigLoader loader = loader(Map.of());
        ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED),
                "an oversized malformed content-type value must fail the boot as an aggregated "
                        + "ConfigLoadException, never as a StackOverflowError out of the regex engine");

        List<ConfigError> contentTypeErrors = exception.errors().stream()
                .filter(error -> "gateway.yaml".equals(error.file()) && error.pointer().contains("content_types"))
                .toList();
        assertEquals(2, contentTypeErrors.size(),
                () -> "both the length cap and the shape pattern must report — one alone would mean the "
                        + "pattern never ran on the oversized input, got: " + exception.errors());
        assertTrue(contentTypeErrors.stream().anyMatch(error -> error.message().contains("255")),
                () -> "expected the maxLength refusal to name the 255-character cap, got: " + contentTypeErrors);
    }

    /**
     * Placeholder reporting: every unset {@code ${VAR}} of a scalar is named in that scalar's one
     * {@link ConfigError}, and every {@code ${VAR:-default}} that fell back is reported through
     * {@link ConfigLoader#load(java.util.function.Consumer)} as a {@link DefaultedPlaceholder} carrying
     * the file, the JSON pointer and the variable name — never a value.
     */
    @Nested
    class PlaceholderReporting {

        private static final String GATEWAY_WITH_DEFAULTED_RETURN_URL = """
                version: 1
                oidc:
                  login:
                    path: /auth/login
                    default_return_url: "/app/${TAB:-%s}"
                """;

        /**
         * The endpoint-side default sits in the redirect target, not in the {@code id}: an endpoint's
         * id must equal its file name, so a defaulted id would put the default literal into the file
         * name every recorded entry carries — which is exactly what these tests assert never happens.
         */
        private static final String ENDPOINT_WITH_DEFAULTED_LOCATION = """
                endpoint:
                  id: home
                  auth:
                    require: none
                  routes:
                    - id: home
                      match:
                        path: /home
                      redirect:
                        location: "/home/${PAGE:-%s}"
                        status: 302
                """;

        private String sentinel() {
            return "sentinel" + Generators.letterStrings(6, 12).next().toLowerCase(Locale.ROOT);
        }

        @Test
        void namesEveryUnsetVariableOncePerScalarWithItsPointer() throws Exception {
            String setValue = sentinel();
            String defaultValue = sentinel();
            writeConfig("gateway.yaml", """
                    version: 1
                    oidc:
                      redirect_uri: "https://${SET_HOST}/${FIRST_MISSING}/${OPTIONAL:-%s}/${SECOND_MISSING}"
                      login:
                        path: /auth/login
                        default_return_url: "/${THIRD_MISSING}"
                    """.formatted(defaultValue));

            ConfigLoader loader = loader(Map.of("SET_HOST", setValue));
            ConfigLoadException exception = assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED));

            assertEquals(List.of(
                            new ConfigError("gateway.yaml", "/oidc/redirect_uri",
                                    "Unresolved environment variable: FIRST_MISSING, SECOND_MISSING"),
                            new ConfigError("gateway.yaml", "/oidc/login/default_return_url",
                                    "Unresolved environment variable: THIRD_MISSING")),
                    exception.errors());
            assertTrue(exception.errors().stream()
                            .noneMatch(error -> error.message().contains(setValue)
                                    || error.message().contains(defaultValue)),
                    () -> "no resolved or default value may appear in any error: " + exception.errors());
        }

        @Test
        void reportsEachAppliedDefaultWithFilePointerAndVariableName() throws Exception {
            String gatewayDefault = sentinel();
            String endpointDefault = sentinel();
            writeConfig("gateway.yaml", GATEWAY_WITH_DEFAULTED_RETURN_URL.formatted(gatewayDefault));
            writeConfig("endpoints/home.yaml", ENDPOINT_WITH_DEFAULTED_LOCATION.formatted(endpointDefault));
            List<DefaultedPlaceholder> defaulted = new ArrayList<>();

            ConfigLoader.LoadedConfig loaded = loader(Map.of()).load(defaulted::add);

            assertEquals(List.of(
                            new DefaultedPlaceholder("gateway.yaml", "/oidc/login/default_return_url", "TAB"),
                            new DefaultedPlaceholder("endpoints/home.yaml",
                                    "/endpoint/routes/0/redirect/location", "PAGE")),
                    defaulted);
            assertAll("the defaults were applied, yet no recorded field carries them",
                    () -> assertEquals("/app/" + gatewayDefault, loaded.gateway().oidc().login().defaultReturnUrl()),
                    () -> assertEquals("/home/" + endpointDefault,
                            loaded.endpoints().getFirst().routes().getFirst().redirect().location()),
                    () -> assertTrue(defaulted.stream().noneMatch(entry -> entry.toString().contains(gatewayDefault)
                                    || entry.toString().contains(endpointDefault)),
                            () -> "a default literal reached a recorded field: " + defaulted));
        }

        @Test
        void setVariablesProduceNoDefaultedEntry() throws Exception {
            writeConfig("gateway.yaml", GATEWAY_WITH_DEFAULTED_RETURN_URL.formatted(sentinel()));
            writeConfig("endpoints/home.yaml", ENDPOINT_WITH_DEFAULTED_LOCATION.formatted(sentinel()));
            List<DefaultedPlaceholder> defaulted = new ArrayList<>();

            loader(Map.of("TAB", "overview", "PAGE", "start")).load(defaulted::add);

            assertTrue(defaulted.isEmpty(), () -> "no default applied, but got " + defaulted);
        }

        @Test
        void reportsAppliedDefaultEvenWhenTheLoadFails() throws Exception {
            writeConfig("gateway.yaml", """
                    version: 1
                    oidc:
                      redirect_uri: "https://${ABSENT_HOST}/callback"
                      login:
                        path: /auth/login
                        default_return_url: "/app/${TAB:-%s}"
                    """.formatted(sentinel()));
            ConfigLoader loader = loader(Map.of());
            List<DefaultedPlaceholder> defaulted = new ArrayList<>();

            assertThrows(ConfigLoadException.class, () -> loader.load(defaulted::add));

            assertEquals(List.of(new DefaultedPlaceholder("gateway.yaml", "/oidc/login/default_return_url", "TAB")),
                    defaulted);
        }

        @Test
        void loadWithoutSinkReturnsTheSameConfiguration() throws Exception {
            writeConfig("gateway.yaml", GATEWAY_WITH_DEFAULTED_RETURN_URL.formatted(sentinel()));
            writeConfig("endpoints/home.yaml", ENDPOINT_WITH_DEFAULTED_LOCATION.formatted(sentinel()));
            ConfigLoader loader = loader(Map.of());

            ConfigLoader.LoadedConfig withoutSink = loader.load(IGNORE_DEFAULTED);
            ConfigLoader.LoadedConfig withSink = loader.load(entry -> {
                // the sink must not influence the bound result
            });

            assertEquals(withSink, withoutSink);
        }
    }

    private static final String CATALOG_ENDPOINT = """
            endpoint:
              id: orders
              auth:
                require: none
              %s
              routes:
                - id: orders-home
                  match:
                    path: /orders
                  redirect:
                    location: /orders/
                    status: 302
            """;

    private void writeCatalogEndpoint(String catalogBlock) throws IOException {
        writeConfig("endpoints/orders.yaml", CATALOG_ENDPOINT.formatted(catalogBlock));
    }

    private List<ConfigError> loadErrors() {
        ConfigLoader loader = loader(Map.of());
        return assertThrows(ConfigLoadException.class, () -> loader.load(IGNORE_DEFAULTED)).errors();
    }

    private static void assertErrorAt(List<ConfigError> errors, String file, String pointerPrefix) {
        assertTrue(errors.stream().anyMatch(error -> file.equals(error.file())
                        && error.pointer().startsWith(pointerPrefix)),
                () -> "expected a " + file + " error under " + pointerPrefix + ", got: " + errors);
    }

    @Test
    void bindsAFullPortalBlock() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                portal:
                  path: /
                  title: Applications
                  template_dir: /app/sheriff-config/portal
                  cache_seconds: 60
                  error_pages: true
                """);

        GatewayConfig gateway = loader(Map.of()).load(IGNORE_DEFAULTED).gateway();

        assertEquals(new PortalConfig("/", "Applications", "/app/sheriff-config/portal", 60, true),
                gateway.portal());
    }

    @Test
    void bindsAMinimalPortalBlockWithAbsentOptionalKeys() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                portal:
                  path: /portal
                  title: Applications
                """);

        PortalConfig portal = loader(Map.of()).load(IGNORE_DEFAULTED).gateway().portal();

        assertNotNull(portal);
        assertAll("omitted optional portal keys bind as absent",
                () -> assertNull(portal.templateDir()),
                () -> assertNull(portal.cacheSeconds()),
                () -> assertNull(portal.errorPages()));
    }

    @Test
    void omittedPortalBlockBindsAsAbsent() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");

        assertNull(loader(Map.of()).load(IGNORE_DEFAULTED).gateway().portal());
    }

    @Test
    void refusesAPortalBlockWithoutPath() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                portal:
                  title: Applications
                """);

        List<ConfigError> errors = loadErrors();

        assertErrorAt(errors, "gateway.yaml", "/portal");
        assertTrue(errors.stream().anyMatch(error -> error.message().contains("path")),
                () -> "expected the missing required key to be named, got: " + errors);
    }

    @Test
    void bindsAFullCatalogBlock() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeCatalogEndpoint("""
                catalog:
                    title: Orders
                    description: Order management
                    entry: /orders/
                    order: 10
                """.strip().replace("\n", "\n  "));

        EndpointConfig endpoint = loader(Map.of()).load(IGNORE_DEFAULTED).endpoints().getFirst();

        assertEquals(new CatalogConfig("Orders", "Order management", "/orders/", 10), endpoint.catalog());
    }

    @Test
    void omittedCatalogBlockBindsAsAbsent() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeCatalogEndpoint("enabled: true");

        assertNull(loader(Map.of()).load(IGNORE_DEFAULTED).endpoints().getFirst().catalog());
    }

    @Test
    void refusesACatalogBlockWithoutEntry() throws Exception {
        writeConfig("gateway.yaml", "version: 1\n");
        writeCatalogEndpoint("""
                catalog:
                    title: Orders
                """.strip().replace("\n", "\n  "));

        List<ConfigError> errors = loadErrors();

        assertErrorAt(errors, "endpoints/orders.yaml", "/endpoint/catalog");
        assertTrue(errors.stream().anyMatch(error -> error.message().contains("entry")),
                () -> "expected the missing required key to be named, got: " + errors);
    }

    /**
     * The YAML spelling of the server-mode {@code Cookie} cap binds to the model component the edge
     * reads ({@code ServerModeCookieHeaderCapTest} drives that component through the pre-route floor),
     * so the key both parses AND acts; an omitted key binds as absent, the secure default.
     */
    @Test
    void bindsTheServerModeCookieHeaderCap() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  session:
                    mode: server
                    store: memory
                    max_cookie_header_value_length: 2048
                """);

        OidcConfig.Session session = loader(Map.of()).load(IGNORE_DEFAULTED).gateway().oidc().session();

        assertEquals(2048, session.maxCookieHeaderValueLength());
    }

    @Test
    void refusesAServerModeCookieHeaderCapAboveTheSchemaMaximum() throws Exception {
        writeConfig("gateway.yaml", """
                version: 1
                oidc:
                  session:
                    mode: server
                    store: memory
                    max_cookie_header_value_length: 8193
                """);

        assertErrorAt(loadErrors(), "gateway.yaml", "/oidc/session/max_cookie_header_value_length");
    }
}
