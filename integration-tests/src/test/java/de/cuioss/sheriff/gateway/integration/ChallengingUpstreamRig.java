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
package de.cuioss.sheriff.gateway.integration;

import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.docker;
import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.dockerQuietly;
import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.removeContainer;
import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.startAuxiliaryContainer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Pattern;

import io.restassured.path.json.JsonPath;

/**
 * The upstream of {@code BffUpstreamStepUpIT}, and of the upstream step-up variant of
 * {@link StubIdentityProviderRig} that {@code BffUpstreamStepUpReplayIT} runs: a scripted,
 * request-recording origin that answers a request with an OAuth step-up challenge unless the bearer it
 * is sent already carries what the challenge asks for.
 *
 * <h2>What it answers</h2>
 *
 * The answer is chosen by a path segment, so one container serves every row of the suite, and the
 * segment matches wherever it stands in the received path — the route prefix the gateway may or may not
 * strip does not change the answer. For each scope {@code s} the rig was {@linkplain #start started}
 * with:
 * <ul>
 *   <li><code>.../{@value #NEEDS}/s/...</code> — {@code 200} when the bearer it receives carries the
 *       scope {@code s}, otherwise {@code 403} with
 *       {@code WWW-Authenticate: Bearer error="insufficient_scope", scope="s"} (RFC 6750 section 3.1);</li>
 *   <li><code>.../{@value #REFUSES}/s/...</code> — that same {@code 403} challenge whatever the bearer
 *       carries: an upstream that refuses a token holding exactly what it asks for.</li>
 * </ul>
 * and, whatever it was started with:
 * <ul>
 *   <li><code>.../{@value #NEEDS_ACR}/...</code> — {@code 401} with
 *       {@code WWW-Authenticate: Bearer error="insufficient_user_authentication",
 *       acr_values="}{@value #DEMANDED_ACR}{@code "} (RFC 9470 section 3);</li>
 *   <li><code>.../{@value #OPEN}/...</code> — {@code 200} for any request, so a suite can read what a
 *       session relays without being challenged.</li>
 * </ul>
 * Every answer of the rig carries the JSON body member {@value #MARKER_MEMBER}{@code :}
 * {@value #MARKER}, so a client can tell an answer the gateway relayed from one the gateway wrote
 * itself — the status alone cannot, since a relayed challenge and the gateway's own step-up answer are
 * both {@code 403}. Any other path is answered {@code 404}.
 *
 * <h2>How it reads the bearer</h2>
 *
 * The scope test is made on the request as received, before any answer is chosen, by matching the
 * {@code Authorization} header against a regular expression: the base64url encodings of the scope
 * token, quoted or space-delimited as it stands inside a JWT {@code scope} claim, at each of the three
 * byte alignments a base64 encoding can place it at (see {@link #carriesScopePattern(String)}). That is
 * a property of the token's payload bytes and needs no JWT support in the upstream. It cannot tell the
 * {@code scope} claim from another claim holding the same delimited token; the realm puts client scope
 * names into the {@code scope} claim alone.
 *
 * <h2>What it records</h2>
 *
 * Every request the rig receives is journaled. {@link #received(String)} reads the journal back and
 * reports, per request, the method, the path, whether an {@code Authorization} header came with it and
 * the scope of the bearer it carried, decoded in this JVM.
 *
 * <h2>The topology</h2>
 *
 * A WireMock container from the image {@code StubIdentityProviderRig} pins, started through
 * {@link OneOffGatewayContainers#startAuxiliaryContainer(String, String, List, List)} on one network —
 * the network of the gateway that dials it — under the alias {@value #ALIAS}, serving plain HTTP on
 * {@value #PORT}. It publishes no host port: the gateway reaches it on that network, and the suite
 * reaches its admin API through {@code docker exec}, with the {@code curl} the image carries for its
 * own health check. A container without a published port can leave no host port number dead, whatever
 * networks it is on. Its answers are mounted read-only as one mapping file written below
 * {@code target/}, so nothing is registered over the network and nothing a test does changes them.
 * <p>
 * A test-support class: named neither {@code *IT} nor {@code *Test}, so neither Failsafe nor Surefire
 * runs it. One rig at a time — the container name is fixed, so {@code BffUpstreamStepUpIT} and the stub
 * rig's variant exclude each other by running one after the other in the sequential Failsafe execution.
 * The journal is read from the container, so the instance is safe to use from several threads once
 * started.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
final class ChallengingUpstreamRig implements AutoCloseable {

    /** The image: the WireMock release the stub identity provider runs, pinned by tag and digest there. */
    static final String IMAGE = StubIdentityProviderRig.IMAGE;

    /** The container name. */
    static final String CONTAINER = "sheriff-challenging-upstream";

    /** The name the gateway dials the rig under on their shared network. */
    static final String ALIAS = "challenging-upstream";

    /** The plain-HTTP port the rig serves on inside the network; published nowhere. */
    static final int PORT = 8080;

    /** The origin a gateway reaches the rig at, the value its {@code UPSTREAM} alias is pointed at. */
    static final String ORIGIN = "http://" + ALIAS + ":" + PORT;

    /** The path segment of a resource the rig serves only to a bearer carrying the scope that follows it. */
    static final String NEEDS = "needs";

    /** The path segment of a resource the rig refuses with a challenge for the scope that follows it. */
    static final String REFUSES = "refuses";

    /** The path segment of a resource the rig answers with an RFC 9470 challenge. */
    static final String NEEDS_ACR = "needs-acr";

    /** The path segment of a resource the rig serves to anyone. */
    static final String OPEN = "open";

    /** The authentication context class the RFC 9470 challenge demands; no realm user ever holds it. */
    static final String DEMANDED_ACR = "urn:sheriff:it:upstream-gold";

    /** The body member every answer of the rig carries. */
    static final String MARKER_MEMBER = "upstream";

    /** The value of {@link #MARKER_MEMBER}. */
    static final String MARKER = "challenging-upstream";

    /** The scope tokens the rig serves; the RFC 6749 scope-token grammar narrowed to the realm's names. */
    private static final Pattern SCOPE_NAME = Pattern.compile("[a-z][a-z0-9_]*");

    /** What a scope token stands between inside a JWT {@code scope} claim: a quote or a space. */
    private static final List<String> SCOPE_DELIMITERS = List.of("\"", " ");

    private static final Path WORK_DIRECTORY = Path.of("target", "challenging-upstream");
    private static final Path MAPPINGS_DIRECTORY = WORK_DIRECTORY.resolve("mappings");
    private static final String MAPPINGS_FILE = "challenging-upstream.json";
    private static final String MAPPINGS_MOUNT = "/home/wiremock/mappings";
    private static final String ADMIN = "http://localhost:" + PORT + "/__admin";

    /** Readable and traversable by the container user, which is not the uid the build runs as. */
    private static final String FILE_MODE = "rw-r--r--";
    private static final String DIRECTORY_MODE = "rwxr-xr-x";

    private static final String HEALTHY = "healthy";
    private static final long BOOT_TIMEOUT_SECONDS = 60L;
    private static final long POLL_INTERVAL_MILLIS = 250L;

    /** A mapping parameter that is not set: no {@code Authorization} requirement, or no challenge. */
    private static final String NONE = "";

    private static final int SERVED_PRIORITY = 1;
    private static final int CHALLENGE_PRIORITY = 5;

    private final List<String> scopes;

    private ChallengingUpstreamRig(List<String> scopes) {
        this.scopes = List.copyOf(scopes);
    }

    // ---------------------------------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------------------------------

    /**
     * Writes the mapping file, starts the container on {@code network} and returns once it reports
     * healthy and holds every mapping. What a failed start had created is removed before the failure
     * propagates; what an aborted earlier run left behind is removed first.
     *
     * @param network the network of the gateway that dials the rig — the one network it joins
     * @param scopes  the scope tokens the {@value #NEEDS} and {@value #REFUSES} resources are served
     *                for; each a lower-case scope name
     * @return the running rig; close it to remove the container
     */
    static ChallengingUpstreamRig start(String network, List<String> scopes) {
        ChallengingUpstreamRig rig = new ChallengingUpstreamRig(scopes);
        removeContainer(CONTAINER);
        boolean started = false;
        try {
            int mappings = rig.writeMappings();
            startAuxiliaryContainer(CONTAINER, IMAGE, runOptions(network), List.of("--disable-banner"));
            awaitHealthy();
            assertEquals(mappings, rig.admin("mappings").getList("mappings").size(),
                    () -> "the challenging upstream must hold every mapping of " + MAPPINGS_FILE + ". "
                            + containerLog());
            started = true;
            return rig;
        } finally {
            if (!started) {
                removeContainer(CONTAINER);
            }
        }
    }

    /**
     * The {@code docker run} options of the rig: the one network, the alias and the read-only mapping
     * mount — and nothing published. Package-private so the harness test can hold them to the
     * publication rule without a docker daemon.
     *
     * @param network the network the rig joins
     * @return the options placed before the image
     */
    static List<String> runOptions(String network) {
        return List.of("--network", network,
                "--network-alias", ALIAS,
                "-v", MAPPINGS_DIRECTORY.toAbsolutePath() + ":" + MAPPINGS_MOUNT + ":ro");
    }

    /** Removes the container; a failure is returned by the harness rather than raised. Idempotent. */
    @Override
    public void close() {
        removeContainer(CONTAINER);
    }

    @SuppressWarnings("java:S2925") // NOSONAR java:S2925 - bounded poll of an external container's state
    private static void awaitHealthy() {
        long deadline = System.nanoTime() + Duration.ofSeconds(BOOT_TIMEOUT_SECONDS).toNanos();
        String status = "not inspected yet";
        while (System.nanoTime() < deadline) {
            status = dockerQuietly("inspect", "--format", "{{.State.Health.Status}}", CONTAINER).strip();
            if (HEALTHY.equals(status)) {
                return;
            }
            try {
                Thread.sleep(POLL_INTERVAL_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for the challenging upstream", interrupted);
            }
        }
        fail("the challenging upstream did not report healthy within " + BOOT_TIMEOUT_SECONDS + "s; last status '"
                + status + "'. " + containerLog());
    }

    /** The rig's container output, prefixed for a failure message. */
    static String containerLog() {
        return "Challenging upstream log:\n" + dockerQuietly("logs", CONTAINER);
    }

    // ---------------------------------------------------------------------------------------------
    // Challenges
    // ---------------------------------------------------------------------------------------------

    /**
     * @param scope the scope token demanded
     * @return the {@code WWW-Authenticate} value of the rig's challenge for {@code scope}, exactly as sent
     */
    static String scopeChallenge(String scope) {
        return "Bearer error=\"insufficient_scope\", scope=\"" + scope + "\"";
    }

    /**
     * @return the {@code WWW-Authenticate} value of the rig's RFC 9470 challenge, exactly as sent
     */
    static String authenticationChallenge() {
        return "Bearer error=\"insufficient_user_authentication\", acr_values=\"" + DEMANDED_ACR + "\"";
    }

    /**
     * A regular expression that matches an {@code Authorization} value whose JWT payload carries
     * {@code scope} as one token of its {@code scope} claim.
     * <p>
     * The payload is base64url without padding, where each three bytes become four characters. A byte
     * sequence inside the payload is therefore encoded one of three ways, depending on its offset modulo
     * three, and in each of them the characters that depend on the bytes before or after it differ from
     * token to token. For each alignment the fragment kept is the run of characters that depends on the
     * sequence alone: the leading characters that share bits with an earlier byte, and the trailing ones
     * that share bits with a later byte, are dropped. The sequence is the scope token with a quote or a
     * space on either side, as it stands in {@code "scope":"openid profile s"}, so a scope whose name
     * merely begins with {@code scope} does not match.
     *
     * @param scope the scope token, a lower-case scope name
     * @return the expression, to be matched against the whole header value
     */
    static String carriesScopePattern(String scope) {
        assertTrue(SCOPE_NAME.matcher(scope).matches(),
                () -> "the challenging upstream serves lower-case scope names only, not '" + scope + "'");
        StringJoiner alternatives = new StringJoiner("|", ".*(?:", ").*");
        for (String before : SCOPE_DELIMITERS) {
            for (String after : SCOPE_DELIMITERS) {
                byte[] sequence = (before + scope + after).getBytes(StandardCharsets.US_ASCII);
                for (int alignment = 0; alignment < 3; alignment++) {
                    alternatives.add(stableFragment(sequence, alignment));
                }
            }
        }
        return alternatives.toString();
    }

    /**
     * The base64url characters that encode {@code sequence} alone when it starts {@code alignment}
     * bytes into a three-byte group.
     */
    private static String stableFragment(byte[] sequence, int alignment) {
        byte[] aligned = new byte[alignment + sequence.length];
        System.arraycopy(sequence, 0, aligned, alignment, sequence.length);
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(aligned);
        // A group with one leading foreign byte shares its first two characters with it, a group with
        // two its first three; a trailing partial group's last character shares bits with the next byte.
        int from = alignment == 0 ? 0 : alignment + 1;
        int to = aligned.length / 3 * 4 + aligned.length % 3;
        return encoded.substring(from, to);
    }

    // ---------------------------------------------------------------------------------------------
    // Journal
    // ---------------------------------------------------------------------------------------------

    /**
     * Every request the rig has received whose path contains {@code pathFragment}, in arrival order.
     * A suite gives each of its requests a path fragment of its own, so the requests of one row are
     * counted apart from every other row's.
     *
     * @param pathFragment a fragment of the received path, such as a per-test identifier
     * @return the recorded requests
     */
    List<RecordedRequest> received(String pathFragment) {
        List<Map<String, Object>> events = admin("requests").getList("requests");
        assertNotNull(events, () -> "the challenging upstream answered no request journal. " + containerLog());
        List<RecordedRequest> received = new ArrayList<>();
        for (Map<String, Object> event : events) {
            Map<?, ?> request = assertInstanceOf(Map.class, event.get("request"), "a journaled request");
            String url = String.valueOf(request.get("url"));
            if (url.contains(pathFragment)) {
                received.add(RecordedRequest.of(request));
            }
        }
        received.sort(Comparator.comparingLong(RecordedRequest::loggedAtMillis));
        return received;
    }

    /** One {@code GET} of the admin API, made inside the container. */
    private JsonPath admin(String resource) {
        return new JsonPath(docker("read " + resource + " from the challenging upstream", "exec", CONTAINER,
                "curl", "--silent", "--fail", ADMIN + "/" + resource));
    }

    // ---------------------------------------------------------------------------------------------
    // Mappings
    // ---------------------------------------------------------------------------------------------

    /**
     * Writes the mapping file the container loads at start, readable by the container user.
     *
     * @return the number of mappings written
     */
    private int writeMappings() {
        List<String> mappings = new ArrayList<>();
        for (String scope : scopes) {
            mappings.add(mapping(SERVED_PRIORITY, NEEDS + "/" + scope, carriesScopePattern(scope), 200, NONE,
                    "served"));
            mappings.add(mapping(CHALLENGE_PRIORITY, NEEDS + "/" + scope, NONE, 403, scopeChallenge(scope),
                    "challenged"));
            mappings.add(mapping(CHALLENGE_PRIORITY, REFUSES + "/" + scope, NONE, 403, scopeChallenge(scope),
                    "challenged"));
        }
        mappings.add(mapping(CHALLENGE_PRIORITY, NEEDS_ACR, NONE, 401, authenticationChallenge(), "challenged"));
        mappings.add(mapping(SERVED_PRIORITY, OPEN, NONE, 200, NONE, "served"));
        Path file = MAPPINGS_DIRECTORY.resolve(MAPPINGS_FILE);
        try {
            Files.createDirectories(MAPPINGS_DIRECTORY);
            Files.setPosixFilePermissions(WORK_DIRECTORY, PosixFilePermissions.fromString(DIRECTORY_MODE));
            Files.setPosixFilePermissions(MAPPINGS_DIRECTORY, PosixFilePermissions.fromString(DIRECTORY_MODE));
            Files.writeString(file, "{\"mappings\": [\n" + String.join(",\n", mappings) + "\n]}\n",
                    StandardCharsets.UTF_8);
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(FILE_MODE));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write the challenging upstream's mappings to " + file, e);
        }
        return mappings.size();
    }

    /**
     * One WireMock mapping: any method on a path that contains {@code /segment} as whole segments,
     * required to carry an {@code Authorization} value matching {@code authorization} unless that is
     * {@link #NONE}, answered with {@code status}, a {@code WWW-Authenticate} of {@code challenge} unless
     * that is {@link #NONE}, and the marked JSON body.
     */
    private static String mapping(int priority, String segment, String authorization, int status,
            String challenge, String outcome) {
        String request = "\"method\": \"ANY\", \"urlPathPattern\": " + quoted(".*/" + segment + "(/.*)?")
                + (authorization.isEmpty() ? ""
                : ", \"headers\": {\"Authorization\": {\"matches\": " + quoted(authorization) + "}}");
        String headers = "\"Content-Type\": \"application/json\""
                + (challenge.isEmpty() ? "" : ", \"WWW-Authenticate\": " + quoted(challenge));
        String body = "{" + quoted(MARKER_MEMBER) + ": " + quoted(MARKER) + ", \"outcome\": " + quoted(outcome) + "}";
        return "{\"priority\": " + priority + ", \"request\": {" + request + "}, \"response\": {\"status\": "
                + status + ", \"headers\": {" + headers + "}, \"body\": " + quoted(body) + "}}";
    }

    /** A JSON string literal; the rig writes fixed ASCII text only, so quotes and backslashes are escaped. */
    private static String quoted(String text) {
        assertTrue(text.chars().allMatch(character -> character >= 0x20 && character < 0x7f),
                () -> "the challenging upstream writes printable ASCII only: " + text);
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    // ---------------------------------------------------------------------------------------------
    // Types
    // ---------------------------------------------------------------------------------------------

    /**
     * One request the rig received.
     *
     * @param method         the request method
     * @param url            the received path and query
     * @param authorized     whether an {@code Authorization} header came with it
     * @param scopes         the scope of the bearer it carried; empty when none came
     * @param loggedAtMillis when the rig recorded it, in epoch milliseconds
     * @author API Sheriff Team
     * @since 1.0
     */
    record RecordedRequest(String method, String url, boolean authorized, Set<String> scopes, long loggedAtMillis) {

        /**
         * Canonical constructor copying the scope set.
         */
        RecordedRequest {
            scopes = Set.copyOf(scopes);
        }

        private static RecordedRequest of(Map<?, ?> request) {
            String authorization = headerValue(request.get("headers"), "Authorization");
            Number loggedDate = assertInstanceOf(Number.class, request.get("loggedDate"),
                    "a journaled request carries its loggedDate");
            return new RecordedRequest(String.valueOf(request.get("method")), String.valueOf(request.get("url")),
                    authorization != null,
                    authorization == null ? Set.of() : BffEndpointScopesIT.grantedScopes(authorization),
                    loggedDate.longValue());
        }

        /**
         * The first value of a header of a journaled request, matched without regard to letter case.
         * WireMock renders a header with one value as a string and one with several as a list.
         */
        private static String headerValue(Object headers, String name) {
            if (!(headers instanceof Map<?, ?> byName)) {
                return null;
            }
            for (Map.Entry<?, ?> header : byName.entrySet()) {
                if (name.equalsIgnoreCase(String.valueOf(header.getKey()))) {
                    Object value = header.getValue();
                    if (value instanceof List<?> values) {
                        return values.isEmpty() ? null : String.valueOf(values.getFirst());
                    }
                    return value == null ? null : String.valueOf(value);
                }
            }
            return null;
        }
    }
}
