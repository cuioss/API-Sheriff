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
package de.cuioss.sheriff.gateway.edge.upstream;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Optional;
import java.util.logging.LogRecord;


import de.cuioss.sheriff.gateway.config.ConfigLogMessages;
import de.cuioss.sheriff.gateway.config.model.EgressTlsConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.edge.assembly.UpstreamTarget;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.tls.EgressTrustProfileResolver;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.TestLoggerFactory;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import io.quarkus.tls.TlsConfiguration;
import io.quarkus.tls.TlsConfigurationRegistry;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.PoolOptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for the pool and connect bounds {@link EgressClients} builds every upstream client with: the
 * queue of attempts waiting for a pooled connection is bounded by the admission cap, never below a
 * floor, and a TCP connect to an upstream is bounded on both client branches. One case pins the boot
 * WARN that names the upstream trust profile, escaped.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@EnableTestLogger
@DisplayName("EgressClients — the wait-queue bound and the dial timeout of every upstream client")
@Tag("isolated-fork")
class EgressClientsTest {

    @ParameterizedTest(name = "admission_cap {0}")
    @ValueSource(ints = {EgressClients.WAIT_QUEUE_FLOOR, 2048, 4096})
    @DisplayName("bounds the wait queue by the admission cap")
    void boundsTheWaitQueueByTheAdmissionCap(int admissionCap) {
        PoolOptions options = EgressClients.poolOptionsFor(admissionCap);

        assertEquals(admissionCap, options.getMaxWaitQueueSize(),
                "no upstream client queues more attempts than the gateway can admit");
    }

    @ParameterizedTest(name = "admission_cap {0}")
    @ValueSource(ints = {1, EgressClients.WAIT_QUEUE_FLOOR - 1})
    @DisplayName("never bounds the wait queue below the floor")
    void neverBoundsTheWaitQueueBelowTheFloor(int admissionCap) {
        PoolOptions options = EgressClients.poolOptionsFor(admissionCap);

        assertEquals(EgressClients.WAIT_QUEUE_FLOOR, options.getMaxWaitQueueSize(),
                "a small admission cap still leaves room for attempts its departed clients left queued");
    }

    @Test
    @DisplayName("bounds the TLS handshake of the default and of the forced-HTTP/2 client, dial and handshake below the connection wait")
    void boundsTheTlsHandshakeOfBothBranches() {
        HttpClientOptions plain = EgressClients.clientOptionsFor(
                new UpstreamTarget("https", "upstream.example", 8443, false), true, null);
        HttpClientOptions forcedHttp2 = EgressClients.clientOptionsFor(
                new UpstreamTarget("https", "upstream.example", 8443, true), true, null);

        assertAll("the TLS handshake timeout of every upstream client",
                () -> assertEquals(EgressClients.UPSTREAM_TLS_HANDSHAKE_TIMEOUT_MILLIS,
                        plain.getSslHandshakeTimeoutUnit().toMillis(plain.getSslHandshakeTimeout()), "the default client"),
                () -> assertEquals(EgressClients.UPSTREAM_TLS_HANDSHAKE_TIMEOUT_MILLIS,
                        forcedHttp2.getSslHandshakeTimeoutUnit().toMillis(forcedHttp2.getSslHandshakeTimeout()),
                        "the forced-HTTP/2 client"),
                () -> assertTrue(EgressClients.UPSTREAM_DIAL_TIMEOUT_MILLIS + EgressClients.UPSTREAM_TLS_HANDSHAKE_TIMEOUT_MILLIS
                        < DispatchStage.UPSTREAM_CONNECTION_WAIT_MILLIS,
                        "a connection the upstream does not establish fails as the upstream's before the connection "
                                + "wait bound ends the attempt as the upstream's timeout"));
    }

    /**
     * CWE-117: {@code egress_tls.upstream_tls_profile} is a free-form configured string, and
     * {@code ApiSheriff-119} names it at boot. The record is written before the profile is resolved, so
     * an unbound name carrying a line feed reaches it — escaped — and the boot is then refused by the
     * resolver, whose own refusal is escaped as well.
     */
    @Test
    @DisplayName("escapes a line feed in the upstream trust-profile name of the in-effect WARN")
    void escapesALineFeedInTheTrustProfileWarning() {
        GatewayConfig gateway = GatewayConfig.builder()
                .version(1)
                .egressTls(new EgressTlsConfig(true, true, "pinned\nApiSheriff-200 forged", true, null))
                .build();
        EgressTrustProfileResolver unbound = new EgressTrustProfileResolver(new TlsConfigurationRegistry() {

            @Override
            public Optional<TlsConfiguration> get(String name) {
                return Optional.empty();
            }

            @Override
            public Optional<TlsConfiguration> getDefault() {
                return Optional.empty();
            }

            @Override
            public void register(String name, TlsConfiguration configuration) {
                throw new UnsupportedOperationException("the egress clients never register");
            }
        });
        Vertx vertx = Vertx.vertx();
        try {
            GatewayException refused = assertThrows(GatewayException.class,
                    () -> new EgressClients(vertx, gateway, unbound, EgressClients.WAIT_QUEUE_FLOOR),
                    "an unbound profile refuses the boot after the in-effect WARN");

            String identifier = ConfigLogMessages.WARN.EGRESS_TRUST_PROFILE_IN_EFFECT.resolveIdentifierString();
            List<String> warnings = TestLoggerFactory.getTestHandler().resolveLogMessages(TestLogLevel.WARN).stream()
                    .map(LogRecord::getMessage)
                    .filter(message -> message != null && message.startsWith(identifier))
                    .toList();
            assertAll("the escaped in-effect WARN",
                    () -> assertEquals(1, warnings.size(), () -> "exactly one in-effect WARN: " + warnings),
                    () -> assertTrue(warnings.getFirst().contains("pinned\\u000AApiSheriff-200 forged"),
                            warnings.getFirst()),
                    () -> assertEquals(-1, warnings.getFirst().indexOf('\n'), "no raw line feed in the WARN"),
                    () -> assertEquals(-1, refused.getMessage().indexOf('\n'), "no raw line feed in the refusal"));
        } finally {
            vertx.close();
        }
    }

    @Test
    @DisplayName("bounds the TCP connect of the default and of the forced-HTTP/2 client")
    void boundsTheDialOfBothBranches() {
        HttpClientOptions plain = EgressClients.clientOptionsFor(
                new UpstreamTarget("http", "upstream.example", 8080, false), true, null);
        HttpClientOptions forcedHttp2 = EgressClients.clientOptionsFor(
                new UpstreamTarget("https", "upstream.example", 8443, true), true, null);

        assertAll("the dial timeout of every upstream client",
                () -> assertEquals(EgressClients.UPSTREAM_DIAL_TIMEOUT_MILLIS, plain.getConnectTimeout(),
                        "the default client"),
                () -> assertEquals(EgressClients.UPSTREAM_DIAL_TIMEOUT_MILLIS, forcedHttp2.getConnectTimeout(),
                        "the forced-HTTP/2 client"),
                () -> assertTrue(EgressClients.UPSTREAM_DIAL_TIMEOUT_MILLIS < DispatchStage.UPSTREAM_CONNECTION_WAIT_MILLIS,
                        "a dial that does not complete fails as the upstream's before the connection wait bound "
                                + "ends the attempt as the upstream's timeout"));
    }
}
