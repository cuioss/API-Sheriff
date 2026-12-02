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
package de.cuioss.sheriff.gateway.config;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;

import io.smallrye.config.SmallRyeConfigBuilder;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.spi.ConfigSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link NeutralPolicyConfigSource}: the management TLS projection, the access-log
 * projection, the ordinal contract that lets a policy named in {@code gateway.yaml} outrank the same
 * knob supplied as a deployment environment variable, the silent-degradation contract for an absent or
 * malformed document, and the negative constraints that bound what the source is allowed to project.
 * <p>
 * <strong>The projection is asserted through the real config-resolution path.</strong> The
 * behaviour that matters is not what {@link NeutralPolicyConfigSource#getValue(String)} returns in
 * isolation but what the assembled {@link Config} resolves after ordinal arbitration — that is the
 * question Quarkus actually asks the source. Calling the source's own accessor would leave a
 * mechanism green while it was never exercised through the seam that uses it. Every projection
 * assertion therefore builds a {@code SmallRyeConfig} and reads the value back through the
 * {@code Config} API.
 * <p>
 * <strong>The lower-ordinal stand-in is a matched control, not scenery.</strong> A no-projection
 * assertion made against an otherwise-empty configuration proves nothing: the value would be absent
 * whether or not the source declined to project it. Each case therefore runs against a competing value
 * supplied at the environment source's ordinal, so "the deployment value survives" and "the projection
 * wins" are both positive observations rather than the absence of any observation at all.
 */
class NeutralPolicyConfigSourceTest {

    private static final String MANAGEMENT_TLS_CONFIGURATION_NAME =
            NeutralPolicyConfigSource.MANAGEMENT_TLS_CONFIGURATION_NAME;
    private static final String PLAIN_MANAGEMENT = NeutralPolicyConfigSource.PLAIN_MANAGEMENT_BUCKET;
    private static final String ACCESS_LOG_ENABLED = NeutralPolicyConfigSource.ACCESS_LOG_ENABLED;
    private static final String ACCESS_LOG_PATTERN = NeutralPolicyConfigSource.ACCESS_LOG_PATTERN;
    private static final String RECORD_REQUEST_START_TIME = NeutralPolicyConfigSource.RECORD_REQUEST_START_TIME;

    /** A value only a deployment could have supplied, so its survival is unambiguous. */
    private static final String DEPLOYMENT_SUPPLIED = "deployment-supplied-bucket";

    /** A widened pattern a deployment could try to supply: the request line carries the query string. */
    private static final String DEPLOYMENT_PATTERN = "%r %{i,Authorization}";

    /** The ordinal SmallRye gives the environment-variable source — the precedence being contested. */
    private static final int ENVIRONMENT_ORDINAL = 300;

    private static final String MANAGEMENT_TLS_DISABLED = """
            version: 1
            tls:
              min_version: "1.3"
            management:
              tls:
                enabled: false
            """;

    private static final String MANAGEMENT_TLS_ENABLED = """
            version: 1
            tls:
              min_version: "1.3"
            management:
              tls:
                enabled: true
            """;

    private static final String NO_POLICY_BLOCK = """
            version: 1
            tls:
              min_version: "1.3"
            """;

    private static final String ACCESS_LOG_ON = """
            version: 1
            access_log:
              enabled: true
            """;

    private static final String ACCESS_LOG_OFF = """
            version: 1
            access_log:
              enabled: false
            """;

    @TempDir
    Path configDir;

    private void writeGateway(String content) throws IOException {
        Files.writeString(configDir.resolve("gateway.yaml"), content);
    }

    /**
     * Resolves {@code key} the way Quarkus does — through an assembled {@link Config} — with the given
     * competing deployment values present at the environment source's ordinal.
     */
    private @Nullable String resolveAgainst(Map<String, String> deploymentValues, String key) {
        Config config = new SmallRyeConfigBuilder()
                .withSources(new NeutralPolicyConfigSource(configDir))
                .withSources(new StandInEnvironmentSource(deploymentValues))
                .build();
        return config.getOptionalValue(key, String.class).orElse(null);
    }

    private @Nullable String resolveAgainstDeploymentValue() {
        return resolveAgainst(Map.of(MANAGEMENT_TLS_CONFIGURATION_NAME, DEPLOYMENT_SUPPLIED),
                MANAGEMENT_TLS_CONFIGURATION_NAME);
    }

    @Test
    @DisplayName("The ordinal outranks the environment-variable source")
    void ordinalOutranksTheEnvironmentVariableSource() {
        assertTrue(NeutralPolicyConfigSource.ORDINAL > ENVIRONMENT_ORDINAL,
                "an ordinal at or below the environment source's 300 would let a deployment variable "
                        + "silently override a policy named in gateway.yaml");
    }

    @Nested
    @DisplayName("management block")
    class Management {

        @Test
        @DisplayName("management.tls.enabled=false selects the key-less bucket through the resolved Config")
        void disabledManagementTlsSelectsThePlainBucketThroughTheResolvedConfig() throws Exception {
            writeGateway(MANAGEMENT_TLS_DISABLED);

            assertEquals(PLAIN_MANAGEMENT, resolveAgainstDeploymentValue(),
                    "the neutral opt-out must reach the management listener through the config-resolution "
                            + "path and must outrank the deployment value — that precedence is the entire "
                            + "reason the ordinal sits above 300");
        }

        @Test
        @DisplayName("management.tls.enabled=true projects nothing, so the deployment value stands")
        void enabledManagementTlsLeavesTheDeploymentValueStanding() throws Exception {
            writeGateway(MANAGEMENT_TLS_ENABLED);

            assertEquals(DEPLOYMENT_SUPPLIED, resolveAgainstDeploymentValue(),
                    "HTTPS is the secure default and needs no key to express it; projecting one here "
                            + "would outrank QUARKUS_MANAGEMENT_TLS_CONFIGURATION_NAME and turn the two "
                            + "doors onto this lever into two competing mechanisms");
        }

        @Test
        @DisplayName("An absent management block projects nothing, so the deployment value stands")
        void absentManagementBlockLeavesTheDeploymentValueStanding() throws Exception {
            writeGateway(NO_POLICY_BLOCK);

            assertEquals(DEPLOYMENT_SUPPLIED, resolveAgainstDeploymentValue(),
                    "a document that says nothing about management TLS must leave the deployment's own "
                            + "route onto the same Quarkus key working unchanged");
        }

        @ParameterizedTest
        @DisplayName("A shape the schema will reject projects nothing rather than guessing")
        @ValueSource(strings = {
                "version: 1\nmanagement: not-a-map\n",
                "version: 1\nmanagement:\n  tls: not-a-map\n",
                "version: 1\nmanagement:\n  tls:\n    enabled: \"false\"\n",
                "version: 1\nmanagement:\n  tls:\n    enabled: 0\n"
        })
        void malformedManagementShapeLeavesTheDeploymentValueStanding(String document) throws Exception {
            writeGateway(document);

            assertEquals(DEPLOYMENT_SUPPLIED, resolveAgainstDeploymentValue(),
                    "this parse runs before the schema validates the document, so an unexpected shape must "
                            + "read as 'not explicitly disabled' — keeping TLS on is the fail-safe direction, "
                            + "and ConfigLoader reports the real error moments later");
        }
    }

    @Nested
    @DisplayName("access_log block")
    class AccessLog {

        @Test
        @DisplayName("access_log.enabled=true switches the log on with the fixed pattern, over the environment")
        void enabledAccessLogOutranksTheEnvironment() throws Exception {
            writeGateway(ACCESS_LOG_ON);
            Map<String, String> deployment = Map.of(ACCESS_LOG_ENABLED, "false", ACCESS_LOG_PATTERN,
                    DEPLOYMENT_PATTERN, RECORD_REQUEST_START_TIME, "false");

            assertAll("the gateway.yaml switch and the gateway-owned pattern",
                    () -> assertEquals("true", resolveAgainst(deployment, ACCESS_LOG_ENABLED),
                            "gateway.yaml's access_log.enabled is the one switch"),
                    () -> assertEquals(NeutralPolicyConfigSource.ACCESS_LOG_LINE_PATTERN,
                            resolveAgainst(deployment, ACCESS_LOG_PATTERN),
                            "QUARKUS_HTTP_ACCESS_LOG_PATTERN must not widen the line to the request line or a header"),
                    () -> assertEquals("true", resolveAgainst(deployment, RECORD_REQUEST_START_TIME),
                            "the duration token renders '-' unless the start time is recorded"));
        }

        @ParameterizedTest
        @DisplayName("An off, absent or malformed access_log block keeps the log off, over the environment")
        @ValueSource(strings = {
                ACCESS_LOG_OFF,
                NO_POLICY_BLOCK,
                "version: 1\naccess_log: true\n",
                "version: 1\naccess_log:\n  enabled: \"true\"\n",
                "version: 1\naccess_log:\n  enabled: 1\n"
        })
        void offAccessLogOutranksTheEnvironment(String document) throws Exception {
            writeGateway(document);
            Map<String, String> deployment = Map.of(ACCESS_LOG_ENABLED, "true", ACCESS_LOG_PATTERN,
                    DEPLOYMENT_PATTERN);

            assertAll("the environment can neither switch the log on nor change its line",
                    () -> assertEquals("false", resolveAgainst(deployment, ACCESS_LOG_ENABLED),
                            "only a literal access_log.enabled: true switches the log on — the fail-safe "
                                    + "direction for every other shape, which ConfigLoader rejects moments later"),
                    () -> assertEquals(NeutralPolicyConfigSource.ACCESS_LOG_LINE_PATTERN,
                            resolveAgainst(deployment, ACCESS_LOG_PATTERN),
                            "the pattern is projected even while the log is off, so it can never be pre-widened"));
        }

        @Test
        @DisplayName("The projection of the bound switch is the one derivation the source applies")
        void accessLogProjectionIsTheSharedDerivation() throws Exception {
            writeGateway(ACCESS_LOG_ON);

            NeutralPolicyConfigSource source = new NeutralPolicyConfigSource(configDir);

            assertEquals(NeutralPolicyConfigSource.accessLogProjection(true), source.getProperties(),
                    "ConfigProducer compares the running configuration against accessLogProjection, so the "
                            + "source must project exactly that map — no more, no less");
        }

        @Test
        @DisplayName("The fixed pattern carries no query, header, cookie or address token")
        void fixedPatternCarriesNoSensitiveToken() {
            String pattern = NeutralPolicyConfigSource.ACCESS_LOG_LINE_PATTERN;

            assertAll("every token that can carry a secret or personal data stays out of the line",
                    () -> assertFalse(pattern.contains("%U"), "%U reads the request URI, query string included"),
                    () -> assertFalse(pattern.contains("%r"), "%r is the request line, query string included"),
                    () -> assertFalse(pattern.contains("%q"), "%q is the query string"),
                    () -> assertFalse(pattern.contains("{i,"), "%{i,...} is a request header value"),
                    () -> assertFalse(pattern.contains("{o,"), "%{o,...} is a response header value"),
                    () -> assertFalse(pattern.contains("{c,"), "%{c,...} is a cookie value"),
                    () -> assertFalse(pattern.contains("{q,"), "%{q,...} is a query parameter value"),
                    () -> assertFalse(pattern.contains("ALL_REQUEST_HEADERS"), "every request header"),
                    () -> assertFalse(pattern.contains("%a"), "%a is the remote address"),
                    () -> assertFalse(pattern.contains("%h"), "%h is the remote host"),
                    () -> assertTrue(pattern.contains("%R"), "%R is the path without the query string"));
        }
    }

    @Test
    @DisplayName("The projected key set is the management opt-out plus the access-log keys")
    void projectedKeySetIsTheManagementOptOutPlusTheAccessLogKeys() throws Exception {
        writeGateway(MANAGEMENT_TLS_DISABLED);

        NeutralPolicyConfigSource source = new NeutralPolicyConfigSource(configDir);

        assertAll("projection",
                () -> assertEquals(Set.of(MANAGEMENT_TLS_CONFIGURATION_NAME, ACCESS_LOG_ENABLED, ACCESS_LOG_PATTERN),
                        source.getPropertyNames(),
                        "the key set is pinned deliberately: this source outranks every environment variable, "
                                + "so a further projected key must be a visible diff rather than an unnoticed "
                                + "widening of the policy-keys-only constraint"),
                () -> assertEquals(Map.of(MANAGEMENT_TLS_CONFIGURATION_NAME, PLAIN_MANAGEMENT, ACCESS_LOG_ENABLED,
                                "false", ACCESS_LOG_PATTERN, NeutralPolicyConfigSource.ACCESS_LOG_LINE_PATTERN),
                        source.getProperties(), "getProperties must agree with getPropertyNames"));
    }

    @Test
    @DisplayName("An absent document degrades silently rather than failing the boot early")
    void absentDocumentProjectsNoKey() {
        NeutralPolicyConfigSource source = new NeutralPolicyConfigSource(configDir);

        assertTrue(source.getProperties().isEmpty(),
                "ConfigLoader reports a missing gateway.yaml with full context moments later; failing "
                        + "here would replace that diagnostic with a context-free config-system error");
    }

    @Test
    @DisplayName("A malformed document degrades silently rather than failing the boot early")
    void malformedDocumentProjectsNoKey() throws Exception {
        writeGateway("this: [is: not: valid: yaml");

        NeutralPolicyConfigSource source = new NeutralPolicyConfigSource(configDir);

        assertTrue(source.getProperties().isEmpty(), "a parse failure here is re-reported by ConfigLoader");
    }

    @ParameterizedTest
    @DisplayName("No deployment-bound or key-material key is ever projected")
    @ValueSource(strings = {
            "quarkus.management.port",
            "quarkus.http.port",
            "quarkus.http.ssl-port",
            "quarkus.http.access-log.log-directory",
            "quarkus.http.access-log.base-file-name",
            "quarkus.tls.key-store.pem.0.cert",
            "quarkus.tls.key-store.p12.path",
            "quarkus.tls.trust-store.p12.path",
            "quarkus.tls." + PLAIN_MANAGEMENT + ".key-store.p12.path"
    })
    void neverProjectsADeploymentBoundOrKeyMaterialKey(String forbiddenKey) throws Exception {
        // the actively-projecting documents, so the constraint is asserted while the source is live
        writeGateway(MANAGEMENT_TLS_DISABLED + "access_log:\n  enabled: true\n");

        NeutralPolicyConfigSource source = new NeutralPolicyConfigSource(configDir);

        assertNull(source.getValue(forbiddenKey),
                () -> forbiddenKey + " must never be projected: this source outranks every environment "
                        + "variable, so projecting a port or a file location would override the deployment's "
                        + "own knob and projecting key material would populate the default TLS registry bucket");
    }

    @Test
    @DisplayName("The source names itself after the document it reads")
    void nameIdentifiesTheDocumentItReads() {
        assertEquals("NeutralPolicyConfigSource[gateway.yaml]", new NeutralPolicyConfigSource(configDir).getName());
    }

    @Test
    @DisplayName("getOrdinal reports the declared ordinal")
    void getOrdinalReportsTheDeclaredOrdinal() {
        assertEquals(NeutralPolicyConfigSource.ORDINAL, new NeutralPolicyConfigSource(configDir).getOrdinal());
    }

    @Test
    @DisplayName("The registered provider yields exactly one source")
    void providerYieldsExactlyOneSource() {
        var sources = new NeutralPolicyConfigSource.Provider().getConfigSources(getClass().getClassLoader());

        assertEquals(1, StreamSupport.stream(sources.spliterator(), false).count(),
                "the ServiceLoader entry must contribute the single neutral source, no more");
    }

    /**
     * Stands in for the deployment's environment-variable source at its real ordinal, so precedence is
     * genuinely contested rather than resolved by default against an empty configuration.
     */
    private record StandInEnvironmentSource(Map<String, String> properties) implements ConfigSource {

        @Override
        public int getOrdinal() {
            return ENVIRONMENT_ORDINAL;
        }

        @Override
        public String getName() {
            return "StandInEnvironmentSource";
        }

        @Override
        public Set<String> getPropertyNames() {
            return properties.keySet();
        }

        @Override
        public @Nullable String getValue(String propertyName) {
            return properties.get(propertyName);
        }

        @Override
        public Map<String, String> getProperties() {
            return properties;
        }
    }
}
