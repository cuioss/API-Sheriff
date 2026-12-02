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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import de.cuioss.sheriff.gateway.integration.BffKeycloakLoginFlow.Session;
import de.cuioss.sheriff.gateway.integration.ChallengingUpstreamRig.RecordedRequest;
import de.cuioss.sheriff.gateway.integration.StubIdentityProviderRig.Endpoint;

import io.restassured.response.Response;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Proves the refresh-and-replay leg of the upstream-signalled step-up end to end (ADR-0086, acceptance
 * row (a)), through the native image, against the scripted identity provider of
 * {@link StubIdentityProviderRig} and the challenging upstream of {@link ChallengingUpstreamRig}.
 *
 * <h2>Why a scripted identity provider</h2>
 *
 * The leg refreshes and replays a bodyless request once when the upstream challenges a scope inside the
 * session's granted set {@code S} but outside its active set {@code A}. Only one thing opens that gap: a
 * near-expiry refresh answered with fewer scopes than it asked for, which leaves {@code S} as it was and
 * makes {@code A} follow the answer. Keycloak cannot be made to answer a refresh that way, so
 * {@code BffUpstreamStepUpIT}, which runs against it, cannot reach the leg; a stub whose token endpoint
 * answers what the test scripted can.
 *
 * <h2>The topology</h2>
 *
 * {@link StubIdentityProviderRig#startForUpstreamStepUp()}: the stub identity provider, the rig's gateway
 * with {@code oidc.step_up.path} and the key-on route {@value #KEY_ON} ({@code upstream_step_up: true}),
 * and a challenging upstream serving {@value #SCOPE} behind the shared {@code UPSTREAM} alias, so the
 * shared {@code /app} route reaches the same upstream without the key.
 *
 * <h2>What this suite proves</h2>
 *
 * One session, five mediated calls, each asserted on what the stub and the upstream recorded:
 * <ol>
 *   <li>The login starts on the shared scoped route, so the session's active and granted sets are
 *       {@code oidc.scopes} plus {@value #SCOPE}. Its access token is minted inside the refresh leeway.</li>
 *   <li><em>The narrowing.</em> A call on the key-off route refreshes because the token is near expiry;
 *       the grant carries the full active set and the stub answers it without {@value #SCOPE}. The
 *       upstream receives a bearer without the scope: {@code A} is narrowed, {@code S} still holds it.</li>
 *   <li><em>The control.</em> The key-off route is challenged for {@value #SCOPE} and relays the
 *       upstream's own {@code 403}, its {@code WWW-Authenticate} and its body unchanged — one upstream
 *       call, no refresh grant, no {@code step_up_url}. The difference to the next call is the key.</li>
 *   <li><em>The leg.</em> The same challenge on the key-on route, a bodyless {@code GET}, is answered
 *       by exactly one further refresh grant, carrying {@code A} plus {@value #SCOPE}, and exactly two
 *       upstream calls: the challenged one with a bearer without the scope, and one replay of the same
 *       method and URI with a bearer that carries it. The replay's {@code 200} is the client's
 *       answer. The session is a server-mode one, so the refresh is written in place under the cookie
 *       the browser already holds, and the answer sets no cookie; the cookie-mode {@code Set-Cookie} of
 *       the leg is proven at unit level.</li>
 *   <li><em>The write.</em> A further key-off call relays a bearer carrying {@value #SCOPE} without a
 *       further refresh grant: the session the leg refreshed is the one the cookie resolves.</li>
 * </ol>
 * The suite fails if the leg is removed — the challenged call is then answered the browser step-up — and
 * if it stops replaying or replays with the bearer it was challenged with.
 * <p>
 * <strong>What this suite does NOT prove.</strong> Anything about a real identity provider's handling of
 * the refresh token: the stub grants whatever it was scripted to grant and checks only the DPoP proof's
 * {@code htu} and {@code htm}. The browser leg, the loop guard and the boot rules are
 * {@code BffUpstreamStepUpIT}'s; the body rule is proven at unit level. Like every {@code Bff*IT} it
 * replays a cookie map and asserts nothing about browser cookie policy.
 * <p>
 * Runs in the sequential Failsafe execution, untagged: the stub rig and the challenging upstream each
 * have one container name, and the rig one network and one port.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@DisplayName("BFF upstream-signalled step-up — refresh and replay inside the grant, end to end")
class BffUpstreamStepUpReplayIT {

    /** The scope the upstream challenges for: inside the session's grant, outside its narrowed token. */
    private static final String SCOPE = StubIdentityProviderRig.UPSTREAM_STEP_UP_SCOPE;

    /** The route that declares {@code upstream_step_up: true}. */
    private static final String KEY_ON = "/app/challenged";

    /** The shared session route on the same upstream, which does not. */
    private static final String KEY_OFF = "/app";

    /** A navigation on the shared scoped route: a login for it asks for {@value #SCOPE} as well. */
    private static final String LOGIN_PATH = "/app/scoped/get";

    /**
     * The scope set the login asks for and is granted, spelled out: this suite asserts what is sent on
     * the wire, so it states the names itself.
     */
    private static final Set<String> FULL_SCOPES = Set.of("openid", "profile", "email", "sheriff_it_endpoint");

    /** What the stub narrows the near-expiry refresh to: {@code oidc.scopes}, without {@value #SCOPE}. */
    private static final List<String> NARROWED_SCOPES = List.of("openid", "profile", "email");

    /** {@link #NARROWED_SCOPES} plus {@value #SCOPE}: what the leg's refresh asks for and is granted. */
    private static final List<String> NARROWED_PLUS_CHALLENGED_SCOPES =
            List.of("openid", "profile", "email", "sheriff_it_endpoint");

    /**
     * A token lifetime below the descriptor's {@code session.refresh.leeway_seconds} of 30, so the first
     * mediated call refreshes because the token is near expiry.
     */
    private static final Duration INSIDE_THE_LEEWAY = Duration.ofSeconds(20);

    /** A token lifetime far above the leeway, so no near-expiry refresh is due afterwards. */
    private static final Duration FAR_FROM_EXPIRY = Duration.ofMinutes(10);

    private static final String STEP_UP_URL = "step_up_url";
    private static final String WWW_AUTHENTICATE = "WWW-Authenticate";
    private static final String SET_COOKIE = "Set-Cookie";
    private static final String PARAM_SCOPE = "scope";

    @Test
    @DisplayName("(a) a scope inside the grant but outside the narrowed token: one refresh, one replay, the replay's 200")
    void scopeInsideTheGrantIsRefreshedAndReplayedOnce() {
        try (StubIdentityProviderRig rig = StubIdentityProviderRig.startForUpstreamStepUp()) {
            ChallengingUpstreamRig upstream = rig.challengingUpstream();
            Session session = rig.login(LOGIN_PATH, INSIDE_THE_LEEWAY);
            assertEquals(FULL_SCOPES, scopeOf(rig.received(Endpoint.PUSHED_AUTHORIZATION_REQUEST).getLast(),
                    "the pushed authorization request of the login"), "precondition: the login on the scoped route "
                    + "asks for oidc.scopes plus " + SCOPE + "; that set is the session's active and granted set");

            rig.script(Endpoint.TOKEN, rig.tokenAnswer(NARROWED_SCOPES, FAR_FROM_EXPIRY));
            String narrowingId = requestId();
            assertEquals(200, call(session, KEY_OFF + "/" + ChallengingUpstreamRig.OPEN + "/" + narrowingId)
                    .statusCode(), BffUpstreamStepUpReplayIT::gatewayLog);
            List<StubIdentityProviderRig.RecordedRequest> narrowing = rig.refreshGrants();
            assertAll("precondition: a near-expiry refresh answered with fewer scopes narrowed the active set",
                    () -> assertEquals(1, narrowing.size(), "the call inside the leeway records one refresh grant"),
                    () -> assertEquals(FULL_SCOPES, scopeOf(narrowing.getFirst(), "the near-expiry refresh grant"),
                            "the near-expiry refresh asks for the active set"),
                    () -> assertEquals(Set.copyOf(NARROWED_SCOPES), relayedScopes(upstream, narrowingId),
                            "the upstream receives the narrowed token"));

            String controlId = requestId();
            Response relayed = call(session, KEY_OFF + "/" + ChallengingUpstreamRig.NEEDS + "/" + SCOPE + "/" + controlId);
            assertAll("control: the key-off route relays the upstream's challenge unchanged",
                    () -> assertEquals(403, relayed.statusCode(), BffUpstreamStepUpReplayIT::gatewayLog),
                    () -> assertEquals(ChallengingUpstreamRig.scopeChallenge(SCOPE), relayed.getHeader(WWW_AUTHENTICATE),
                            "the challenge reaches the client unchanged"),
                    () -> assertEquals(ChallengingUpstreamRig.MARKER, relayed.path(ChallengingUpstreamRig.MARKER_MEMBER),
                            "the body is the upstream's"),
                    () -> assertNull(relayed.path(STEP_UP_URL), "the key is off: no step-up is offered"),
                    () -> assertEquals(1, upstream.received(controlId).size(), "a relayed challenge is not replayed"),
                    () -> assertEquals(1, rig.refreshGrants().size(), "a relayed challenge refreshes nothing"));

            rig.script(Endpoint.TOKEN, rig.tokenAnswer(NARROWED_PLUS_CHALLENGED_SCOPES, FAR_FROM_EXPIRY));
            String replayId = requestId();
            Response replayed = call(session, KEY_ON + "/" + ChallengingUpstreamRig.NEEDS + "/" + SCOPE + "/" + replayId);
            List<RecordedRequest> received = upstream.received(replayId);
            List<StubIdentityProviderRig.RecordedRequest> grants = rig.refreshGrants();
            assertAll("the leg: one refresh for the challenged scope, one replay, the replay's answer relayed",
                    () -> assertEquals(200, replayed.statusCode(), BffUpstreamStepUpReplayIT::gatewayLog),
                    () -> assertEquals(ChallengingUpstreamRig.MARKER, replayed.path(ChallengingUpstreamRig.MARKER_MEMBER),
                            "the answer is the upstream's own"),
                    () -> assertEquals("served", replayed.path("outcome"), "the answer is the replay's, not the challenge"),
                    () -> assertNull(replayed.path(STEP_UP_URL), "no browser leg"),
                    () -> assertEquals(2, grants.size(), () -> "exactly one further refresh grant: " + grants.size()),
                    () -> assertEquals(Set.copyOf(NARROWED_PLUS_CHALLENGED_SCOPES),
                            scopeOf(grants.getLast(), "the leg's refresh grant"),
                            "the leg's refresh asks for the active set plus the challenged scope"),
                    () -> assertEquals(2, received.size(),
                            () -> "the challenged call and exactly one replay: " + received),
                    () -> assertEquals(List.of("GET", "GET"), received.stream().map(RecordedRequest::method).toList(),
                            "the replay keeps the method"),
                    () -> assertEquals(received.getFirst().url(), received.getLast().url(), "the replay keeps the URI"),
                    () -> assertFalse(received.getFirst().scopes().contains(SCOPE),
                            "the challenged call relayed the narrowed token"),
                    () -> assertTrue(received.getLast().scopes().contains(SCOPE),
                            () -> "the replay relays the refreshed token; it carried " + received.getLast().scopes()),
                    () -> assertTrue(replayed.getHeaders().getValues(SET_COOKIE).isEmpty(), "a server-mode refresh "
                            + "is written in place under the handle the browser holds, so the answer sets no cookie"));

            String followUpId = requestId();
            assertEquals(200, call(session, KEY_OFF + "/" + ChallengingUpstreamRig.OPEN + "/" + followUpId)
                    .statusCode(), BffUpstreamStepUpReplayIT::gatewayLog);
            assertAll("the leg's refresh is the session's from now on",
                    () -> assertEquals(Set.copyOf(NARROWED_PLUS_CHALLENGED_SCOPES), relayedScopes(upstream, followUpId),
                            "the next call relays the refreshed token"),
                    () -> assertEquals(2, rig.refreshGrants().size(), "and refreshes nothing further"));
        }
    }

    /** A path segment no other request of the run carries, by which the upstream's journal is read. */
    private static String requestId() {
        return "r" + UUID.randomUUID().toString().replace("-", "");
    }

    /** One API call on the rig's gateway with the session's cookies, not following redirects. */
    private static Response call(Session session, String path) {
        return BffKeycloakLoginFlow.gateway(session.gatewayCookies(), StubIdentityProviderRig.ORIGIN)
                .header("Accept", "application/json")
                .redirects().follow(false)
                .when().get(path)
                .then().extract().response();
    }

    /** The scopes of the one bearer the upstream received for the request {@code id}. */
    private static Set<String> relayedScopes(ChallengingUpstreamRig upstream, String id) {
        List<RecordedRequest> received = upstream.received(id);
        assertEquals(1, received.size(), () -> "received: " + received);
        assertTrue(received.getFirst().authorized(), "the session route relays a bearer");
        return received.getFirst().scopes();
    }

    /**
     * The scope names a recorded request carries as its {@code scope} form parameter.
     *
     * @param request the recorded request
     * @param what    which recorded request this is, for the failure message
     * @return the names, as a set; a request without the parameter, or one naming a scope twice, fails
     */
    private static Set<String> scopeOf(StubIdentityProviderRig.RecordedRequest request, String what) {
        String scope = request.form().get(PARAM_SCOPE);
        assertNotNull(scope, () -> what + " carries no scope form parameter; its parameters are "
                + request.form().keySet());
        List<String> names = List.of(scope.split(" "));
        Set<String> distinct = new TreeSet<>(names);
        assertEquals(names.size(), distinct.size(), () -> what + " names a scope more than once: " + scope);
        return distinct;
    }

    private static String gatewayLog() {
        return OneOffGatewayContainers.gatewayLog(StubIdentityProviderRig.GATEWAY);
    }
}
