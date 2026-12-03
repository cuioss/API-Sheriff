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

import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.DOCKER;
import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.assembleConfigurationDirectory;
import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.assertApplicationPortAnswers;
import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.awaitReadiness;
import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.composeNetwork;
import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.docker;
import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.gatewayLog;
import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.managementHostPort;
import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.removeContainer;
import static de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.startBffGatewayWithSigningKeys;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.cuioss.sheriff.gateway.config.boot.ConfigBootPipeline;
import de.cuioss.sheriff.gateway.config.load.ConfigError;
import de.cuioss.sheriff.gateway.config.load.EnvSecretResolver;
import de.cuioss.sheriff.gateway.integration.BffKeycloakLoginFlow.Session;
import de.cuioss.sheriff.gateway.integration.ChallengingUpstreamRig.RecordedRequest;
import de.cuioss.sheriff.gateway.integration.OneOffGatewayContainers.BffGateway;

import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Proves the upstream-signalled step-up leg end to end (ADR-0086): a session route whose effective
 * {@code auth} block declares {@code upstream_step_up: true} answers an upstream's step-up challenge
 * itself instead of relaying it, through the native image, against the compose Keycloak and an upstream
 * that challenges.
 *
 * <h2>The topology</h2>
 *
 * One one-off server-mode BFF gateway, {@value #GATEWAY}, on the compose network, published on
 * {@value #APPLICATION_PORT}. Its configuration is assembled below {@code target/} by
 * {@link #assembleConfiguration(Path)}: the shared {@code sheriff-config} tree, a {@code gateway.yaml}
 * derived from the shared {@code sheriff-config/gateway.yaml}, and
 * {@code sheriff-config-upstream-step-up/endpoints/bff-upstream-step-up.yaml} beside the shared endpoint
 * files, so the key-on route {@value #KEY_ON} reaches this gateway alone. It authenticates as
 * {@code integration-client} with the committed key files, so the signing-key directory is mounted and
 * {@code OIDC_DPOP_KEY_FILE} names the proof key. {@code TOPOLOGY_UPSTREAM} points the shared
 * {@code UPSTREAM} alias at {@link ChallengingUpstreamRig}, an auxiliary container on the same network
 * that publishes no port. See {@code doc/development/integration-test-topology.adoc}.
 *
 * <h2>The descriptor is derived, not committed</h2>
 *
 * The shared document already carries everything the leg needs: {@code oidc.step_up.path}, server
 * session mode with refresh enabled, {@code integration-client} and its two key files. So the
 * descriptor is {@link OneOffGatewayContainers#writeDerivedDescriptor(String, Path, String, int, Map, List)}
 * over that document, the same derivation the sibling one-off gateways use, with two changes and no
 * more: the gateway-origin triple moves from {@value #SHARED_ORIGIN} to this gateway's own origin, and
 * the {@link #REMOVED_BLOCKS} are left out — {@code tls}, whose {@code passthrough_sni} would start the
 * SNI front listener on 8443, and {@code portal}, whose {@code error_pages: true} would turn an
 * HTML-accepting error answer into a page. The anchors, issuers and every other block are the shared
 * document's, so a shared endpoint that names a new anchor resolves here as on a compose instance. The
 * offline check of {@code .github/workflows/config-validation.yml} validates the set
 * {@link UpstreamStepUpConfigurationTest} assembles through the very same method, so it checks what
 * this suite starts.
 *
 * <h2>What this suite proves</h2>
 *
 * <ul>
 *   <li><em>A scope outside the session's grant</em> (row (b)): the challenged {@code GET} is not
 *       replayed; the client receives {@code 403 application/problem+json} with a {@code step_up_url}
 *       naming the scope. Following that URL as a same-origin iframe navigation widens the live
 *       session through Keycloak's {@code prompt=none} answer from the realm SSO session and lands on the
 *       completion page, which signals {@code completed} to the gateway's own origin under a CSP nonce
 *       the page's script carries. The retried call is served, with a token carrying the scope.</li>
 *   <li><em>A scope the identity provider will not grant</em> (row (c)): the completion page signals
 *       {@code refused}, no cookie is set, the session relays the scopes it had, the retried call is
 *       answered the step-up again, and the upstream has seen exactly the two calls the client made.</li>
 *   <li><em>The matched control</em>: the shared {@code /app} route reaches the same upstream with the key
 *       off and relays the very challenge — its status, its {@code WWW-Authenticate} and its body —
 *       unchanged. The difference between the two answers is the key.</li>
 *   <li><em>The loop guard</em>: a challenge for a scope the relayed token already carries is answered the
 *       terminal {@code 403} without a {@code step_up_url}, on a {@code GET} and on a {@code POST}
 *       alike, and the upstream is called once — neither refreshed nor replayed.</li>
 *   <li><em>An RFC 9470 challenge</em>: answered the step-up with an {@code acr_values}
 *       {@code step_up_url}, never replayed.</li>
 *   <li><em>The boot rules</em> (row (d)): a configuration declaring one of the removed keys
 *       {@code oidc.step_up.enabled} and {@code oidc.step_up.honor_upstream_challenge}, the key on a
 *       {@code require: bearer} route without {@code session_fallback}, or the key without
 *       {@code oidc.step_up.path}, is refused by the native image's offline check, line for line as
 *       the boot pipeline refuses it in this JVM; the unmodified configuration passes both. The offline
 *       check runs the one pipeline the boot runs ({@code ConfigBootPipeline}), so it is the boot's
 *       verdict without a gateway start per variant.</li>
 * </ul>
 *
 * <h2>What this suite does NOT prove: the refresh-and-replay leg (row (a))</h2>
 *
 * The leg refreshes and replays a bodyless request once when the challenged scope lies inside the
 * session's granted set {@code S} but outside its active set {@code A}. That state cannot be produced
 * against Keycloak through the gateway: {@code S = A} after a login, a widening replaces both with the
 * grant, a near-expiry refresh requests {@code A} and leaves {@code S} as it is, and a scope-driven
 * refresh only removes from {@code S} what the response did not return ({@code SessionRecord}). The two
 * sets drift apart only when a near-expiry refresh is answered with fewer scopes than it asked for, and
 * Keycloak cannot be made to answer one that way. A challenge for a scope inside {@code S} is therefore
 * always one for a scope inside {@code A} here, which is the loop guard's terminal answer shown here —
 * the same reason a body-bearing request inside the grant cannot be told apart from it on this stack.
 * {@link BffUpstreamStepUpReplayIT} proves the refresh-and-replay leg end to end against the scripted
 * identity provider of {@link StubIdentityProviderRig}, which narrows such a refresh. The body rule that
 * withholds the leg is proven at unit level with a scripted refresh seam: {@code UpstreamStepUpTest},
 * {@code GatewayEdgeRouteUpstreamStepUpTest} and {@code TokenRefreshCoordinatorTest}.
 * <p>
 * Like every {@code Bff*IT}, the suite replays cookie maps and asserts nothing about browser cookie
 * policy, and it posts no message: it reads what the completion page would post (see
 * {@link BffKeycloakLoginFlow}). Runs in the sequential Failsafe execution: it takes a fixed host port
 * and fixed container names.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@DisplayName("BFF upstream-signalled step-up — answered at the gateway, end to end")
class BffUpstreamStepUpIT {

    /**
     * The fixed host port of the gateway's application listener, published on every interface (see
     * {@link OneOffGatewayContainers#applicationPortPublication(int)}); the origin its descriptor names.
     */
    private static final int APPLICATION_PORT = 10479;

    /** The browser-facing origin of the gateway. */
    private static final String ORIGIN = "https://localhost:" + APPLICATION_PORT;

    /** The gateway container, and its alias on the compose network. */
    private static final String GATEWAY = "sheriff-upstream-step-up";

    /** The shared document this gateway's descriptor is derived from. */
    static final Path SHARED_DESCRIPTOR = DOCKER.resolve(Path.of("sheriff-config", "gateway.yaml"));

    /** The gateway origin the shared document names, which the derivation retargets. */
    static final String SHARED_ORIGIN = "https://localhost:10443";

    /**
     * The top-level blocks of the shared document this gateway must not carry: {@code tls}, whose
     * {@code passthrough_sni} would start the SNI front listener on 8443, and {@code portal}, whose
     * {@code error_pages: true} would answer an HTML-accepting error with a page.
     */
    static final List<String> REMOVED_BLOCKS = List.of("tls", "portal");

    /**
     * The committed key-on endpoint file, declaring {@value #KEY_ON}; the upstream step-up variant of
     * {@link StubIdentityProviderRig} loads the same file.
     */
    static final Path ENDPOINT_FILE = DOCKER.resolve(
            Path.of("sheriff-config-upstream-step-up", "endpoints", "bff-upstream-step-up.yaml"));

    /** Where this suite assembles what it mounts; a build output, never committed. */
    private static final Path WORK = Path.of("target", "upstream-step-up");

    /**
     * Where {@link UpstreamStepUpConfigurationTest} assembles the configuration set the offline check of
     * {@code .github/workflows/config-validation.yml} validates.
     */
    static final Path OFFLINE_CHECK_SET = WORK.resolve("config-validation");

    /** Where the gateway finds the proof key, in the mounted signing-key directory. */
    private static final String PROOF_KEY_FILE = "/app/signing-keys/dpop-ec.pem";

    /** The two placeholders the configuration reads, as the gateway and the offline check are given them. */
    private static final Map<String, String> ENVIRONMENT = Map.of(
            "OIDC_DPOP_KEY_FILE", PROOF_KEY_FILE,
            "TOPOLOGY_UPSTREAM", ChallengingUpstreamRig.ORIGIN);

    /** The route that declares {@code upstream_step_up: true}. */
    private static final String KEY_ON = "/app/challenged";

    /** The shared session route on the same upstream, which does not. */
    private static final String KEY_OFF = "/app";

    /** The optional client scope Keycloak grants when asked. */
    private static final String GRANTABLE_SCOPE = BffEndpointScopesIT.ENDPOINT_SCOPE;

    /** The scope the realm assigns to no client, so a pushed request naming it is refused. */
    private static final String REFUSED_SCOPE = "sheriff_it_unassigned";

    /** The configured {@code oidc.step_up.path}. */
    private static final String STEP_UP_PATH = "/bff/step-up";

    /** The {@code acr_values} the RFC 9470 challenge names, percent-encoded as a query value. */
    private static final String DEMANDED_ACR_ENCODED = "urn%3Asheriff%3Ait%3Aupstream-gold";

    /** A login whose return target needs {@code oidc.scopes} alone. */
    private static final String PLAIN_LOGIN_PATH = KEY_OFF + "/" + ChallengingUpstreamRig.OPEN + "/login";

    /** A login whose return target, the shared scoped route, needs the grantable scope as well. */
    private static final String SCOPED_LOGIN_PATH = "/bff/login?returnUrl=/app/scoped/get";

    private static final String STEP_UP_URL = "step_up_url";
    private static final String PROBLEM_JSON = "application/problem+json";
    private static final String ACCEPT = "Accept";
    private static final String WWW_AUTHENTICATE = "WWW-Authenticate";
    private static final String CONTENT_SECURITY_POLICY = "Content-Security-Policy";
    private static final String CALLBACK_PREFIX = ORIGIN + "/bff/callback?";

    private static final long BOOT_TIMEOUT_SECONDS = 90L;

    /** The message the completion page posts: its type, its outcome and the target origin. */
    private static final Pattern POSTED_MESSAGE =
            Pattern.compile("postMessage\\(\\{\"type\": \"([^\"]+)\", \"outcome\": \"([^\"]+)\"\\}, \"([^\"]+)\"\\)");
    private static final Pattern SCRIPT_NONCE = Pattern.compile("<script nonce=\"([^\"]+)\">");
    private static final Pattern CSP_NONCE = Pattern.compile("script-src 'nonce-([^']+)'");

    private static ChallengingUpstreamRig rig;

    @BeforeAll
    static void startTheRigAndTheGateway() {
        removeContainer(GATEWAY);
        String network = composeNetwork();
        rig = ChallengingUpstreamRig.start(network, List.of(GRANTABLE_SCOPE, REFUSED_SCOPE));
        Path configuration = assembleConfiguration(WORK.resolve("configuration"));
        List<String> environment = new ArrayList<>();
        ENVIRONMENT.forEach((name, value) -> environment.add(name + "=" + value));
        startBffGatewayWithSigningKeys(new BffGateway(GATEWAY, network, GATEWAY, APPLICATION_PORT, configuration,
                "localhost.crt", "localhost.key", environment), List.of());
        awaitReadiness(GATEWAY, "https://localhost:" + managementHostPort(APPLICATION_PORT),
                response -> response.statusCode() == 200, BOOT_TIMEOUT_SECONDS,
                "the upstream step-up gateway to report readiness UP");
        assertApplicationPortAnswers(GATEWAY, ORIGIN);
    }

    @AfterAll
    static void removeTheGatewayAndTheRig() {
        removeContainer(GATEWAY);
        if (rig != null) {
            rig.close();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // The configuration: one derivation for this suite and for the offline check of config-validation.yml
    // ---------------------------------------------------------------------------------------------

    /**
     * Derives this gateway's descriptor from {@link #SHARED_DESCRIPTOR}: the origin triple retargeted at
     * {@value #APPLICATION_PORT} and the {@link #REMOVED_BLOCKS} left out, nothing else changed.
     *
     * @return the derived descriptor, below {@code target/}{@value #GATEWAY}
     */
    static Path derivedDescriptor() {
        return OneOffGatewayContainers.writeDerivedDescriptor(GATEWAY, SHARED_DESCRIPTOR, SHARED_ORIGIN,
                APPLICATION_PORT, Map.of(), REMOVED_BLOCKS);
    }

    /**
     * Assembles the configuration directory this gateway mounts: the shared tree, the
     * {@link #derivedDescriptor() derived descriptor} as its {@code gateway.yaml} and the key-on endpoint
     * file beside the shared ones. {@link UpstreamStepUpConfigurationTest} assembles the set the offline
     * check of {@code .github/workflows/config-validation.yml} validates through this method too, so the
     * workflow and this suite cannot assemble two different configurations.
     *
     * @param destination where to assemble; strictly below the module's {@code target/}
     * @return the assembled directory, absolute
     */
    static Path assembleConfiguration(Path destination) {
        return assembleConfigurationDirectory(destination, derivedDescriptor(), List.of(ENDPOINT_FILE));
    }

    // ---------------------------------------------------------------------------------------------
    // The browser leg
    // ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("(b) a scope outside the grant: step-up answer, silent widening, completion page 'completed', retry served")
    void scopeOutsideTheGrantIsSteppedUpAndTheRetryIsServed() {
        Session session = BffKeycloakLoginFlow.login(PLAIN_LOGIN_PATH, ORIGIN);
        Map<String, String> browser = new HashMap<>(session.gatewayCookies());
        String id = requestId();
        String path = KEY_ON + "/" + ChallengingUpstreamRig.NEEDS + "/" + GRANTABLE_SCOPE + "/" + id;

        Response challenged = xhr(browser, path);

        assertStepUpAnswer(challenged, STEP_UP_PATH + "?scope=" + GRANTABLE_SCOPE);
        assertEquals(1, rig.received(id).size(), "a scope outside the session's grant is never replayed");

        Response stepUp = stepUpNavigation(browser, challenged.jsonPath().getString(STEP_UP_URL));
        assertEquals(302, stepUp.statusCode(), () -> "the step-up must redirect into the identity provider. "
                + gatewayLog(GATEWAY));
        BffLoginInitiationIT.assertPushedRequestRedirect(stepUp, "integration-client");
        browser.putAll(stepUp.getCookies());
        Response idp = BffKeycloakLoginFlow.keycloak(session.keycloakCookies())
                .redirects().follow(false)
                .when().get(BffKeycloakLoginFlow.location(stepUp))
                .then().extract().response();
        assertEquals(302, idp.statusCode(), "Keycloak must answer the prompt=none request from the SSO session "
                + "with a redirect, not with a page of its own");
        String callbackUrl = BffKeycloakLoginFlow.location(idp);
        // The URL stays out of the messages: it carries the authorization code.
        assertTrue(callbackUrl.startsWith(CALLBACK_PREFIX) && callbackUrl.contains("code=")
                && !callbackUrl.contains("error="), "the silent attempt must return a code to the gateway callback");

        Response completion = navigation(browser).urlEncodingEnabled(false).when().get(callbackUrl)
                .then().extract().response();

        assertCompletionPage(completion, "completed");
        BffKeycloakLoginFlow.absorbSetCookies(browser, completion);
        Response retried = xhr(browser, path);
        assertEquals(200, retried.statusCode(), () -> "the retried call must be served once the session was "
                + "widened. " + gatewayLog(GATEWAY));
        assertEquals(ChallengingUpstreamRig.MARKER, retried.path(ChallengingUpstreamRig.MARKER_MEMBER),
                "the retried call must be the upstream's own answer");
        List<RecordedRequest> received = rig.received(id);
        assertAll("the upstream saw the first call and the retry, and nothing in between",
                () -> assertEquals(2, received.size(), () -> "received: " + received),
                () -> assertFalse(received.getFirst().scopes().contains(GRANTABLE_SCOPE),
                        "precondition: the first call relayed a token without the scope"),
                () -> assertTrue(received.getLast().scopes().contains(GRANTABLE_SCOPE),
                        () -> "the retry relays a token carrying the scope; it carried " + received.getLast().scopes()));
    }

    @Test
    @DisplayName("(c) a scope the IdP refuses: completion page 'refused', session unchanged, retry 403, no further upstream call")
    void scopeTheIdentityProviderRefusesIsSignalledAndTheSessionSurvives() {
        Session session = BffKeycloakLoginFlow.login(PLAIN_LOGIN_PATH, ORIGIN);
        Map<String, String> browser = session.gatewayCookies();
        Set<String> before = relayedScopes(browser);
        String id = requestId();
        String path = KEY_ON + "/" + ChallengingUpstreamRig.NEEDS + "/" + REFUSED_SCOPE + "/" + id;
        String expectedStepUpUrl = STEP_UP_PATH + "?scope=" + REFUSED_SCOPE;

        Response challenged = xhr(browser, path);
        assertStepUpAnswer(challenged, expectedStepUpUrl);

        Response completion = stepUpNavigation(browser, challenged.jsonPath().getString(STEP_UP_URL));

        assertCompletionPage(completion, "refused");
        assertNoSetCookie(completion, "a refused push stores nothing and leaves the session cookie as it was");
        Response retried = xhr(browser, path);
        assertStepUpAnswer(retried, expectedStepUpUrl);
        assertEquals(2, rig.received(id).size(), "the upstream sees the first call and the retry, and no replay "
                + "of either");
        assertEquals(before, relayedScopes(browser),
                "the session keeps relaying the scopes it had, under the cookie the login set");
    }

    @Test
    @DisplayName("control: the shared /app route, key off, relays the same upstream challenge unchanged")
    void keyOffRouteRelaysTheChallengeUnchanged() {
        Session session = BffKeycloakLoginFlow.login(PLAIN_LOGIN_PATH, ORIGIN);
        String id = requestId();

        Response relayed = xhr(session.gatewayCookies(),
                KEY_OFF + "/" + ChallengingUpstreamRig.NEEDS + "/" + GRANTABLE_SCOPE + "/" + id);

        assertAll("the upstream's own challenge, relayed",
                () -> assertEquals(403, relayed.statusCode()),
                () -> assertEquals(ChallengingUpstreamRig.scopeChallenge(GRANTABLE_SCOPE),
                        relayed.getHeader(WWW_AUTHENTICATE), "the challenge reaches the client unchanged"),
                () -> assertEquals(ChallengingUpstreamRig.MARKER, relayed.path(ChallengingUpstreamRig.MARKER_MEMBER),
                        "the body is the upstream's"),
                () -> assertNull(relayed.path(STEP_UP_URL), "the key is off: no step-up is offered"),
                () -> assertEquals(1, rig.received(id).size(), "a relayed challenge is not replayed"));
    }

    @Test
    @DisplayName("an RFC 9470 challenge is answered with an acr_values step-up URL and never replayed")
    void authenticationContextChallengeIsSteppedUp() {
        Session session = BffKeycloakLoginFlow.login(PLAIN_LOGIN_PATH, ORIGIN);
        String id = requestId();

        Response answered = xhr(session.gatewayCookies(), KEY_ON + "/" + ChallengingUpstreamRig.NEEDS_ACR + "/" + id);

        assertStepUpAnswer(answered, STEP_UP_PATH + "?acr_values=" + DEMANDED_ACR_ENCODED);
        assertEquals(1, rig.received(id).size(), "an RFC 9470 challenge is never replayed");
    }

    // ---------------------------------------------------------------------------------------------
    // The loop guard
    // ---------------------------------------------------------------------------------------------

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"GET", "POST"})
    @DisplayName("a challenge for a scope the relayed token carries is the terminal 403, neither refreshed nor replayed")
    void challengeForAScopeTheTokenCarriesIsTheTerminalAnswer(String method) {
        Session session = BffKeycloakLoginFlow.login(SCOPED_LOGIN_PATH, ORIGIN);
        assertTrue(relayedScopes(session.gatewayCookies()).contains(GRANTABLE_SCOPE),
                "precondition: a login for the scoped route relays a token carrying " + GRANTABLE_SCOPE);
        String id = requestId();
        String path = KEY_ON + "/" + ChallengingUpstreamRig.REFUSES + "/" + GRANTABLE_SCOPE + "/" + id;

        Response answered = "POST".equals(method)
                ? BffKeycloakLoginFlow.gateway(session.gatewayCookies(), ORIGIN)
                .header(ACCEPT, "application/json")
                .header("Origin", ORIGIN)
                .contentType("application/json")
                .body("{\"probe\":\"" + id + "\"}")
                .redirects().follow(false)
                .when().post(path)
                .then().extract().response()
                : xhr(session.gatewayCookies(), path);

        List<RecordedRequest> received = rig.received(id);
        assertAll("the loop guard's terminal answer",
                () -> assertEquals(403, answered.statusCode(), () -> gatewayLog(GATEWAY)),
                () -> assertTrue(answered.contentType().contains(PROBLEM_JSON), "the answer is the gateway's problem"),
                () -> assertNull(answered.path(STEP_UP_URL), "a step-up cannot cure it, so none is offered"),
                () -> assertNull(answered.path(ChallengingUpstreamRig.MARKER_MEMBER), "the challenge is not relayed"),
                () -> assertEquals(1, received.size(), () -> "one upstream call, no replay: " + received),
                () -> assertEquals(method, received.getFirst().method()));
    }

    // ---------------------------------------------------------------------------------------------
    // The boot rules
    // ---------------------------------------------------------------------------------------------

    /**
     * A configuration the boot refuses, made by one textual change to the derived descriptor or to the
     * committed endpoint file.
     */
    enum BootRefusal {

        /** The removed key {@code oidc.step_up.enabled}, declared. */
        REMOVED_ENABLED_KEY(true, Fixture.STEP_UP_BLOCK, Fixture.STEP_UP_BLOCK + "    enabled: true\n",
            List.of("INVALID gateway.yaml", "enabled")),

        /** The removed key {@code oidc.step_up.honor_upstream_challenge}, declared. */
        REMOVED_HONOR_KEY(true, Fixture.STEP_UP_BLOCK, Fixture.STEP_UP_BLOCK + "    honor_upstream_challenge: true\n",
                List.of("INVALID gateway.yaml", "honor_upstream_challenge")),

        /** The key on a {@code require: bearer} route without {@code session_fallback}. */
        KEY_WITHOUT_A_SESSION_POSTURE(false, Fixture.SESSION_AUTH,
                Fixture.SESSION_AUTH.replace("require: session", "require: bearer"),
                List.of("/endpoint/auth", "on a posture that bears no session")),

        /** The key on a gateway without {@code oidc.step_up.path}. */
        KEY_WITHOUT_A_STEP_UP_PATH(true, Fixture.STEP_UP_BLOCK, "",
                List.of("/endpoint/auth", "oidc.step_up.path is not configured"));

        private final boolean inDescriptor;
        private final String committed;
        private final String replacement;
        private final List<String> diagnostic;

        BootRefusal(boolean inDescriptor, String committed, String replacement, List<String> diagnostic) {
            this.inDescriptor = inDescriptor;
            this.committed = committed;
            this.replacement = replacement;
            this.diagnostic = diagnostic;
        }
    }

    /** The text each {@link BootRefusal} changes. */
    private static final class Fixture {

        /** The {@code oidc.step_up} block of the derived descriptor, as the derivation renders it. */
        static final String STEP_UP_BLOCK = "  step_up:\n    path: /bff/step-up\n";

        /** The endpoint-level {@code auth} block of the key-on endpoint. */
        static final String SESSION_AUTH = "  auth:\n    require: session\n    upstream_step_up: true\n";

        private Fixture() {
        }
    }

    @Test
    @DisplayName("control: the unmodified configuration passes the boot pipeline and the image's offline check")
    void unmodifiedConfigurationPasses() {
        Path configuration = assembleConfiguration(WORK.resolve("boot-control"));

        List<String> expected = jvmVerdict(configuration);
        OfflineCheck check = offlineCheck(configuration);

        assertAll("the unmodified configuration",
                () -> assertEquals(List.of(), expected, "the boot pipeline admits it"),
                () -> assertEquals(0, check.exitCode(), check::output),
                () -> assertTrue(check.output().lines().anyMatch(line -> line.startsWith("RESULT: violations=0 ")),
                        check::output));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(BootRefusal.class)
    @DisplayName("(d) the boot refuses a removed step_up key and each misuse of upstream_step_up")
    void bootRefusesTheConfiguration(BootRefusal refusal) throws Exception {
        Path configuration = refusedConfiguration(refusal);

        List<String> expected = jvmVerdict(configuration);
        OfflineCheck check = offlineCheck(configuration);

        List<String> printed = check.output().lines().filter(line -> line.startsWith("INVALID ")).toList();
        assertAll("the refused configuration " + refusal,
                () -> assertEquals(1, check.exitCode(), () -> "a refused configuration exits 1: " + check.output()),
                () -> assertEquals(expected, printed, "the native check reports the boot pipeline's verdict"),
                () -> assertTrue(printed.stream().anyMatch(line -> refusal.diagnostic.stream().allMatch(line::contains)),
                        () -> "a line must carry " + refusal.diagnostic + ": " + printed));
    }

    /**
     * The configuration directory of a refusal: the derived descriptor and the committed endpoint file,
     * one of them changed as the refusal says, assembled below {@code target/} like the gateway's own.
     */
    private static Path refusedConfiguration(BootRefusal refusal) throws IOException {
        Path variant = WORK.resolve("boot-" + refusal.name().toLowerCase(Locale.ROOT));
        Path derived = derivedDescriptor();
        Path source = refusal.inDescriptor ? derived : ENDPOINT_FILE;
        String original = Files.readString(source, StandardCharsets.UTF_8);
        int at = original.indexOf(refusal.committed);
        assertTrue(at >= 0 && at == original.lastIndexOf(refusal.committed),
                () -> source + " must hold the text " + refusal + " changes exactly once");
        Path changed = variant.resolve("input").resolve(source.getFileName());
        Files.createDirectories(changed.getParent());
        Files.writeString(changed, original.replace(refusal.committed, refusal.replacement), StandardCharsets.UTF_8);
        Path descriptor = refusal.inDescriptor ? changed : derived;
        Path endpoint = refusal.inDescriptor ? ENDPOINT_FILE : changed;
        return assembleConfigurationDirectory(variant.resolve("configuration"), descriptor, List.of(endpoint));
    }

    /** The boot pipeline's violations over a configuration, rendered as the offline check prints them. */
    static List<String> jvmVerdict(Path configuration) {
        return new ConfigBootPipeline(new EnvSecretResolver(ENVIRONMENT::get)).run(configuration, null)
                .violations().stream().map(BffUpstreamStepUpIT::invalidLine).toList();
    }

    private static String invalidLine(ConfigError violation) {
        return "INVALID " + violation.file() + " [" + violation.pointer() + "]: " + violation.message();
    }

    /**
     * The outcome of one offline check.
     *
     * @param exitCode the exit status of the image
     * @param output   its merged output
     */
    private record OfflineCheck(int exitCode, String output) {
    }

    /**
     * Runs the image's offline configuration check over a configuration directory, with no network,
     * and removes the container afterwards.
     */
    private static OfflineCheck offlineCheck(Path configuration) {
        String container = GATEWAY + "-check-" + UUID.randomUUID().toString().substring(0, 8);
        List<String> arguments = new ArrayList<>(List.of("run", "-d", "--name", container, "--network", "none",
                "--read-only", "--cap-drop", "ALL", "--security-opt", "no-new-privileges:true"));
        ENVIRONMENT.forEach((name, value) -> {
            arguments.add("-e");
            arguments.add(name + "=" + value);
        });
        arguments.addAll(List.of("-v", configuration.toAbsolutePath() + ":/app/sheriff-config:ro",
                OneOffGatewayContainers.IMAGE, "--validate-config", "/app/sheriff-config"));
        try {
            docker("start the offline check " + container, arguments.toArray(String[]::new));
            String exitCode = docker("wait for the offline check " + container, "wait", container);
            String output = docker("read the offline check output " + container, "logs", container);
            return new OfflineCheck(Integer.parseInt(exitCode.strip()), output);
        } finally {
            removeContainer(container);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    /** A path segment no other request of the run carries, by which the upstream's journal is read. */
    private static String requestId() {
        return "r" + UUID.randomUUID().toString().replace("-", "");
    }

    private static Response xhr(Map<String, String> cookies, String path) {
        return BffKeycloakLoginFlow.gateway(cookies, ORIGIN)
                .header(ACCEPT, "application/json")
                .redirects().follow(false)
                .when().get(path)
                .then().extract().response();
    }

    /** A top-level navigation request to the gateway, not following redirects. */
    private static RequestSpecification navigation(Map<String, String> cookies) {
        return BffKeycloakLoginFlow.gateway(cookies, ORIGIN)
                .header(ACCEPT, "text/html")
                .redirects().follow(false);
    }

    /**
     * Opens a {@code step_up_url} the way the application does, in a hidden iframe: a same-origin
     * navigation into a frame, sent byte for byte as the gateway issued it.
     */
    private static Response stepUpNavigation(Map<String, String> cookies, String stepUpUrl) {
        assertNotNull(stepUpUrl, "the answer must name a step_up_url");
        return navigation(cookies)
                .urlEncodingEnabled(false)
                .header("Sec-Fetch-Site", "same-origin")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Dest", "iframe")
                .when().get(stepUpUrl)
                .then().extract().response();
    }

    /**
     * The scopes of the token the session relays on the key-on route, read from the upstream's journal
     * of a request that is served without a challenge.
     */
    private static Set<String> relayedScopes(Map<String, String> cookies) {
        String id = requestId();
        Response served = xhr(cookies, KEY_ON + "/" + ChallengingUpstreamRig.OPEN + "/" + id);
        assertEquals(200, served.statusCode(), () -> "the session must be served on the key-on route. "
                + gatewayLog(GATEWAY));
        List<RecordedRequest> received = rig.received(id);
        assertEquals(1, received.size(), () -> "received: " + received);
        assertTrue(received.getFirst().authorized(), "the session route relays a bearer");
        return received.getFirst().scopes();
    }

    /**
     * Asserts the gateway's step-up answer: {@code 403 application/problem+json} naming exactly
     * {@code expectedStepUpUrl}, and not the upstream's body.
     */
    private static void assertStepUpAnswer(Response answer, String expectedStepUpUrl) {
        assertAll("the step-up answer",
                () -> assertEquals(403, answer.statusCode(), () -> gatewayLog(GATEWAY)),
                () -> assertTrue(answer.contentType().contains(PROBLEM_JSON), () -> "content type " + answer.contentType()),
                () -> assertEquals(expectedStepUpUrl, answer.path(STEP_UP_URL)),
                () -> assertNull(answer.path("missing_scopes"), "missing_scopes names boot-configured scopes only"),
                () -> assertNull(answer.path(ChallengingUpstreamRig.MARKER_MEMBER), "the challenge is not relayed"));
    }

    /**
     * Asserts the completion page: {@code 200 text/html} posting {@code outcome} under the fixed message
     * type to the gateway's own origin, from a script whose nonce is the one the page's
     * {@code Content-Security-Policy} admits, a policy that lets only the gateway's own origin frame it.
     */
    private static void assertCompletionPage(Response page, String outcome) {
        String body = page.asString();
        String policy = page.getHeader(CONTENT_SECURITY_POLICY);
        Matcher message = POSTED_MESSAGE.matcher(body);
        Matcher scriptNonce = SCRIPT_NONCE.matcher(body);
        assertEquals(200, page.statusCode(), () -> "the step-up must land on the completion page. " + gatewayLog(GATEWAY));
        assertNotNull(policy, "the completion page carries a Content-Security-Policy");
        Matcher policyNonce = CSP_NONCE.matcher(policy);
        assertTrue(message.find() && scriptNonce.find() && policyNonce.find(),
                () -> "the page must post a message from a nonce-bearing script under a nonce policy: " + body);
        assertAll("the completion page",
                () -> assertTrue(page.contentType().startsWith("text/html"), page::contentType),
                () -> assertEquals("api-sheriff-step-up", message.group(1), "the fixed message type"),
                () -> assertEquals(outcome, message.group(2), "the outcome the page signals"),
                () -> assertEquals(ORIGIN, message.group(3), "the message is delivered to the gateway's origin only"),
                () -> assertEquals(policyNonce.group(1), scriptNonce.group(1),
                        "the script carries the nonce its policy admits"),
                () -> assertTrue(policy.contains("frame-ancestors 'self'"), policy),
                () -> assertTrue(policy.contains("default-src 'none'"), policy));
    }

    private static void assertNoSetCookie(Response response, String message) {
        assertTrue(response.getHeaders().getValues("Set-Cookie").isEmpty(), message);
    }
}
