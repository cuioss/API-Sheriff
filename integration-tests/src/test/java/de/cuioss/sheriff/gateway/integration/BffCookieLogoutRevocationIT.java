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

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import de.cuioss.sheriff.gateway.integration.BffKeycloakLoginFlow.Session;

import io.restassured.http.Cookie;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Proves that an RP-initiated logout of a <em>stateless sealed-cookie</em> session revokes, at the
 * identity provider, the refresh token sealed in the cookie the logout request presents (RFC 7009,
 * ADR-0080) — the cookie-mode counterpart of the revocation leg {@code BffLogoutIT} proves in server
 * mode.
 * <p>
 * <strong>Why the {@code api-sheriff-cookie-refresh} instance.</strong> A cookie-mode session holds a
 * refresh token only when {@code oidc.session.refresh.enabled} is on: with refresh off the code
 * exchange drops it before it is sealed, and a session without a refresh token sends no revocation
 * request at all. {@code api-sheriff-cookie} runs with refresh off, so a logout there could never be
 * observed revoking anything. This suite therefore drives
 * {@link BffKeycloakLoginFlow#COOKIE_REFRESH_GATEWAY_ORIGIN}, which seals the refresh token and
 * authenticates as {@value #CLIENT_ID}. It makes no request inside the near-expiry window, so no
 * refresh runs and the token the logout revokes is the one the login sealed.
 * <p>
 * <strong>How the revocation is observed.</strong> Keycloak answers a refresh-token revocation by
 * detaching the revoking client from the user session the token belongs to, so the effect is read off
 * the realm through the admin API: before the logout the user session whose id is the {@code sid} of
 * the session's ID token names {@value #CLIENT_ID} among its clients; after it, no session of the user
 * with that id does. The precondition keeps the assertion from passing on a {@code sid} that never
 * named the client.
 * <p>
 * <strong>Why the detachment can only come from the revocation.</strong> The suite does not follow the
 * end-session redirect, so Keycloak never sees the browser's end-session request, and a stateless
 * gateway has no server-side session whose destruction could reach the realm. Bound to a revocation
 * that sent nothing, the gateway would leave the user session naming {@value #CLIENT_ID} and the
 * assertion would go red. The realm is read once, right after the {@code 302}: the revocation is made
 * synchronously before the redirect is built, so a revocation landing only later would be a defect of
 * that contract, not a timing margin to wait out.
 * <p>
 * <strong>What it does not assert.</strong> That a retained copy of the logged-out cookie is refused at
 * once: it is not. In this mode the cookie <em>is</em> the session and still carries a usable access
 * token; a retained copy ends at its next transparent refresh, which the revoked refresh token fails
 * (see {@code doc/variants/03-bff-cookie.adoc}). Nor that the access token is revoked: it stays valid at
 * a resource server until it expires.
 * <p>
 * <strong>Why the admin-API calls live in this class.</strong> {@code FailsafeConcurrencyContractTest}
 * detects admin-API use by reading the source text of each class, so a helper elsewhere would hide this
 * suite's admin-API use from it. The class carries no {@code sleep-bound} tag and runs in the sequential
 * execution: it logs in as {@link BffKeycloakLoginFlow#REFRESH_USERNAME}, whose sessions the concurrent
 * suites hold too, and the admin API is only read here, never used to end a session. The revocation it
 * provokes detaches the client from the one user session this suite created.
 * <p>
 * This suite deliberately does not extend {@code BaseIntegrationTest}: that base binds the primary
 * server-mode instance's origin, while every gateway request here must go to the cookie-refresh
 * instance.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
class BffCookieLogoutRevocationIT {

    /** The cookie-mode gateway instance that seals a refresh token into the session cookie. */
    private static final String COOKIE_REFRESH_ORIGIN = BffKeycloakLoginFlow.COOKIE_REFRESH_GATEWAY_ORIGIN;

    /** The default session-cookie name; the overlay declares no {@code session.cookie_name}. */
    private static final String SESSION_COOKIE = "__Host-sheriff-session";

    /** The require:session route mediating a bearer to the go-httpbin echo upstream. */
    private static final String SESSION_ROUTE = "/app/get";

    /**
     * The end-session endpoint the integration realm publishes under its browser-facing identity, which
     * is what the gateway redirects the browser to.
     */
    private static final String END_SESSION_ENDPOINT = "https://" + BffKeycloakLoginFlow.KEYCLOAK_HOST_AUTHORITY
            + "/realms/integration/protocol/openid-connect/logout";

    /** The host-published Keycloak origin the test JVM can reach (compose {@code 1443 -> 8443}). */
    private static final String KEYCLOAK_ORIGIN = "https://" + BffKeycloakLoginFlow.KEYCLOAK_HOST_AUTHORITY;

    /** The realm client the cookie-refresh instance authenticates as, and revokes the token as. */
    private static final String CLIENT_ID = "cookie-refresh-client";

    /** The query parameter of the end-session redirect that carries the session's ID token. */
    private static final String ID_TOKEN_HINT = "id_token_hint";

    /** The {@code sid} claim of a decoded JWT payload. */
    private static final Pattern SID_CLAIM = Pattern.compile("\"sid\"\\s*:\\s*\"([^\"]+)\"");

    private static final int OK = 200;

    @Test
    @DisplayName("cookie-mode RP-initiated logout clears the sealed cookie and revokes its refresh token at Keycloak")
    void cookieModeLogoutRevokesTheSealedRefreshToken() {
        // Arrange — a real login on the refresh-enabled cookie instance, a working mediated request, and
        // the Keycloak sessions of the user that cookie-refresh-client is attached to, read before
        // anything is logged out.
        Session session = BffKeycloakLoginFlow.login(SESSION_ROUTE, COOKIE_REFRESH_ORIGIN,
                BffKeycloakLoginFlow.REFRESH_USERNAME, BffKeycloakLoginFlow.REFRESH_PASSWORD);
        assertNotNull(session.gatewayCookies().get(SESSION_COOKIE),
                "the login must establish a sealed " + SESSION_COOKIE + " cookie");
        BffKeycloakLoginFlow.gateway(session.gatewayCookies(), COOKIE_REFRESH_ORIGIN)
                .when().get(SESSION_ROUTE)
                .then().statusCode(OK);
        String adminToken = adminToken();
        String userId = userIdOf(adminToken);
        Set<String> attachedBeforeLogout = sessionIdsNamingTheClient(adminToken, userId);

        // Act — log out without following the redirect, so the end-session request never reaches
        // Keycloak. REST Assured sends no fetch metadata, so the same-origin proof a browser navigating
        // from a gateway page sends is set explicitly.
        Response logout = BffKeycloakLoginFlow.gateway(session.gatewayCookies(), COOKIE_REFRESH_ORIGIN)
                .header("Sec-Fetch-Site", "same-origin")
                .redirects().follow(false)
                .when().get("/bff/logout")
                .then().statusCode(302)
                .extract().response();

        // Assert — the redirect goes to the realm's end-session endpoint carrying the ID token, and the
        // browser's copy of the sealed session is cleared. The location stays out of every message.
        String location = logout.header("Location");
        assertNotNull(location, "RP-initiated logout must redirect into the logout round trip");
        assertTrue(location.startsWith(END_SESSION_ENDPOINT + "?"),
                "cookie-mode logout of a live session must redirect to the realm's end-session endpoint");
        Cookie cleared = logout.getDetailedCookies().get(SESSION_COOKIE);
        assertNotNull(cleared, "logout must emit the clearing Set-Cookie for the sealed session");
        assertEquals(0, cleared.getMaxAge(), "the clearing cookie must expire immediately");

        // Assert — the refresh token sealed in the presented cookie is revoked at Keycloak: the user
        // session the logged-out session belonged to no longer names cookie-refresh-client.
        String sid = sidOf(location);
        assertTrue(attachedBeforeLogout.contains(sid),
                () -> "precondition: before the logout, the Keycloak session named by the sid of the session's"
                        + " ID token must have " + CLIENT_ID + " attached (" + attachedBeforeLogout.size()
                        + " session(s) of the user had it); otherwise its absence afterwards proves nothing"
                        + " about the revocation");
        Set<String> attachedAfterLogout = sessionIdsNamingTheClient(adminToken, userId);
        assertFalse(attachedAfterLogout.contains(sid),
                () -> "the cookie-mode logout must revoke the refresh token sealed in the presented cookie,"
                        + " which detaches " + CLIENT_ID + " from the user session; it is still attached. The"
                        + " end-session redirect was not followed and the binding is stateless, so only the"
                        + " revocation could have detached it: check that the gateway log carries no"
                        + " ApiSheriff-147 (a failed revocation), that the instance runs with"
                        + " oidc.session.refresh.enabled: true (otherwise no refresh token is sealed), and that"
                        + " the realm's discovery document declares a revocation_endpoint");
    }

    /**
     * Reads the {@code sid} claim of the ID token the end-session redirect carries as its
     * {@code id_token_hint}. The payload is decoded, not verified: the token came from the gateway the
     * suite is testing, and only the claim naming the Keycloak user session is needed.
     * <p>
     * No message names the location, the token or the claim value.
     *
     * @param location the end-session redirect's {@code Location}
     * @return the {@code sid} claim of the ID token
     */
    private static String sidOf(String location) {
        String rawQuery = URI.create(location).getRawQuery();
        assertNotNull(rawQuery, "the end-session redirect must carry a query");
        Optional<String> idToken = List.of(rawQuery.split("&")).stream()
                .filter(parameter -> parameter.startsWith(ID_TOKEN_HINT + "="))
                .map(parameter -> URLDecoder.decode(parameter.substring(ID_TOKEN_HINT.length() + 1),
                        StandardCharsets.UTF_8))
                .findFirst();
        assertTrue(idToken.isPresent(), "the end-session redirect must carry an id_token_hint parameter");
        String[] segments = idToken.get().split("\\.");
        assertEquals(3, segments.length, "the id_token_hint must be a compact-serialized JWT of three segments");
        String payload = new String(Base64.getUrlDecoder().decode(segments[1]), StandardCharsets.UTF_8);
        Matcher sid = SID_CLAIM.matcher(payload);
        assertTrue(sid.find(), "the ID token must carry a sid claim naming the Keycloak user session");
        return sid.group(1);
    }

    /**
     * The ids of the Keycloak user sessions of {@code userId} that {@value #CLIENT_ID} is attached to:
     * the sessions whose {@code clients} map, client UUID to client id, names it.
     *
     * @param adminToken a master-realm admin token
     * @param userId     the Keycloak id of the user
     * @return the session ids, empty when there are none
     */
    private static Set<String> sessionIdsNamingTheClient(String adminToken, String userId) {
        List<Map<String, Object>> sessions = admin(adminToken)
                .when().get(KEYCLOAK_ORIGIN + "/admin/realms/integration/users/" + userId + "/sessions")
                .then().statusCode(OK)
                .extract().jsonPath().getList("$");
        return sessions.stream()
                .filter(candidate -> candidate.get("clients") instanceof Map<?, ?> clients
                        && clients.containsValue(CLIENT_ID))
                .map(candidate -> Objects.toString(candidate.get("id"), ""))
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Resolves {@link BffKeycloakLoginFlow#REFRESH_USERNAME} in the {@code integration} realm.
     *
     * @param adminToken a master-realm admin token
     * @return the user's Keycloak id
     */
    private static String userIdOf(String adminToken) {
        String userId = admin(adminToken)
                .queryParam("username", BffKeycloakLoginFlow.REFRESH_USERNAME)
                .queryParam("exact", true)
                .when().get(KEYCLOAK_ORIGIN + "/admin/realms/integration/users")
                .then().statusCode(OK)
                .extract().path("[0].id");
        assertNotNull(userId, "the admin API must resolve " + BffKeycloakLoginFlow.REFRESH_USERNAME
                + " in the integration realm");
        return userId;
    }

    private static String adminToken() {
        String token = keycloak()
                .contentType("application/x-www-form-urlencoded")
                .formParam("grant_type", "password")
                .formParam("client_id", "admin-cli")
                .formParam("username", "admin")
                .formParam("password", "admin")
                .when().post(KEYCLOAK_ORIGIN + "/realms/master/protocol/openid-connect/token")
                .then().statusCode(OK)
                .extract().path("access_token");
        assertNotNull(token, "the Keycloak master realm must issue an admin token");
        return token;
    }

    private static RequestSpecification admin(String adminToken) {
        return keycloak().auth().oauth2(adminToken);
    }

    private static RequestSpecification keycloak() {
        return given().config(BffKeycloakLoginFlow.clientDeadlines(BffKeycloakLoginFlow.CONNECT_TIMEOUT_SECONDS,
                BffKeycloakLoginFlow.RESPONSE_TIMEOUT_SECONDS)).relaxedHTTPSValidation();
    }
}
