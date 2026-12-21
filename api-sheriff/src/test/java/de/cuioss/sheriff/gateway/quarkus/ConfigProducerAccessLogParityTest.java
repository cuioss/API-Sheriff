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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;


import de.cuioss.sheriff.gateway.config.NeutralPolicyConfigSource;
import de.cuioss.sheriff.gateway.config.model.AccessLogConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.test.juli.LogAsserts;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.TestLoggerFactory;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import io.quarkus.runtime.configuration.MemorySize;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for the access-log parity check of {@link ConfigProducer} (ADR-0088): the boot refuses when the
 * access log the running gateway resolved is not the one the bound {@code access_log} block projects.
 * <p>
 * Each case drives the producer's real boot path — a {@code gateway.yaml} on disk, the startup
 * assembly — with the three resolved Quarkus values set the way the container would inject them, so the
 * refusal is observed where an operator meets it: an aborted boot and its ERROR records. The cases that
 * boot are the matched controls of the cases that refuse: the same document boots when the resolved
 * values are the projected ones.
 * <p>
 * The key is traced to its reader here and in {@code AccessLogRedactionTest}: with the
 * {@code access_log} block deleted from the schema or the model, the documents below no longer load and
 * every case goes red; with the parity check deleted, the refusing cases boot and go red.
 */
@EnableTestLogger
@DisplayName("ConfigProducer — the running access log must be the one gateway.yaml projects")
class ConfigProducerAccessLogParityTest {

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

    private static final String NO_ACCESS_LOG_BLOCK = """
            version: 1
            """;

    /** A pattern a system property could supply: the request line carries the query string. */
    private static final String WIDENED_PATTERN = "%r %{i,Authorization}";

    private static final long FRAMEWORK_LIMIT_BYTES = 64L * 1024 * 1024;

    @TempDir
    Path configDir;

    /**
     * A producer over {@code gatewayYaml} whose resolved start-time key is the one the projection emits
     * for the resolved switch — {@code true} while the log is on — so a case varies only what it names.
     */
    private ConfigProducer producerFor(String gatewayYaml, boolean resolvedEnabled, String resolvedPattern)
            throws IOException {
        return producerFor(gatewayYaml, resolvedEnabled, resolvedPattern, resolvedEnabled);
    }

    private ConfigProducer producerFor(String gatewayYaml, boolean resolvedEnabled, String resolvedPattern,
            boolean resolvedRecordStartTime) throws IOException {
        Files.writeString(configDir.resolve("gateway.yaml"), gatewayYaml);
        ConfigProducer producer = new ConfigProducer();
        producer.configDir = configDir.toString();
        producer.frameworkBodyLimit = MemorySize.of(FRAMEWORK_LIMIT_BYTES);
        producer.resolvedAccessLogEnabled = resolvedEnabled;
        producer.resolvedAccessLogPattern = resolvedPattern;
        producer.resolvedRecordRequestStartTime = resolvedRecordStartTime;
        return producer;
    }

    @Test
    @DisplayName("access_log.enabled=true boots when the running log is on with the fixed pattern")
    void enabledBootsWhenTheProjectionReachedTheLog() throws Exception {
        ConfigProducer producer = producerFor(ACCESS_LOG_ON, true, NeutralPolicyConfigSource.ACCESS_LOG_LINE_PATTERN);

        GatewayConfig gateway = producer.gatewayConfig();

        assertTrue(AccessLogConfig.switchedOn(gateway.accessLog()),
                "the bound block carries the switch the projection acted on");
    }

    @ParameterizedTest
    @DisplayName("An off or omitted block boots when the running log is off, whatever pattern is resolved")
    @ValueSource(strings = {ACCESS_LOG_OFF, NO_ACCESS_LOG_BLOCK})
    void offBootsWhenTheRunningLogIsOff(String document) throws Exception {
        ConfigProducer producer = producerFor(document, false, WIDENED_PATTERN);

        GatewayConfig gateway = producer.gatewayConfig();

        assertFalse(AccessLogConfig.switchedOn(gateway.accessLog()),
                "a line that is never written carries nothing, so the pattern is not compared while off");
    }

    @Test
    @DisplayName("access_log.enabled=true refuses the boot when the switch did not reach the running log")
    void enabledRefusesWhenTheProjectionDidNotReachTheLog() throws Exception {
        ConfigProducer producer = producerFor(ACCESS_LOG_ON, false, NeutralPolicyConfigSource.ACCESS_LOG_LINE_PATTERN);

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> producer.onStartup(null),
                "a declared switch that the running gateway did not resolve is a key that parses and does "
                        + "not act — the projection read another directory than the loader");

        assertTrue(refused.getMessage().contains("Refusing to start"), "the abort carries the summary");
        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.ERROR,
                "'" + ConfigProducer.ACCESS_LOG_ENABLED_POINTER + "'");
        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.ERROR, "SHERIFF_CONFIG_DIR");
    }

    @Test
    @DisplayName("An omitted block refuses the boot when a system property switched the running log on")
    void omittedRefusesWhenTheRunningLogIsOn() throws Exception {
        ConfigProducer producer = producerFor(NO_ACCESS_LOG_BLOCK, true, NeutralPolicyConfigSource.ACCESS_LOG_LINE_PATTERN);

        assertThrows(IllegalStateException.class, () -> producer.onStartup(null),
                "gateway.yaml is the one switch: a -Dquarkus.http.access-log.enabled=true must not log behind it");

        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.ERROR,
                "-D" + NeutralPolicyConfigSource.ACCESS_LOG_ENABLED);
    }

    @Test
    @DisplayName("A widened pattern refuses the boot while the log is on, and is not echoed")
    void widenedPatternRefusesWhileOn() throws Exception {
        ConfigProducer producer = producerFor(ACCESS_LOG_ON, true, WIDENED_PATTERN);

        assertThrows(IllegalStateException.class, () -> producer.onStartup(null),
                "a pattern other than the fixed one could write a query string or a header value");

        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.ERROR, "'" + ConfigProducer.ACCESS_LOG_POINTER + "'");
        assertTrue(TestLoggerFactory.getTestHandler().resolveLogMessagesContaining(TestLogLevel.ERROR, "%{i,")
                .isEmpty(), "the refusal names the key and never echoes the resolved pattern");
    }

    @Test
    @DisplayName("A start time that is not recorded refuses the boot while the log is on")
    void unrecordedStartTimeRefusesWhileOn() throws Exception {
        ConfigProducer producer = producerFor(ACCESS_LOG_ON, true, NeutralPolicyConfigSource.ACCESS_LOG_LINE_PATTERN,
                false);

        assertThrows(IllegalStateException.class, () -> producer.onStartup(null),
                "without a recorded start time the duration field of every line renders '-', so a "
                        + "-Dquarkus.http.record-request-start-time=false must not pass the check");

        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.ERROR,
                "-D" + NeutralPolicyConfigSource.RECORD_REQUEST_START_TIME);
    }

    @Test
    @DisplayName("A start time that is not recorded boots while the log is off")
    void unrecordedStartTimeBootsWhileOff() throws Exception {
        ConfigProducer producer = producerFor(ACCESS_LOG_OFF, false, NeutralPolicyConfigSource.ACCESS_LOG_LINE_PATTERN,
                false);

        GatewayConfig gateway = producer.gatewayConfig();

        assertFalse(AccessLogConfig.switchedOn(gateway.accessLog()),
                "a line that is never written has no duration to lose, so the key is not compared while off");
    }
}
