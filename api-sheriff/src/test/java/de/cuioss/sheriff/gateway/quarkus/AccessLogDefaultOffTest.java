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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.net.http.HttpResponse;
import java.util.Map;

import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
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
 * same root path write exactly one line there, where the key is on. The line is written before the
 * client holds the complete response (see {@link AccessLogLines}), so its absence after the response is
 * an observation.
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

        assertAll("the default boot declares no access_log block",
                () -> assertTrue(response.statusCode() > 0, "the precondition: the request was answered"),
                () -> assertTrue(accessLog.containing(segment).isEmpty(),
                        "an omitted access_log block writes no access-log line"));
    }
}
