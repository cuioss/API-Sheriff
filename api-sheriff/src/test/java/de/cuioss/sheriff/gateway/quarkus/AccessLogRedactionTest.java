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

import java.net.URL;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


import de.cuioss.sheriff.gateway.config.NeutralPolicyConfigSource;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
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
 * Proves on a live gateway that {@code access_log.enabled: true} switches the per-request access log on
 * and that the line it writes carries no secret (ADR-0088).
 * <p>
 * The boot reads {@code config/accesslog}, whose {@code gateway.yaml} declares the key and nothing
 * else of the access log: the switch and the pattern reach Quarkus only through
 * {@link NeutralPolicyConfigSource}. Each request carries a secret in the query string, in an
 * {@code Authorization} header and in a {@code Cookie} header, and the written line is asserted to
 * contain none of the three — so the test goes red when the shipped pattern is widened to the request
 * line ({@code %r}), the request URI ({@code %U}), the query or a header token. The line is also matched
 * field by field against what the pattern names, so the redaction is observed on a line that was
 * actually written, never on the absence of one. Each test waits, bounded, for its line before
 * asserting on it: the line is written after the response's bytes are handed to the connection, so
 * holding the response does not mean the line exists yet (see {@link AccessLogLines}).
 * <p>
 * <strong>Why the directory is a system property.</strong> The projection runs while the configuration
 * system is still being built and reads only the {@code sheriff.config.dir} system property or the
 * {@code SHERIFF_CONFIG_DIR} environment variable, never a test-profile override. The profile's test
 * resource therefore sets the system property before the application starts and clears it when the
 * application stops, so no later test class of the shared Quarkus JVM boots this directory.
 * <p>
 * Deleting the key turns this test red twice over: without {@code access_log} in the schema the fixture
 * no longer loads, and without the projection no line is written.
 */
@QuarkusTest
@TestProfile(AccessLogRedactionTest.AccessLogOnProfile.class)
@EnableGeneratorController
@DisplayName("Access log on — one fixed line per request, carrying no query, header or cookie value")
@Tag("quarkus-fork")
class AccessLogRedactionTest {

    private static final String CONFIG_DIR_PROPERTY = "sheriff.config.dir";
    private static final String FIXTURE_DIR = "target/test-classes/config/accesslog";

    @TestHTTPResource(tls = true)
    URL httpsUrl;

    private AccessLogLines accessLog;

    /**
     * Boots the access-log fixture, named through the system property the projection reads.
     * <p>
     * The profile also pins {@code quarkus.http.root-path} to the literal {@code /} the packaged
     * artifact records. Under {@code @QuarkusTest} the shipped expression reads back as {@code //}
     * (see {@code application.properties} (f) and {@code ContextPathDefaultsTest}), and Quarkus mounts
     * the access-log handler on the main router only when the root path is exactly {@code /} — with
     * {@code //} it lands on a router the gateway's catch-all route never passes through, and no line
     * is written. Pinning the literal reproduces the packaged artifact's mounting, which is what this
     * test is about.
     */
    public static final class AccessLogOnProfile implements QuarkusTestProfile {

        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("quarkus.http.root-path", "/");
        }

        @Override
        public List<TestResourceEntry> testResources() {
            return List.of(new TestResourceEntry(AccessLogConfigDirectory.class));
        }
    }

    /**
     * Sets {@code sheriff.config.dir} as a system property for exactly the lifetime of the profile's
     * application, and as a configuration override so the authoritative loader reads the same directory.
     */
    public static final class AccessLogConfigDirectory implements QuarkusTestResourceLifecycleManager {

        @Override
        public Map<String, String> start() {
            System.setProperty(CONFIG_DIR_PROPERTY, FIXTURE_DIR);
            return Map.of(CONFIG_DIR_PROPERTY, FIXTURE_DIR);
        }

        @Override
        public void stop() {
            System.clearProperty(CONFIG_DIR_PROPERTY);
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
    @DisplayName("A routed request writes the fixed line with its branch, and none of its secrets")
    void routedRequestWritesTheFixedLineWithoutSecrets() throws Exception {
        String segment = Generators.letterStrings(16, 24).next();
        String querySecret = Generators.letterStrings(24, 32).next();
        String bearerSecret = Generators.letterStrings(24, 32).next();
        String cookieSecret = Generators.letterStrings(24, 32).next();

        HttpResponse<String> response = AccessLogLines.get(httpsUrl.getPort(),
                "/proxy/" + segment + "?access_token=" + querySecret,
                Map.of("Authorization", "Bearer " + bearerSecret, "Cookie", "session=" + cookieSecret));
        Awaits.until(() -> accessLog.hasLineContaining(segment), "the access-log line of the routed request",
                Awaits.CONNECT_CEILING_SECONDS);

        List<String> lines = accessLog.containing(segment);
        assertEquals(1, lines.size(), () -> "one access-log line per request, got " + lines);
        String line = lines.getFirst();
        Matcher fields = Pattern.compile("^GET /proxy/" + segment + " HTTP/1\\.1 (\\d{3}) (\\d+|-) (\\d+) none$")
                .matcher(line);
        assertAll("the line is the fixed pattern and nothing else",
                () -> assertTrue(fields.matches(),
                        () -> "method, path without query, protocol, status, bytes, milliseconds and the "
                                + "'none' branch of a require: none route — got: " + line),
                () -> assertEquals(String.valueOf(response.statusCode()), fields.matches() ? fields.group(1) : null,
                        "the status field is the status the client received"),
                () -> assertFalse(line.contains(querySecret), "a query-string secret must never reach the line"),
                () -> assertFalse(line.contains("access_token"), "no part of the query string reaches the line"),
                () -> assertFalse(line.contains(bearerSecret), "an Authorization value must never reach the line"),
                () -> assertFalse(line.contains(cookieSecret), "a Cookie value must never reach the line"));
    }

    @Test
    @DisplayName("An unrouted request writes the line with no branch, and none of its secrets")
    void unroutedRequestWritesTheLineWithoutABranch() throws Exception {
        String segment = Generators.letterStrings(16, 24).next();
        String querySecret = Generators.letterStrings(24, 32).next();
        String bearerSecret = Generators.letterStrings(24, 32).next();

        HttpResponse<String> response = AccessLogLines.get(httpsUrl.getPort(),
                "/" + segment + "?code=" + querySecret, Map.of("Authorization", "Bearer " + bearerSecret));
        Awaits.until(() -> accessLog.hasLineContaining(segment), "the access-log line of the unrouted request",
                Awaits.CONNECT_CEILING_SECONDS);

        List<String> lines = accessLog.containing(segment);
        assertEquals(1, lines.size(), () -> "one access-log line per request, got " + lines);
        String line = lines.getFirst();
        assertAll("an unrouted request ends before a branch is resolved",
                () -> assertEquals(404, response.statusCode(), "the precondition: the request is unrouted"),
                () -> assertTrue(line.matches("^GET /" + segment + " HTTP/1\\.1 404 (\\d+|-) \\d+ -$"),
                        () -> "the branch field renders '-' when no route was selected — got: " + line),
                () -> assertFalse(line.contains(querySecret), "a query-string secret must never reach the line"),
                () -> assertFalse(line.contains(bearerSecret), "an Authorization value must never reach the line"));
    }

    /**
     * The verb gate ends a routed request by throwing, ahead of the rest of the pipeline. To this
     * untrusted caller the rejection is answered as the uniform {@code 404}, the same status an unrouted
     * request receives, so the branch field is what tells the two apart. The branch is resolved from the
     * route alone, so the line carries it like any other routed request's line. Had the branch been
     * recorded after the verb gate, the field would render {@code -} here.
     */
    @Test
    @DisplayName("A routed request the verb gate rejects writes its branch too")
    void verbGateRejectionWritesTheBranch() throws Exception {
        String segment = Generators.letterStrings(16, 24).next();

        HttpResponse<String> response = AccessLogLines.get(httpsUrl.getPort(), "/gated/" + segment, Map.of());
        Awaits.until(() -> accessLog.hasLineContaining(segment), "the access-log line of the verb-gate rejection",
                Awaits.CONNECT_CEILING_SECONDS);

        List<String> lines = accessLog.containing(segment);
        assertEquals(1, lines.size(), () -> "one access-log line per request, got " + lines);
        String line = lines.getFirst();
        assertAll("a verb-gate rejection is a routed request",
                () -> assertEquals(404, response.statusCode(),
                        "the precondition: the GET reaches the POST-only route, the verb gate rejects it, and "
                                + "the rejection is answered as the uniform 404 rather than dispatched"),
                () -> assertTrue(line.matches("^GET /gated/" + segment + " HTTP/1\\.1 404 (\\d+|-) \\d+ none$"),
                        () -> "the branch field carries the route's 'none' branch — got: " + line));
    }
}
