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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;


import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Proves on a live gateway that the access log is off by default: the test boot's {@code gateway.yaml}
 * declares no {@code access_log} block, and a request is served without any line in the access-log
 * category (ADR-0088).
 * <p>
 * The matched control is {@code AccessLogRedactionTest}: the same capture, the same request shape and the
 * same root path write exactly one line there, where the key is on. A line is written only after the
 * response's bytes have been handed to the connection, so the client can hold the complete response
 * before it exists (see {@link AccessLogLines}). Absence is therefore not read off the moment the
 * response arrives: the test requires that no line for the request appears throughout a bounded
 * {@linkplain #ABSENCE_WINDOW window} after it. A log that is on is expected to write the line within
 * that window and so fail the test, but nothing guarantees the timing. What the test establishes is
 * absence within the window, not that no line is ever written.
 * <p>
 * The test goes red when a boot whose {@code gateway.yaml} declares no {@code access_log} block writes
 * a line. Two layers keep the log off on such a boot, the shipped
 * {@code quarkus.http.access-log.enabled} value and the projection's forced switch, and either one alone
 * is enough, so this test does not tell them apart. {@code ShippedApplicationPropertiesTest} holds the
 * shipped value and {@code NeutralPolicyConfigSourceTest} the projection.
 */
@QuarkusTest
@TestProfile(AccessLogDefaultOffTest.PackagedRootPathProfile.class)
@EnableGeneratorController
@DisplayName("Access log off by default — a served request writes no access-log line")
@Tag("quarkus-fork")
class AccessLogDefaultOffTest {

    /**
     * How long no line may appear after the response. The line trails the response only by the
     * remainder of the server thread's synchronous {@code end} sequence, which is expected to be orders
     * of magnitude shorter; the window is a generous bound for it, not a guarantee.
     */
    private static final Duration ABSENCE_WINDOW = Duration.ofSeconds(2);

    /** The slack Awaitility needs above the window to evaluate the hold to its end. */
    private static final Duration ABSENCE_WINDOW_SLACK = Duration.ofSeconds(1);

    private static final Duration POLL_INTERVAL = Duration.ofMillis(25);

    @TestHTTPResource(tls = true)
    URL httpsUrl;

    private AccessLogLines accessLog;

    /**
     * Pins {@code quarkus.http.root-path} to the literal {@code /} the packaged artifact records. Without
     * it no access-log line is written even when the log is on, so the absence this test asserts would
     * prove nothing (see {@code AccessLogRedactionTest.AccessLogOnProfile}).
     */
    public static final class PackagedRootPathProfile implements QuarkusTestProfile {

        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("quarkus.http.root-path", "/");
        }
    }

    @BeforeEach
    void attachCapture() {
        accessLog = AccessLogLines.attach();
    }

    @AfterEach
    void detachCapture() {
        accessLog.close();
    }

    @Test
    @DisplayName("A routed request with secrets is served and writes no line")
    void servedRequestWritesNoLine() throws Exception {
        String segment = Generators.letterStrings(16, 24).next();
        String querySecret = Generators.letterStrings(24, 32).next();

        HttpResponse<String> response = AccessLogLines.get(httpsUrl.getPort(),
                "/proxy/" + segment + "?access_token=" + querySecret,
                Map.of("Authorization", "Bearer " + Generators.letterStrings(24, 32).next()));
        assertTrue(response.statusCode() > 0, "the precondition: the request was answered");

        assertDoesNotThrow(() -> Awaitility.await("no access-log line for the request")
                        .during(ABSENCE_WINDOW)
                        .atMost(ABSENCE_WINDOW.plus(ABSENCE_WINDOW_SLACK))
                        .pollInterval(POLL_INTERVAL)
                        .until(() -> !accessLog.hasLineContaining(segment)),
                "an omitted access_log block writes no access-log line — one appeared within the window");
        assertTrue(accessLog.containing(segment).isEmpty(),
                "an omitted access_log block writes no access-log line, at the end of the window too");
    }
}
