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
package de.cuioss.sheriff.gateway.quarkus;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;


import de.cuioss.sheriff.gateway.auth.IssuerKeySetStatus;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.OidcConfig;
import de.cuioss.sheriff.gateway.config.model.TokenValidationConfig;
import de.cuioss.test.juli.LogAsserts;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import jakarta.enterprise.inject.CreationException;
import jakarta.enterprise.inject.Instance;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Tests for the redaction of the {@code oidc_discovery} read in {@link GatewayReadinessCheck}. The
 * probe's other data and its verdict are covered by {@code SheriffMetricsTest.Readiness}.
 * <p>
 * Reading the discovery state can throw: resolving the view builds the BFF runtime's back channel on
 * first use, and a refused back-channel posture throws there on every call. An exception escaping the
 * probe would be rendered by SmallRye's own check-failure handling — its message on a payload served
 * by an interface that may be plain HTTP — and would turn the verdict {@code DOWN}, which the datum
 * must never do (ADR-0079). Each case below therefore asserts three things: the probe answers, its
 * verdict is the one the key sets alone decide, and no datum carries anything of the failure.
 */
@EnableTestLogger(debug = GatewayReadinessCheck.class)
@DisplayName("GatewayReadinessCheck — a throwing oidc_discovery read is redacted and never changes the verdict")
class GatewayReadinessCheckTest {

    /** A failure message shaped like the ones the redaction exists to contain. */
    private static final String DISCLOSIVE_CAUSE =
            "back channel refused for https://idp.internal.example.com/realms/main using /etc/sheriff/trust/ca.pem";
    private static final List<String> DISCLOSIVE_FRAGMENTS =
            List.of(DISCLOSIVE_CAUSE, "idp.internal.example.com", "/etc/sheriff/trust", "https://");

    @Nested
    @DisplayName("on a gateway without bearer validation")
    class WithoutBearerValidation {

        @Test
        @DisplayName("a view that cannot be resolved is reported failed, and the probe stays UP")
        void unresolvableViewIsReportedFailed() {
            GatewayReadinessCheck check = check(null,
                    FakeInstance.failing(new CreationException(DISCLOSIVE_CAUSE)));

            HealthCheckResponse response = assertDoesNotThrow(check::call, "the read failure never escapes the probe");

            assertRedactedFailedDatum(response, HealthCheckResponse.Status.UP);
        }

        @Test
        @DisplayName("a view whose state read throws is reported failed, and the probe stays UP")
        void throwingStateReadIsReportedFailed() {
            GatewayReadinessCheck.DiscoveryState throwing = () -> {
                throw new IllegalStateException(DISCLOSIVE_CAUSE);
            };
            GatewayReadinessCheck check = check(null, FakeInstance.resolving(throwing));

            HealthCheckResponse response = assertDoesNotThrow(check::call, "the read failure never escapes the probe");

            assertRedactedFailedDatum(response, HealthCheckResponse.Status.UP);
        }
    }

    @Nested
    @DisplayName("on a gateway with bearer validation")
    class WithBearerValidation {

        @Test
        @DisplayName("a throwing read leaves the verdict to the key sets: UP while every issuer is loaded")
        void throwingReadLeavesTheVerdictToTheKeySets() {
            GatewayReadinessCheck check = check(new TokenValidationConfig(List.of()),
                    FakeInstance.failing(new CreationException(DISCLOSIVE_CAUSE)));

            HealthCheckResponse response = assertDoesNotThrow(check::call, "the read failure never escapes the probe");

            assertRedactedFailedDatum(response, HealthCheckResponse.Status.UP);
            assertEquals("ready", response.getData().orElseThrow().get("jwks"),
                    "the key-set verdict is the one the probe reports");
        }
    }

    @Test
    @DisplayName("the cause of a throwing read reaches the DEBUG log, never the payload")
    void causeReachesTheDebugLogOnly() {
        GatewayReadinessCheck check = check(null, FakeInstance.failing(new CreationException(DISCLOSIVE_CAUSE)));

        check.call();

        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.DEBUG,
                "Readiness could not read the OIDC provider-metadata state");
    }

    /**
     * Asserts the verdict, the {@code failed} datum, and that no datum of the payload carries a fragment
     * of the failure.
     */
    private static void assertRedactedFailedDatum(HealthCheckResponse response, HealthCheckResponse.Status verdict) {
        Map<String, Object> data = response.getData().orElseThrow();
        assertAll("the read failure is redacted to a fixed token and leaves the verdict alone",
                () -> assertEquals(verdict, response.getStatus(), "the datum never changes the verdict"),
                () -> assertEquals(OidcConfig.Session.MODE_SERVER, data.get("oidc")),
                () -> assertEquals(GatewayReadinessCheck.DISCOVERY_FAILED, data.get("oidc_discovery"),
                        "a resolver that cannot be read is reported as a failed resolution"));
        for (Map.Entry<String, Object> datum : data.entrySet()) {
            String rendered = String.valueOf(datum.getValue());
            for (String disclosive : DISCLOSIVE_FRAGMENTS) {
                assertFalse(rendered.contains(disclosive),
                        () -> "readiness datum '%s' disclosed '%s': %s".formatted(datum.getKey(), disclosive, rendered));
            }
        }
    }

    /**
     * A probe for a server-mode BFF gateway whose discovery state view is {@code discovery}; with
     * {@code tokenValidation} its validator resolves and every issuer is loaded, without it neither is
     * resolved.
     */
    private static GatewayReadinessCheck check(@Nullable TokenValidationConfig tokenValidation,
            Instance<GatewayReadinessCheck.DiscoveryState> discovery) {
        GatewayConfig config = GatewayConfig.builder()
                .version(1)
                .tokenValidation(tokenValidation)
                .oidc(OidcConfig.builder()
                        .session(OidcConfig.Session.builder().mode(OidcConfig.Session.MODE_SERVER).build())
                        .redirectUri("https://gateway.example.com/callback")
                        .build())
                .build();
        if (tokenValidation == null) {
            return new GatewayReadinessCheck(config, FakeInstance.mustNotResolve(), FakeInstance.mustNotResolve(),
                    discovery);
        }
        return new GatewayReadinessCheck(config, FakeInstance.resolving(null),
                FakeInstance.resolving(IssuerKeySetStatus.of(Map.of())), discovery);
    }
}
